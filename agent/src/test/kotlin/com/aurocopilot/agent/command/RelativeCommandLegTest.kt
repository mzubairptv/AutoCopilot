package com.aurocopilot.agent.command

import com.aurocopilot.agent.command.RelativeCommandLeg.Plan
import com.aurocopilot.agent.command.RelativeCommandParser.Decision.Claim
import com.aurocopilot.agent.command.RelativeCommandParser.Direction
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VehicleStateSnapshot
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * ACR-R1: the step comes from the vehicle's own fresh reading, moves by the owner's step (volume 10, fan 1,
 * temperature 1 °C), stops at the end of the range, and never guesses: anything short of a usable reading is a
 * question for the number.
 */
class RelativeCommandLegTest {

    private val volumeUp = Claim(CommandPatternParser.SET_VOLUME, "level", Direction.UP)
    private val volumeDown = Claim(CommandPatternParser.SET_VOLUME, "level", Direction.DOWN)
    private val fanUp = Claim(CommandPatternParser.SET_FAN, "speed", Direction.UP)
    private val fanDown = Claim(CommandPatternParser.SET_FAN, "speed", Direction.DOWN)
    private val warmer = Claim(CommandPatternParser.SET_TEMPERATURE, "temperature", Direction.UP)
    private val cooler = Claim(CommandPatternParser.SET_TEMPERATURE, "temperature", Direction.DOWN)

    private fun capability(id: String, supported: Boolean = true, readable: Boolean = true, writable: Boolean = true) =
        VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = id,
            category = if (id == "AUDIO_VOLUME_CONTROL") "AUDIO" else "HVAC",
            readable = readable,
            writable = writable,
            supported = supported,
            protectionLevel = ProtectionLevel.NORMAL,
            safetyLevel = SafetyLevel.NON_CRITICAL,
            grantableToThisApp = true,
            dataType = CapabilityDataType.FLOAT,
            unit = null,
            source = CapabilitySource.SYSTEM,
        )

    private val all = listOf("AUDIO_VOLUME_CONTROL", "HVAC_FAN_CONTROL", "HVAC_TEMPERATURE_CONTROL")

    private fun registry(vararg caps: VehicleCapability = all.map { capability(it) }.toTypedArray()) =
        CapabilityRegistry().apply { refresh(caps.toList()) }

    private fun state(id: String, value: Value, status: StateStatus = StateStatus.FRESH) = VehicleState(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        propertyId = id,
        desired = null,
        current = value,
        reported = value,
        verified = null,
        consistent = true,
        freshness = Instant.EPOCH,
        status = status,
    )

    private fun leg(snapshot: VehicleStateSnapshot, capabilities: CapabilityRegistry = registry()) =
        RelativeCommandLeg({ snapshot }, capabilities)

    private fun reading(volume: Double = 40.0, fan: Double = 3.0, temperature: Double = 22.0): VehicleStateSnapshot = mapOf(
        "AUDIO_VOLUME_CONTROL" to state("AUDIO_VOLUME_CONTROL", Value.NumberValue(volume)),
        "HVAC_FAN_CONTROL" to state("HVAC_FAN_CONTROL", Value.NumberValue(fan)),
        "HVAC_TEMPERATURE_CONTROL" to state("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(temperature)),
    )

    @Test
    fun `one step from a mid value, the owner's steps`() {
        val leg = leg(reading(volume = 40.0, fan = 3.0, temperature = 22.0))
        assertEquals(Plan.Write(volumeUp, 40.0, 50.0), leg.plan(volumeUp))
        assertEquals(Plan.Write(volumeDown, 40.0, 30.0), leg.plan(volumeDown))
        assertEquals(Plan.Write(fanUp, 3.0, 4.0), leg.plan(fanUp))
        assertEquals(Plan.Write(fanDown, 3.0, 2.0), leg.plan(fanDown))
        assertEquals(Plan.Write(warmer, 22.0, 23.0), leg.plan(warmer))
        assertEquals(Plan.Write(cooler, 22.0, 21.0), leg.plan(cooler))
        // A half-degree temperature steps a whole degree and keeps its half.
        assertEquals(Plan.Write(cooler, 22.5, 21.5), leg(reading(temperature = 22.5)).plan(cooler))
    }

    @Test
    fun `a step past the end stops at the end, and at the end nothing is written`() {
        assertEquals(Plan.Write(volumeUp, 95.0, 100.0), leg(reading(volume = 95.0)).plan(volumeUp))
        assertEquals(Plan.Write(volumeDown, 5.0, 0.0), leg(reading(volume = 5.0)).plan(volumeDown))
        assertEquals(Plan.Write(warmer, 29.5, 30.0), leg(reading(temperature = 29.5)).plan(warmer))
        assertEquals(Plan.AtLimit(volumeUp, 100.0), leg(reading(volume = 100.0)).plan(volumeUp))
        assertEquals(Plan.AtLimit(volumeDown, 0.0), leg(reading(volume = 0.0)).plan(volumeDown))
        assertEquals(Plan.AtLimit(fanUp, 7.0), leg(reading(fan = 7.0)).plan(fanUp))
        assertEquals(Plan.AtLimit(fanDown, 0.0), leg(reading(fan = 0.0)).plan(fanDown))
        assertEquals(Plan.AtLimit(warmer, 30.0), leg(reading(temperature = 30.0)).plan(warmer))
        assertEquals(Plan.AtLimit(cooler, 16.0), leg(reading(temperature = 16.0)).plan(cooler))
        // At one end, the other direction still moves.
        assertEquals(Plan.Write(volumeDown, 100.0, 90.0), leg(reading(volume = 100.0)).plan(volumeDown))
    }

    @Test
    fun `no usable reading never guesses`() {
        // Not in the snapshot: INFO_ONLY's empty snapshot, AAOS with no audio-volume binding.
        assertIs<Plan.NoReading>(leg(emptyMap()).plan(volumeUp))
        assertIs<Plan.NoReading>(leg(reading() - "AUDIO_VOLUME_CONTROL").plan(volumeUp))
        // Stale or unknown.
        for (status in listOf(StateStatus.STALE, StateStatus.UNKNOWN)) {
            val snapshot = reading() + ("HVAC_FAN_CONTROL" to state("HVAC_FAN_CONTROL", Value.NumberValue(3.0), status))
            assertIs<Plan.NoReading>(leg(snapshot).plan(fanUp), "$status")
        }
        // Not a number, not a usable number, outside the range, or a fraction where whole steps are taken.
        for (value in listOf(Value.NullValue, Value.BooleanValue(true), Value.StringValue("3"), Value.NumberValue(Double.NaN))) {
            val snapshot = reading() + ("HVAC_FAN_CONTROL" to state("HVAC_FAN_CONTROL", value))
            assertIs<Plan.NoReading>(leg(snapshot).plan(fanUp), "$value")
        }
        assertIs<Plan.NoReading>(leg(reading(fan = 9.0)).plan(fanDown))
        assertIs<Plan.NoReading>(leg(reading(volume = -5.0)).plan(volumeUp))
        assertIs<Plan.NoReading>(leg(reading(temperature = 40.0)).plan(cooler))
        assertIs<Plan.NoReading>(leg(reading(fan = 2.5)).plan(fanUp))
        assertIs<Plan.NoReading>(leg(reading(volume = 33.3)).plan(volumeUp))
        // A read that fails (ADR-019 D2: it throws) is a question, not a crash.
        val failing = RelativeCommandLeg({ throw IllegalStateException("snapshot read failed") }, registry())
        assertIs<Plan.NoReading>(failing.plan(volumeUp))
    }

    @Test
    fun `a capability not discovered, unsupported, unreadable or unwritable never moves`() {
        val volume = "AUDIO_VOLUME_CONTROL"
        val others = all.filter { it != volume }.map { capability(it) }
        for (caps in listOf(
            others,
            others + capability(volume, supported = false),
            others + capability(volume, readable = false),
            others + capability(volume, writable = false),
        )) {
            assertIs<Plan.NoReading>(leg(reading(), registry(*caps.toTypedArray())).plan(volumeUp))
        }
    }

    @Test
    fun `a tool outside the catalog's numeric writes never moves`() {
        val leg = leg(reading())
        assertIs<Plan.NoReading>(leg.plan(Claim("set_window_position", "position", Direction.UP)))
        assertIs<Plan.NoReading>(leg.plan(Claim(CommandPatternParser.SET_POWER, "power", Direction.UP)))
        assertIs<Plan.NoReading>(leg.plan(Claim(CommandPatternParser.SET_VOLUME, "speed", Direction.UP)))
    }
}
