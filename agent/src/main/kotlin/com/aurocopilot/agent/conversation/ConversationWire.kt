package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Conversation Turn contract, spec §10 — transcribed field-for-field. Wire shapes for the
 * L3 conversation lifecycle (Part 12: ConversationTurn is the FK anchor for Intent /
 * ToolCall / AI response ids).
 *
 * PLACEMENT NOTE: these types are pinned wire shapes, but Sprint 4's constraint limits
 * `:domain` changes to ADR-019 D1 only, so they live in :agent (the only module that
 * owns the turn lifecycle). If a second module ever needs them (e.g. :voice in Sprint 6),
 * that promotion is the moment to move them to :domain via an ACR — not before.
 */
data class ConversationTurn(
    val schemaVersion: Int,
    val turnId: UUID,
    val sessionId: UUID,
    val userRequestId: UUID,
    val intentId: UUID?,
    val toolCallId: UUID?,
    val aiResponseId: UUID?,
    val startedAt: Instant,
    val completedAt: Instant?,
    // ADR-020 D1: additive optional field — register carried from the input channel
    // (voice LangID at L2); null = no voice metadata (text input), NEVER coerced to EN.
    val detectedLanguage: Language? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
    }

    /** A turn is open until [completedAt] is set; completion is one-way (fail-closed). */
    val isCompleted: Boolean get() = completedAt != null
}

/** spec §10 — transcribed field-for-field. */
data class ConversationSession(
    val schemaVersion: Int,
    val sessionId: UUID,
    val startedAt: Instant,
    val lastActivityAt: Instant,
    val turnIds: List<UUID>,
) {
    init {
        requireSchemaVersion(schemaVersion)
    }
}

/**
 * spec §10 — "the trimmed form that actually enters ContextPack.conversationContext".
 * No schemaVersion on this shape (the spec §10 record carries none — kept verbatim).
 *
 * The CURRENT turn enters the pack with [utteranceSummary] holding the verbatim trimmed
 * utterance: this is the only in-spec channel by which the user's request text reaches
 * the SLM (spec §9's ContextPack omits an explicit utterance field — flagged as a spec
 * gap for a future ACR; see [com.aurocopilot.agent.slm.SlmOutputDecoder]).
 *
 * [utteranceLanguage] is ADDITIVE (ADR-020 D1): the register carried from the input
 * channel, so normalization / intent-language and response-register selection can default
 * from it at L3. null = no voice metadata (text input), never coerced to EN.
 */
data class ConversationTurnSummary(
    val turnId: UUID,
    val utteranceSummary: String,
    val outcome: String,
    val utteranceLanguage: Language? = null,
)
