package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.parseClosedEnum
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant

/**
 * L4 User Preference Memory (Phase 0.4 §13): STRUCTURED, fixed-schema facts about the
 * user — never a vector store, never inferred-from-documents. Examples: preferred
 * language, preferred temperature, preferred audio volume, preferred HVAC zone,
 * preferred response style.
 *
 * USER CONTROL (Phase 0.4 §13): the user must control memory persistence. The store
 * therefore has no implicit-write path: every entry enters through an explicit
 * [PreferenceMemoryStore.put] call (the app's memory-consent UI is the only caller;
 * the agent may propose a write but never performs one itself).
 *
 * Provenance is a CLOSED set per contract spec §0 (unknown values rejected, never
 * coerced). [EXPLICIT_USER_STATEMENT] maps to the wire value "explicit" in
 * `PreferenceRecord.source` (spec §9); the others map to "inferred".
 */
enum class PreferenceProvenance(val wire: String, val wireSource: String) {
    EXPLICIT_USER_STATEMENT("explicit_user_statement", "explicit"),
    INFERRED_USAGE("inferred_usage", "inferred"),
    DEFAULT("default", "inferred");

    companion object {
        /**
         * Closed-enum parse on the WIRE value: unknown values REJECTED, never coerced
         * (spec §0). Matches the pinned wire spelling ("explicit_user_statement"), not
         * the Kotlin constant name.
         */
        fun fromWire(raw: String): PreferenceProvenance =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown PreferenceProvenance '$raw' — closed set per Phase 0.4 §13, refusing to coerce"
                )
    }
}

/**
 * One stored preference. Shape extends the wire `PreferenceRecord` (spec §9) with the
 * provenance/timestamp fields Phase 0.4 §13 requires; the wire record is produced by
 * :agent's adapter at ContextPack assembly time — this type is the store's own record.
 *
 * @property schemaVersion wire-contract version (ADR-015) — this record crosses the
 *   :memory → :agent module boundary.
 */
data class PreferenceEntry(
    val schemaVersion: Int,
    val key: String,
    val value: Value,
    val confidence: Float,
    val provenance: PreferenceProvenance,
    val updatedAt: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(key.isNotBlank()) { "PreferenceEntry.key must not be blank" }
        require(confidence in 0.0f..1.0f) {
            "PreferenceEntry.confidence must be in [0.0, 1.0], was: $confidence"
        }
    }
}

/**
 * Port for the preference store (Phase 0.4 §13, §19 logical store
 * `preference_store`). Retention baseline (Phase 0.4 §20): preference retention is
 * "until changed/deleted" — hence the explicit [delete]/[clear] seam; the UI does not
 * consume it yet, but the seam EXISTS (Sprint 5 requirement).
 */
interface PreferenceMemoryStore {
    /** Returns the entry for [key], or null if none is stored. */
    fun get(key: String): PreferenceEntry?

    /** All stored entries keyed by preference key. */
    fun all(): Map<String, PreferenceEntry>

    /**
     * Explicit, user-controlled write (insert or overwrite). Returns the previous
     * entry, or null when the key was new.
     */
    fun put(entry: PreferenceEntry): PreferenceEntry?

    /** Deletes one preference. Returns true iff it existed. */
    fun delete(key: String): Boolean

    /** Deletes ALL preferences (full-scope deletion, Phase 0.4 §20). */
    fun clear()
}

/** In-memory preference store (Phase 0.4 §19: the physical storage engine is an implementation choice). */
class InMemoryPreferenceMemoryStore : PreferenceMemoryStore {
    private val entries = LinkedHashMap<String, PreferenceEntry>()

    override fun get(key: String): PreferenceEntry? = entries[key]

    override fun all(): Map<String, PreferenceEntry> = entries.toMap()

    override fun put(entry: PreferenceEntry): PreferenceEntry? = entries.put(entry.key, entry)

    override fun delete(key: String): Boolean = entries.remove(key) != null

    override fun clear() = entries.clear()
}
