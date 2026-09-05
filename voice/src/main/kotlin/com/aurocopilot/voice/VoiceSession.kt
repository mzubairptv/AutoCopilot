package com.aurocopilot.voice

import com.aurocopilot.agent.conversation.VoiceTurnOutcome
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import java.util.UUID
import kotlinx.coroutines.flow.toList

/**
 * L2 Voice Session orchestrator (Phase 0.3 §2.1 owner: L2 Interaction; Phase 0.2 Part 14).
 * Owns the speech-session lifecycle for ONE voice interaction: capture buffer → VAD →
 * push-to-talk gating → streaming ASR → language ID → L3 turn (via the `:agent`
 * [VoiceTurnProcessor] seam, Part 27) → TTS → done.
 *
 * State machine (Phase 0.3 §22 subset — the Sprint 6 slice):
 *
 * ```text
 * IDLE → LISTENING → PROCESSING → SPEAKING → IDLE
 *   LISTENING → IDLE            (no speech — §30 recovery: remain listening briefly, then idle)
 * ```
 *
 * Deliberately absent in Sprint 6 (roadmap §25): the INTERRUPTING edge and everything that
 * drives it (VAD-during-SPEAKING → cancel TTS → new ASR session = barge-in). Until then the
 * state enum cannot even express SPEAKING → LISTENING, so barge-in is structurally
 * unrepresentable rather than merely unexercised.
 *
 * Boundaries (Phase 0.3 §2.1): the voice layer NEVER touches vehicle tools — its only
 * downstream is the L3 turn API. Partial transcripts never reach L3 (Part 14: only the final
 * goes to the SLM); they surface through [partialListener] for L1 "I can hear you" UI only.
 *
 * §30 recovery implemented here: no-speech → idle; TTS failure → text fallback (the reply
 * text is returned in the result so an L1 surface can display it — the voice loop never
 * fabricates audio). Low-ASR-confidence and SLM-failure phrasing is owned by the L3
 * responder through the [VoiceTurnProcessor] (single phraser; the voice layer stays dumb
 * transport).
 *
 * @param vad VAD seam (deterministic in Sprint 6)
 * @param asr spec §12 StreamingAsrProvider
 * @param tts spec §12 TtsProvider
 * @param languageIdentifier L2 LangID on ASR text (Phase 0.2 Part 14)
 * @param processor the L3 turn API this voice session drives (ADR-020 D1/D2 seam)
 */
class VoiceSession(
    private val vad: VoiceActivityDetector,
    private val asr: StreamingAsrProvider,
    private val tts: TtsProvider,
    private val languageIdentifier: LanguageIdentifier,
    private val processor: VoiceTurnProcessor,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) {

    /** L1 partial-transcript surface (never sent to L3 — Part 14). */
    var partialListener: ((String) -> Unit)? = null

    private val conversationSessionId: UUID by lazy { processor.openSession() }

    private var state: VoiceSessionState = VoiceSessionState.IDLE

    /** Current lifecycle state (Phase 0.3 §22 subset). */
    val currentState: VoiceSessionState get() = state

    /**
     * Runs one push-to-talk interaction over the captured [audio] buffer and returns the
     * result (transcript, reply, synthesized speech) or a no-speech outcome. Fail-closed:
     * an empty/no-speech buffer is a first-class outcome, never a fabricated transcript.
     *
     * If VAD splits [audio] into several utterances only the FIRST is processed — barge-in /
     * multi-utterance handling is Sprint 7 (roadmap §25); the remaining audio is dropped and
     * that is documented behavior, not silent loss within a supported interaction.
     */
    suspend fun interaction(audio: List<AudioChunk>): VoiceSessionResult {
        require(state == VoiceSessionState.IDLE) { "interaction: session is $state, expected IDLE" }
        transitionTo(VoiceSessionState.LISTENING)
        try {
            val segments = vad.splitSpeech(audio)
            val utterance = segments.firstOrNull()
                ?: return finish(VoiceSessionResult.noSpeech())

            // LISTENING → ASR: push the utterance, end the session, drain the transcript.
            val handle = asr.startSession()
            utterance.chunks.forEach { asr.pushAudio(handle, it) }
            asr.endSession(handle)
            val events = asr.transcriptions(handle).toList()
            val final = events.lastOrNull()
                ?: return finish(VoiceSessionResult.noSpeech())
            events.dropLast(1).forEach { partial -> partialListener?.invoke(partial.text) }

            // Part 14 ordering: LangID runs on the ASR text before anything reaches L3.
            val identifiedLanguage = languageIdentifier.identify(final.text)
            val transcription = final.copy(language = identifiedLanguage)

            transitionTo(VoiceSessionState.PROCESSING)
            val outcome = processor.process(
                sessionId = conversationSessionId,
                text = transcription.text,
                confidence = transcription.confidence,
                language = transcription.language,
            )
            return finish(speak(outcome, transcription))
        } catch (e: VoiceSessionException) {
            throw e
        } catch (e: Exception) {
            // L2 boundary failure isolation: anything unexpected must not crash the caller
            // into a fabricated success — rethrow wrapped (fail-closed, no silent success).
            throw VoiceSessionException("voice session failed: ${e.message}", e)
        }
    }

    /** SPEAKING leg: form the §11 SpeechOutput and synthesize; TTS failure → text fallback. */
    private suspend fun speak(outcome: VoiceTurnOutcome, transcription: Transcription): VoiceSessionResult {
        transitionTo(VoiceSessionState.SPEAKING)
        val response: TurnResponse = outcome.response
        // ADR-020 D1: the reply's turn is the conversation turn that produced it; the
        // repeat-request micro-reply (no turn opened) carries a transient L2 session id.
        val turnId = outcome.turnId ?: idGenerator()
        val speech = SpeechOutput(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = turnId,
            text = response.text,
            targetLanguage = response.language,
        )
        return try {
            val chunks = tts.synthesize(speech).toList()
            VoiceSessionResult(
                transcript = transcription,
                response = response,
                speechOutput = speech,
                synthesizedChunks = chunks,
                ttsFailed = false,
            )
        } catch (e: Exception) {
            // §30 "TTS failure → display response": reply text is returned for an L1 text
            // surface; no audio is fabricated.
            VoiceSessionResult(
                transcript = transcription,
                response = response,
                speechOutput = speech,
                synthesizedChunks = emptyList(),
                ttsFailed = true,
            )
        }
    }

    private fun finish(result: VoiceSessionResult): VoiceSessionResult {
        transitionTo(VoiceSessionState.IDLE)
        return result
    }

    private fun transitionTo(target: VoiceSessionState) {
        require(target in LEGAL_TRANSITIONS.getValue(state)) {
            "illegal voice-session transition $state -> $target (Phase 0.3 §22 subset; " +
                "barge-in edges arrive in Sprint 7)"
        }
        state = target
    }

    /** Test/observability seam: returns the conversation session this voice session drives. */
    fun conversationSessionId(): UUID = conversationSessionId

    companion object {
        /** Phase 0.3 §22 subset, Sprint 6 (no INTERRUPTING edge — that is roadmap §25). */
        private val LEGAL_TRANSITIONS: Map<VoiceSessionState, Set<VoiceSessionState>> = mapOf(
            VoiceSessionState.IDLE to setOf(VoiceSessionState.LISTENING),
            VoiceSessionState.LISTENING to setOf(VoiceSessionState.PROCESSING, VoiceSessionState.IDLE),
            VoiceSessionState.PROCESSING to setOf(VoiceSessionState.SPEAKING),
            VoiceSessionState.SPEAKING to setOf(VoiceSessionState.IDLE),
        )
    }
}

/** Phase 0.3 §22 voice-session states — Sprint 6 subset (INTERRUPTING is Sprint 7). */
enum class VoiceSessionState {
    IDLE,
    LISTENING,
    PROCESSING,
    SPEAKING,
}

/**
 * Outcome of one [VoiceSession.interaction]. [transcript] is null for the no-speech path;
 * [response]/[speechOutput] are null then too. [ttsFailed] means §30's text-fallback fired:
 * the reply text is still available for an L1 display surface.
 */
data class VoiceSessionResult(
    val transcript: Transcription?,
    val response: TurnResponse?,
    val speechOutput: SpeechOutput?,
    val synthesizedChunks: List<AudioChunk>,
    val ttsFailed: Boolean,
) {
    val spoke: Boolean get() = speechOutput != null && !ttsFailed

    companion object {
        fun noSpeech(): VoiceSessionResult = VoiceSessionResult(
            transcript = null,
            response = null,
            speechOutput = null,
            synthesizedChunks = emptyList(),
            ttsFailed = false,
        )
    }
}

/** Fail-closed wrapper for L2 boundary failures (never a fabricated success). */
class VoiceSessionException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
