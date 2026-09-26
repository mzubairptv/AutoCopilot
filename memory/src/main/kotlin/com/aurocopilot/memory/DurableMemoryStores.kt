package com.aurocopilot.memory

import java.time.Instant
import java.util.UUID

/**
 * Durable implementations of the four L4 store ports (Sprint 20, ADR-035).
 *
 * ## The invariant these classes exist to hold
 *
 * **The persisted snapshot always equals the in-memory state.** Every mutator computes the
 * next state, [MemoryStorage.write]s it, and only then swaps it in. If the write throws, the
 * in-memory state is untouched and the caller sees the failure — so there is no window in
 * which the store has accepted a change it cannot survive a restart with.
 *
 * The obvious alternative — mutate in memory, then persist — is one line shorter and
 * strictly worse: a failed write would leave the live store ahead of disk, the caller would
 * have been told the operation failed while it in fact took effect in this process, and the
 * divergence would stay invisible until a restart silently rolled the change back.
 *
 * ## Erasure is a DELETE, never a write (Sprint 21, ADR-037)
 *
 * The clear family ([ConversationMemoryStore.clear] and siblings) removes the payload through
 * [MemoryStorage.delete] instead of persisting an empty snapshot. That is what keeps Phase 0.5
 * §20's promise that **deletion is never gated by consent**: [ConsentGatedMemoryStorage] passes
 * `delete` straight through and gates only `write`, so a driver who revoked a scope can still
 * erase what is already stored.
 *
 * Persisting an empty snapshot instead would route erasure through the gated write path, and a
 * revoked scope would refuse it. The failure is silent and the data survives: the driver presses
 * Clear, `clear()` returns normally, the bytes stay on disk — and the next restart resurrects
 * the history the user believes they deleted. `clear()` returning normally must mean the data
 * is gone from disk in **every** consent state, so it cannot be expressed as a write.
 *
 * The cost is deliberate: after a clear, "this store holds nothing" and "this store was never
 * written" are no longer distinguishable through [MemoryStorage.stores]. Nothing in production
 * reads that distinction (ADR-037 records the check), and §20's erasure guarantee is worth more
 * than the observability nicety.
 *
 * ## Persist-on-every-other-mutator, not only on real change
 *
 * Every mutating call that is not an erasure writes, including one that turns out to be a no-op
 * (`deleteByTurn` on an absent id). The rule is uniform on purpose: "a mutator returned normally
 * ⇒ disk reflects it" is a property a reader can check in one place, whereas "we skip the write
 * when nothing changed" is a property that has to be re-verified per call site. The redundant
 * write is a bounded cost on stores whose size §20 already bounds.
 *
 * Partial removals — [ConversationMemoryStore.deleteByTurn], `deleteBySession`,
 * `purgeOlderThan`, `delete(key)`, `remove(vehicleId)`, `clearCheckpoint(threadId)` — rewrite the
 * surviving snapshot, so they remain writes and remain subject to the control. Only *wholesale*
 * erasure is a delete. ADR-037 D4 records that asymmetry rather than hiding it.
 *
 * ## The one sanctioned exception (Sprint 21, ADR-037)
 *
 * "A mutator returned normally ⇒ disk reflects it" holds **unless the user's persistence
 * control for that store is revoked**, in which case [ConsentGatedMemoryStorage] refuses the
 * write by policy. That exception is named here because it is the only thing in the
 * repository allowed to break this invariant: a failed write still throws (up above), and no
 * other path may skip a write. See [MemoryPersistenceControl] for why gating writes — and not
 * reads or deletion — is the correct shape, and ask the control directly when a caller must
 * know whether data reached disk.
 *
 * ## Why `clear()` deletes before it persists (Sprint 21, ADR-037)
 *
 * The §20 reset seam would otherwise be the one control that consent could break: `clear()`
 * used to be nothing but a write of an empty snapshot, and a write is exactly what a revoked
 * scope refuses — so a user who revoked persistence could no longer destroy what was already
 * stored, which is the state in which they are most likely to ask for it. `clear()` therefore
 * DELETES the payload first (deletion is never gated) and then persists the empty snapshot.
 *
 * With the scope granted the net on-disk result is unchanged — an empty snapshot — so the
 * `clear` contract and its tests hold. With it revoked, the delete lands and the empty-snapshot
 * write is the refused one, which is the outcome the user asked for.
 *
 * ## Fail-closed on load
 *
 * A store whose stored payload cannot be decoded throws from its CONSTRUCTOR rather than
 * starting empty. Starting empty would look like success and would present a user's wiped
 * history as a fresh install; refusing to construct surfaces the problem while the payload
 * is still on disk and still recoverable. See [MemorySnapshotFormatException].
 *
 * These classes hold the same semantics as their `InMemory*` counterparts — that is not a
 * claim, it is enforced: `MemoryStoreConformanceTest` runs one shared suite against both
 * implementations, so a divergence fails the build.
 */

/** Durable [ConversationMemoryStore] (Phase 0.4 §12; §20 retention: limited/session oriented). */
class DurableConversationMemoryStore(
    private val storage: MemoryStorage,
) : ConversationMemoryStore {

    private var records: List<ConversationRecord> =
        storage.read(MemoryStoreId.CONVERSATION)
            ?.let { MemorySnapshotCodec.decodeConversation(it) }
            ?: emptyList()

    private fun persist(next: List<ConversationRecord>) {
        storage.write(MemoryStoreId.CONVERSATION, MemorySnapshotCodec.encodeConversation(next))
    }

    override fun append(record: ConversationRecord) {
        val next = records + record
        persist(next)
        records = next
    }

    override fun turnsForSession(sessionId: UUID): List<ConversationRecord> =
        records.filter { it.sessionId == sessionId }

    override fun recentTurns(limit: Int): List<ConversationRecord> {
        require(limit >= 0) { "recentTurns.limit must be >= 0, was: $limit" }
        return if (limit >= records.size) records.toList() else records.subList(records.size - limit, records.size).toList()
    }

    override fun deleteByTurn(turnId: UUID): Boolean {
        val next = records.filterNot { it.turnId == turnId }
        val removed = next.size != records.size
        persist(next)
        records = next
        return removed
    }

    override fun deleteBySession(sessionId: UUID): Int {
        val next = records.filterNot { it.sessionId == sessionId }
        val removed = records.size - next.size
        persist(next)
        records = next
        return removed
    }

    override fun purgeOlderThan(cutoff: Instant): Int {
        val next = records.filterNot { it.timestamp.isBefore(cutoff) }
        val removed = records.size - next.size
        persist(next)
        records = next
        return removed
    }

    /** P12 (ADR-059): O(1) on the in-memory list — no payload read, no decode. */
    override fun countAll(): Int = records.size

    override fun clear() {
        // Erasure, not a write (class KDoc): a gated write could refuse this and leave the
        // cleared history on disk for the next restart to resurrect.
        storage.delete(MemoryStoreId.CONVERSATION)
        records = emptyList()
    }
}

/** Durable [PreferenceMemoryStore] (Phase 0.4 §13; §20 retention: until changed/deleted). */
class DurablePreferenceMemoryStore(
    private val storage: MemoryStorage,
) : PreferenceMemoryStore {

    private var entries: Map<String, PreferenceEntry> =
        storage.read(MemoryStoreId.PREFERENCE)
            ?.let { MemorySnapshotCodec.decodePreferences(it) }
            ?.associateByTo(LinkedHashMap()) { it.key }
            ?: LinkedHashMap()

    private fun persist(next: Map<String, PreferenceEntry>) {
        storage.write(MemoryStoreId.PREFERENCE, MemorySnapshotCodec.encodePreferences(next.values.toList()))
    }

    override fun get(key: String): PreferenceEntry? = entries[key]

    override fun all(): Map<String, PreferenceEntry> = entries.toMap()

    override fun put(entry: PreferenceEntry): PreferenceEntry? {
        // LinkedHashMap re-put keeps the ORIGINAL insertion position, matching the
        // in-memory implementation's iteration order.
        val next = LinkedHashMap(entries)
        val previous = next.put(entry.key, entry)
        persist(next)
        entries = next
        return previous
    }

    override fun delete(key: String): Boolean {
        val next = LinkedHashMap(entries)
        val removed = next.remove(key) != null
        persist(next)
        entries = next
        return removed
    }

    override fun clear() {
        storage.delete(MemoryStoreId.PREFERENCE)
        entries = LinkedHashMap()
    }
}

/** Durable [VehicleMemoryStore] (Phase 0.4 §14; §20 retention: until removed/vehicle forgotten). */
class DurableVehicleMemoryStore(
    private val storage: MemoryStorage,
) : VehicleMemoryStore {

    private var byVehicle: Map<String, List<VehicleMemoryEntry>> =
        storage.read(MemoryStoreId.VEHICLE_MEMORY)
            ?.let { MemorySnapshotCodec.decodeVehicleEntries(it) }
            ?.groupByTo(LinkedHashMap()) { it.vehicleId }
            ?: LinkedHashMap()

    private fun persist(next: Map<String, List<VehicleMemoryEntry>>) {
        storage.write(
            MemoryStoreId.VEHICLE_MEMORY,
            MemorySnapshotCodec.encodeVehicleEntries(next.values.flatten()),
        )
    }

    override fun put(entry: VehicleMemoryEntry): VehicleMemoryEntry? {
        val next = LinkedHashMap<String, List<VehicleMemoryEntry>>()
        byVehicle.forEach { (vehicleId, list) -> next[vehicleId] = list.toList() }
        val current = next[entry.vehicleId].orEmpty()
        val previous = current.firstOrNull { it.record::class == entry.record::class }
        // One record per record KIND per vehicle: a re-cached capability fact replaces the
        // old one rather than accumulating history (Phase 0.4 §14 — the store is a cache,
        // and the current discovery wins).
        next[entry.vehicleId] = current.filterNot { it.record::class == entry.record::class } + entry
        persist(next)
        byVehicle = next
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
        val next = LinkedHashMap(byVehicle)
        val removed = next.remove(vehicleId)
        persist(next)
        byVehicle = next
        return removed?.size ?: 0
    }

    override fun clear() {
        storage.delete(MemoryStoreId.VEHICLE_MEMORY)
        byVehicle = LinkedHashMap()
    }
}

/** Durable [AgenticMemoryStore] (Phase 0.4 §15; §20: checkpoints carry no retention promise). */
class DurableAgenticMemoryStore(
    private val storage: MemoryStorage,
) : AgenticMemoryStore {

    private var checkpoints: Map<String, AgenticCheckpoint> =
        storage.read(MemoryStoreId.AGENTIC_CHECKPOINT)
            ?.let { MemorySnapshotCodec.decodeCheckpoints(it) }
            ?.associateByTo(LinkedHashMap()) { it.threadId }
            ?: LinkedHashMap()

    private fun persist(next: Map<String, AgenticCheckpoint>) {
        storage.write(
            MemoryStoreId.AGENTIC_CHECKPOINT,
            MemorySnapshotCodec.encodeCheckpoints(next.values.toList()),
        )
    }

    override fun saveCheckpoint(checkpoint: AgenticCheckpoint) {
        val next = LinkedHashMap(checkpoints)
        next[checkpoint.threadId] = checkpoint
        persist(next)
        checkpoints = next
    }

    override fun loadCheckpoint(threadId: String): AgenticCheckpoint? = checkpoints[threadId]

    override fun clearCheckpoint(threadId: String): Boolean {
        val next = LinkedHashMap(checkpoints)
        val removed = next.remove(threadId) != null
        persist(next)
        checkpoints = next
        return removed
    }

    override fun clearAll() {
        storage.delete(MemoryStoreId.AGENTIC_CHECKPOINT)
        checkpoints = LinkedHashMap()
    }
}
