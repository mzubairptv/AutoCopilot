package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarInternalErrorException
import android.car.hardware.property.CarPropertyManager
import android.car.hardware.property.PropertyAccessDeniedSecurityException
import android.car.hardware.property.PropertyNotAvailableAndRetryException
import android.car.hardware.property.PropertyNotAvailableException
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Exception -> VehicleError mapping completeness for [AaosVehicleAdapter] (Phase 0.2 Part 26
 * "Vehicle Adapter Tests" rung; contract spec §6's pinned ErrorType taxonomy).
 *
 * Every mapped exception type is tested by having a REAL CarPropertyManager subclass (the
 * stub's subclass role, as on an AAOS image) THROW that exact type — not by scripting
 * faults only — because the adapter's `when(error)` catch arms are typed, and the arm that
 * fires depends on the exception's actual runtime class. The parent-class behaviour is
 * load-bearing (see the stub KDoc): the tests assert BOTH directions —
 *  - the specific AOSP exception lands on its mapped ErrorType, and
 *  - its PARENT class does NOT hijack the specific arm (a bare SecurityException is an
 *    "unexpected failure" -> VEHICLE_ERROR, never PERMISSION_ERROR).
 *
 * Wire-shape assertions pin contract §6/§0 on every produced VehicleError: schemaVersion,
 * closed ErrorType, layer L8, template key, correlation linkage.
 */
class AaosExceptionMappingTest {

    /** Resolves the structured error behind a REPORTED_FAILURE result's errorRef. */
    private fun AaosVehicleAdapter.recentError(
        result: com.aurocopilot.domain.VehicleCommandResult,
    ): com.aurocopilot.domain.VehicleError =
        recentErrorsSnapshot().first { it.errorId == result.errorRef }

    // ---- helpers ----

    /**
     * A CarService-role manager that passes discovery (so `requireExposed` succeeds and the
     * adapter really reaches the getProperty/setProperty call) but then throws the
     * SCRIPTED exception — the exact class the real CarService would throw.
     */
    private fun managerThrowing(
        env: Sprint3VehicleTestEnvironment,
        readError: Exception? = null,
        writeError: Exception? = null,
    ): CarPropertyManager = object : CarPropertyManager() {
        override fun getPropertyList() = env.manager.getPropertyList()

        override fun getProperty(
            valueClass: Class<*>,
            propertyId: Int,
            areaId: Int,
        ): CarPropertyValue<*> = throw (readError ?: IllegalStateException("no read error scripted"))

        override fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) {
            throw (writeError ?: IllegalStateException("no write error scripted"))
        }
    }

    private fun adapterWith(env: Sprint3VehicleTestEnvironment, manager: CarPropertyManager) =
        AaosVehicleAdapter(
            managerProvider = { manager },
            permissionState = emulatorDevPermissionState(),
            clock = { env.clock.tickMillis() },
            idGenerator = { env.ids.next() },
        )

    /** Wire-shape pin (spec §6 + §0) shared by every produced VehicleError. */
    private fun assertErrorWireShape(
        error: com.aurocopilot.domain.VehicleError,
        expectedType: ErrorType,
        expectedCorrelationId: java.util.UUID? = null,
    ) {
        assertEquals(expectedType, error.type)
        assertEquals(CURRENT_SCHEMA_VERSION, error.schemaVersion)
        assertEquals(ErrorLayer.L8, error.layer, "adapter errors originate at L8 (spec §6)")
        assertEquals("error.${expectedType.name.lowercase()}", error.userTemplateKey)
        assertTrue(error.internalDetail.isNotBlank(), "internalDetail is the log-only detail")
        assertEquals(expectedCorrelationId, error.correlationId)
    }

    // ---- read path: every mapped exception type, thrown for real ----

    @Test
    fun `read PropertyAccessDeniedSecurityException maps to PERMISSION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = PropertyAccessDeniedSecurityException("denied")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.PERMISSION_ERROR)
    }

    @Test
    fun `read PropertyNotAvailableException maps to VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = PropertyNotAvailableException("not available")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    @Test
    fun `read PropertyNotAvailableAndRetryException maps to VEHICLE_ERROR (sibling, not subclass)`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = PropertyNotAvailableAndRetryException("retry")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    @Test
    fun `read CarInternalErrorException maps to VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = CarInternalErrorException("internal")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    @Test
    fun `read IllegalArgumentException maps to VALIDATION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = IllegalArgumentException("bad argument")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VALIDATION_ERROR)
    }

    // ---- read path: parent-class behaviour (no arm may be hijacked by a parent) ----

    @Test
    fun `read a bare SecurityException (parent, not the AOSP subclass) is an unexpected VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = SecurityException("plain platform denial")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        // PERMISSION_ERROR is reserved for the pinned AOSP type; a plain SecurityException
        // must fall to the catch-all, never widen the permission classification.
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    @Test
    fun `read a bare IllegalStateException (parent of the NotAvailable pair) is an unexpected VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = IllegalStateException("plain illegal state")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    @Test
    fun `read a generic RuntimeException maps to VEHICLE_ERROR (nothing escapes unmapped)`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = RuntimeException("binder death")),
        )
        val error = assertFailsWith<VehicleAdapterException> {
            adapter.getProperty("HVAC_TEMPERATURE_CONTROL")
        }
        assertErrorWireShape(error.error, ErrorType.VEHICLE_ERROR)
    }

    // ---- write path: every mapped exception type surfaces as a typed REPORTED_FAILURE ----

    @Test
    fun `write PropertyAccessDeniedSecurityException returns REPORTED_FAILURE with PERMISSION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, writeError = PropertyAccessDeniedSecurityException("denied")),
        )
        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        val error = adapter.recentError(result)
        assertErrorWireShape(error, ErrorType.PERMISSION_ERROR, expectedCorrelationId = result.correlationId)
    }

    @Test
    fun `write PropertyNotAvailableAndRetryException returns REPORTED_FAILURE with VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, writeError = PropertyNotAvailableAndRetryException("retry")),
        )
        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertErrorWireShape(
            adapter.recentError(result),
            ErrorType.VEHICLE_ERROR,
            expectedCorrelationId = result.correlationId,
        )
    }

    @Test
    fun `write CarInternalErrorException returns REPORTED_FAILURE with VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, writeError = CarInternalErrorException("internal")),
        )
        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertErrorWireShape(
            adapter.recentError(result),
            ErrorType.VEHICLE_ERROR,
            expectedCorrelationId = result.correlationId,
        )
    }

    @Test
    fun `write IllegalArgumentException returns REPORTED_FAILURE with VALIDATION_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, writeError = IllegalArgumentException("class mismatch")),
        )
        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertErrorWireShape(
            adapter.recentError(result),
            ErrorType.VALIDATION_ERROR,
            expectedCorrelationId = result.correlationId,
        )
    }

    @Test
    fun `write a bare SecurityException returns REPORTED_FAILURE with VEHICLE_ERROR (no permission widening)`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, writeError = SecurityException("plain platform denial")),
        )
        val result = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertErrorWireShape(
            adapter.recentError(result),
            ErrorType.VEHICLE_ERROR,
            expectedCorrelationId = result.correlationId,
        )
    }

    // ---- executeCommand GET path: the same mapping applies ----

    @Test
    fun `executeCommand GET through a retry-exception maps to a REPORTED_FAILURE with VEHICLE_ERROR`() {
        val env = Sprint3VehicleTestEnvironment()
        val adapter = adapterWith(
            env,
            managerThrowing(env, readError = PropertyNotAvailableAndRetryException("retry")),
        )
        val command = env.getCommand(action = CommandAction.GET, capability = "HVAC_TEMPERATURE_CONTROL")
        val result = adapter.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        val error = adapter.recentError(result)
        assertErrorWireShape(error, ErrorType.VEHICLE_ERROR, expectedCorrelationId = command.correlationId)
    }

    // ---- the stub hierarchy itself is load-bearing and must stay AOSP-faithful ----

    @Test
    fun `stub exception hierarchy matches the real AOSP parents (the catch arms depend on it)`() {
        val denied = PropertyAccessDeniedSecurityException("x")
        assertIs<SecurityException>(denied, "PropertyAccessDeniedSecurityException extends SecurityException")

        val notAvailable = PropertyNotAvailableException("x")
        assertIs<IllegalStateException>(notAvailable)

        val retry = PropertyNotAvailableAndRetryException("x")
        assertIs<IllegalStateException>(retry)
        // Runtime reflection form: the Kotlin `is` check is statically impossible here (the
        // two stub classes are unrelated siblings), which is exactly the hierarchy pin.
        assertFalse(
            PropertyNotAvailableException::class.java.isInstance(retry),
            "PropertyNotAvailableAndRetryException is a SIBLING of PropertyNotAvailableException, not a subclass",
        )

        val internal = CarInternalErrorException("x")
        assertIs<RuntimeException>(internal)
        assertFalse(
            IllegalStateException::class.java.isInstance(internal),
            "CarInternalErrorException extends RuntimeException, not IllegalStateException",
        )
    }
}
