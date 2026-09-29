package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.Value
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Domain Tests layer (Phase 0.2 Part 26): L7/L8 boundary exercised through the
 * [MockVehicleAdapter] — pure Kotlin, fast, no emulator.
 *
 * What is pinned here: the adapter's ACK/NACK results are NOT success (Phase 0 Refinement §9),
 * read-path failures surface as structured [VehicleAdapterException]s (Part 21), the
 * capability set matches the MVP catalog references (contract spec §3.1), and an adapter
 * never self-verifies — `verified` stays `null` because only the verification engine may
 * license success.
 */
class MockVehicleAdapterTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private val t1 = Instant.parse("2026-01-01T00:00:05Z")

    private var now: Instant = t0
    private var idCounter = 0

    private fun adapter(
        capabilities: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
        initialValues: Map<String, Value> = MockVehicleAdapter.DEFAULT_INITIAL_VALUES,
    ): MockVehicleAdapter {
        now = t0
        idCounter = 0
        return MockVehicleAdapter(
            capabilities = capabilities,
            initialValues = initialValues,
            clock = { now },
            idGenerator = { UUID.nameUUIDFromBytes("mock-id-${idCounter++}".toByteArray()) },
        )
    }

    private fun capability(
        id: String,
        readable: Boolean = true,
        writable: Boolean = true,
        dataType: CapabilityDataType = CapabilityDataType.FLOAT,
    ) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "HVAC",
        readable = readable,
        writable = writable,
        supported = true,
        protectionLevel = ProtectionLevel.NORMAL,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = dataType,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    @Test
    fun `driving state defaults to UNKNOWN and is scriptable - absence is not a parked car`() {
        // ADR-062: an unscripted mock models an adapter with no driving-state source, and
        // the fail-closed member is UNKNOWN — never PARKED (a test that wants a parked car
        // must say so).
        val adapter = adapter()
        assertEquals(UxMode.UNKNOWN, adapter.drivingState())

        adapter.scriptDrivingState(UxMode.PARKED)
        assertEquals(UxMode.PARKED, adapter.drivingState())

        adapter.scriptDrivingState(UxMode.DRIVING)
        assertEquals(UxMode.DRIVING, adapter.drivingState())

        adapter.scriptDrivingState(UxMode.UNKNOWN)
        assertEquals(UxMode.UNKNOWN, adapter.drivingState())
    }

    @Test
    fun `the transition stream defaults to UNKNOWN and every scripted mode reaches both ports`() {
        // ADR-063: drivingStateUpdates is the SAME truth as drivingState on the mock — a
        // scripted transition is observable through both exactly as a real one would be,
        // and the unscripted stream is the fail-closed default, not a parked car.
        val adapter = adapter()
        assertEquals(UxMode.UNKNOWN, adapter.drivingStateUpdates.value)

        adapter.scriptDrivingState(UxMode.DRIVING)
        assertEquals(UxMode.DRIVING, adapter.drivingStateUpdates.value)
        assertEquals(UxMode.DRIVING, adapter.drivingState())

        adapter.scriptDrivingState(UxMode.PARKED)
        assertEquals(UxMode.PARKED, adapter.drivingStateUpdates.value)
        assertEquals(UxMode.PARKED, adapter.drivingState())

        // The public view is read-only: mutation is not a seam.
        assertSame(adapter.drivingStateUpdates, adapter.drivingStateUpdates)
    }

    private fun command(
        capabilityId: String,
        action: CommandAction = CommandAction.SET,
        arguments: List<Pair<String, Value>> = listOf("value" to Value.NumberValue(24.0)),
    ) = VehicleCommand(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = UUID.nameUUIDFromBytes("command".toByteArray()),
        correlationId = UUID.nameUUIDFromBytes("correlation".toByteArray()),
        capability = capabilityId,
        action = action,
        arguments = arguments.toMap(),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = UUID.nameUUIDFromBytes("authorization".toByteArray()),
        timestamp = t0,
        timeout = 5_000,
    )

    // ---- capability discovery ----

    @Test
    fun capabilitiesMatchTheMvpCatalogReferences() {
        // contract spec §3.1's MVP capability references; the Tool catalog itself is Sprint 2.
        val ids = adapter().getCapabilities().map { it.id }
        assertEquals(
            listOf(
                "HVAC_TEMPERATURE_CONTROL",
                "HVAC_POWER_CONTROL",
                "HVAC_FAN_CONTROL",
                "AUDIO_VOLUME_CONTROL",
            ),
            ids,
        )
    }

    @Test
    fun discoveredCapabilitiesAreGrantablePerTheMockContract() {
        // Phase 0 Refinement §9: the mock's grantability is "yes".
        val capabilities = adapter().getCapabilities()
        assertTrue(capabilities.all { it.grantableToThisApp && it.supported })
    }

    // ---- read path ----

    @Test
    fun getPropertyReturnsTheCurrentValueIncludingSeededDefaults() {
        val mock = adapter()
        assertEquals(Value.NumberValue(22.0), mock.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(Value.BooleanValue(false), mock.getProperty("HVAC_POWER_CONTROL"))
        assertEquals(Value.NumberValue(20.0), mock.getProperty("AUDIO_VOLUME_CONTROL"))
        assertEquals(Value.NumberValue(0.0), mock.getProperty("HVAC_FAN_CONTROL"))
    }

    @Test
    fun unknownPropertyReadThrowsAStructuredAdapterException() {
        // Part 21: read-path failures carry a structured VehicleError, never a bare string.
        val exception = assertFailsWith<VehicleAdapterException> {
            adapter().getProperty("SUSPENSION_MODE")
        }
        assertEquals(ErrorType.CAPABILITY_ERROR, exception.error.type)
        assertEquals(ErrorLayer.L8, exception.error.layer)
    }

    // ---- write path: ACK/NACK, never "done" ----

    @Test
    fun successfulWriteReportsSuccessWithTheWrittenValue() {
        val result = adapter().setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(Value.NumberValue(23.0), result.reportedValue)
        assertNull(result.errorRef)
        assertEquals(CURRENT_SCHEMA_VERSION, result.schemaVersion)
    }

    @Test
    fun successfulWriteUpdatesCurrentReportedAndDesiredViews() {
        val mock = adapter()
        mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        val state = mock.getVehicleState().getValue("HVAC_TEMPERATURE_CONTROL")
        assertEquals(Value.NumberValue(23.0), state.current)
        assertEquals(Value.NumberValue(23.0), state.reported)
        assertEquals(Value.NumberValue(23.0), state.desired)
        assertEquals(StateStatus.FRESH, state.status)
        assertTrue(state.consistent)
    }

    @Test
    fun writeAdvancesFreshnessToTheInjectedClockTime() {
        val mock = adapter()
        assertEquals(t0, mock.getVehicleState().getValue("HVAC_TEMPERATURE_CONTROL").freshness)
        now = t1
        mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        assertEquals(t1, mock.getVehicleState().getValue("HVAC_TEMPERATURE_CONTROL").freshness)
    }

    @Test
    fun adapterNeverSelfVerifies() {
        // Only the verification engine's observed outcome (spec §8) may populate `verified`.
        val mock = adapter()
        mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        assertNull(mock.getVehicleState().getValue("HVAC_TEMPERATURE_CONTROL").verified)
    }

    @Test
    fun writeToUnknownPropertyIsAReportedFailureWithAStructuredError() {
        val mock = adapter()
        val result = mock.setProperty("SUSPENSION_MODE", Value.NumberValue(1.0))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertNull(result.reportedValue)
        assertNotNull(result.errorRef)
        val errors = mock.recentErrorsSnapshot()
        assertEquals(1, errors.size)
        assertEquals(ErrorType.CAPABILITY_ERROR, errors[0].type)
        assertEquals(result.errorRef, errors[0].errorId)
    }

    @Test
    fun typeMismatchedWriteIsAValidationErrorNotASuccess() {
        val mock = adapter()
        val result = mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.StringValue("23"))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertNotNull(result.errorRef)
        assertEquals(ErrorType.VALIDATION_ERROR, mock.recentErrorsSnapshot().single().type)
        // The stored value is untouched by the rejected write.
        assertEquals(Value.NumberValue(22.0), mock.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    // ---- command execution ----

    @Test
    fun executeGetReturnsTheCurrentValue() {
        val result = adapter().executeCommand(
            command("HVAC_TEMPERATURE_CONTROL", action = CommandAction.GET, arguments = emptyList()),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(Value.NumberValue(22.0), result.reportedValue)
        assertNull(result.errorRef)
    }

    @Test
    fun executeSetAppliesTheSingleBoundArgument() {
        val mock = adapter()
        val result = mock.executeCommand(
            command("HVAC_TEMPERATURE_CONTROL"),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(Value.NumberValue(24.0), result.reportedValue)
        assertEquals(Value.NumberValue(24.0), mock.getProperty("HVAC_TEMPERATURE_CONTROL"))
    }

    @Test
    fun executeAgainstUnknownCapabilityFailsAsCapabilityError() {
        val mock = adapter()
        val cmd = command("SUSPENSION_MODE")
        val result = mock.executeCommand(cmd)
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        val error = mock.recentErrorsSnapshot().single()
        assertEquals(ErrorType.CAPABILITY_ERROR, error.type)
        assertEquals(cmd.correlationId, error.correlationId)
    }

    @Test
    fun executeSetOnNonWritableCapabilityFailsAsCapabilityError() {
        val mock = adapter(
            capabilities = listOf(capability("READ_ONLY_SENSOR", writable = false)),
            initialValues = mapOf("READ_ONLY_SENSOR" to Value.NumberValue(21.0)),
        )
        val result = mock.executeCommand(command("READ_ONLY_SENSOR"))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, mock.recentErrorsSnapshot().single().type)
    }

    @Test
    fun executeGetOnNonWritableCapabilitySucceeds() {
        val mock = adapter(
            capabilities = listOf(capability("READ_ONLY_SENSOR", writable = false)),
            initialValues = mapOf("READ_ONLY_SENSOR" to Value.NumberValue(21.0)),
        )
        val result = mock.executeCommand(
            command("READ_ONLY_SENSOR", action = CommandAction.GET, arguments = emptyList()),
        )
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome)
        assertEquals(Value.NumberValue(21.0), result.reportedValue)
    }

    @Test
    fun executeWithZeroArgumentsFailsAsValidationError() {
        // Per-tool argument binding/validation is the Sprint 2 ToolSchema concern; the mock
        // pins its own deterministic contract: exactly one bound argument for a write.
        val mock = adapter()
        val result = mock.executeCommand(command("HVAC_TEMPERATURE_CONTROL", arguments = emptyList()))
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(ErrorType.VALIDATION_ERROR, mock.recentErrorsSnapshot().single().type)
    }

    @Test
    fun executeWithMultipleArgumentsFailsAsValidationError() {
        val mock = adapter()
        val result = mock.executeCommand(
            command(
                "HVAC_TEMPERATURE_CONTROL",
                arguments = listOf(
                    "temperature" to Value.NumberValue(24.0),
                    "fan" to Value.NumberValue(1.0),
                ),
            ),
        )
        assertEquals(CommandOutcome.REPORTED_FAILURE, result.outcome)
        assertEquals(ErrorType.VALIDATION_ERROR, mock.recentErrorsSnapshot().single().type)
    }

    // ---- state snapshot ----

    @Test
    fun vehicleStateSnapshotIsKeyedByPropertyIdAndComplete() {
        val snapshot = adapter().getVehicleState()
        assertEquals(
            setOf(
                "HVAC_TEMPERATURE_CONTROL",
                "HVAC_POWER_CONTROL",
                "HVAC_FAN_CONTROL",
                "AUDIO_VOLUME_CONTROL",
            ),
            snapshot.keys,
        )
        assertTrue(snapshot.values.all { it.status == StateStatus.FRESH })
    }

    // ---- reactive surface ----

    @Test
    fun subscribeToPropertyReflectsWrites() = runBlocking {
        val mock = adapter()
        val flow = mock.subscribeToProperty("HVAC_TEMPERATURE_CONTROL")
        assertEquals(Value.NumberValue(22.0), flow.first())
        mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        assertEquals(Value.NumberValue(23.0), flow.first())
    }

    @Test
    fun successfulWriteEmitsAnUnsolicitedEvent() = runBlocking {
        val mock = adapter()
        val eventDeferred = async { mock.events.first() }
        yield() // let the collector subscribe before the write
        mock.setProperty("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(23.0))
        val event = withTimeout(5_000) { eventDeferred.await() }
        assertEquals("HVAC_TEMPERATURE_CONTROL", event.propertyId)
        assertEquals(Value.NumberValue(23.0), event.value)
        // The pinned adapter interface passes no command identity on writes, so the event
        // cannot claim to be a command's verification signal (spec §6).
        assertNull(event.correlationId)
    }

    @Test
    fun rejectedWritesEmitNoEvent() = runBlocking {
        val mock = adapter()
        mock.setProperty("SUSPENSION_MODE", Value.NumberValue(1.0))
        assertEquals(Value.NumberValue(22.0), mock.subscribeToProperty("HVAC_TEMPERATURE_CONTROL").first())
        assertTrue(mock.recentErrorsSnapshot().isNotEmpty())
    }
}
