package com.aurocopilot.agent.command

import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.tooling.ToolRegistry

/**
 * ACR-R1 (accepted by the owner 2026-12-21): turns a [RelativeCommandParser] claim into a value, from the vehicle's
 * current reading and one step. Never a guess:
 *  - the capability must be discovered as supported, readable and writable ("AVAILABLE", ACR-R1 item 3.1);
 *  - the reading must be in the vehicle snapshot, FRESH, a number, inside the tool's range, and a whole number for the
 *    fan and the volume (which take whole steps). Anything else is [Plan.NoReading], and the driver is asked for the
 *    number (ADR-126's question). An INFO_ONLY build's empty snapshot, and AAOS without an audio-volume binding
 *    (`AaosCapabilityCatalog`), land here;
 *  - a reading the snapshot read could not produce (the read throws, ADR-019 D2) is [Plan.NoReading] too;
 *  - the step is the owner's: volume 10, fan 1, temperature 1 °C. A step past the end of the range stops at the end;
 *    a reading already AT the end in that direction is [Plan.AtLimit] and nothing is written.
 *
 * The value it returns enters the unchanged chain as an ordinary absolute write (validation, policy, spoken
 * confirmation, execution, verification), so everything downstream treats it like "volume 30".
 *
 * @param readState the vehicle snapshot read, the same port context assembly reads (`VehicleAdapter.getVehicleState`)
 * @param capabilities the discovered capabilities, as context assembly and policy see them
 */
class RelativeCommandLeg(
    private val readState: () -> VehicleStateSnapshot,
    private val capabilities: CapabilityRegistry,
    val parser: RelativeCommandParser = RelativeCommandParser(),
    private val toolRegistry: ToolRegistry = ToolRegistry(),
) {

    /** What the leg decided for one claim. */
    sealed interface Plan {
        val claim: RelativeCommandParser.Decision.Claim

        /** Write [target], moved one step from [current]. */
        data class Write(
            override val claim: RelativeCommandParser.Decision.Claim,
            val current: Double,
            val target: Double,
        ) : Plan

        /** Already at the end of the range in the asked direction: nothing is written. */
        data class AtLimit(override val claim: RelativeCommandParser.Decision.Claim, val current: Double) : Plan

        /** No usable reading: ask for the number. [why] is for tests and logs, never spoken. */
        data class NoReading(override val claim: RelativeCommandParser.Decision.Claim, val why: String) : Plan
    }

    /** Plans [claim]. Never throws. */
    fun plan(claim: RelativeCommandParser.Decision.Claim): Plan {
        val tool = toolRegistry.lookup(claim.tool) ?: return Plan.NoReading(claim, "tool not in the catalog")
        val parameter = tool.schema.parameters[claim.argument]
            ?.takeIf { it.type == ParameterType.NUMBER }
            ?: return Plan.NoReading(claim, "no numeric parameter ${claim.argument}")
        val min = parameter.min ?: return Plan.NoReading(claim, "no minimum")
        val max = parameter.max ?: return Plan.NoReading(claim, "no maximum")
        val step = STEPS[claim.tool] ?: return Plan.NoReading(claim, "no step")
        val capability = capabilities.find(tool.capability) ?: return Plan.NoReading(claim, "${tool.capability} not discovered")
        if (!capability.supported || !capability.readable || !capability.writable) {
            return Plan.NoReading(claim, "${tool.capability} is not available to read and write")
        }
        val snapshot = try {
            readState()
        } catch (e: Exception) {
            // ADR-019 D2: the read fails whole. The class name only: a message can carry a path.
            return Plan.NoReading(claim, "state read failed: ${e.javaClass.simpleName}")
        }
        val state = snapshot[tool.capability] ?: return Plan.NoReading(claim, "${tool.capability} not in the snapshot")
        if (state.status != StateStatus.FRESH) return Plan.NoReading(claim, "${tool.capability} is ${state.status}")
        val current = (state.current as? Value.NumberValue)?.v ?: return Plan.NoReading(claim, "not a number")
        if (current.isNaN() || current < min || current > max) return Plan.NoReading(claim, "reading outside the range")
        if (claim.tool in WHOLE_STEP_TOOLS && current != Math.floor(current)) {
            return Plan.NoReading(claim, "a fractional reading for a whole-step setting")
        }
        val moved = when (claim.direction) {
            RelativeCommandParser.Direction.UP -> current + step
            RelativeCommandParser.Direction.DOWN -> current - step
        }
        val target = moved.coerceIn(min, max)
        if (target == current) return Plan.AtLimit(claim, current)
        return Plan.Write(claim, current, target)
    }

    companion object {
        /** The owner's steps (ACR-R1 question 1, 2026-12-21). Named so a change is one line and one ADR. */
        val STEPS: Map<String, Double> = mapOf(
            CommandPatternParser.SET_VOLUME to 10.0,
            CommandPatternParser.SET_FAN to 1.0,
            CommandPatternParser.SET_TEMPERATURE to 1.0,
        )

        /** Settings that take whole steps, as [CommandPatternParser] claims them. */
        private val WHOLE_STEP_TOOLS = setOf(CommandPatternParser.SET_VOLUME, CommandPatternParser.SET_FAN)
    }
}
