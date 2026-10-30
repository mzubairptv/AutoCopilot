package com.aurocopilot.voice

/**
 * P14 (ADR-061): the ASR engine seam — one call, captured PCM in, final transcript text out.
 *
 * The exact mirror of `:agent`'s `OnDeviceLlmInference` for the input half, and for the same
 * reason that seam exists: the ONE point where engine-specific code is allowed to live. The
 * pure provider ([OnDeviceAsrProvider]) never names a transport; the real binding
 * ([com.aurocopilot.app.engine.LocalAsrServerInference]) lives in `:app`, the composition
 * root, exactly as `LlamaServerInference` does for the SLM (freeze principle 10).
 *
 * It takes the whole utterance rather than a stream: this first wiring is a FINAL-transcript
 * seam, so the provider emits one transcription and no partials. A streaming engine (partial
 * hypotheses as audio arrives) is a different seam than this one — adding partials here would
 * quietly change what the real provider means, and the deterministic fixture is the only
 * producer of partials today. The distinction is stated in [OnDeviceAsrProvider]'s KDoc
 * rather than left for a reader to infer from an absent method.
 *
 * Fail-closed: an implementation that cannot reach its engine THROWS. The provider maps any
 * throw onto [AsrProviderException] — never onto an empty transcript, because "the engine was
 * unreachable" and "the driver said nothing" must not be the same outcome (§30's honesty rule
 * applied to the input path).
 */
fun interface OnDeviceAsrInference {
    /** Transcribes one captured utterance. Throws when the engine cannot be reached or answers unusably. */
    fun transcribe(chunks: List<AudioChunk>): String

    /**
     * ADR-112: the transcript with the engine's OWN confidence for it, when the engine reports one
     * (null otherwise). The default is [transcribe] with no confidence — a binding that cannot
     * measure one never invents one.
     */
    fun transcribeScored(chunks: List<AudioChunk>): ScoredTranscript = ScoredTranscript(transcribe(chunks), null)
}

/** ADR-112: a transcript and the engine's confidence in it, in [0, 1], or null when it reported none. */
data class ScoredTranscript(val text: String, val confidence: Float?) {
    init {
        require(confidence == null || confidence in 0.0f..1.0f) { "ScoredTranscript.confidence must be in [0, 1], was: $confidence" }
    }
}
