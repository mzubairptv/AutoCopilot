package com.aurocopilot.agent.context

import com.aurocopilot.agent.conversation.ConversationTurnSummary
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Context schema, spec §9 (pins Phase 0.2 Parts 10–11 into the ContextPack handed to the
 * SLM) — transcribed field-for-field. Sub-shapes carry no schemaVersion of their own: the
 * spec pins it on [ContextPack] only (kept verbatim).
 *
 * PLACEMENT NOTE: pinned wire shape, but Sprint 4's constraint limits `:domain` changes to
 * ADR-019 D1 only, so the pack lives in :agent (L3 owns context assembly, Part 27). If a
 * second module ever needs it, promotion to :domain is an ACR-gated move.
 *
 * Every optional field being `null` is a valid, expected state (spec §9: Part 10's whole
 * point is that most turns populate only 1–2 of these) — a ContextPack with five nulls is
 * NOT a partial failure.
 */
data class ContextPack(
    val schemaVersion: Int,
    val turnId: UUID,
    val coarseDomains: List<String>,
    val conversationContext: ConversationContext?,
    val vehicleContext: VehicleContext?,
    val userContext: UserContext?,
    val knowledgeContext: KnowledgeContext?,
    val temporalContext: TemporalContext?,
    val drivingContext: DrivingContext?,
    val tokenBudget: Int,
    val assembledAt: Instant,
    /**
     * ADDITIVE (ADR-129): the tools retrieval offered for this turn. A real engine narrows its
     * `requestedTool` grammar to them. Null = no retrieval ran, and the full catalog applies. Never rendered
     * into the prompt, and never authority: L5 validates whatever comes back.
     */
    val candidateTools: List<String>? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(tokenBudget >= 0) { "ContextPack.tokenBudget must be >= 0, was: $tokenBudget" }
    }
}

/** spec §9: `ConversationContext { turns, sessionId }`. */
data class ConversationContext(
    val turns: List<ConversationTurnSummary>,
    val sessionId: UUID,
)

/**
 * spec §9: `VehicleContext { properties, capabilities }` — "relevant-domain subset only,
 * never the full registry" (Part 10's selective-source rule). The assembler never packs
 * properties for domains the coarse sketch did not select.
 */
data class VehicleContext(
    val properties: Map<String, VehicleState>,
    val capabilities: List<VehicleCapability>,
)

/** spec §9: `UserContext { preferences }`. */
data class UserContext(
    val preferences: Map<String, PreferenceRecord>,
)

/** spec §9: `KnowledgeContext { chunks }` — populated ONLY when the RAG router fires (Part 12). */
data class KnowledgeContext(
    val chunks: List<RetrievedChunk>,
)

/** spec §9: `TemporalContext { timeOfDay, dayOfWeek }`. */
data class TemporalContext(
    val timeOfDay: String,
    val dayOfWeek: String,
)

/**
 * spec §9: `DrivingContext { speed, gear, uxMode }` — present only when safety-relevant
 * (Part 11).
 *
 * [uxMode] is ADDITIVE (ADR-062, ACR accepted 2026-09-27): the platform's driving-state
 * answer, carried verbatim from [com.aurocopilot.domain.VehicleAdapter.drivingState]. `null`
 * means no restrictions source was consulted; [UxMode.UNKNOWN] means the source was consulted
 * and did not answer — a consumer gating on either treats it as the restrictive member, never
 * as PARKED. Absence is not a parked car.
 */
data class DrivingContext(
    val speed: Value?,
    val gear: Value?,
    val uxMode: UxMode? = null,
)

/**
 * spec §9: `PreferenceRecord.source : "explicit" | "inferred"` — a closed two-value set,
 * closed-enum parsed (unknown values rejected, never coerced — spec §0).
 */
enum class PreferenceSource(val wire: String) {
    EXPLICIT("explicit"),
    INFERRED("inferred");

    companion object {
        fun fromWire(raw: String): PreferenceSource =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown PreferenceSource '$raw' — closed set per contract spec §9"
                )
    }
}

/** spec §9: `PreferenceRecord { key, value, confidence, source }`. */
data class PreferenceRecord(
    val key: String,
    val value: Value,
    val confidence: Float,
    val source: PreferenceSource,
) {
    init {
        require(key.isNotBlank()) { "PreferenceRecord.key must not be blank" }
        require(confidence in 0.0f..1.0f) {
            "PreferenceRecord.confidence must be in [0.0, 1.0], was: $confidence"
        }
    }
}

/** spec §9: `RetrievedChunk { chunkId, text, sourceDocId, score }` (RAG-domain shape, Sprint 5). */
data class RetrievedChunk(
    val chunkId: UUID,
    val text: String,
    val sourceDocId: String,
    val score: Float,
)
