package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.Language

/**
 * Plan Phase 4 (knowledge leg): the port the turn spine consumes to answer a KNOWLEDGE question
 * from the local corpus — defined here, beside [AnalyticsTurnLeg], so the dependency points inward.
 *
 * ## Where it runs, and why there
 *
 * Unlike the analytics leg it runs as a FALLBACK: only after the normal chain produced no command
 * (a model failure, or a decode the validator rejected as unsupported / not understood), and only
 * for an utterance phrased as a question. Running it first would let retrieval steal turns the
 * tool chain owns ("what is the hvac state" is a READ TOOL, not a document lookup); running it
 * last changes nothing any existing turn already answers.
 *
 * ## What an answer may contain
 *
 * Extractive text only: passages quoted from retrieved sections, framed by fixed per-register
 * templates, with the sections they came from in [KnowledgeTurnAnswer.sources]. The model never
 * writes a knowledge answer (the SLM is for language understanding only — freeze), and retrieved
 * text is reference material: a leg answer carries no tool call and cannot execute anything.
 */
interface KnowledgeTurnLeg {
    /**
     * The answer for [utterance], or null when the utterance is not a knowledge question (the
     * caller then keeps its own reply). A question the corpus cannot answer is NOT null: it is an
     * answer with [KnowledgeTurnAnswer.grounded] false that says so.
     */
    fun answer(utterance: String, language: Language?): KnowledgeTurnAnswer?
}

/** A knowledge-leg reply and the sections it was built from. In-process only (no wire shape). */
data class KnowledgeTurnAnswer(
    val text: String,
    val language: Language,
    /** True only when [sources] is non-empty and the text quotes them. */
    val grounded: Boolean,
    val sources: List<KnowledgeSource>,
    /** True when a cited section is marked safety-critical; the text then carries the escalation line. */
    val safetyEscalation: Boolean = false,
) {
    init {
        require(grounded == sources.isNotEmpty()) {
            "KnowledgeTurnAnswer: grounded must hold exactly when sources are cited"
        }
    }
}

/** One cited section: what a surface shows as the citation. */
data class KnowledgeSource(
    /** The section title path, e.g. `Trip metrics › Idle time`. */
    val title: String,
    /** The concept the section belongs to, e.g. `analytics/trip-metrics`. */
    val conceptId: String,
    /** The trust tier wire value (`project_authored`, `curated_technical`, …). */
    val trustLevel: String,
)
