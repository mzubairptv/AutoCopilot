package com.aurocopilot.voice

import kotlinx.coroutines.flow.Flow

/**
 * Voice provider ports — the pinned ones come from contract spec §12 "Provider Contracts"
 * (Phase 0.2 Part 24 / ADR-006), transcribed verbatim into the module that consumes them
 * (`:voice`), exactly as `LocalModelProvider` lives in `:agent`. The capture and VAD seams
 * are NOT pinned by the spec (Phase 0.3 §2.1 lists them as L2 dependencies without shapes),
 * so they are declared here as narrow L2-internal ports.
 *
 * Engine discipline (mirrors `:agent`'s OnDeviceSlmProvider): these ports are the seams a
 * sherpa-onnx-class engine (or MMS Urdu checkpoints, licensing caveat per the feasibility
 * report §17) binds to. Sprint 6 ships deterministic fixtures only — model selection happens
 * on the Phase 0.6 / Sprint 9 benchmark track (roadmap §30.7), never as an unmeasured
 * dependency choice in this module.
 */

/** Contract spec §12 — pinned verbatim. */
interface StreamingAsrProvider {
    fun startSession(): AsrSessionHandle
    fun pushAudio(handle: AsrSessionHandle, chunk: AudioChunk)
    fun transcriptions(handle: AsrSessionHandle): Flow<Transcription>
    fun endSession(handle: AsrSessionHandle)
}

/** Contract spec §12 — pinned verbatim (cancel must resolve scoped per §22.1, driven in Sprint 7). */
interface TtsProvider {
    fun synthesize(input: SpeechOutput): Flow<AudioChunk>
    fun cancel(turnId: java.util.UUID)
}

/**
 * L2-internal capture seam (Phase 0.3 §2.1 "audio capture"; roadmap §29: MVP is
 * hardware-free). A provider yields raw PCM chunk buffers; the deterministic fixture
 * supplies fixture payloads. Hardware capture binding needs an AAOS app context that does
 * not exist yet and lands with the app/UI phase, not here.
 */
fun interface AudioCaptureProvider {
    /** Captures one push-to-talk interaction's raw audio (already trimmed to speech). */
    fun capture(): List<AudioChunk>
}

/**
 * L2 speaker sink (Phase 0.3 §2.1 output path / Part 14 "Speaker"): where synthesized
 * audio actually plays. Deterministic fixtures collect; the real AAOS audio output binding
 * lands with the app/UI phase (playback must be streamable so §22 barge-in can cancel it
 * mid-flight — that is why the session streams through this seam instead of returning
 * pre-collected chunks).
 */
fun interface Speaker {
    suspend fun play(chunk: AudioChunk)
}

/**
 * Rung 26 (ADR-042 D5): the barge-in cut for a sink that may be mid-write on a device.
 * A coroutine cancel cannot interrupt a BLOCKING platform write (AudioTrack.write does not
 * observe coroutines), which is why rung 25 made the real speaker's `stop()` public — but
 * the session cannot call it through the [Speaker] port, and a fan-out must cut EVERY
 * sink. [cancelActive] is that cut, default no-op so every existing Speaker keeps
 * compiling and behaving identically; the real speaker overrides it.
 */
interface CancellableSpeaker : Speaker {
    /** Stops any in-flight playback immediately. Safe to call when nothing is playing. */
    fun cancelActive()
}

/**
 * L2 wake-word seam (Phase 0.3 §2.1 "optional wake-word provider"; §23 strategy). A
 * deterministic fixture stands in for the engine; no model is locked (Phase 0.6 /
 * Sprint 9 benchmark track), and §23's hybrid posture keeps the seam OPTIONAL and
 * config-gated OFF by default — push-to-talk is the guaranteed baseline.
 */
fun interface WakeWordDetector {
    /** True when [audio] begins with the configured wake phrase. */
    fun isWakePhrase(audio: List<AudioChunk>): Boolean
}

/** L2-internal VAD seam (Phase 0.3 §2.1 "VAD provider"). */
interface VoiceActivityDetector {
    /**
     * Splits captured audio into one or more speech utterances, discarding leading/trailing
     * silence. A deterministic segmentation is all the voice-session state machine needs in
     * Sprint 6; model-grade VAD (noise-robust, cabin-adaptive) is a benchmarked provider
     * choice (Part 14: thresholds OPEN — REQUIRES BENCHMARK).
     */
    fun splitSpeech(audio: List<AudioChunk>): List<SpeechSegment>
}

/** One VAD-delimited utterance (contiguous speech chunks). */
data class SpeechSegment(val chunks: List<AudioChunk>)
