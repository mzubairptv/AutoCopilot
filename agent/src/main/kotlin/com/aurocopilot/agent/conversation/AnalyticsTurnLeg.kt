package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.Language

/**
 * The analytics turn leg (Phase 3 of the copilot product pass).
 *
 * ## Why a PORT and not a ninth tool
 *
 * The MVP tool catalog is FROZEN at eight entries (contract spec §3.1) and ADR-070's
 * **ACR-A** is explicit: discovered-but-non-catalog data may be read as **context only**, and
 * *"a ninth tool name is a guardian blocker"*. So analytics CANNOT be delivered as tool
 * entries. What the accepted architecture DOES allow — ACR-A (context) and ACR-E
 * ("additive, schema-versioned context fields — **never tools**") — is an analytics surface
 * on the existing approved pathway: the turn spine, fed by deterministic analytics.
 *
 * ## What this port is and is not
 *
 * It is a **deterministic reply leg**, not a model capability and not a second agent. It sits
 * beside [GroupReadExecutor] in the same seam shape the codebase already uses: an optional,
 * inject-at-the-composition-root collaborator that returns a fully-computed answer or null
 * (meaning "this utterance is not mine — carry on down the normal chain").
 *
 * The split of responsibility is the frozen one and is stated here so a future reader does
 * not have to infer it:
 *
 * ```
 * understand      -> AnalyticsIntentMatcher (deterministic, closed keyword sets, 3 registers)
 * select          -> a closed query kind, chosen by rule — never by the model
 * retrieve        -> AnalyticsQueries / the analytics repository (recorded telemetry only)
 * calculate       -> DeterministicAnalyticsEngine (the SLM never computes a number)
 * explain         -> the narrator, over facts the engine produced
 * ```
 *
 * Every number in an [AnalyticsTurnAnswer] originates in recorded telemetry or the analytics
 * engine. The leg reports `unavailable(reason)` rather than substituting a zero, a guess, or
 * a plausible-looking figure — the same posture the analytics domain takes and the one the
 * non-negotiable "never fabricate telemetry" rule requires.
 *
 * Null (the default at every construction site) = analytics is not bound, and the turn spine
 * behaves exactly as it did before this leg existed.
 */
interface AnalyticsTurnLeg {

    /**
     * The deterministic answer for [utterance], or null when this leg does not own the
     * question. Returning null is the safe outcome and is never an error: the turn then runs
     * the ordinary model → tool → execution chain unchanged.
     *
     * [language] is the caller's detected register (voice LangID, or the validated decode).
     * Null means "no register was supplied" and the answer is rendered in English — the same
     * never-coerced-to-EN posture the rest of the turn path takes.
     */
    fun answer(utterance: String, language: Language?): AnalyticsTurnAnswer?

    /**
     * ADR-094: the same answer for the turn [turnId], so an implementation that audits (a sensor
     * denial) can correlate the event to the turn. Defaults to [answer].
     */
    fun answer(utterance: String, language: Language?, turnId: java.util.UUID): AnalyticsTurnAnswer? =
        answer(utterance, language)
}

/**
 * One analytics reply: the rendered text plus the STRUCTURED facts behind it.
 *
 * The structure is not decoration — it is what makes the answer auditable. A driver (or a
 * test, or a guardian) can read exactly which fact came from observed telemetry, which from
 * a deterministic calculation, which from stored history, and which was simply unavailable.
 * [provenance] is that ledger.
 */
data class AnalyticsTurnAnswer(
    /** The prose shown (and spoken). Grounded in [facts]; never a number the engine did not produce. */
    val text: String,
    /** Which closed query kind answered this — stable, testable, and never a model-chosen string. */
    val queryKind: String,
    /** True when at least one numeric fact was available; false for a pure "I don't have that" answer. */
    val grounded: Boolean,
    /** The facts, each tagged with where it came from. */
    val facts: List<AnalyticsFact> = emptyList(),
    /** The stated reason when nothing was available, else null. Never a substituted value. */
    val unavailableReason: String? = null,
    /**
     * The register [text] is written in — so the turn spine can wrap it in a
     * [com.aurocopilot.agent.respond.TurnResponse] without re-deriving the language (and
     * risk answering in a different register than the prose was authored in).
     */
    val language: Language = Language.EN,
)

/**
 * Where one fact in an [AnalyticsTurnAnswer] came from. Closed set — an answer must be able
 * to say which of these it is, and an unclassifiable fact is a defect rather than a fourth
 * category.
 *
 * The categories are the four the product brief asks a driver to be able to tell apart:
 * something the car reported right now, something the app computed deterministically from
 * recorded samples, something from a previous journey, and something that simply is not
 * there.
 */
enum class AnalyticsFactProvenance {
    /** Read live from the vehicle layer this instant. */
    OBSERVED,

    /** Computed by the deterministic analytics engine from recorded samples. */
    CALCULATED,

    /** A completed trip from stored history. */
    HISTORICAL,

    /** Not present, with a stated reason. Carries no number. */
    UNAVAILABLE,
}

/**
 * One fact. [value] is `null` exactly when [provenance] is
 * [AnalyticsFactProvenance.UNAVAILABLE], in which case [unavailableReason] states why —
 * never a zero, never an estimate.
 */
data class AnalyticsFact(
    /** Stable dotted key (e.g. `trip.distanceKm`, `score.overall`) so tests assert on identity. */
    val key: String,
    /** The value the analytics layer produced, already in DISPLAY units. */
    val value: AnalyticsValue?,
    /** The display unit, or null for a dimensionless fact. */
    val unit: String? = null,
    val provenance: AnalyticsFactProvenance,
    val unavailableReason: String? = null,
) {
    init {
        require(key.isNotBlank()) { "AnalyticsFact.key must not be blank" }
        require(
            (provenance == AnalyticsFactProvenance.UNAVAILABLE) == (value == null),
        ) {
            "AnalyticsFact '$key': an UNAVAILABLE fact carries no value and a present fact " +
                "carries one (was: $provenance, value=${value != null})"
        }
        require(provenance != AnalyticsFactProvenance.UNAVAILABLE || unavailableReason != null) {
            "AnalyticsFact '$key': an unavailable fact must state its reason"
        }
    }
}

/**
 * A display-ready value. Deliberately narrower than [com.aurocopilot.domain.Value]: this type
 * only ever holds something the analytics layer computed and formatted, so a narrator cannot
 * accidentally surface a raw enum code or an unparsed wire string as if it were a number.
 */
sealed interface AnalyticsValue {
    /** A number, already rounded for display (never re-rounded by a narrator). */
    data class Number(val magnitude: Double) : AnalyticsValue

    /** Free text produced by a deterministic renderer (an on/off word, a reason). */
    data class Label(val rendered: String) : AnalyticsValue
}