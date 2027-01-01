package com.aurocopilot.voice

import com.aurocopilot.agent.conversation.VoiceTurnOutcome
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch

/**
 * L2 Voice Session orchestrator (Phase 0.3 §2.1 owner: L2; Part 14). Sprint 7 (roadmap §25)
 * extends the Sprint 6 core into the full §22 speech lifecycle:
 *
 * ```text
 * IDLE → LISTENING → PROCESSING → SPEAKING → IDLE
 *          LISTENING → IDLE               (no speech — §30)
 *          SPEAKING → INTERRUPTING → LISTENING   (barge-in, §22)
 * ```
 *
 * Barge-in (roadmap §25 / §22): while the assistant is SPEAKING (audio streaming through
 * the injected [Speaker]), a new captured utterance is VAD-confirmed and then cancels the
 * active TTS (scoped per §22.1 by the speech's turnId — [FakeTtsProvider]/real providers
 * cancel by turn), emits the §13.4 `USER_INTERRUPT` → `TTS_CANCELLED` sequence, and starts
 * a fresh ASR session + fresh conversation turn. §22.2 is honored structurally: TTS
 * cancellation never touches any vehicle/command path (the Voice layer's only downstream is
 * the L3 turn API) — cancel is speech-scoped, full stop.
 *
 * Speech delivery is STREAMED through [Speaker] (not returned pre-collected) because a
 * barge-in must be able to cancel audio mid-flight. Playback runs on the injected
 * [playbackScope]; the session stays SPEAKING until the playback job completes naturally
 * (→ IDLE) or is interrupted. [interaction] therefore returns once speech STARTS; callers
 * wait on [awaitSpeechEnd] for the (spoken / tts-failed / interrupted) outcome.
 *
 * Wake word (§23 hybrid posture): OPTIONAL and config-gated OFF by default via
 * [wakeWordEnabled]; push-to-talk is the guaranteed baseline. No wake-word model is locked —
 * the detector is a fixture seam until the Phase 0.6 benchmark track chooses one.
 *
 * Audio focus (§31): each speech turn holds an [AudioFocusLease] acquired from the injected
 * [AudioFocusManager] before speaking and closed when the speech ends or is interrupted —
 * deterministic policy lives in [AudioFocusPolicy]; the AAOS platform binding is below L2
 * and arrives with the app phase.
 *
 * @param vad VAD seam
 * @param asr spec §12 StreamingAsrProvider
 * @param tts spec §12 TtsProvider
 * @param languageIdentifier L2 LangID on ASR text
 * @param processor the L3 turn API (ADR-020 D1/D2 seam)
 * @param speaker L2 playback sink (streamed — cancellable mid-speech)
 * @param playbackScope scope that runs speech playback jobs
 * @param wakeWordDetector optional wake seam (Sprint 7, §23)
 * @param wakeWordEnabled config gate — OFF by default (§23 hybrid: PTT baseline)
 * @param audioFocusManager focus-lease source (§31); default passthrough until the platform binding
 */
class VoiceSession(
    private val vad: VoiceActivityDetector,
    private val asr: StreamingAsrProvider,
    private val tts: TtsProvider,
    private val languageIdentifier: LanguageIdentifier,
    private val processor: VoiceTurnProcessor,
    private val speaker: Speaker,
    private val playbackScope: CoroutineScope,
    private val wakeWordDetector: WakeWordDetector? = null,
    private val wakeWordEnabled: Boolean = false,
    private val audioFocusManager: AudioFocusManager = PassthroughAudioFocusManager,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
    /**
     * Rung 25 (ADR-041): the capture seam — and the reason [pushToTalk] can exist at all.
     *
     * Optional and LAST so every existing construction site (the composition root and three
     * tests) keeps compiling positionally. That placement is the rung-23 lesson about adding a
     * parameter to a pinned constructor: an insertion ahead of existing ones silently renumbers
     * every positional caller, and the compiler only catches the ones it can see.
     *
     * Null means the caller supplies audio itself, which is the deterministic rungs' posture.
     * Non-null means the session captures through the port — the consumer
     * [AudioCaptureProvider] was declared in Sprint 6 without one.
     */
    private val captureProvider: AudioCaptureProvider? = null,
) {

    /** L1 partial-transcript surface (never reaches L3 — Part 14). */
    var partialListener: ((String) -> Unit)? = null

    /** §13.4/§11 barge-in event surface (also returned inline in [InteractionResult.BargeIn]). */
    var bargeInEventListener: ((BargeInEvent) -> Unit)? = null

    /**
     * P14 (ADR-061): the most recent STATED ASR-engine failure, or null when the last turn
     * had none. A dead engine is not "the driver said nothing", and the difference has to
     * exist somewhere observable — this is that somewhere. It carries the exception CLASS
     * name only (§22: no driver content reaches a surface), it is cleared by the next turn
     * that reaches ASR, and it is deliberately NOT an [InteractionResult] variant: adding
     * one would move a `:voice` shape across the `:ui` presentation seam for a case the
     * shell does not yet render, which is a boundary change this rung does not need.
     *
     * The turn still ends as [InteractionResult.NoSpeech] and the session still returns to
     * IDLE, so a dead engine leaves a usable session rather than a wedged LISTENING state.
     */
    var lastAsrFailure: String? = null
        private set

    private val conversationSessionId: UUID by lazy { processor.openSession() }

    private var state: VoiceSessionState = VoiceSessionState.IDLE

    /** Current lifecycle state (Phase 0.3 §22). */
    val currentState: VoiceSessionState get() = state

    /**
     * P8 (ADR-057): the §13.2 pending state the LAST voice turn raised, and the register the
     * turn that asked replied in — read by the push-to-talk seam so a spoken command that
     * needs confirmation is ANSWERABLE through the one §13.2 authority (the shell submits
     * the WORD through `processConfirmation`; the token never enters presentation state).
     * Both are null after a turn that raised none — and the registry's consume-once rule is
     * what actually retires a consumed token, not these mirrors.
     */
    var lastPendingConfirmation: com.aurocopilot.agent.conversation.PendingConfirmation? = null
        private set
    var lastPendingLanguage: com.aurocopilot.domain.Language? = null
        private set

    /**
     * ADR-075 limit closed: the `Concept › Section` titles the LAST spoken answer was grounded
     * in — display-only, read by the push-to-talk seam exactly like [lastPendingConfirmation], so
     * a spoken knowledge answer is cited on screen. Empty after a turn that cited nothing.
     */
    var lastKnowledgeSources: List<String> = emptyList()
        private set

    /**
     * ADR-166: the LAST turn this session ran, so the push-to-talk seam can show a spoken command's verification the way
     * a typed one is shown. Display only, and a mirror: every spoken turn replaces it, one that ran no command included.
     */
    var lastTurnOutcome: VoiceTurnOutcome? = null
        private set

    // Active speech bookkeeping (only one speech at a time — the §22 model).
    private var activePlayback: Job? = null
    private var activeSpeech: SpeechOutput? = null
    private var activeTranscript: Transcription? = null
    private var activeReply: TurnResponse? = null
    private var activeTurnId: UUID? = null
    private var lastEnd: SpeechEnd? = null

    /**
     * One interaction. From IDLE this runs capture → VAD → ASR → LangID → L3 → speech start
     * (PTT or, if [trigger] is WAKE_WORD and the gate is on, wake-confirmed). From SPEAKING
     * this is a barge-in (§22): the new utterance interrupts the active speech. From any
     * other state it is an error (LISTENING/PROCESSING/INTERRUPTING are internal).
     */
    suspend fun interaction(
        audio: List<AudioChunk>,
        trigger: InteractionTrigger = InteractionTrigger.PUSH_TO_TALK,
    ): InteractionResult {
        // ADR-088: the failure slot describes THIS interaction only. It used to be cleared just
        // before the ASR call, so a press the VAD found silent kept the previous press's engine
        // failure — a stale message presented as a current one.
        lastAsrFailure = null
        return when (state) {
            VoiceSessionState.IDLE -> startTurn(audio, trigger)
            VoiceSessionState.SPEAKING -> bargeIn(audio)
            else -> throw VoiceSessionException(
                "interaction: session is $state — only IDLE (new turn) and SPEAKING (barge-in) accept audio",
            )
        }
    }

    /**
     * One push-to-talk interaction that CAPTURES its own audio (rung 25, ADR-041).
     *
     * The only difference from [interaction] is where the audio comes from. [interaction] takes
     * it as a parameter, which is what the deterministic rungs do — a fixture hands in payloads.
     * This method asks [captureProvider] instead, and that is the only production path that
     * exists for the port: it was declared in Sprint 6, documented, and called by NOTHING, so a
     * correct implementation could never reach a running turn. That is the same defect rung 23
     * found in `Reranker`, and it takes the same remedy — give the port a consumer.
     *
     * Everything after the capture is [interaction] unchanged, so the state machine, the §13.2
     * confirmation path, verification and the response wording are identical whether the driver
     * typed, spoke into a fixture, or spoke into a microphone. That identity is the point: a
     * separate push-to-talk pipeline would be a second implementation of a turn, and the two
     * would drift.
     *
     * `suspend`, but the capture it calls is BLOCKING — the dispatcher is the caller's choice and
     * belongs to the composition root, not to this class (ADR-041 D2).
     *
     * @throws VoiceSessionException when no [captureProvider] is bound. An unconfigured
     *   push-to-talk must fail rather than silently dispatch an empty turn as if the driver had
     *   said nothing.
     */
    suspend fun pushToTalk(trigger: InteractionTrigger = InteractionTrigger.PUSH_TO_TALK): InteractionResult {
        val provider = captureProvider ?: throw VoiceSessionException(
            "pushToTalk: no capture provider is bound — pass audio to interaction() instead, or bind one " +
                "at the composition root (ADR-041)",
        )
        return interaction(audio = provider.capture(), trigger = trigger)
    }

    /**
     * P8 (ADR-057): the §13.2 answer path for a pending raised by a SPOKEN turn. The caller
     * submits the ANSWER WORD only; the REAL pending — token, target value, correlation id —
     * stays here, where the registry put it, and the answer drives the delegate's
     * `processConfirmation` against it. Fail-closed: no pending is held → the answer is
     * refused (a yes submitted with nothing pending must never execute anything).
     *
     * The reply is returned (not spoken): the shell renders it as a conversation turn, which
     * keeps the confirmation's reply in the SAME surface as every other turn.
     */
    suspend fun answerPendingConfirmation(
        answer: String,
        language: com.aurocopilot.domain.Language? = lastPendingLanguage,
    ): VoiceTurnOutcome {
        val awaiting = lastPendingConfirmation ?: throw VoiceSessionException(
            "answerPendingConfirmation: no pending confirmation is held — an answer without a " +
                "pending is refused, never executed (fail closed)",
        )
        val outcome = processor.processConfirmation(
            sessionId = conversationSessionId,
            text = answer,
            // The answer is a BUTTON press, not a misheard utterance: confidence 1.0 is the
            // honest value — the ASR-confidence gate exists to filter misrecognized SPEECH,
            // and this text never passed through ASR (same reasoning as the text path).
            confidence = 1.0f,
            pending = awaiting,
            language = language,
        )
        // The registry's consume-once rule has retired the token (CONFIRM/DENY) or the turn
        // went down the full-pipeline path (NOT_A_CONFIRMATION) — either way the mirror is
        // refreshed from the outcome, exactly as `speak` does for a spoken turn.
        lastPendingConfirmation = outcome.pendingConfirmation
        lastPendingLanguage = if (outcome.pendingConfirmation != null) outcome.response.language else null
        return outcome
    }

    /**
     * Waits until the current speech has ended (naturally, via failure, or via barge-in)
     * and returns how it ended. Idempotent: returns the last end once the session is back
     * to IDLE.
     */
    suspend fun awaitSpeechEnd(): SpeechEnd {
        activePlayback?.join()
        return lastEnd ?: SpeechEnd(
            speech = activeSpeech ?: error("awaitSpeechEnd: no speech has been produced"),
            ttsFailed = false,
            interrupted = false,
        )
    }

    /**
     * ADR-114 (V6): the driver pressed Stop while the car is speaking. The reply is cut through the
     * SAME path a spoken barge-in takes — SPEAKING → INTERRUPTING, USER_INTERRUPT, the sink cut and
     * the scoped TTS cancel + join ([cancelActivePlayback]), TTS_CANCELLED — and the session returns
     * to IDLE without opening a new turn: a button press is not an utterance. Returns how the reply
     * ended (interrupted), or null when nothing was speaking (Stop is then a no-op here).
     */
    suspend fun stopSpeaking(): SpeechEnd? {
        if (state != VoiceSessionState.SPEAKING) return null
        val interrupted = activeSpeech ?: return null
        // Guardian (ADR-114 follow-up): the reply can end naturally between the check above and this
        // transition (finishPlayback moves SPEAKING → IDLE on the playback coroutine). Then there is
        // nothing left to stop: a stated no-op, never an exception out of a button press.
        try {
            transitionTo(VoiceSessionState.INTERRUPTING)
        } catch (_: IllegalArgumentException) {
            return null
        }
        emitBarge(BargeInType.USER_INTERRUPT, interrupted.turnId)
        val end = cancelActivePlayback()
        emitBarge(BargeInType.TTS_CANCELLED, interrupted.turnId)
        transitionTo(VoiceSessionState.IDLE)
        return end
    }

    /** Test/observability seam: the conversation session this voice session drives. */
    fun conversationSessionId(): UUID = conversationSessionId

    // ------------------------------------------------------------- IDLE path

    private suspend fun startTurn(audio: List<AudioChunk>, trigger: InteractionTrigger): InteractionResult {
        require(state == VoiceSessionState.IDLE)
        if (trigger == InteractionTrigger.WAKE_WORD) {
            if (!wakeWordEnabled || wakeWordDetector == null) return InteractionResult.WakeWordDisabled
            if (!wakeWordDetector.isWakePhrase(audio)) return InteractionResult.NoSpeech
            // Wake confirmed — the audio continues as the utterance (real ASR engines
            // commonly transcribe the wake phrase with the command; fixtures model that).
        }

        transitionTo(VoiceSessionState.LISTENING)
        val segment = vad.splitSpeech(audio).firstOrNull()
            ?: return finishWith(InteractionResult.NoSpeech)
        val processed = runAsrTurn(segment)
            ?: return finishWith(InteractionResult.NoSpeech)
        return speak(processed.first, processed.second)
    }

    // -------------------------------------------------------- barge-in path

    private suspend fun bargeIn(audio: List<AudioChunk>): InteractionResult {
        require(state == VoiceSessionState.SPEAKING)
        val interrupted = activeSpeech ?: error("barge-in while SPEAKING with no active speech")

        // §22: cancel only AFTER VAD confirms new user speech (silence = no interruption).
        if (vad.splitSpeech(audio).isEmpty()) {
            return InteractionResult.Speaking(
                transcript = activeTranscript!!,
                reply = activeReply!!,
                speech = interrupted,
                turnId = activeTurnId,
            )
        }

        transitionTo(VoiceSessionState.INTERRUPTING)
        val events = ArrayList<BargeInEvent>()
        events.add(emitBarge(BargeInType.USER_INTERRUPT, interrupted.turnId))
        // §22.1 scoped cancel + join: the old speech must be fully stopped (release/restore
        // media focus) before the new turn starts, so its completion can never contaminate it.
        // The interrupted speech's end is captured HERE — at the join — because the single
        // lastEnd slot would otherwise be overwritten by the interrupting turn's own speech
        // (rung 26, ADR-042 D5: the barge-in caller must be able to observe that the
        // interrupted reply recorded interruption, not the new turn's natural end).
        val interruptedEnd = cancelActivePlayback()
        events.add(emitBarge(BargeInType.TTS_CANCELLED, interrupted.turnId))

        // §13.4 NEW_ASR_SESSION: same buffer becomes the interrupting utterance's turn.
        transitionTo(VoiceSessionState.LISTENING)
        val segment = vad.splitSpeech(audio).firstOrNull()
        val next = if (segment == null) {
            finishWith(InteractionResult.NoSpeech)
        } else {
            val processed = runAsrTurn(segment)
            if (processed == null) {
                finishWith(InteractionResult.NoSpeech)
            } else {
                speak(processed.first, processed.second)
            }
        }
        return InteractionResult.BargeIn(
            interrupted = interrupted,
            events = events,
            next = next,
            interruptedEnd = interruptedEnd,
        )
    }

    // ---------------------------------------------------------- shared steps

    /** ASR + LangID + L3 turn for one VAD segment; null when nothing intelligible was captured. */
    private suspend fun runAsrTurn(segment: SpeechSegment): Pair<Transcription, VoiceTurnOutcome>? {
        val handle = asr.startSession()
        segment.chunks.forEach { asr.pushAudio(handle, it) }
        // P14 (ADR-061): a real engine that cannot be reached fails CLOSED here. The failure
        // is STATED on the session and the turn ends as no-speech — never as a fixture
        // fallback (which would fabricate a transcript) and never as a thrown exception out
        // of `interaction()` (which would leave the state machine in LISTENING and wedge the
        // session). The next turn clears the slot.
        lastAsrFailure = null
        try {
            asr.endSession(handle)
        } catch (failure: AsrProviderException) {
            lastAsrFailure = failure.javaClass.simpleName
            return null
        }
        val events = asr.transcriptions(handle).toList()
        val final = events.lastOrNull() ?: return null
        events.dropLast(1).forEach { partial -> partialListener?.invoke(partial.text) }

        val identified = languageIdentifier.identify(final.text)
        val transcription = final.copy(language = identified)

        transitionTo(VoiceSessionState.PROCESSING)
        // ADR-105: with a confirmation pending, the next SPOKEN utterance is its answer — the
        // ADR-027 D3 spoken path, until now reachable only from the Yes/No buttons. The processor
        // applies the ASR-confidence gate first (a misheard "yes" never confirms), the closed-set
        // classification decides yes / no, and anything else re-drives the full chain as a new
        // request (NOT_A_CONFIRMATION). The real token never leaves this session.
        val awaiting = lastPendingConfirmation
        val outcome = if (awaiting != null) {
            processor.processConfirmation(
                sessionId = conversationSessionId,
                text = transcription.text,
                confidence = transcription.confidence,
                pending = awaiting,
                language = transcription.language,
            )
        } else {
            processor.process(
                sessionId = conversationSessionId,
                text = transcription.text,
                confidence = transcription.confidence,
                language = transcription.language,
                calibratedWriteGate = transcription.calibratedWriteGate,
            )
        }
        return transcription to outcome
    }

    private fun speak(transcription: Transcription, outcome: VoiceTurnOutcome): InteractionResult {
        val turnId = outcome.turnId ?: idGenerator()
        val speech = SpeechOutput(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = turnId,
            text = outcome.response.text,
            targetLanguage = outcome.response.language,
        )
        activeTranscript = transcription
        activeReply = outcome.response
        activeTurnId = outcome.turnId
        // P8 (ADR-057): the §13.2 pending state a voice turn raised — exposed for the shell's
        // Yes/No controls through the `:ui` seam (the token itself NEVER crosses; the L1
        // surface can only ask, exactly as the text path's display-only prompt guarantees).
        // A turn that resolved its own pending (answered, expired, not-a-confirmation) clears
        // it; the token's consume-once registry stays the one authority.
        lastPendingConfirmation = outcome.pendingConfirmation
        lastPendingLanguage = if (outcome.pendingConfirmation != null) outcome.response.language else null
        lastKnowledgeSources = outcome.knowledge?.takeIf { it.grounded }?.sources.orEmpty().map { it.title }
        lastTurnOutcome = outcome
        startPlayback(speech)
        return InteractionResult.Speaking(
            transcript = transcription,
            reply = outcome.response,
            speech = speech,
            turnId = outcome.turnId,
        )
    }

    /** Streams [speech] to the speaker on [playbackScope]; SPEAKING until it ends or is cancelled. */
    private fun startPlayback(speech: SpeechOutput) {
        transitionTo(VoiceSessionState.SPEAKING)
        activeSpeech = speech
        val lease = audioFocusManager.acquireForAssistantSpeech()
        var ttsFailed = false
        // ATOMIC: a reply cut before this coroutine was scheduled still runs its `finally`. With the default start it never
        // ran at all, so the media stayed ducked and the interruption was not recorded (CI run 52363481971).
        @OptIn(DelicateCoroutinesApi::class)
        val job = playbackScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                coroutineContext.ensureActive() // already cut: play nothing
                tts.synthesize(speech).collect { chunk -> speaker.play(chunk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // §30 "TTS failure → display response": the reply text stays available on the
                // result/SpeechEnd for an L1 text surface; no audio is fabricated.
                ttsFailed = true
            } finally {
                lease.close() // §31: restore prior media state, always
                finishPlayback(speech, ttsFailed, interrupted = coroutineContext[Job]?.isCancelled ?: false)
            }
        }
        activePlayback = job
    }

    private fun finishPlayback(speech: SpeechOutput, ttsFailed: Boolean, interrupted: Boolean) {
        if (state == VoiceSessionState.SPEAKING) transitionTo(VoiceSessionState.IDLE)
        // If the session is INTERRUPTING the barge-in path owns the state from here.
        lastEnd = SpeechEnd(speech = speech, ttsFailed = ttsFailed, interrupted = interrupted)
    }

    private suspend fun cancelActivePlayback(): SpeechEnd? {
        val job = activePlayback
        var cut = false
        if (job != null && job.isActive) {
            // Rung 26 (ADR-042 D5): cut the SINK first. A blocking platform write (AudioTrack)
            // does not observe coroutine cancellation, so `cancelAndJoin` alone can wait out an
            // in-flight chunk — the driver hears the interrupted reply keep sounding while the
            // state machine believes it stopped. The device cut is best-effort (the fixture
            // sink has nothing to cut); the coroutine cancel below remains the correctness
            // guarantee, and the engine's own cancel (§22.1, turn-scoped) stops synthesis.
            (speaker as? CancellableSpeaker)?.cancelActive()
            cut = true
            tts.cancel(activeSpeech?.turnId ?: return null)
            job.cancelAndJoin()
        }
        activePlayback = null
        // The join above guarantees the cancelled job's `finishPlayback` has run, so lastEnd
        // IS this speech's end at this exact point — before the interrupting turn's own
        // speech can overwrite the slot.
        val end = lastEnd
        if (cut && end != null && !end.interrupted) {
            // Coroutine cancellation is best-effort TIMING: a drained collect can complete
            // naturally in the window between the device cut and the cancel landing, and the
            // job's own `interrupted` flag would then read false. The DRIVER-facing truth is
            // the cut: once this session has cut the device, this speech ended because the
            // driver interrupted it, whatever the race did to the coroutine's view.
            lastEnd = end.copy(interrupted = true)
        }
        return lastEnd
    }

    private fun emitBarge(type: BargeInType, turnId: UUID): BargeInEvent {
        val event = BargeInEvent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = turnId,
            type = type,
            timestamp = clock(),
        )
        bargeInEventListener?.invoke(event)
        return event
    }

    private fun finishWith(result: InteractionResult): InteractionResult {
        transitionTo(VoiceSessionState.IDLE)
        return result
    }

    private fun transitionTo(target: VoiceSessionState) {
        require(target in LEGAL_TRANSITIONS.getValue(state)) {
            "illegal voice-session transition $state -> $target (Phase 0.3 §22)"
        }
        state = target
    }

    companion object {
        /** Full §22 machine (Sprint 7): SPEAKING exits to IDLE or INTERRUPTING; INTERRUPTING to LISTENING. */
        private val LEGAL_TRANSITIONS: Map<VoiceSessionState, Set<VoiceSessionState>> = mapOf(
            VoiceSessionState.IDLE to setOf(VoiceSessionState.LISTENING),
            VoiceSessionState.LISTENING to setOf(VoiceSessionState.PROCESSING, VoiceSessionState.IDLE),
            VoiceSessionState.PROCESSING to setOf(VoiceSessionState.SPEAKING),
            VoiceSessionState.SPEAKING to setOf(VoiceSessionState.INTERRUPTING, VoiceSessionState.IDLE),
            VoiceSessionState.INTERRUPTING to setOf(VoiceSessionState.LISTENING, VoiceSessionState.IDLE),
        )
    }
}

/** How an interaction was triggered (§23 hybrid: PTT baseline + optional config-gated wake). */
enum class InteractionTrigger {
    PUSH_TO_TALK,
    WAKE_WORD,
}

/** Phase 0.3 §22 voice-session states (full machine from Sprint 7). */
enum class VoiceSessionState {
    IDLE,
    LISTENING,
    PROCESSING,
    SPEAKING,
    INTERRUPTING,
}

/** Outcome of one [VoiceSession.interaction]. */
sealed interface InteractionResult {

    /** VAD found no speech — nothing was understood, nothing was spoken. */
    data object NoSpeech : InteractionResult

    /** Wake word requested but the §23 gate is off (PTT is the baseline) or no detector is bound. */
    data object WakeWordDisabled : InteractionResult

    /**
     * A reply is SPEAKING (audio streaming to the speaker). The session stays SPEAKING
     * until [VoiceSession.awaitSpeechEnd] resolves it; a further [VoiceSession.interaction]
     * now means barge-in.
     */
    data class Speaking(
        val transcript: Transcription,
        val reply: TurnResponse,
        val speech: SpeechOutput,
        val turnId: UUID?,
    ) : InteractionResult

    /**
     * A barge-in interrupted the active speech (§22/§13.4). [events] carries the emitted
     * `USER_INTERRUPT` → `TTS_CANCELLED` sequence; [next] is the outcome of the interrupting
     * utterance (Speaking / NoSpeech). The interrupted speech can never contaminate [next]'s turn.
     *
     * Rung 26 (ADR-042 D5): [interruptedEnd] is how the INTERRUPTED speech ended, captured at
     * the cancel-join — the additive field exists because the session's single `lastEnd` slot
     * is overwritten by [next]'s own speech, which would make the interruption unobservable
     * to the caller. Null only in the impossible case of no recorded end (fail-closed callers
     * treat that as "unknown", never as "not interrupted").
     */
    data class BargeIn(
        val interrupted: SpeechOutput,
        val events: List<BargeInEvent>,
        val next: InteractionResult?,
        val interruptedEnd: SpeechEnd? = null,
    ) : InteractionResult
}

/** How the most recent speech ended. [interrupted] means a barge-in cancelled it (§22). */
data class SpeechEnd(
    val speech: SpeechOutput,
    val ttsFailed: Boolean,
    val interrupted: Boolean,
)

/** Fail-closed wrapper for L2 boundary failures (never a fabricated success). */
class VoiceSessionException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
