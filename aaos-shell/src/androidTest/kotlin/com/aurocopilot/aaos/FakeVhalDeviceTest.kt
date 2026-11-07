package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.vehicleintegration.aaos.FakeVhalAccess
import com.aurocopilot.vehicleintegration.aaos.FakeVhalErrorCode
import com.aurocopilot.vehicleintegration.aaos.FakeVhalException
import com.aurocopilot.vehicleintegration.aaos.FakeVhalFault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 22 (ADR-038): the Fake VHAL DRIVEN FROM AN INSTRUMENTED TEST, on the device.
 *
 * These are Phase 0.2 Part 26's "Mock VHAL Tests" scenarios — capability present/absent, an
 * unavailable property, a scripted hardware failure — executed where they had never run: on an
 * Android runtime, through the harness [FakeVhalHarness] that this rung adds. On the JVM these
 * scenarios were already covered; what is new is that the VHAL model, the property table derived
 * from the production AAOS catalog, and the fail-closed error mapping all survive a real device.
 *
 * Every assertion about a failure is deliberately about the ERROR CODE rather than the message: the
 * code is the contract (the adapter maps it onto a `:domain` error), while the message is wording.
 */
@RunWith(AndroidJUnit4::class)
class FakeVhalDeviceTest {

    @Test(timeout = 120_000)
    fun `an_injected_value_reaches_subscribers_and_reads_back`() {
        val harness = FakeVhalHarness()

        harness.inject(FakeVhalHarness.HVAC_TEMPERATURE, 24.0f)

        assertEquals(24.0f, harness.read(FakeVhalHarness.HVAC_TEMPERATURE))
        val notification = harness.notifications.single()
        assertEquals(harness.binding(FakeVhalHarness.HVAC_TEMPERATURE).propertyId, notification.propertyId)
        assertEquals(24.0f, notification.value)
    }

    @Test(timeout = 120_000)
    fun `an_injected_value_bypasses_the_read-only_access_rule_only_where_the_panel_would`() {
        val harness = FakeVhalHarness()
        val speed = harness.binding(FakeVhalHarness.VEHICLE_SPEED)

        // A WRITE to a read-only property is refused — the panel's override is not a licence to
        // invert the VHAL's access mode.
        try {
            harness.hardware.write(speed.propertyId, speed.areaId, 8.0f)
            fail("a write to a read-only VHAL property must fail, not silently succeed")
        } catch (expected: FakeVhalException) {
            assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, expected.code)
        }

        // The injection path, by contrast, is the emulator panel's lever and is allowed to set it.
        harness.inject(FakeVhalHarness.VEHICLE_SPEED, 8.0f)
        assertEquals(8.0f, harness.read(FakeVhalHarness.VEHICLE_SPEED))
    }

    @Test(timeout = 120_000)
    fun `a_supported_property_with_no_reported_value_fails_closed_instead_of_defaulting`() {
        val harness = FakeVhalHarness()

        try {
            harness.read(FakeVhalHarness.HVAC_TEMPERATURE)
            fail("an unreported property must not fabricate a value")
        } catch (expected: FakeVhalException) {
            assertEquals(FakeVhalErrorCode.NOT_AVAILABLE, expected.code)
        }
    }

    @Test(timeout = 120_000)
    fun `a_property_the_vehicle_does_not_expose_is_NOT_SUPPORTED_rather_than_assumed`() {
        val harness = FakeVhalHarness()

        try {
            // An id outside the catalog: the equivalent of a capability this vehicle lacks.
            harness.hardware.read(UNKNOWN_PROPERTY_ID, areaId = 0)
            fail("an unconfigured VHAL property must be NOT_SUPPORTED, never a default read")
        } catch (expected: FakeVhalException) {
            assertEquals(FakeVhalErrorCode.NOT_SUPPORTED, expected.code)
        }
    }

    @Test(timeout = 120_000)
    fun `a_scripted_hardware_fault_fails_closed_and_is_cleared_explicitly`() {
        val harness = FakeVhalHarness(
            initialValues = mapOf(FakeVhalHarness.HVAC_TEMPERATURE to 22.0f),
        )

        harness.setFault(FakeVhalHarness.HVAC_TEMPERATURE, FakeVhalFault.INTERNAL_ERROR)
        try {
            harness.read(FakeVhalHarness.HVAC_TEMPERATURE)
            fail("a faulted property must not read")
        } catch (expected: FakeVhalException) {
            assertEquals(FakeVhalErrorCode.INTERNAL_ERROR, expected.code)
        }

        harness.setFault(FakeVhalHarness.HVAC_TEMPERATURE, null)
        assertEquals(22.0f, harness.read(FakeVhalHarness.HVAC_TEMPERATURE))
    }

    /**
     * The harness configures itself from the production catalog rather than a copied table, so this
     * is a real invariant and not a restatement: every binding it drives must be one the real
     * adapter binds, with a resolvable access mode.
     */
    @Test(timeout = 120_000)
    fun `the_harness_is_configured_from_the_production_AAOS_catalog`() {
        val harness = FakeVhalHarness()

        val temperature = harness.binding(FakeVhalHarness.HVAC_TEMPERATURE)
        assertTrue("HVAC temperature is a writable binding", temperature.writable)
        assertTrue(
            "the read-only global property must be configured read-only",
            harness.binding(FakeVhalHarness.VEHICLE_SPEED).let {
                !it.writable && harness.hardware.configFor(it.propertyId, it.areaId)?.access == FakeVhalAccess.READ
            },
        )
    }

    private companion object {
        /** Not in any catalog: the vehicle does not expose it, which is the point. */
        const val UNKNOWN_PROPERTY_ID = 0x00BADF00
    }
}
