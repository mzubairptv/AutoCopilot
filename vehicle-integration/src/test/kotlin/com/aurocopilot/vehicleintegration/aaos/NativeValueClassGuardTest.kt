package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Review pass 2026-10-09 (plan I-01): pins the fake's value-class check to the PLATFORM's.
 *
 * `CarPropertyManager.getProperty(Class, int, int)` does an identity check against the BOXED
 * runtime class of the value. Kotlin's `Int::class.java` is the primitive `int` (`Integer.TYPE`),
 * which a static-analysis "use the Kotlin type" rewrite once substituted for `Integer::class.java`
 * in BOTH the adapter and this fake — so every JVM test stayed green while every INT-typed read
 * would have failed on the device. The fake and the adapter must never be able to agree on the
 * wrong class again: this test fails if the fake accepts the primitive, and the adapter's own
 * INT reads (exercised throughout this suite) then fail against it.
 */
class NativeValueClassGuardTest {

    private val env = Sprint3VehicleTestEnvironment()

    @Test
    fun `the fake rejects the primitive int class for an INT property, as the platform does`() {
        assertFailsWith<IllegalArgumentException> {
            env.manager.getProperty(
                Integer.TYPE,
                VehiclePropertyIds.HVAC_FAN_SPEED,
                AaosAreaIds.SEAT_ROW_1_LEFT,
            )
        }
    }

    @Test
    fun `the fake accepts the boxed Integer class for an INT property`() {
        val value = env.manager.getProperty(
            java.lang.Integer::class.java,
            VehiclePropertyIds.HVAC_FAN_SPEED,
            AaosAreaIds.SEAT_ROW_1_LEFT,
        )
        assertEquals(VehiclePropertyIds.HVAC_FAN_SPEED, value.propertyId)
    }

    @Test
    fun `the fake rejects the primitive float and boolean classes too`() {
        assertFailsWith<IllegalArgumentException> {
            env.manager.getProperty(
                java.lang.Float.TYPE,
                VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                AaosAreaIds.SEAT_ROW_1_LEFT,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            env.manager.getProperty(
                java.lang.Boolean.TYPE,
                VehiclePropertyIds.HVAC_POWER_ON,
                AaosAreaIds.SEAT_ROW_1_LEFT,
            )
        }
    }
}
