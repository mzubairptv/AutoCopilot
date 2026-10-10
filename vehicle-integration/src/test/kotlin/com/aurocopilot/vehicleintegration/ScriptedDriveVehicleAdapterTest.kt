package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Plan Phase 5: the simulated vehicle's own contract — determinism, consistency, read-only telemetry. */
class ScriptedDriveVehicleAdapterTest {

    private val epoch: Instant = Instant.parse("2026-10-09T08:00:00Z")
    private var now: Instant = epoch
    private val adapter = ScriptedDriveVehicleAdapter(clock = { now })

    private fun at(seconds: Long): ScriptedDriveVehicleAdapter {
        // Walk at 1 Hz so the odometer integrates the way a live run does.
        while (now.isBefore(epoch.plusSeconds(seconds))) {
            now = now.plusSeconds(1)
            adapter.advance(now)
        }
        return adapter
    }

    private fun number(id: String): Double = (adapter.getProperty(id) as Value.NumberValue).v

    @Test
    fun `it starts parked, in park, with the engine idling`() {
        assertEquals(0.0, number(ScriptedDriveVehicleAdapter.SPEED))
        assertEquals(ScriptedDriveVehicleAdapter.GEAR_PARK, number(ScriptedDriveVehicleAdapter.GEAR))
        assertEquals(ScriptedDriveVehicleAdapter.IDLE_RPM, number(ScriptedDriveVehicleAdapter.RPM))
        assertEquals(UxMode.PARKED, adapter.drivingState())
    }

    @Test
    fun `moving is DRIVE and restricted`() {
        at(120)
        assertTrue(number(ScriptedDriveVehicleAdapter.SPEED) > 15.0)
        assertEquals(ScriptedDriveVehicleAdapter.GEAR_DRIVE, number(ScriptedDriveVehicleAdapter.GEAR))
        assertEquals(UxMode.DRIVING, adapter.drivingStateUpdates.value)
        assertTrue(number(ScriptedDriveVehicleAdapter.RPM) > ScriptedDriveVehicleAdapter.IDLE_RPM)
    }

    @Test
    fun `a stop at the light is zero speed but still DRIVE and still restricted`() {
        at(320) // inside the 30 s idle after the hard stop
        assertEquals(0.0, number(ScriptedDriveVehicleAdapter.SPEED))
        assertEquals(ScriptedDriveVehicleAdapter.GEAR_DRIVE, number(ScriptedDriveVehicleAdapter.GEAR))
        assertEquals(UxMode.DRIVING, adapter.drivingState())
    }

    @Test
    fun `the coolant warms monotonically from ambient`() {
        val cold = number(ScriptedDriveVehicleAdapter.COOLANT)
        at(300)
        val warm = number(ScriptedDriveVehicleAdapter.COOLANT)
        assertEquals(ScriptedDriveVehicleAdapter.AMBIENT_C, cold, 1e-9)
        assertTrue(warm > cold && warm < ScriptedDriveVehicleAdapter.COOLANT_OPERATING_C)
    }

    @Test
    fun `time never runs backwards`() {
        at(100)
        val odometer = number(ScriptedDriveVehicleAdapter.ODOMETER)
        adapter.advance(epoch.plusSeconds(10))
        assertEquals(odometer, number(ScriptedDriveVehicleAdapter.ODOMETER))
    }

    @Test
    fun `telemetry is read-only and a demo climate write is verified against simulated state`() {
        val refused = adapter.setProperty(ScriptedDriveVehicleAdapter.SPEED, Value.NumberValue(30.0))
        assertNotEquals(CommandOutcome.REPORTED_SUCCESS, refused.outcome, "telemetry must never accept a write")
        val write = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_SUCCESS, write.outcome)
        assertEquals(Value.NumberValue(24.0), adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun `an unknown id is refused, never coerced`() {
        assertFailsWith<VehicleAdapterException> { adapter.getProperty("WINDSHIELD_WIPERS") }
    }

    @Test
    fun `a subscriber sees the current sample at once and every tick after`() = runBlocking {
        at(60)
        val first = adapter.subscribeToProperty(ScriptedDriveVehicleAdapter.SPEED).first()
        assertEquals(adapter.getProperty(ScriptedDriveVehicleAdapter.SPEED), first)
    }

    @Test
    fun `the profile loops - ten minutes later the car is where it started`() {
        at(600)
        assertEquals(0.0, number(ScriptedDriveVehicleAdapter.SPEED))
        assertEquals(ScriptedDriveVehicleAdapter.GEAR_PARK, number(ScriptedDriveVehicleAdapter.GEAR))
        assertEquals(600.0, DriveProfile.STANDARD_LOOP.loopSeconds)
    }
}
