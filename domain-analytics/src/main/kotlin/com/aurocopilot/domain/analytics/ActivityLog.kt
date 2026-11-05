package com.aurocopilot.domain.analytics

import java.time.Instant
import java.util.UUID

/**
 * The activity log (profiles-activity-retention rung, ADR-089): what happened in the car, and for
 * which driver — kept on this device only, pruned by the retention policy, erasable by the driver.
 *
 * ## What an entry may hold — and what it may not
 *
 * Every field is a CLOSED value: a kind, an outcome, a catalog tool id, an analytics query kind.
 * An entry never holds what the driver SAID or what the car REPLIED: free text is personal data
 * the conversation store already keeps under its own consent gate (Phase 0.4 §20), and a second,
 * ungated copy of it here would be a privacy leak with a friendlier name. "Climate temperature set
 * — verified" is an activity; the words that asked for it are not.
 */
data class ActivityEntry(
    val id: UUID,
    val at: Instant,
    /** The driver selected when it happened; null = no profile was selected. */
    val profileId: UUID?,
    val kind: ActivityKind,
    /** How it ended — only for kinds that have an outcome. */
    val outcome: ActivityOutcome?,
    /** A closed id naming the subject: a catalog tool id, an analytics query kind, a metric id. */
    val subject: String?,
) {
    init {
        require(subject == null || SUBJECT_PATTERN.matches(subject)) {
            "an activity subject is a closed id (letters, digits, '_', '.'), never free text"
        }
    }

    companion object {
        /** Ids only: catalog tool ids, query kinds and metric ids all fit; a sentence never does. */
        val SUBJECT_PATTERN: Regex = Regex("[A-Za-z0-9_.]{1,64}")
    }
}

/** What kind of thing happened — closed; a stored unknown value fails the entry (spec §0). */
enum class ActivityKind {
    /** A spoken request was handled. */
    VOICE_REQUEST,

    /** A typed request was handled. */
    TEXT_REQUEST,

    /** A trip ended and was recorded. */
    TRIP_RECORDED,

    /** The selected driver changed. */
    DRIVER_SWITCHED,

    /** The retention sweep removed data past its retention period. */
    DATA_PRUNED,

    /** The driver erased data by hand. */
    DATA_ERASED,
}

/** How a request or command ended — closed, and deliberately as honest as the verification chain. */
enum class ActivityOutcome {
    /** Verified by reading the vehicle back: it reached exactly what was asked. */
    VERIFIED,

    /**
     * The read-back was CLOSE to what was asked but outside the tool's tolerance (`CLOSE_MATCH`, ADR-017),
     * and that is NOT a success (ADR-133). The name is kept because it is stored in existing logs.
     */
    VERIFIED_CLOSE,

    /** Ran, but the result could not be confirmed — not a success. */
    UNVERIFIED,

    /** Refused by policy or permission before anything ran. */
    DENIED,

    /** Answered from the car's data or knowledge, with nothing executed. */
    ANSWERED,

    /** Waiting for the driver to confirm. */
    AWAITING_CONFIRMATION,

    /** The request could not be handled (not understood, unsupported, or failed). */
    NOT_HANDLED,
}

/** A load that may have recovered only part of the file — the store convention. */
data class ActivityLoadResult(
    val entries: List<ActivityEntry>,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the activity log (one local file; see `JsonActivityLogStore`). */
interface ActivityLogStore {
    fun load(): ActivityLoadResult
    fun save(entries: List<ActivityEntry>)
}

/**
 * ADR-092: seals a store's bytes at rest. `open(seal(x)) == x`, and [open] THROWS on anything it
 * did not seal (plaintext, another key, a modified file) — it never returns a best guess. The
 * composition root binds the platform's AES-256-GCM provider (`:safety`, ADR-040); this port exists
 * only because `:vehicle-integration-analytics` must not name `:safety` (no new module edge).
 */
interface StoreCipher {
    fun seal(plaintext: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** Newest first, bounded: a log the driver can read, not an unbounded trail. */
fun List<ActivityEntry>.appendNewest(entry: ActivityEntry): List<ActivityEntry> =
    (listOf(entry) + this).take(MAX_ACTIVITY_ENTRIES)

/** Hard bound on stored entries, whatever the retention period. */
const val MAX_ACTIVITY_ENTRIES: Int = 1_000
