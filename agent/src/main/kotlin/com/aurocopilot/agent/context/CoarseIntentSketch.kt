package com.aurocopilot.agent.context

/**
 * The coarse intent sketch (Phase 0.2 Part 10, step 1): a cheap, deterministic, rule-based
 * keyword-to-domain pre-pass that decides WHICH context domains a turn plausibly touches,
 * so the Context Assembler queries only the relevant sources ("AC 22 pe kar do" -> HVAC
 * only, not battery/GPS/tire).
 *
 * Deliberately rule-based at MVP scope (Part 10: a model call just to decide what to feed
 * the real model is a latency regression). Whether a rule-based sketch stays accurate
 * enough, or a tiny classifier is needed, is OPEN — REQUIRES BENCHMARK (Part 10 / Part 29);
 * this class is the swap point.
 *
 * The keyword set is register-balanced by construction (Phase 0 Refinement §11): Roman-Urdu
 * and code-switched phrasings ("garam", "thanda", "awaaz", "gaari") map to the same domain
 * space as English — normalization before the SLM (Phase 0.8 §10) lands upstream of this
 * sketch in later sprints.
 */
class CoarseIntentSketch {

    /** Returns the closed domain set the turn plausibly touches (never empty — see KDoc). */
    fun sketch(utterance: String): List<String> {
        val normalized = utterance.trim().lowercase()
        val domains = LinkedHashSet<String>()
        for ((domain, keywords) in KEYWORDS) {
            if (keywords.any { normalized.contains(it) }) domains += domain
        }
        // Fail-open-to-general: a no-match sketch would strip the SLM of ALL vehicle
        // context (including for read-only "get_*" phrasings the keyword list does not
        // anticipate), which silently degrades understanding — the conservative MVP
        // reading is the general VEHICLE domain (documented; Part 10 benchmark decides).
        if (domains.isEmpty()) domains += DOMAIN_VEHICLE
        return domains.toList()
    }

    companion object {
        const val DOMAIN_HVAC: String = "HVAC"
        const val DOMAIN_AUDIO: String = "AUDIO"
        const val DOMAIN_VEHICLE: String = "VEHICLE"
        const val DOMAIN_DRIVING: String = "DRIVING"

        /** Domain -> keywords. Aligned with [com.aurocopilot.domain.VehicleCapability.category] values. */
        private val KEYWORDS: Map<String, List<String>> = mapOf(
            DOMAIN_HVAC to listOf(
                "hvac", "ac ", "a/c", "air condition", "temperature", "temp ", "fan",
                "heat", "cool", "garam", "garmi", "thanda", "thand", "گرمی", "ٹھنڈ",
            ),
            DOMAIN_AUDIO to listOf(
                "audio", "volume", "music", "sound", "radio", "song", "awaaz", "آواز",
            ),
            DOMAIN_DRIVING to listOf("speed", "gear", "driving", "raftaar"),
            DOMAIN_VEHICLE to listOf(
                "vehicle", "car", "gaari", "گاڑی", "capabilit", "state",
                "what can you", "kya kar sakte",
            ),
        )
    }
}
