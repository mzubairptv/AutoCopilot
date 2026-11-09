package com.aurocopilot.agent.context

import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.ConversationTurnSummary
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.VehicleAdapter
import java.time.Instant
import java.util.UUID

/**
 * Named source seams (Sprint 4; FILLED in Sprint 5, roadmap §23): the RAG, preference,
 * and driving-context stores are consulted through these seams and the corresponding
 * ContextPack fields stay null when a source returns null — fail-closed "no data", never
 * a fabricated placeholder (a source returning null means "no data"; spec §9: null
 * optional fields are a valid, expected state).
 *
 * Sprint 5 change: [KnowledgeSource.retrieve] now carries the utterance. The Sprint 4
 * signature took only the coarse domains, which is insufficient for knowledge retrieval
 * — a RAG query IS the user's question text. The seam stays in :agent; :rag/:memory
 * never see this interface (:agent's adapters translate).
 */
fun interface KnowledgeSource {
    /** Returns [KnowledgeContext] or null ("no retrieval this turn / knowledge unavailable"). */
    fun retrieve(utterance: String, coarseDomains: List<String>): KnowledgeContext?
}

/** Supplies the driver's stored preferences to context assembly (Phase 0.4 user context). */
fun interface UserPreferenceSource {
    /** Returns [UserContext] or null ("no preference store"). */
    fun preferences(): UserContext?
}

/** Supplies the current driving context (speed, gear, UX mode) when it is safety-relevant to the turn. */
fun interface DrivingContextSource {
    /** Returns [DrivingContext] or null ("not safety-relevant"). */
    fun drivingContext(): DrivingContext?
}

/**
 * L3 Context Assembler (Phase 0.2 Part 10 pipeline; roadmap §22 "context assembly"):
 * builds the [ContextPack] (spec §9) for one turn from the sources that exist today —
 * conversation history (L3 Conversation Manager), vehicle state snapshot via the
 * [VehicleAdapter] port, and the capability registry — selected by the
 * [CoarseIntentSketch]'s coarse domains (Part 10: selective source query; the vehicle
 * subset is "relevant-domain only, never the full registry", spec §9).
 *
 * Pipeline as implemented (Part 10):
 *  1. Coarse Intent Sketch (deterministic, rule-based);
 *  2. Selective source query (only the sketch's domains for vehicle/capabilities);
 *  3. Relevance/budget trim (see [estimateTokens] — a scaffold estimator; the real
 *     tokenizer is model-dependent, Phase 0.6);
 *  4. Assembled ContextPack -> SLM (via the [com.aurocopilot.agent.slm.LocalModelProvider]
 *     port).
 *
 * Fail-closed behavior:
 *  - the current turn MUST exist in the [ConversationManager] (the caller starts the turn
 *    before assembling); its summary rides the pack as the LAST conversation summary —
 *    the only in-spec channel for the utterance to reach the SLM (see [SlmOutputDecoder]);
 *  - [VehicleAdapter.getVehicleState] is whole-snapshot fail-closed (ADR-019 D2): a
 *    failing read PROPAGATES — the assembly fails rather than producing a pack that
 *    silently omits live vehicle truth (a model asked to command HVAC without HVAC state
 *    would answer from memory, which the architecture forbids);
 *  - NO FABRICATED CONTEXT: an absent source leaves its ContextPack field null (the
 *    [KnowledgeSource] seam is filled in Sprint 5 by :agent's RAG adapter; Part 12's
 *    router decides per turn whether knowledge is even consulted).
 *
 * @param adapter the vehicle port (state snapshot source — never :vehicle-integration
 *   directly, Part 27)
 * @param capabilityRegistry deterministic capability truth (freeze principle 2)
 * @param conversationManager owner of the session/turn lifecycle
 * @param tokenBudget the pack's token budget (Part 10 Budget Trim); MVP constant pending
 *   the model-selection benchmark
 * @param knowledgeSource RAG seam (Sprint 5: [com.aurocopilot.agent.graph.RagKnowledgeSourceAdapter]; null = no knowledge retrieval)
 * @param preferenceSource user-preference seam (Sprint 5: [com.aurocopilot.agent.graph.PreferenceUserSourceAdapter]; null = no preferences)
 * @param drivingContextSource driving-context seam — null in Sprint 4
 * @param sketch the coarse intent sketch (swappable per Part 10's benchmark note)
 * @param clock injectable time source (deterministic tests)
 */
class ContextAssembler(
    private val adapter: VehicleAdapter,
    private val capabilityRegistry: CapabilityRegistry,
    private val conversationManager: ConversationManager,
    private val tokenBudget: Int = DEFAULT_TOKEN_BUDGET,
    private val knowledgeSource: KnowledgeSource? = null,
    private val preferenceSource: UserPreferenceSource? = null,
    private val drivingContextSource: DrivingContextSource? = null,
    private val sketch: CoarseIntentSketch = CoarseIntentSketch(),
    private val clock: () -> Instant = { Instant.now() },
) {

    fun assemble(sessionId: UUID, turnId: UUID, utterance: String): ContextPack {
        require(utterance.isNotBlank()) { "assemble: utterance must not be blank" }

        // 1. Coarse sketch.
        val coarseDomains = sketch.sketch(utterance)

        // 2. Selective source queries.
        val currentSummary = requireCurrentTurnSummary(turnId)
        val summaries = conversationManager.summaries(sessionId)
        val conversationContext = ConversationContext(
            turns = summaries,
            sessionId = sessionId,
        )

        val selectedCapabilities = capabilityRegistry.all
            .filter { it.category in coarseDomains }
        val selectedIds = selectedCapabilities.map { it.id }.toSet()
        val vehicleContext = VehicleContext(
            // ADR-019 D2: a failing snapshot read throws — the assembly fails loudly.
            properties = adapter.getVehicleState().filterKeys { it in selectedIds },
            capabilities = selectedCapabilities,
        )

        val userContext = preferenceSource?.preferences()
        val knowledgeContext = knowledgeSource?.retrieve(utterance, coarseDomains)
        val drivingContext = drivingContextSource?.drivingContext()
        val temporalContext = temporalContext(clock())

        var pack = ContextPack(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = turnId,
            coarseDomains = coarseDomains,
            conversationContext = conversationContext,
            vehicleContext = vehicleContext,
            userContext = userContext,
            knowledgeContext = knowledgeContext,
            temporalContext = temporalContext,
            drivingContext = drivingContext,
            tokenBudget = tokenBudget,
            assembledAt = clock(),
        )

        // 3. Budget trim: lowest-relevance-first (Part 10) — drop the OLDEST conversation
        //    summaries while over budget; the current turn (user request) is last-dropped.
        pack = trimToBudget(pack)

        // Invariant: the current turn's summary must survive trimming — it IS the user request.
        require(pack.conversationContext?.turns?.lastOrNull()?.turnId == turnId) {
            "assemble: the current turn's summary was trimmed away (budget too small?)"
        }
        return pack
    }

    private fun requireCurrentTurnSummary(turnId: UUID): ConversationTurnSummary =
        conversationManager.summaryFor(turnId)
            ?: throw IllegalArgumentException(
                "assemble: turn $turnId is not known to the ConversationManager — start the " +
                    "turn before assembling its context (fail-closed; no unattributed packs)"
            )

    /** Drops oldest summaries while the estimated token count exceeds the budget. */
    private fun trimToBudget(pack: ContextPack):
        ContextPack {
        val conversation = pack.conversationContext ?: return pack
        var turns = conversation.turns
        var trimmed = pack
        while (estimateTokens(trimmed) > trimmed.tokenBudget && turns.size > 1) {
            turns = turns.drop(1)
            trimmed = pack.copy(
                conversationContext = conversation.copy(turns = turns),
            )
        }
        return trimmed
    }

    /**
     * Scaffold token estimator (Sprint 4, §22: benchmark before optimizing — nothing here
     * is tuned): ~4 characters per token across the pack's textual content. Replace with
     * the selected model's tokenizer in Phase 0.6; the budget-trim STRUCTURE (lowest
     * relevance first, user request last-dropped) is the load-bearing part.
     */
    private fun estimateTokens(pack: ContextPack): Int {
        var chars = 0
        pack.conversationContext?.turns?.forEach { chars += it.utteranceSummary.length + 16 }
        pack.vehicleContext?.properties?.forEach { (id, state) ->
            chars += id.length + state.current.toString().length + PROPERTY_OVERHEAD_CHARS
        }
        pack.vehicleContext?.capabilities?.forEach { chars += it.id.length + it.category.length + ENTRY_OVERHEAD_CHARS }
        pack.userContext?.preferences?.keys?.forEach { chars += it.length + ENTRY_OVERHEAD_CHARS }
        pack.knowledgeContext?.chunks?.forEach { chars += it.text.length + BLOCK_OVERHEAD_CHARS }
        pack.temporalContext?.let { chars += BLOCK_OVERHEAD_CHARS }
        pack.drivingContext?.let { chars += BLOCK_OVERHEAD_CHARS }
        return (chars + TOKEN_CHARS_PER_TOKEN - 1) / TOKEN_CHARS_PER_TOKEN
    }

    private fun temporalContext(now: Instant): TemporalContext {
        val zoned = now.atZone(TIME_ZONE)
        val hour = zoned.hour
        val timeOfDay = when {
            hour < NIGHT_ENDS_HOUR -> "night"
            hour < MORNING_ENDS_HOUR -> "morning"
            hour < AFTERNOON_ENDS_HOUR -> "afternoon"
            hour < EVENING_ENDS_HOUR -> "evening"
            else -> "night"
        }
        return TemporalContext(
            timeOfDay = timeOfDay,
            dayOfWeek = zoned.dayOfWeek.name,
        )
    }

    companion object {
        /** MVP budget constant pending the Phase 0.6 model-selection benchmark. */
        const val DEFAULT_TOKEN_BUDGET: Int = 2048

        private const val TOKEN_CHARS_PER_TOKEN = 4

        private val TIME_ZONE = java.time.ZoneOffset.UTC
    }
}

/** Allowance in the token estimate for what surrounds each item in the prompt. */
private const val PROPERTY_OVERHEAD_CHARS: Int = 16
private const val ENTRY_OVERHEAD_CHARS: Int = 24
private const val BLOCK_OVERHEAD_CHARS: Int = 32

/** Local hours at which each part of the day ends. */
private const val NIGHT_ENDS_HOUR: Int = 5
private const val MORNING_ENDS_HOUR: Int = 12
private const val AFTERNOON_ENDS_HOUR: Int = 17
private const val EVENING_ENDS_HOUR: Int = 21
