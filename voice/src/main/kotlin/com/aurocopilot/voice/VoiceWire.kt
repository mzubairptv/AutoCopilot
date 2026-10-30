package com.aurocopilot.voice

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.parseClosedEnum
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant
import java.util.UUID

/**
 * Voice Event Contract, contract spec §11 (pins Phase 0.2 Part 3 "Voice domain" + Phase 0.3
 * §22 barge-in model) — transcribed field-for-field and realized in `:voice` per ADR-020 D3:
 * the shapes live in the only module that produces/consumes them in Sprint 6 (`:ui`/`:app`
 * do not exist yet). If a second module ever needs them, promotion to `:domain` is an
 * ACR-gated move — mirroring the `ConversationWire` placement precedent.
 *
 * `Language` itself lives in `:domain` (spec §1) and is reused here; the closed enum is
 * `EN | UR_SCRIPT | ROMAN_UR | MIXED`.
 */
data class VoiceInput(
    val schemaVersion: Int,
    val segmentId: UUID,
    val audioRef: String,
    val capturedAt: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(audioRef.isNotBlank()) { "VoiceInput.audioRef must not be blank" }
    }
}

/** spec §11: ASR output — interpretation of audio, never factual truth (Phase 0.3 §2.1 Trust). */
data class Transcription(
    val schemaVersion: Int,
    val segmentId: UUID,
    val text: String,
    /**
     * ACR-S1 (ADR-117): the recognizer's OWN confidence in [0, 1], or null when it reported none.
     * Null is "not measured" — never 1.0, and never a reason to trust the transcript more.
     */
    val confidence: Float?,
    val language: Language,
    /**
     * ACR-S1: the spoken-write gate MEASURED for this recognizer and language (`AsrCalibrations`),
     * or null when it has no recorded calibration. Only a calibrated confidence at or above it may
     * waive the ADR-112 spoken-write confirmation.
     */
    val calibratedWriteGate: Float? = null,
) {
    /** ACR-S1: whether [confidence] is on a calibrated scale for this recognizer and language. */
    val confidenceCalibrated: Boolean get() = calibratedWriteGate != null

    init {
        requireSchemaVersion(schemaVersion)
        require(confidence == null || confidence in 0.0f..1.0f) {
            "Transcription.confidence must be null or in [0.0, 1.0], was: $confidence"
        }
        require(calibratedWriteGate == null || calibratedWriteGate in 0.0f..1.0f) {
            "Transcription.calibratedWriteGate must be null or in [0.0, 1.0], was: $calibratedWriteGate"
        }
        require(text.isNotBlank()) { "Transcription.text must not be blank" }
    }

    /** ACR-S1: a calibrated confidence at or above its measured gate — the only waiver of D1. */
    val clearsCalibratedWriteGate: Boolean
        get() = calibratedWriteGate != null && confidence != null && confidence >= calibratedWriteGate
}

/** spec §11: TTS-ready text + the register it should be spoken in. */
data class SpeechOutput(
    val schemaVersion: Int,
    val turnId: UUID,
    val text: String,
    val targetLanguage: Language,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(text.isNotBlank()) { "SpeechOutput.text must not be blank" }
    }
}

/**
 * spec §11: barge-in event, closed three-value `type`. Realized but UN-DRIVEN in Sprint 6:
 * the orchestration that emits it (VAD-during-speech → cancel TTS → new ASR session) is
 * roadmap §25 (Sprint 7). The shape exists now because the spec pins it and the L2 event
 * vocabulary should not appear piecemeal.
 */
data class BargeInEvent(
    val schemaVersion: Int,
    val turnId: UUID,
    val type: BargeInType,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
    }
}

/** spec §11: `type: "USER_INTERRUPT" | "TTS_CANCELLED" | "TTS_RESUMED"` — closed set. */
enum class BargeInType(val wire: String) {
    USER_INTERRUPT("USER_INTERRUPT"),
    TTS_CANCELLED("TTS_CANCELLED"),
    TTS_RESUMED("TTS_RESUMED");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): BargeInType = parseClosedEnum(raw, "BargeInType")
    }
}
