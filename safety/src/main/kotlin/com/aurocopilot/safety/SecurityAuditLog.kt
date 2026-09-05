package com.aurocopilot.safety

/**
 * Phase 0.5 §23 security-audit port: security-relevant events are AUDITABLE — recorded
 * locally, bounded, and privacy-aware.
 *
 * This store is also Phase 0.5 §20's **Diagnostics** control scope (ADR-021 D1): the
 * diagnostic data of the system is its log data, so the user-facing privacy controls
 * (view / clear / reset) map onto [events] / [clear] / a fresh store respectively. The
 * other three §20 scopes (Conversation / Preference / Vehicle memory) keep their existing
 * per-store seams in `:memory`; a cross-module privacy audit proves every scope deletable.
 *
 * CONTENT POLICY (Phase 0.5 §22): default log entries may carry only the §22 field kinds —
 * intent category, selected tool, policy outcome, capability result, verification result,
 * latency, error code. The never-log list (raw audio, full free-form transcripts, sensitive
 * personal details, location traces) is enforced structurally by [SecurityEvent] having no
 * free-text field. This port must never grow a "message: String" overload.
 *
 * Bounded (Phase 0.5 §23 "Logs must be local, bounded"): implementations MUST evict the
 * oldest event at capacity rather than grow without limit — see [InMemoryBoundedAuditLog].
 */
interface SecurityAuditLog {
    /** Records one event. Must never throw on a full store (evict-oldest, §23 bounded). */
    fun record(event: SecurityEvent)

    /** All retained events, oldest first (§20 Diagnostics view). */
    fun events(): List<SecurityEvent>

    /** The fixed retention capacity in events. */
    val capacity: Int

    /** Deletes every retained event (§20 Diagnostics reset / §23 bounded lifecycle). */
    fun clear()
}

/**
 * Bounded, in-memory, thread-safe audit log (Phase 0.5 §23; the physical store is an
 * implementation choice — an app-phase persistent, encrypted-at-rest binding lands behind
 * this port together with the Phase 0.5 §21 encryption work, classified EXPERIMENT
 * REQUIRED in the Sprint 8 audit). Evicts the OLDEST event at capacity: recording never
 * fails and the store never grows without limit.
 */
class InMemoryBoundedAuditLog(
    override val capacity: Int = DEFAULT_CAPACITY,
) : SecurityAuditLog {
    init {
        require(capacity > 0) { "InMemoryBoundedAuditLog.capacity must be > 0, was: $capacity" }
    }

    private val lock = Any()
    private val events = ArrayDeque<SecurityEvent>()

    override fun record(event: SecurityEvent) = synchronized(lock) {
        if (events.size == capacity) events.removeFirst()
        events.addLast(event)
    }

    override fun events(): List<SecurityEvent> = synchronized(lock) { events.toList() }

    override fun clear() = synchronized(lock) { events.clear() }

    companion object {
        /** Default bound (Phase 0.5 §23 "bounded"; the value is an MVP constant seam). */
        const val DEFAULT_CAPACITY: Int = 1_000
    }
}
