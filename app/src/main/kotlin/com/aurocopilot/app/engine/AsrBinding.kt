package com.aurocopilot.app.engine

/**
 * P14 (ADR-061): the closed ASR-transport vocabulary the composition root's config seam takes —
 * the exact mirror of [SlmBinding]'s P7 precedent, applied to the voice input half.
 *
 * Why this exists at all: `StreamingAsrProvider` has been bound to
 * [com.aurocopilot.voice.fixture.FakeStreamingAsrProvider] in production since Sprint 12, and
 * the fixture's "transport" is one ASCII character per sample's high byte — real cabin speech
 * decodes to garbage and lands in `MODEL_FAILURE`. A real engine was never *reachable*: the
 * shell cannot name a `:voice` type (it reaches `:app` through `implementation`, and `:voice`
 * arrives only as a runtime-transitive), so an override expressed as a provider object would
 * have had no production caller — the same defect rungs 23 and 25 found in `Reranker` and
 * `AudioCaptureProvider`. This enum is the fact the shell CAN state, exactly as [SlmBinding]
 * is: the shell names a transport, the composition root chooses the provider (freeze
 * principle 10).
 *
 * Members are TRANSPORTS, not models. No ASR model is selected here: the ASR cell stays
 * `OPEN — MODEL BENCHMARK` (ADR-058's pre-stated WER/offline/latency gates decide), and this
 * enum deliberately carries no model identity at all — an engine's model lives with the
 * engine, outside the repo, exactly as the bound SLM's GGUF does.
 */
enum class AsrBinding {
    /**
     * The deterministic scripted fixture — the default of every CI, demo and device rung.
     * A build that names nothing keeps the byte-identical behaviour Sprints 12–28 shipped.
     */
    FAKE,

    /**
     * A locally-run ASR engine reachable over HTTP, bound via
     * [com.aurocopilot.voice.OnDeviceAsrInference] → [LocalAsrServerInference]. Unreachable
     * engine ⇒ the turn fails CLOSED (no transcription, a stated failure on the session) —
     * never a silent fall-back to the fixture, which would let a broken engine present as a
     * driver who said nothing.
     */
    LOCAL_SERVER,

    /**
     * ACR-V1 (ADR-086): the platform's ON-DEVICE speech recognizer, bound via
     * [PlatformOnDeviceAsrInference] over a [SpeechRecognitionEngineFactory] the shell supplies
     * (it owns the Android Context). No recognizer on the image, or none for the driver's
     * language ⇒ a stated ASR failure — never the fixture, never a network recognizer.
     */
    PLATFORM_ON_DEVICE,

    /**
     * ACR-H6 (ADR-140): whisper.cpp inside the app over JNI ([InProcessWhisperInference]), with a side-loaded model. For Android 10
     * to 12 and head units with no on-device recognizer. An absent model or library is a stated ASR failure, never another recognizer.
     */
    IN_PROCESS_WHISPER,
    ;

    companion object {
        /**
         * Closed wire-name mapping for the shell's config seam — see [SlmBinding.parseWire]
         * for the full reasoning (the shell cannot name a member, so it passes a string; an
         * unrecognised value is REJECTED, never aliased to [FAKE], per spec §0).
         */
        fun parseWire(value: String): AsrBinding =
            entries.firstOrNull { it.name == value }
                ?: throw IllegalArgumentException(
                    "AsrBinding.parseWire: unknown transport '$value' — expected one of " +
                        entries.joinToString(", ") { it.name },
                )
    }
}
