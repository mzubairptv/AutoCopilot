package com.aurocopilot.voice

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * P14 (ADR-061): the real-engine `StreamingAsrProvider` — the deterministic fixture's twin,
 * bound over an [OnDeviceAsrInference] transport instead of the ASCII-per-sample fixture
 * channel. The provider is PORT-shaped (`:voice` owns it, as `:agent` owns
 * `OnDeviceSlmProvider`); the transport is bound in `:app`.
 *
 * ## What it does, precisely
 *
 * It buffers the session's pushed [AudioChunk]s and transcribes the WHOLE utterance at
 * [endSession]. That is a FINAL-transcript provider: it emits **no partials**, deliberately.
 * The fixture emits partials because its transport makes them free; a real engine that
 * reports only a final has none to give, and inventing them would put a fabricated hypothesis
 * on the L1 partial surface. A streaming ASR engine therefore needs a different seam than
 * this one — recorded in the ADR rather than concealed behind an absent method.
 *
 * ## Fail-closed, and what that means here
 *
 * A transport throw becomes an [AsrProviderException] carrying the exception CLASS name only
 * (§22: an engine's message could quote recognized speech, and recognized speech is driver
 * content). [VoiceSession] catches it, states the failure on the session, and ends the turn
 * as no-speech — the session returns to IDLE and stays usable. What it NEVER does is
 * substitute the fixture or emit an empty transcript: a broken engine must not present as a
 * driver who said nothing, and it must not silently fall back to a script that would.
 *
 * ## Confidence is NOT measured on this rung
 *
 * The HTTP protocol this transport speaks carries no calibrated confidence, so a finalized
 * transcription carries [DEFAULT_CONFIDENCE]. Consequence, stated rather than hidden: the
 * §30 ASR-confidence gate cannot filter misrecognitions on the real rung yet — that needs an
 * engine that reports a confidence, which is part of the benchmark track (ADR-058), not of
 * this wiring rung.
 */
class OnDeviceAsrProvider(
    private val inference: OnDeviceAsrInference,
    private val defaultLanguage: Language = Language.EN,
    private val defaultConfidence: Float = DEFAULT_CONFIDENCE,
) : StreamingAsrProvider {

    private class Session : AsrSessionHandle {
        val chunks = ArrayList<AudioChunk>()
        var finalized = false
        var final: Transcription? = null
    }

    private val sessions = HashMap<AsrSessionHandle, Session>()

    override fun startSession(): AsrSessionHandle {
        val session = Session()
        sessions[session] = session
        return session
    }

    override fun pushAudio(handle: AsrSessionHandle, chunk: AudioChunk) {
        val session = requireSession(handle)
        check(!session.finalized) { "OnDeviceAsrProvider: pushAudio after endSession" }
        session.chunks.add(chunk)
    }

    /**
     * Replays the session's final transcription. No partials exist to replay (see the class
     * KDoc): a collector that reads after [endSession] sees the single final event, which is
     * what makes [VoiceSession.runAsrTurn]'s `lastOrNull` pick it up unchanged.
     */
    override fun transcriptions(handle: AsrSessionHandle): Flow<Transcription> = flow {
        requireSession(handle).final?.let { emit(it) }
    }

    override fun endSession(handle: AsrSessionHandle) {
        val session = requireSession(handle)
        if (session.finalized) return
        session.finalized = true
        // Nothing captured is not an engine failure — it is the caller having captured
        // nothing, and it produces no transcription (the §30 no-speech path).
        if (session.chunks.isEmpty()) return
        val scored = try {
            inference.transcribeScored(session.chunks)
        } catch (failure: Exception) {
            throw AsrProviderException(
                "OnDeviceAsrProvider: the bound ASR engine failed " +
                    "(${failure.javaClass.simpleName}) — no transcription is produced and no " +
                    "fixture is substituted (fail closed)",
                failure,
            )
        }
        val text = scored.text.trim()
        // An engine that answers with blank text recognized nothing: no transcription, and no
        // fabricated one (§30 — never invent a success).
        if (text.isEmpty()) return
        session.final = Transcription(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            segmentId = UUID.randomUUID(),
            text = text,
            // ADR-112: the engine's own score when it gave one. When it gave none, the spec §11
            // Float still needs a number: [defaultConfidence] is a placeholder, NOT a measurement —
            // and no decision trusts it for a write (every spoken write confirms; ACR-S1 drafts
            // carrying "unknown" on the wire).
            confidence = scored.confidence ?: defaultConfidence,
            language = defaultLanguage,
        )
    }

    private fun requireSession(handle: AsrSessionHandle): Session =
        sessions[handle] ?: throw IllegalArgumentException(
            "OnDeviceAsrProvider: unknown ASR session handle",
        )

    companion object {
        /**
         * The confidence a finalized transcription carries when the engine reports none.
         * Deliberately the fixture's own default so the deterministic and real rungs differ in
         * ENGINE, not in the number that crosses the port — and named, so the ADR can point at
         * one constant when it records that this is not a measured confidence.
         */
        const val DEFAULT_CONFIDENCE: Float = 1.0f
    }
}

/**
 * An L2 ASR-boundary failure (P14, ADR-061) — an ASR engine that could not be reached, or
 * answered unusably. A sibling of [VoiceSessionException], not a subtype: `VoiceSessionException`
 * is the session's own fail-closed wrapper (a call the session itself refuses), while this is
 * raised by a PROVIDER and is caught by the session before it can escape a turn — converting a
 * dead engine into a stated failure plus a returned-to-IDLE session rather than an exception
 * out of `interaction()` that would leave the state machine wedged in LISTENING.
 *
 * The message carries the engine exception's CLASS name only: §22 forbids a driver-content
 * path into a surface, and a speech engine's own error text can quote what it heard.
 */
class AsrProviderException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
