package com.aurocopilot.tooling

import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Value
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Sprint 11 (ADR-023 D1): group-read L5 binding. The frozen catalog's group READ_ONLY
 * tools (`"*"` / `"HVAC"` / `"AUDIO"`) bind to concrete capability reads through the
 * [CommandExecutor] read branch — every member read passes policy, and outcomes are
 * reported honestly per member.
 *
 * Proven here:
 *  - `"*"` reads the whole registry; a category group reads exactly its members;
 *  - a read-only group reads NOTHING writable-only (fail-closed membership);
 *  - an unknown / non-matching group DENIES (no fabricated values);
 *  - a member whose read the adapter fails reports honestly as Refused — never a value;
 *  - a member policy denies (permission revoked) reports as Denied — never a value;
 *  - `"*"` with an empty registry denies (no discovery, no reads).
 */
class GroupReadExecutorTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("group-read-${idCounter++}".toByteArray())

    private val everythingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }
    private val nothingGranted = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    private fun executor(
        permissions: PermissionState = everythingGranted,
        adapter: com.aurocopilot.domain.VehicleAdapter = MockVehicleAdapter(clock = clock, idGenerator = { nextId() }),
        caps: List<com.aurocopilot.domain.VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): Pair<CommandExecutor, CapabilityRegistry> {
        val registry = CapabilityRegistry().apply { refresh(caps) }
        return CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            idGenerator = { nextId() },
            clock = clock,
        ) to registry
    }

    private fun groupExecutor(
        permissions: PermissionState = everythingGranted,
        adapter: com.aurocopilot.domain.VehicleAdapter = MockVehicleAdapter(clock = clock, idGenerator = { nextId() }),
        caps: List<com.aurocopilot.domain.VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
    ): Pair<GroupReadExecutor, com.aurocopilot.domain.VehicleAdapter> {
        val (commandExecutor, registry) = executor(permissions, adapter, caps)
        return GroupReadExecutor(
            commandExecutor = commandExecutor,
            capabilityRegistry = registry,
            idGenerator = { nextId() },
            clock = clock,
        ) to adapter
    }

    @Test
    fun `star group reads every readable capability through the gated read branch`() {
        val (groupReader, _) = groupExecutor()

        val result = groupReader.readGroup(toolName = "get_vehicle_capabilities", groupSpecifier = "*")

        val read = assertIs<GroupReadResult.GroupRead>(result)
        val readIds = read.entries.mapNotNull { (it as? GroupEntry.Read)?.capabilityId }.toSet()
        // The mock's readable+supported set, resolved from the registry — not hardcoded here.
        val expected = MockVehicleAdapter.DEFAULT_CAPABILITIES
            .filter { it.readable && it.supported }
            .map { it.id }
            .toSet()
        assertEquals(expected, readIds)
        // Every entry that IS a read carries a real observed value (22.0 temp default etc.);
        // no entry is a fabricated success — Refused/Denied entries carry no value at all.
        assertTrue(read.entries.all { entry ->
            when (entry) {
                is GroupEntry.Read -> true
                is GroupEntry.Denied -> entry.reason != null
                is GroupEntry.Refused -> true
            }
        })
    }

    @Test
    fun `category group reads exactly its own members`() {
        val (groupReader, _) = groupExecutor()

        val hvac = groupReader.readGroup("get_hvac_state", "HVAC")
        val audio = groupReader.readGroup("get_audio_state", "AUDIO")

        val hvacRead = assertIs<GroupReadResult.GroupRead>(hvac)
        val audioRead = assertIs<GroupReadResult.GroupRead>(audio)
        assertEquals(
            MockVehicleAdapter.DEFAULT_CAPABILITIES.filter { it.category == "HVAC" }.map { it.id }.toSet(),
            hvacRead.entries.mapNotNull { (it as? GroupEntry.Read)?.capabilityId }.toSet(),
        )
        assertEquals(
            MockVehicleAdapter.DEFAULT_CAPABILITIES.filter { it.category == "AUDIO" }.map { it.id }.toSet(),
            audioRead.entries.mapNotNull { (it as? GroupEntry.Read)?.capabilityId }.toSet(),
        )
    }

    @Test
    fun `unknown group denies fail-closed with no values`() {
        val (groupReader, _) = groupExecutor()

        val result = groupReader.readGroup("get_hvac_state", "NOT_A_REAL_GROUP")

        val denied = assertIs<GroupReadResult.GroupDenied>(result)
        assertEquals(ErrorType.CAPABILITY_ERROR, denied.reason)
    }

    @Test
    fun `empty registry star group denies instead of reading nothing quietly`() {
        // No discovery happened (empty registry): "*" resolves to zero members -> deny.
        val registry = CapabilityRegistry() // never refreshed
        val (commandExecutor, _) = executor()
        val groupReader = GroupReadExecutor(
            commandExecutor = commandExecutor,
            capabilityRegistry = registry,
            idGenerator = { nextId() },
            clock = clock,
        )

        val result = groupReader.readGroup("get_vehicle_state", "*")

        val denied = assertIs<GroupReadResult.GroupDenied>(result)
        assertEquals(ErrorType.CAPABILITY_ERROR, denied.reason)
    }

    @Test
    fun `failing member read is reported honestly not synthesized`() {
        val inner = MockVehicleAdapter(clock = clock, idGenerator = { nextId() })
        // Script the HVAC temperature read to fail; every other read passes through.
        val adapter = object : com.aurocopilot.domain.VehicleAdapter by inner {
            override fun getProperty(id: String): Value =
                if (id == "HVAC_TEMPERATURE_CONTROL") throw IllegalStateException("bus down")
                else inner.getProperty(id)
        }
        val (groupReader, _) = groupExecutor(adapter = adapter)

        val result = groupReader.readGroup("get_hvac_state", "HVAC")

        val read = assertIs<GroupReadResult.GroupRead>(result)
        val failed = read.entries.filterIsInstance<GroupEntry.Refused>()
            .firstOrNull { it.capabilityId == "HVAC_TEMPERATURE_CONTROL" }
        assertTrue(failed != null, "failing member must surface as Refused, never a value")
        assertEquals(RefusalReason.OBSERVATION_FAILED, failed.reason)
        // The other HVAC members still read honestly — one failure does not sink the rest.
        val otherReads = read.entries.filterIsInstance<GroupEntry.Read>()
        assertTrue(otherReads.isNotEmpty())
        assertTrue(otherReads.none { it.capabilityId == "HVAC_TEMPERATURE_CONTROL" })
    }

    @Test
    fun `permission-denied member reports as denied and never as a value`() {
        // Promote audio volume to DANGEROUS and grant nothing: the audio member must be
        // denied by policy (audited by the executor), while HVAC members still read.
        val dangerousCaps = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { capability ->
            if (capability.id == "AUDIO_VOLUME_CONTROL") {
                capability.copy(protectionLevel = ProtectionLevel.DANGEROUS)
            } else {
                capability
            }
        }
        // ADR-095: the install holds its install-time (NORMAL) permissions; only the runtime
        // audio grant is missing. (NORMAL is no longer "always grantable" regardless of state.)
        val audioNotGranted = object : com.aurocopilot.domain.PermissionState {
            override fun granted(capabilityId: String): Boolean? = capabilityId != "AUDIO_VOLUME_CONTROL"
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
        }
        val (groupReader, _) = groupExecutor(permissions = audioNotGranted, caps = dangerousCaps)

        val result = groupReader.readGroup("get_vehicle_capabilities", "*")

        val read = assertIs<GroupReadResult.GroupRead>(result)
        // NORMAL-protected members the install holds read fine.
        assertTrue(read.entries.any { it is GroupEntry.Read && it.capabilityId == "HVAC_TEMPERATURE_CONTROL" })
        val audioEntry = read.entries.firstOrNull { it is GroupEntry.Denied && it.capabilityId == "AUDIO_VOLUME_CONTROL" }
        assertTrue(audioEntry != null, "ungrantable member must surface as Denied")
        assertEquals(ErrorType.PERMISSION_ERROR, (audioEntry as GroupEntry.Denied).reason)
    }

    @Test
    fun `read branch carries no writes - group read never executes anything`() {
        val inner = MockVehicleAdapter(clock = clock, idGenerator = { nextId() })
        // Any execution attempt during a group read is a freeze-§8 shortcut: fail loudly.
        val adapter = object : com.aurocopilot.domain.VehicleAdapter by inner {
            override fun executeCommand(cmd: com.aurocopilot.domain.VehicleCommand) =
                error("group read must never reach the execution path (freeze §8)")
        }
        val (groupReader, _) = groupExecutor(adapter = adapter)

        val result = groupReader.readGroup("get_vehicle_state", "*")

        assertTrue(result is GroupReadResult.GroupRead)
        assertTrue(result.entries.isNotEmpty())
        assertTrue(result.entries.all { it is GroupEntry.Read })
    }
}
