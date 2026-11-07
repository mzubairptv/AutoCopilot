package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCommand
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-135 (ACR-H3): the INFO_ONLY build's vehicle binding discovers, reads and controls NOTHING, and
 * knows no driving state — and it is pure JVM, so it cannot reach a platform service.
 */
class InfoOnlyVehicleAdapterTest {

    private val now = Instant.parse("2026-11-06T08:00:00Z")
    private val adapter = InfoOnlyVehicleAdapter(clock = { now })

    @Test
    fun `it discovers no capability and holds no state`() {
        assertTrue(adapter.getCapabilities().isEmpty())
        assertTrue(adapter.getVehicleState().isEmpty())
    }

    @Test
    fun `every read is refused as a capability error - no value is ever produced`() {
        for (id in listOf("HVAC_TEMPERATURE_CONTROL", "PERF_VEHICLE_SPEED", "FUEL_LEVEL", "ENGINE_RPM", "anything")) {
            val e = assertFailsWith<VehicleAdapterException>(id) { adapter.getProperty(id) }
            assertEquals(ErrorType.CAPABILITY_ERROR, e.error.type, id)
        }
    }

    @Test
    fun `value streams are empty`() = runBlocking {
        assertTrue(adapter.subscribeToProperty("PERF_VEHICLE_SPEED").toList().isEmpty())
    }

    @Test
    fun `every write is reported as a failure, never as applied`() {
        val set = adapter.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, set.outcome)
        assertNull(set.reportedValue)

        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = UUID.randomUUID(),
            correlationId = UUID.randomUUID(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("value" to Value.NumberValue(22.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = UUID.randomUUID(),
            timestamp = now,
            timeout = 10_000,
        )
        val result = adapter.executeCommand(command)
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(command.commandId, result.commandId)
        assertEquals(command.correlationId, result.correlationId)
        assertNull(result.reportedValue)
    }

    @Test
    fun `the driving state is UNKNOWN - absence is never a parked car`() {
        assertEquals(UxMode.UNKNOWN, adapter.drivingState())
        assertEquals(UxMode.UNKNOWN, adapter.drivingStateUpdates.value)
    }

    /** No android.car, no Android at all, no Bluetooth, no network: the binding cannot touch a platform service. */
    @Test
    fun `the adapter source imports no platform, Bluetooth or network API`() {
        val source = String(
            Files.readAllBytes(
                repoRoot.resolve("vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/InfoOnlyVehicleAdapter.kt"),
            ),
            Charsets.UTF_8,
        )
        val imports = source.lines().filter { it.startsWith("import ") }
        for (banned in listOf("android.", "java.net", "javax.net", ".obd.", "bluetooth", "okhttp")) {
            assertFalse(imports.any { banned in it }, "InfoOnlyVehicleAdapter imports $banned: $imports")
        }
    }

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }
}
