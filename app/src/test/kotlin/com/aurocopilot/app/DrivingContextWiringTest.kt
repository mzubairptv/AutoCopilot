package com.aurocopilot.app

import com.aurocopilot.agent.context.DrivingContext
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10 (ADR-054): the driving-context seam's production source — fail-closed by construction.
 *
 * The rules pinned here:
 *  1. **Speed capability present and readable → the context carries the real speed** (spec
 *     §9's `DrivingContext { speed, gear }`; gear stays null — nothing in the frozen catalog
 *     exposes a gear property, and a guessed gear would be worse than none).
 *  2. **A read failure → context ABSENT, never a guessed value** — a null is the honest
 *     "not safety-relevant / not readable" answer; the assembler treats it as absent.
 *  3. **No speed capability → no source work at all** — the capability registry's discovery
 *     wins (§14), and a vehicle that does not report speed gets no context reads.
 */
class DrivingContextWiringTest {

    private class SpeedAdapter(private val behaviour: () -> Value) : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = listOf(
            VehicleCapability(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = "VEHICLE_SPEED",
                category = "DRIVING",
                readable = true,
                writable = false,
                supported = true,
                protectionLevel = ProtectionLevel.DANGEROUS,
                safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                grantableToThisApp = true,
                dataType = CapabilityDataType.FLOAT,
                unit = null,
                source = CapabilitySource.SYSTEM,
            ),
        )
        override fun getProperty(id: String): Value = behaviour()
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("speed is read-only")

        override fun subscribeToProperty(id: String) = flowOf<Value>()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("reads only in this test")

        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private fun graphWith(adapter: VehicleAdapter): AuroCopilotGraph =
        AuroCopilotGraph(
            adapter = adapter,
            modelScript = DemoSlmScripts.standard(),
            policyConfiguration = com.aurocopilot.domain.PolicyConfiguration(
                confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
            ),
        )

    @Test
    fun `a readable speed becomes driving context with a real value and no guessed gear`() {
        val g = graphWith(SpeedAdapter { Value.NumberValue(8.0) })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext, "speed capability present: context must exist")
        assertEquals(Value.NumberValue(8.0), context.speed)
        assertNull(context.gear)
    }

    @Test
    fun `a failed speed read yields ABSENT context - never a guessed value`() {
        val g = graphWith(SpeedAdapter { throw VehicleAdapterException("read refused") })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)

        assertNull(pack.drivingContext, "a failed read must leave the context absent")
    }

    private fun VehicleAdapterException(message: String) =
        com.aurocopilot.domain.VehicleAdapterException(
            com.aurocopilot.domain.VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = java.util.UUID.randomUUID(),
                type = com.aurocopilot.domain.ErrorType.CAPABILITY_ERROR,
                internalDetail = message,
                userTemplateKey = "error.capability",
                correlationId = null,
                layer = "L2",
                timestamp = java.time.Instant.now(),
            ),
        )
}
