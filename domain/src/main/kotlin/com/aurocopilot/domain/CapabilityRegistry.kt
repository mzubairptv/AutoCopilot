package com.aurocopilot.domain

/**
 * Capability registry — the deterministic, single source of truth per connected vehicle
 * (Phase 0.2 Part 5): populated by querying the active `VehicleAdapter.getCapabilities()`
 * at connection time and re-queried on the refresh policy (connection change, explicit
 * refresh, TTL expiry — TTL value is OPEN — REQUIRES BENCHMARK).
 *
 * Deliberately in :domain (Phase 0.2 Part 27: ":tooling — depends on :domain (capability
 * registry, for schema validation)") and deliberately pure/ synchronous: capability is
 * determined by deterministic discovery (freeze principle 2), never by RAG, memory, or the
 * SLM (freeze principles 1, 3, 4).
 *
 * Lookups are fail-closed by shape: an unknown id yields `null`, and every caller must treat
 * `null` as "unknown capability -> DENY" (Phase 0.5 §4).
 */
class CapabilityRegistry {

    private val byId = LinkedHashMap<String, VehicleCapability>()

    /**
     * Replaces the registry contents with the discovered capability set. This is a wholesale
     * refresh, matching the Part 5 model (populate from `getCapabilities()`, re-query on
     * refresh policy) — not an incremental merge.
     */
    fun refresh(capabilities: List<VehicleCapability>) {
        val replacement = LinkedHashMap<String, VehicleCapability>()
        for (capability in capabilities) {
            val previous = replacement.put(capability.id, capability)
            require(previous == null) {
                "Duplicate capability id '${capability.id}' in discovery result — " +
                    "capability ids must be unique"
            }
        }
        synchronized(byId) {
            byId.clear()
            byId.putAll(replacement)
        }
    }

    /** Unknown id -> `null` (fail-closed; callers DENY). */
    fun find(capabilityId: String): VehicleCapability? = synchronized(byId) { byId[capabilityId] }

    fun isKnown(capabilityId: String): Boolean = find(capabilityId) != null

    val all: List<VehicleCapability>
        get() = synchronized(byId) { byId.values.toList() }
}
