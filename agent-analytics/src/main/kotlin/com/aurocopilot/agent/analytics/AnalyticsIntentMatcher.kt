package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language

/**
 * The closed set of analytics questions this platform answers, and the deterministic
 * matcher that decides which one (if any) an utterance is.
 *
 * ## Why a RULE matcher and not the model
 *
 * Two independent reasons, both architectural rather than pragmatic:
 *
 *  1. **The catalog is frozen.** ADR-070 ACR-A accepts analytics data as CONTEXT only and
 *     states that "a ninth tool name is a guardian blocker". There is therefore no tool for
 *     the model to select, so the selection has to be deterministic. This is the same rule-
 *     router arm the context graph already ships (Phase 0.4 §27 "OPEN — rule router vs graph
 *     router"), not a new idea.
 *  2. **Measured model behaviour.** ADR-034 D6 records two prompt attempts at fixing tool
 *     routing and two failures, and that "the remaining lever is the model". Putting
 *     analytics question-routing on the model would inherit that open problem for a
 *     question class that has an exact, testable answer.
 *
 * ## Fail-closed by construction
 *
 * The matcher is a CLOSED keyword table. An utterance that matches nothing returns null and
 * the turn runs the ordinary chain untouched — which is the safe outcome. Two guards keep it
 * from stealing vehicle-CONTROL turns, which must always reach the tool catalog:
 *
 *  - an explicit [CONTROL_GUARD] list short-circuits to null (setting a temperature is never
 *    an analytics question, however many analytics words appear in it);
 *  - every keyword entry is matched on WORD BOUNDARIES, so "rpm" inside a longer token does
 *    not fire.
 */
enum class AnalyticsQueryKind {
    /** "How is my car performing right now?" — a live status roll-up. */
    VEHICLE_STATUS,

    /** "What's my current speed?" — one live metric. */
    CURRENT_SPEED,

    /** "What's my RPM?" — one live metric. */
    CURRENT_RPM,

    /** "How was my last trip?" — the most recent completed trip. */
    LAST_TRIP,

    /** "What was my average speed?" — a single derived fact from the last trip. */
    AVERAGE_SPEED,

    /** "What was my efficiency?" — consumption, which most vehicles cannot supply. */
    EFFICIENCY,

    /** "What's my driving score?" — the deterministic score for the last trip. */
    DRIVING_SCORE,

    /** "Why was my score lower?" — the score's weakest available components. */
    SCORE_EXPLANATION,

    /** "Compare my last two trips." — a trip-over-trip comparison. */
    TRIP_COMPARISON,

    /** "How much did I drive today / this week?" — a period roll-up. */
    DISTANCE_OVER_PERIOD,

    /** "Show my speed trend" / "RPM trend" — a charted series over a window. */
    TREND,

    /** "Is everything okay with the car?" — data health, explicitly not diagnosis. */
    VEHICLE_HEALTH,
}

/**
 * Deterministic classifier from an utterance to an [AnalyticsQueryKind].
 *
 * Every table below is a CLOSED list. Nothing here is learned, sampled, or model-driven, so
 * the same utterance always yields the same kind — which is what makes the whole analytics
 * leg testable without a device.
 */
class AnalyticsIntentMatcher {

    /**
     * The kind this utterance asks for, or null when it is not an analytics question.
     *
     * Order matters and is deliberate: more specific kinds are tested BEFORE general ones,
     * so "why was my score lower" lands on [AnalyticsQueryKind.SCORE_EXPLANATION] rather
     * than the generic score branch, and "compare my last two trips" lands on
     * [AnalyticsQueryKind.TRIP_COMPARISON] rather than the last-trip branch.
     */
    fun match(utterance: String): AnalyticsQueryKind? {
        val normalized = normalize(utterance)
        if (normalized.isEmpty()) return null
        if (anyControlMarker(normalized)) return null
        return orderedKinds.firstOrNull { kind ->
            keywordsFor(kind).any { keyword -> containsWord(normalized, keyword) }
        }
    }

    /** Which register the utterance is written in — for rendering, not for matching. */
    fun detectRegister(utterance: String): Language {
        if (containsUrduScript(utterance)) return Language.UR_SCRIPT
        // Normalized before marker matching, the same way [match] reads an utterance: a
        // marker followed by punctuation ("meri, ...") must still mark the register, and
        // word-boundary matching would miss it on the raw text.
        val normalized = normalize(utterance)
        return if (ROMAN_UR_MARKERS.any { containsWord(normalized, it) }) {
            Language.ROMAN_UR
        } else {
            Language.EN
        }
    }

    private fun keywordsFor(kind: AnalyticsQueryKind): List<String> = when (kind) {
        AnalyticsQueryKind.SCORE_EXPLANATION -> listOf(
            "why", "kyun", "kyu", "kyon", "reason", "wajah", "kyun hua", "kyun kam",
            "kam hua", "kam hui", "kyun gira", "kyun gira",
            "why lower", "why did it drop", "why did my score", "score kam",
            "score kyun", "score low kyun",
            // Urdu script — the same question, asked in the register the reply is authored
            // in. Without these the Urdu arm would be unreachable: the matcher reads the
            // UTTERANCE, so a Roman-Urdu transliteration cannot rescue an Urdu-script ask.
            "کیوں کم", "اسکور کم", "کیوں گرا", "کیوں بیٹھ", "کیا وجہ", "وجہ کیا",
        )
        AnalyticsQueryKind.TRIP_COMPARISON -> listOf(
            // NOTE: entries are BARE words/phrases. [containsWord] supplies the surrounding
            // spaces itself; an entry written as " vs " (spaces included) could never match,
            // because the matcher would look for a double-spaced substring.
            "compare", "comparison", "versus", "vs", "difference between my trips",
            "muqabla", "tabdeeli", "farq", "pichli trip se", "agli trip se",
            "last two trips", "do trips",
            "موازنہ", "موازنہ کریں", "پچھلے سفر سے", "دونوں سفر", "فرق کیا",
        )
        AnalyticsQueryKind.CURRENT_RPM -> listOf(
            "rpm", "engine speed", "engine rpm", "kitna rpm", "rpm kitna",
            "rev per minute",
            "آر پی ایم", "اینجن اسپیڈ", "انجن اسپیڈ", "آرپی ایم", "انجن کی رفتار",
        )
        AnalyticsQueryKind.AVERAGE_SPEED -> listOf(
            "average speed", "avg speed", "average mph", "average km",
            "avg speed kya", "ausat raftar", "average rftar",
            // Ahead of CURRENT_SPEED deliberately: "اوسط رفتار" contains "رفتار", so the
            // average has to be tested first or every Urdu average-speed question is
            // answered with the live speed.
            "اوسط رفتار", "اوسط اسپیڈ", "اوسط کی رفتار",
        )
        AnalyticsQueryKind.CURRENT_SPEED -> listOf(
            "current speed", "my speed", "speed now", "kitni raft", "raftar",
            "kitni speed", "speed kitni", "mashaal", "rusar",
            "رفتار", "اسپیڈ", "موجودہ رفتار", "کتنی رفتار", "کتنی اسپیڈ",
        )
        AnalyticsQueryKind.DRIVING_SCORE -> listOf(
            "driving score", "score", "meri score", "mera score", "score kya",
            "score kitna", "kyun kam", "kmsa", "score hai",
            "ڈرائیونگ اسکور", "اسکور", "میرا اسکور", "اسکور کیا", "اسکور کتنا",
        )
        AnalyticsQueryKind.EFFICIENCY -> listOf(
            "efficiency", "fuel efficiency", "mileage", "consumption",
            "kitna fuel", "fuel average", "fuel kitna", "kharch", "kitna kharch", "bijli",
            "کارآمدی", "مائلیج", "کھپت", "فیل کا", "بجلی کا",
        )
        AnalyticsQueryKind.LAST_TRIP -> listOf(
            "last trip", "recent trip", "how was my trip", "trip kaisi",
            "trip kaisay", "meri trip", "pichli trip", "agli safar", "safar",
            "how was my last drive", "trip detail", "trip ka detail",
            "آخری ٹرپ", "آخری سفر", "پچھلا سفر", "سفر", "ٹرپ", "سفر کیسی",
        )
        AnalyticsQueryKind.TREND -> listOf(
            "trend", "graph", "chart", "history of", "over time",
            "rzana", "graph banai", "trend kya", "history",
            "ٹرینڈ", "گراف", "چارٹ", "رسم", "پچھلے وقت",
        )
        AnalyticsQueryKind.DISTANCE_OVER_PERIOD -> listOf(
            "today", "this week", "is hafte", "aaj", "hafte", "week",
            "kitna chala", "kitni doori", "how much did i drive", "total distance",
            "driven today", "driven this week",
            "آج", "ہفتے", "کتنا چلا", "کتنی دوری", "کل روزہ", "کتنا روزہ",
        )
        AnalyticsQueryKind.VEHICLE_HEALTH -> listOf(
            "health", "any problem", "problem hai", "koi masla", "warning",
            "kuch kharab", "diagnostic", "check karo", "sab theek",
            "everything okay", "everything ok", "everything fine", "all good",
            "is everything", "any trouble",
            // "سب ٹھیک" rather than a bare "ٹھیک": the bare word is also the Urdu
            // affirmative a driver uses to accept a confirmation, and this matcher must
            // not read that as a health question.
            "صحت", "خرابی", "مسئلہ", "کوئی مسئلہ", "کچھ خراب", "سب ٹھیک", "انتباہ",
        )
        AnalyticsQueryKind.VEHICLE_STATUS -> listOf(
            "how is my car", "how's my car", "car performance", "performance",
            "performing", "meri gaadi", "meri car", "gaari", "car kaisi", "car kaisay",
            "car ka haal", "sab kuch", "status", "halat", "car state",
            "how is my vehicle", "vehicle status",
            "گاڑی کیسی", "کار کیسی", "گاڑی کا حال", "کیسی چل رہی", "کار کی حالت",
            "گاڑی کا موجودہ", "کیسی چل رہی ہے",
        )
    }

    /** Highest-specificity first — see [match]. */
    private val orderedKinds: List<AnalyticsQueryKind> = listOf(
        AnalyticsQueryKind.SCORE_EXPLANATION,
        AnalyticsQueryKind.TRIP_COMPARISON,
        // TREND outranks the single-metric kinds because "show my RPM trend" is a TREND
        // question that names a metric, not a request for that metric's live reading.
        AnalyticsQueryKind.TREND,
        AnalyticsQueryKind.AVERAGE_SPEED,
        AnalyticsQueryKind.CURRENT_RPM,
        AnalyticsQueryKind.CURRENT_SPEED,
        AnalyticsQueryKind.DRIVING_SCORE,
        AnalyticsQueryKind.EFFICIENCY,
        AnalyticsQueryKind.LAST_TRIP,
        AnalyticsQueryKind.DISTANCE_OVER_PERIOD,
        AnalyticsQueryKind.VEHICLE_HEALTH,
        AnalyticsQueryKind.VEHICLE_STATUS,
    )

    private fun anyControlMarker(normalized: String): Boolean =
        CONTROL_GUARD.any { containsWord(normalized, it) }

    /**
     * True when [utterance] contains any of [keywords] on word boundaries.
     *
     * The same boundary rule [match] uses, exposed for callers that need to inspect a
     * sub-part of an utterance (which window a period question means, which signal a trend
     * question is about) without re-implementing normalization.
     */
    fun matchesAny(utterance: String, keywords: List<String>): Boolean {
        val normalized = normalize(utterance)
        return keywords.any { containsWord(normalized, it) }
    }

    /** Lower-cases and strips punctuation so keyword tables can match on whole words. */
    private fun normalize(utterance: String): String =
        utterance.lowercase().replace(NON_WORD, " ").trim()

    companion object {
        /**
         * Vehicle-CONTROL vocabulary. A turn containing one of these is never an analytics
         * question: it is a command or a settings question, and it must reach the frozen
         * catalog unchanged. This is the guard that keeps the analytics leg from shadowing
         * a real vehicle command.
         */
        val CONTROL_GUARD: List<String> = listOf(
            // "lower"/"raise" appear as VERBS here, never as adjectives: a bare "lower"
            // would swallow "why was my score lower", which is the single most important
            // analytics question the platform answers.
            "set", "turn on", "turn off", "increase", "decrease", "raise it", "lower it",
            "lower the", "raise the", "bigger", "smaller", "cool", "warmer", "colder",
            "kara", "garm", "thanda",
            "off karo", "on karo", "badlo", "badal do", "kam karo", "zyada karo",
            "temperature", "fan", "volume", "climate", "ac",
            // "band karo" / "بند کرو" (shut/stop) is the most common Urdu control verb
            // after "off": without it, "ac band karo" relies on "ac" or "karo" alone
            // being present, and a control turn that also mentions an analytics signal
            // must be guarded by its verb, not by luck.
            "band karo", "بند کرو", "band kar do",
            // Urdu script control vocabulary, same rule: no bare "کم" (which also means
            // "less", as in "my score got less").
            "سیٹ کرو", "آن کرو", "آف کرو", "کم کرو", "زیادہ کرو", "بدلو", "بدل دو",
            "ٹھنڈا", "گرم کرو", "درجہ حرارت", "صوت", "فیئن",
        )

        /** Roman-Urdu function words that mark a Roman-Urdu utterance. */
        val ROMAN_UR_MARKERS: List<String> = listOf(
            "meri", "mera", "mujhe", "kya", "kyun", "kyu", "kitna", "kitni", "hai",
            "hain", "kaisi", "kaisay", "rahi", "rahe", "gadi", "gaadi",
        )

        /** Any character that is not a letter, digit or whitespace. */
        private val NON_WORD = Regex("[^\\p{L}\\p{N}\\s]+")

        /** Urdu-script codepoints (Arabic block, excluding the ASCII digits punctuation adds). */
        private val URDU_SCRIPT = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\uFB50-\\uFDFF\\uFE70-\\uFEFF]")

        fun containsUrduScript(text: String): Boolean = URDU_SCRIPT.containsMatchIn(text)

        /**
         * Word-boundary containment on a pre-normalized string: `" rpm "` matches inside
         * `"what is my rpm ?"` but not inside `"term"`. Keyword lists may contain multi-word
         * entries, which are matched as space-bounded substrings for the same reason.
         */
        internal fun containsWord(normalized: String, keyword: String): Boolean {
            val padded = " $normalized "
            return padded.contains(" $keyword ")
        }
    }
}