package com.aurocopilot.voice.fixture

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AsrSessionHandle
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.StreamingAsrProvider
import com.aurocopilot.voice.Transcription
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Deterministic scripted ASR (roadmap §24 "ASR"; Phase 0.2 Part 26 fixture posture — the
 * same honesty rule as FakeSlmProvider): the acoustic+capture channel is replaced by a
 * fixture transport in which each pushed [AudioChunk]'s bytes are UTF-8 text, so the fake
 * exercises the REAL provider path the voice session runs (push → partials → end-of-speech
 * final) without an acoustic model. A real engine occupies this same seam later — the fake
 * never pretends to model acoustics.
 *
 * Per-session behavior: partial transcriptions are emitted as text accumulates; the FINAL
 * transcription is emitted on [endSession] with the configured confidence (per-text override
 * or default). Language is provisional [defaultLanguage] here — the L2 LanguageIdentifier
 * refines it after the final (Phase 0.2 Part 14 ordering: LangID on ASR text).
 *
 * [transcriptions] REPLAYS the session's recorded events to the collector, which is what
 * makes the orchestration deterministic when the session is drained after [endSession].
 */
class FakeStreamingAsrProvider(
    private val confidenceOverrides: Map<String, Float> = emptyMap(),
    private val defaultConfidence: Float = DEFAULT_CONFIDENCE,
    private val defaultLanguage: Language = Language.EN,
) : StreamingAsrProvider {

    private class Session : AsrSessionHandle {
        val events = ArrayList<Transcription>()
        val bufferedBytes = java.io.ByteArrayOutputStream()
        val segmentId: UUID = UUID.randomUUID()
        var finalized = false
    }

    private val sessions = HashMap<AsrSessionHandle, Session>()

    override fun startSession(): AsrSessionHandle {
        val session = Session()
        sessions[session] = session
        return session
    }

    override fun pushAudio(handle: AsrSessionHandle, chunk: AudioChunk) {
        val session = requireSession(handle)
        check(!session.finalized) { "FakeStreamingAsrProvider: pushAudio after endSession" }
        session.bufferedBytes.write(chunk.bytes)
        val partial = decodeText(session.bufferedBytes.toByteArray()).trim()
        if (partial.isNotEmpty()) {
            session.events.add(
                Transcription(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    segmentId = session.segmentId,
                    text = partial,
                    confidence = defaultConfidence,
                    language = defaultLanguage,
                )
            )
        }
    }

    override fun transcriptions(handle: AsrSessionHandle): Flow<Transcription> = flow {
        val session = requireSession(handle)
        // Replay in order; a collector that reads after endSession sees every event.
        session.events.toList().forEach { emit(it) }
    }

    override fun endSession(handle: AsrSessionHandle) {
        val session = requireSession(handle)
        if (session.finalized) return
        session.finalized = true
        val text = decodeText(session.bufferedBytes.toByteArray()).trim()
        if (text.isEmpty()) return
        val confidence = confidenceOverrides[text] ?: defaultConfidence
        require(confidence in 0.0f..1.0f) { "FakeStreamingAsrProvider: confidence out of [0,1]: $confidence" }
        session.events.add(
            Transcription(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                segmentId = session.segmentId,
                text = text,
                confidence = confidence,
                language = defaultLanguage,
            )
        )
    }

    private fun requireSession(handle: AsrSessionHandle): Session =
        sessions[handle] ?: throw IllegalArgumentException(
            "FakeStreamingAsrProvider: unknown ASR session handle"
        )

    /**
     * Decodes the fixture transport: each 16-bit sample carries one character in its HIGH
     * byte (low byte zero), so ASCII text reads as real speech-level amplitude through the
     * energy VAD. Trailing zero samples (pads) are stripped.
     */
    private fun decodeText(bytes: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val hi = bytes[i + 1].toInt() and 0xFF
            if (hi == 0) break
            sb.append(hi.toChar())
            i += 2
        }
        return sb.toString()
    }

    companion object {
        /** Deterministic high-confidence default; tests override per text to exercise §30. */
        const val DEFAULT_CONFIDENCE: Float = 1.0f
    }
}
