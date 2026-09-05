package com.aurocopilot.memory

import com.aurocopilot.domain.requireSchemaVersion

/**
 * L4 Vehicle Memory (Phase 0.4 §14): durable facts about a VEHICLE IDENTITY —
 * e.g. "vehicle has seat ventilation = false", the last discovered capability-set
 * snapshot, whether the OEM identifier is known.
 *
 * THE RULE (Phase 0.4 §14, verbatim): "Cached vehicle memory may inform context, but
 * current capability discovery wins." The store is a cache, never an authority: nothing
 * in this module can answer "does the vehicle have X NOW" — consumers must treat every
 * record as historical/contextual and let the Capability Registry / live discovery
 * override it (enforced in :agent's ContextAuthority, Phase 0.4 §17).
 */
sealed interface VehicleMemoryRecord {
    /** Durable per-feature fact, e.g. seat ventilation present = false. */
    data class CapabilityFact(val featureId: String, val present: Boolean) : VehicleMemoryRecord {
        init {
            require(featureId.isNotBlank()) { "CapabilityFact.featureId must not be blank" }
        }
    }

    /** Snapshot of the capability ids seen at the last discovery pass. */
    data class CapabilitySetSnapshot(val capabilityIds: Set<String>) : VehicleMemoryRecord {
        init {
            // An empty snapshot is a legitimate observation (nothing discovered); blank ids are not.
            require(capabilityIds.all { it.isNotBlank() }) {
                "CapabilitySetSnapshot.capabilityIds must not contain blank ids"
            }
        }
    }

    /** Whether the OEM identity of this vehicle is known (and what it is, when known). */
    data class OemIdentifier(val known: Boolean, val oemName: String?) : VehicleMemoryRecord {
        init {
            require(!known || !oemName.isNullOrBlank()) {
                "OemIdentifier: a known OEM must carry a name"
            }
        }
    }
}

/**
 * One stored vehicle-memory record: the record plus when it was cached. The record type
 * itself is a closed set (sealed interface — unknown subtypes cannot exist); no wire
 * enum parsing is needed.
 *
 * @property schemaVersion wire-contract version (ADR-015) — crosses the :memory → :agent
 *   module boundary.
 */
data class VehicleMemoryEntry(
    val schemaVersion: Int,
    val vehicleId: String,
    val record: VehicleMemoryRecord,
    val cachedAt: java.time.Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(vehicleId.isNotBlank()) { "VehicleMemoryEntry.vehicleId must not be blank" }
    }
}

/**
 * Port for the vehicle memory store (Phase 0.4 §19 logical store
 * `vehicle_memory_store`). Retention baseline (Phase 0.4 §20): vehicle memory persists
 * "until removed/vehicle forgotten" — hence [remove] (per-vehicle deletion) and [clear].
 */
interface VehicleMemoryStore {
    /** Caches one fact about [vehicleId]. Returns the previous entry for the same record kind, if any. */
    fun put(entry: VehicleMemoryEntry): VehicleMemoryEntry?

    /** All cached records for [vehicleId], insertion-ordered. */
    fun records(vehicleId: String): List<VehicleMemoryEntry>

    /** The cached [VehicleMemoryRecord.CapabilityFact] for [featureId], if any. */
    fun capabilityFact(vehicleId: String, featureId: String): VehicleMemoryRecord.CapabilityFact?

    /** Forgets one vehicle entirely. Returns the number of records removed. */
    fun remove(vehicleId: String): Int

    /** Forgets every vehicle (full-scope deletion, Phase 0.4 §20). */
    fun clear()
}

/** In-memory vehicle memory store (Phase 0.4 §19: physical engine is an implementation choice). */
class InMemoryVehicleMemoryStore : VehicleMemoryStore {
    private val byVehicle = LinkedHashMap<String, MutableList<VehicleMemoryEntry>>()

    override fun put(entry: VehicleMemoryEntry): VehicleMemoryEntry? {
        val list = byVehicle.getOrPut(entry.vehicleId) { ArrayList() }
        val previous = list.firstOrNull { it.record::class == entry.record::class }
        list.removeAll { it.record::class == entry.record::class }
        list.add(entry)
        return previous
    }

    override fun records(vehicleId: String): List<VehicleMemoryEntry> =
        byVehicle[vehicleId].orEmpty().toList()

    override fun capabilityFact(vehicleId: String, featureId: String): VehicleMemoryRecord.CapabilityFact? =
        byVehicle[vehicleId]
            ?.map { it.record }
            ?.filterIsInstance<VehicleMemoryRecord.CapabilityFact>()
            ?.firstOrNull { it.featureId == featureId }

    override fun remove(vehicleId: String): Int {
        val removed = byVehicle.remove(vehicleId) ?: return 0
        return removed.size
    }

    override fun clear() = byVehicle.clear()
}
