package com.aurocopilot.app.engine

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.SpeechOutput
import com.aurocopilot.voice.TtsProvider
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/** Thrown when platform TTS cannot produce audio for a reply. See [AndroidPlatformTts] for the consequence. */
class TtsSynthesisException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * The slice of `android.speech.tts.TextToSpeech` this binding uses — the TTS mirror of
 * [PcmCapture], and there for the same reason (rung 25, ADR-041 D2/D5).
 *
 * The interesting failures of a platform TTS binding are all non-platform: a callback that never
 * arrives, a file that is not a WAV, a container whose declared chunk sizes lie, a language the
 * device does not have. Narrowing the surface to these six calls puts every one of them in a
 * test's reach.
 */
interface TtsEngine {

    /** True once the platform has reported success. False means "not yet", not "broken". */
    val initialized: Boolean

    /**
     * Suspends until the platform has reported its initialization result.
     *
     * Real initialization is asynchronous and takes hundreds of milliseconds, so a binding that
     * only read [initialized] would fail on the first utterance of every process — the most
     * likely moment for a driver to speak. Implementations bound their own wait.
     */
    suspend fun awaitInitialization(): Boolean

    /** Null when [languageTag] is available; otherwise a reason it is not. */
    fun selectLanguage(languageTag: String): String?

    /** Requests synthesis to [target]. Completion arrives through the callbacks, not here. */
    fun synthesizeToFile(text: String, target: Path, utteranceId: String)

    fun stop()

    fun shutdown()
}

/** Opens an engine and routes its progress callbacks. The production implementation is [TextToSpeechEngineFactory]. */
fun interface TtsEngineFactory {
    fun open(onDone: (String) -> Unit, onError: (String, String) -> Unit): TtsEngine
}

/**
 * Platform TTS behind the `:voice` `[TtsProvider]` port (rung 25, ADR-041 D5).
 *
 * ## Why `synthesizeToFile` and not `TextToSpeech` playing directly
 *
 * The platform's `TextToSpeech` can speak on its own, and every Android app does it that way.
 * That path is not available here, for a reason that is architectural rather than stylistic: the
 * `[TtsProvider]` port returns `Flow<AudioChunk>`, and the session plays those chunks through
 * its own `[Speaker]`. Letting the engine play its own audio would bypass the `Speaker` seam —
 * and with it rung 26's barge-in, which cancels playback by stopping writes to the sink. A car
 * assistant that cannot be interrupted mid-reply is not a car assistant, so synthesis and
 * playback stay separated even though the platform would prefer otherwise.
 *
 * ## Fail-closed, through a path the session already has
 *
 * Every refusal below throws, and `VoiceSession` turns any `synthesize` failure into
 * `ttsFailed = true` with the reply text left intact — Phase 0.3 §30's *"TTS failure → display
 * response"*. So a car with no Urdu voice shows the driver a Roman-Urdu reply as TEXT instead of
 * reading Urdu words with an English voice. Speaking confident nonsense in the wrong language is
 * worse than saying nothing, and it is the kind of failure a driver would blame on the car
 * rather than on a missing voice.
 *
 * @param engines the synthesis seam. Required — see [AndroidAudioCapture] on why the production
 *   factory is a separate class rather than a default argument.
 * @param workDirectory where the platform writes its RIFF/WAVE output. Per-utterance temp files,
 *   deleted in a `finally` on every path including cancellation. This is the ONE place in the app
 *   where synthesized speech touches a disk, and it is a scratch directory, never a memory store
 *   (the §19 raw-audio persistence rule is about keeping audio, not about staging it).
 * @param localeTagFor the reply language → platform locale. Injectable because the right mapping
 *   for Roman Urdu and code-switched replies is a MEASUREMENT question (§15.3's tolerance
 *   experiments), not something this rung may settle; the default is documented in
 *   [defaultLocaleTagFor].
 */
class AndroidPlatformTts(
    private val engines: TtsEngineFactory,
    private val workDirectory: Path,
    private val chunkSamples: Int = DEFAULT_CHUNK_SAMPLES,
    private val localeTagFor: (Language) -> String = ::defaultLocaleTagFor,
) : TtsProvider {

    /**
     * The utterance currently being synthesized, or null.
     *
     * A single slot rather than a map, because the caller is a voice session whose state machine
     * permits exactly one active reply at a time. Volatile because `cancel` arrives from the
     * caller's thread while the flow runs on the playback scope.
     */
    @Volatile
    private var inFlight: InFlight? = null

    private class InFlight(val turnId: UUID, val utteranceId: String, val engine: TtsEngine, val done: CompletableDeferred<Unit>)

    override fun synthesize(input: SpeechOutput): Flow<AudioChunk> = flow {
        Files.createDirectories(workDirectory)
        val utteranceId = input.turnId.toString()
        val target = Files.createTempFile(workDirectory, "tts-", ".wav")
        val done = CompletableDeferred<Unit>()
        var engine: TtsEngine? = null
        try {
            engine = engines.open(
                onDone = { id -> if (id == utteranceId) done.complete(Unit) },
                onError = { id, reason -> if (id == utteranceId) done.completeExceptionally(TtsSynthesisException(reason)) },
            )
            if (!engine.awaitInitialization()) {
                throw TtsSynthesisException("the platform TTS engine did not initialize")
            }
            engine.selectLanguage(localeTagFor(input.targetLanguage))?.let { reason ->
                throw TtsSynthesisException("no voice for ${input.targetLanguage} ($reason)")
            }
            inFlight = InFlight(input.turnId, utteranceId, engine, done)
            engine.synthesizeToFile(input.text, target, utteranceId)
            done.await()
            val wav = parseWav(Files.readAllBytes(target))
            var offset = 0
            while (offset < wav.pcm.size) {
                val take = minOf(chunkSamples * 2, wav.pcm.size - offset)
                emit(AudioChunk(wav.pcm.copyOfRange(offset, offset + take), wav.sampleRateHz))
                offset += take
            }
        } finally {
            if (inFlight?.utteranceId == utteranceId) inFlight = null
            runCatching { engine?.shutdown() }
            runCatching { Files.deleteIfExists(target) }
        }
    }

    override fun cancel(turnId: UUID) {
        val current = inFlight ?: return
        if (current.turnId != turnId) return
        inFlight = null
        // Stop the ENGINE before cancelling the waiter. The waiter's cancellation abandons the
        // coroutine, but the device would keep rendering an utterance nobody will hear — and the
        // partial file it leaves is exactly what a later read could mistake for a whole reply.
        runCatching { current.engine.stop() }
        current.done.cancel()
    }

    companion object {
        /** 100 ms at 16 kHz, matching the capture binding's chunk size. */
        const val DEFAULT_CHUNK_SAMPLES: Int = 1_600
    }
}

/**
 * The reply language → platform locale, for engines that cannot code-switch (rung 25, ADR-041 D5).
 *
 * The honest summary: **the platform has one voice per utterance, and this product's replies are
 * not always one language.** `EN` and scripted Urdu are straightforward. Roman Urdu is Urdu
 * written in Latin script, and it is mapped to `ur-PK` deliberately: an `en-US` voice reading
 * Urdu words produces confident nonsense in a language the driver did not hear a reply in, whereas
 * an Urdu voice reading transliterated Urdu at least attempts the right language. A `MIXED`
 * (code-switched) reply is mapped the same way for the same reason — the code-switch in this
 * product runs Urdu-first.
 *
 * This is a DEFAULT, not a decision. Which mapping is acceptable is Phase 0.3 §15.3's tolerance
 * question and Phase 0.6 §13/§15's benchmark question, and both are still open. The constructor
 * parameter exists so a measured policy can replace this one without touching the binding.
 */
fun defaultLocaleTagFor(language: Language): String = when (language) {
    Language.EN -> "en-US"
    Language.UR_SCRIPT, Language.ROMAN_UR, Language.MIXED -> "ur-PK"
}

/** Decoded PCM from a synthesis result: 16-bit mono little-endian, at the rate the engine chose. */
internal class WavPcm(val pcm: ByteArray, val sampleRateHz: Int)

/**
 * Extracts 16-bit mono PCM from a RIFF/WAVE container (rung 25, ADR-041 D5).
 *
 * Hand-written, and defensive in a way that matters: `synthesizeToFile` output comes from an OEM
 * engine, and the WAVE format permits extra chunks, a streaming `data` size of `0xFFFFFFFF`, and
 * chunk sizes that disagree with the file they are in. Every one of those is handled explicitly
 * below rather than being assumed away — a parser that trusted declared sizes would read past the
 * end of a short file, and one that treated `0xFFFFFFFF` as a length would refuse a file that is
 * perfectly playable.
 *
 * Stereo is DOWNMIXED rather than refused: `AudioChunk` is mono 16-bit, an OEM engine may
 * synthesize stereo, and refusing would turn a playable reply into silence over a container
 * detail that loses nothing important. Anything beyond stereo is refused, because mixing formats
 * this binding has never seen is guessing.
 */
internal fun parseWav(bytes: ByteArray): WavPcm {
    if (bytes.size < HEADER_BYTES || !bytes.hasAscii(0, "RIFF") || !bytes.hasAscii(8, "WAVE")) {
        throw TtsSynthesisException(
            "synthesis result is not a RIFF/WAVE container (${bytes.size} bytes) — the platform engine did " +
                "not produce the format this binding expects",
        )
    }
    var channels = -1
    var sampleRateHz = -1
    var bitsPerSample = -1
    var data: ByteArray? = null
    var offset = HEADER_BYTES
    while (offset + CHUNK_HEADER_BYTES <= bytes.size) {
        val id = String(bytes, offset, 4, StandardCharsets.ISO_8859_1)
        val declared = le32(bytes, offset + 4)
        val body = offset + CHUNK_HEADER_BYTES
        val available = bytes.size - body
        // A streaming writer declares 0xFFFFFFFF (which reads as -1) or a size that overruns the
        // file it just wrote. Both mean "the rest of the file", never "refuse it".
        val size = if (declared < 0 || declared > available) available else declared
        when (id) {
            "fmt " -> if (size >= FMT_BYTES) {
                channels = le16(bytes, body + 2)
                sampleRateHz = le32(bytes, body + 4)
                bitsPerSample = le16(bytes, body + 14)
            }
            "data" -> data = bytes.copyOfRange(body, body + size)
        }
        // Chunks are word-aligned: an odd size is followed by a pad byte.
        offset = body + size + (size % 2)
    }
    val pcm = data ?: throw TtsSynthesisException("RIFF/WAVE container carries no 'data' chunk — nothing to play")
    if (sampleRateHz <= 0) throw TtsSynthesisException("RIFF/WAVE container carries no usable 'fmt ' chunk")
    if (bitsPerSample != 16) {
        throw TtsSynthesisException("expected 16-bit samples, engine produced $bitsPerSample-bit — this binding is mono 16-bit")
    }
    if (channels !in 1..2) {
        throw TtsSynthesisException("expected mono or stereo, engine produced $channels channels")
    }
    // An odd byte count cannot be a whole number of 16-bit samples; a trailing half-sample is
    // dropped rather than transported as if it were audio.
    val aligned = if (pcm.size % 2 == 0) pcm else pcm.copyOf(pcm.size - 1)
    return WavPcm(if (channels == 1) aligned else downmixToMono(aligned), sampleRateHz)
}

/** Averages each stereo frame to mono. Halving is safe: it cannot clip where the input did not. */
private fun downmixToMono(stereo: ByteArray): ByteArray {
    val frames = stereo.size / 4
    return ByteArray(frames * 2) { index ->
        val frame = (index / 2) * 4
        val left = (le16(stereo, frame)).toShort().toInt()
        val right = (le16(stereo, frame + 2)).toShort().toInt()
        val mixed = (left + right) / 2
        if (index % 2 == 0) (mixed and 0xFF).toByte() else ((mixed shr 8) and 0xFF).toByte()
    }
}

private fun ByteArray.hasAscii(at: Int, text: String): Boolean =
    at + text.length <= size && text.indices.all { this[at + it] == text[it].code.toByte() }

private fun le16(bytes: ByteArray, at: Int): Int =
    (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

private fun le32(bytes: ByteArray, at: Int): Int = le16(bytes, at) or (le16(bytes, at + 2) shl 16)

private const val HEADER_BYTES = 12
private const val CHUNK_HEADER_BYTES = 8
private const val FMT_BYTES = 16

/**
 * Opt-in bundle for real platform TTS at the composition root (rung 25, ADR-041 D5).
 *
 * Deliberately an `:app` type holding both pieces rather than two parameters, and deliberately
 * *not* typed with an Android class:
 *
 * - **Why a holder.** A factory without a scratch directory cannot synthesize, and a directory
 *   without a factory has nothing to write. Two nullable parameters that must both be set is a
 *   coupling a caller can get half right; one nullable parameter cannot.
 * - **Why no Android type in the signature.** `:aaos-shell` must construct this, and while it has
 *   the platform SDK it has none of `:app`'s test doubles. Keeping `Context` inside
 *   [TextToSpeechEngineFactory]'s constructor — where the shell, which owns the activity, can
 *   supply it — means the composition root's public surface stays nameable from both sides.
 */
class PlatformTtsBinding(
    val engineFactory: TtsEngineFactory,
    val workDirectory: Path,
)

/**
 * The production [TtsEngineFactory]: `android.speech.tts.TextToSpeech`.
 *
 * The only class in `:app` that names `android.speech`, and the smallest that can be: it
 * constructs the engine, waits for initialization with a bound, reports language availability,
 * and routes the platform's progress callbacks. Everything a test can be wrong about lives in
 * [AndroidPlatformTts].
 *
 * The init wait has a **timeout** rather than being unbounded. A platform engine that never calls
 * back would otherwise hang the playback coroutine while the session sits in SPEAKING — a car
 * that has silently stopped answering, with no failure surfaced and no way for the driver to
 * tell it apart from a long reply. On timeout the binding fails and §30's text path takes over.
 */
class TextToSpeechEngineFactory(
    private val context: Context,
    private val initTimeoutMillis: Long = DEFAULT_INIT_TIMEOUT_MILLIS,
) : TtsEngineFactory {

    override fun open(onDone: (String) -> Unit, onError: (String, String) -> Unit): TtsEngine {
        val initialized = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context) { status ->
            initialized.complete(status == TextToSpeech.SUCCESS)
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            // The platform declares onStart ABSTRACT; the first draft omitted it and the device
            // proof died with AbstractMethodError when the callback fired (ADR-046 D7). The
            // binding has no driver-facing "started" signal to raise, so this is an explicit
            // no-op rather than an omission.
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) = onDone(utteranceId)

            override fun onError(utteranceId: String) = onError(utteranceId, "platform reported a synthesis error")

            override fun onError(utteranceId: String, errorCode: Int) = onError(utteranceId, "platform error $errorCode")
        })
        return object : TtsEngine {
            override val initialized: Boolean = initialized.isCompleted && initialized.getCompleted()

            override suspend fun awaitInitialization(): Boolean =
                withTimeoutOrNull(initTimeoutMillis) { initialized.await() } ?: false

            override fun selectLanguage(languageTag: String): String? {
                val result = engine.setLanguage(Locale.forLanguageTag(languageTag))
                return when (result) {
                    TextToSpeech.LANG_MISSING_DATA -> "the device has no voice data for $languageTag"
                    TextToSpeech.LANG_NOT_SUPPORTED -> "the device does not support $languageTag"
                    else -> if (result < TextToSpeech.SUCCESS) "setLanguage returned $result" else null
                }
            }

            override fun synthesizeToFile(text: String, target: Path, utteranceId: String) {
                // The real android.os.Bundle mutators return void (BaseBundle), not Bundle: the
                // fluent one-liner this first used compiled against the build-time stub and died
                // on the emulator with NoSuchMethodError (rung 27, ADR-046 D7). The params bag is
                // built as statements, which is what the platform actually accepts.
                val params = Bundle()
                params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                val result = engine.synthesizeToFile(
                    text,
                    params,
                    target.toFile(),
                    utteranceId,
                )
                if (result != TextToSpeech.SUCCESS) {
                    throw TtsSynthesisException("synthesizeToFile refused the request (status $result)")
                }
            }

            override fun stop() {
                engine.stop()
            }

            override fun shutdown() {
                engine.shutdown()
                // Release the waiter too: a shutdown that left awaitInitialization suspended would
                // hold the playback coroutine until its timeout for no reason at all.
                initialized.cancel()
            }
        }
    }

    private companion object {
        const val DEFAULT_INIT_TIMEOUT_MILLIS = 5_000L
    }
}
