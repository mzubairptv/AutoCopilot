package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Mixed-outcome group reads: some members Read, some Denied, some Refused — all reported
 * honestly, with no value fabricated for failures (ADR-023 D1).
 */
class GroupReadExecutorMixedOutcomeTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("groupmixed-id-${idCounter++}".toByteArray())

    private val hvacCapabilityId = "HVAC_TEMPERATURE_CONTROL"
    private val audioCapabilityId = "AUDIO_VOLUME_CONTROL"
    private val seatCapabilityId = "SEAT_POSITION_CONTROL"

    /** All granted except SEAT_POSITION_CONTROL, which is denied. */
    private val partialPermissions = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = when (capabilityId) {
            seatCapabilityId -> false
            else -> true
        }
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    private fun caps() = listOf(
        VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = hvacCapabilityId,
            category = "HVAC",
            readable = true,
            writable = true,
            supported = true,
            protectionLevel = ProtectionLevel.NORMAL,
            safetyLevel = SafetyLevel.NON_CRITICAL,
            grantableToThisApp = true,
            dataType = CapabilityDataType.FLOAT,
            unit = null,
            source = CapabilitySource.SYSTEM,
        ),
        VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = audioCapabilityId,
            category = "AUDIO",
            readable = true,
            writable = true,
            supported = true,
            protectionLevel = ProtectionLevel.NORMAL,
            safetyLevel = SafetyLevel.NON_CRITICAL,
            grantableToThisApp = true,
            dataType = CapabilityDataType.INT,
            unit = null,
            source = CapabilitySource.SYSTEM,
        ),
        VehicleCapability(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = seatCapabilityId,
            category = "SEAT",
            readable = true,
            writable = true,
            supported = true,
            protectionLevel = ProtectionLevel.DANGEROUS,
            safetyLevel = SafetyLevel.NON_CRITICAL,
            grantableToThisApp = true,
            dataType = CapabilityDataType.FLOAT,
            unit = null,
            source = CapabilitySource.SYSTEM,
        ),
    )

    private fun mockAdapter(): MockVehicleAdapter = MockVehicleAdapter(
        capabilities = caps(),
        clock = clock,
        idGenerator = { nextId() },
    )

    /** Adapter that refuses reads for the audio capability (simulating observation failure). */
    private fun scriptingAdapter(inner: MockVehicleAdapter): VehicleAdapter =
        object : VehicleAdapter by inner {
            override fun getProperty(id: String): Value = when (id) {
                audioCapabilityId -> throw IllegalStateException("audio read path down")
                else -> inner.getProperty(id)
            }
        }

    private fun groupExecutor(
        adapter: VehicleAdapter,
        permissions: PermissionState = partialPermissions,
    ): GroupReadExecutor {
        val registry = CapabilityRegistry().apply { refresh(caps()) }
        val lifecycle = CommandLifecycleTracker(clock = clock)
        val commandExecutor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = lifecycle,
            idGenerator = { nextId() },
            clock = clock,
        )
        return GroupReadExecutor(
            commandExecutor = commandExecutor,
            capabilityRegistry = registry,
            idGenerator = { nextId() },
            clock = clock,
        )
    }

    @Test
    fun mixedGroupReadReportsEachMemberHonestly() {
        val inner = mockAdapter()
        val adapter = scriptingAdapter(inner)
        val groupExecutor = groupExecutor(adapter = adapter)

        val result = groupExecutor.readGroup(toolName = "get_vehicle_state", groupSpecifier = "*")

        val groupRead = assertIs<GroupReadResult.GroupRead>(result)
        assertEquals(3, groupRead.entries.size)

        val readEntries = groupRead.entries.filterIsInstance<GroupEntry.Read>()
        val deniedEntries = groupRead.entries.filterIsInstance<GroupEntry.Denied>()
        val refusedEntries = groupRead.entries.filterIsInstance<GroupEntry.Refused>()

        assertEquals(1, readEntries.size)
        assertEquals(1, deniedEntries.size)
        assertEquals(1, refusedEntries.size)

        assertEquals(hvacCapabilityId, readEntries.single().capabilityId)
        assertEquals(seatCapabilityId, deniedEntries.single().capabilityId)
        assertEquals(audioCapabilityId, refusedEntries.single().capabilityId)
    }

    @Test
    fun mixedGroupDoesNotFabricateValuesForFailures() {
        val inner = mockAdapter()
        val adapter = scriptingAdapter(inner)
        val groupExecutor = groupExecutor(adapter = adapter)

        val result = groupExecutor.readGroup(toolName = "get_vehicle_state", groupSpecifier = "*")

        val groupRead = assertIs<GroupReadResult.GroupRead>(result)
        val denied = groupRead.entries.filterIsInstance<GroupEntry.Denied>()
        val refused = groupRead.entries.filterIsInstance<GroupEntry.Refused>()

        // Denied and refused entries must not carry an observed value.
        assertTrue(denied.all { it.reason != null })
        assertTrue(refused.all { it.reason == RefusalReason.OBSERVATION_FAILED })
    }

    @Test
    fun partialFailureGroupReadStillReturnsGroupReadNotDenied() {
        val inner = mockAdapter()
        val adapter = scriptingAdapter(inner)
        val groupExecutor = groupExecutor(adapter = adapter)

        val result = groupExecutor.readGroup(toolName = "get_vehicle_state", groupSpecifier = "*")

        // Even with one denied and one refused member, the overall result is GroupRead
        // because the group specifier was valid and at least one member was processed.
        assertIs<GroupReadResult.GroupRead>(result)
    }
}
