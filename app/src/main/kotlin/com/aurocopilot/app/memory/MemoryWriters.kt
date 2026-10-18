package com.aurocopilot.app.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceMemoryStore
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.memory.VehicleMemoryEntry
import com.aurocopilot.memory.VehicleMemoryRecord
import com.aurocopilot.memory.VehicleMemoryStore
import java.time.Instant

/**
 * P6 (ADR-056): the production memory writers — the callers ADR-035 D7 recorded as absent,
 * which is why the shell's vehicle-memory §20 toggle governed nothing.
 *
 * They live in `:app` (the composition root owns provider selection, freeze principle 10)
 * and are reached by the shell through [com.aurocopilot.app.AuroCopilotGraph] methods, never
 * directly — `:memory` is not on `:aaos-shell`'s compile classpath and must not be (the
 * ADR-035 D6 `Path`-not-port reasoning).
 *
 * The vehicle writer is OBSERVATION-DRIVEN and idempotent: one `CapabilitySetSnapshot` per
 * discovery pass, keyed by the record kind the store replaces by type. It records what the
 * platform reports — capabilities are the deterministic truth the registry already consumes
 * (freeze principle 2), so a snapshot cannot contradict it. `cachedAt` is the caller's clock;
 * the graph passes its own so tests stay deterministic.
 *
 * The preference writer is the one consumer ADR-035 D7 allowed a consent UI to be: it records
 * the DRIVER'S response register as an explicit user statement — the provenance enum exists
 * for exactly this, and a store that only ever held a demo seed made its §20 toggle just as
 * decorative as vehicle memory's.
 */
class VehicleMemoryWriter(
    private val store: VehicleMemoryStore,
    private val vehicleScope: String,
    private val clock: () -> Instant,
) {

    /**
     * Records the discovered capability set for the vehicle scope. Returns true when a
     * NEW snapshot was stored (false = unchanged, nothing written — durable bytes are not
     * rewritten for an identical observation).
     */
    fun recordCapabilitySnapshot(capabilities: List<VehicleCapability>): Boolean {
        val ids = capabilities.map { it.id }.toSortedSet()
        val previous = store.records(vehicleScope)
            .map { it.record }
            .filterIsInstance<VehicleMemoryRecord.CapabilitySetSnapshot>()
            .firstOrNull()
        if (previous != null && previous.capabilityIds == ids) return false
        store.put(
            VehicleMemoryEntry(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                vehicleId = vehicleScope,
                record = VehicleMemoryRecord.CapabilitySetSnapshot(capabilityIds = ids),
                cachedAt = clock(),
            ),
        )
        return true
    }
}

/** Writes the driver's explicit preferences (today: the response register) to the §20-gated preference store. */
class PreferenceMemoryWriter(
    private val store: PreferenceMemoryStore,
    private val clock: () -> Instant,
) {

    companion object {
        /** The one key this writer owns — the driver's response register. */
        const val RESPONSE_REGISTER_KEY = "response_register"
    }

    fun recordResponseRegister(register: String): PreferenceEntry? {
        val entry = PreferenceEntry(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            key = RESPONSE_REGISTER_KEY,
            value = com.aurocopilot.domain.Value.StringValue(register),
            confidence = 1.0f,
            provenance = PreferenceProvenance.EXPLICIT_USER_STATEMENT,
            updatedAt = clock(),
        )
        return store.put(entry)
    }
}
