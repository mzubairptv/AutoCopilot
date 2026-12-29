package com.aurocopilot.app.engine

import com.aurocopilot.agent.slm.EnvelopeShape
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import java.nio.file.Files
import java.nio.file.Path

/**
 * Plan Phase 2 (decision J-1): the IN-PROCESS model engine — llama.cpp linked into the APK as a
 * native library and called over JNI, so the shipped app needs no separately started server, no
 * network permission and no loopback socket.
 *
 * ## Same inputs as the measured transport — parity NOT yet proven
 *
 * The native side applies the GGUF's own chat template to the SAME system preamble
 * ([LlamaServerInference.ENVELOPE_PREAMBLE]) and user prompt that [LlamaServerInference] sends, and
 * constrains decoding with a grammar converted from the SAME [LlamaServerInference.RESPONSE_JSON_SCHEMA]
 * by llama.cpp's own `json_schema_to_grammar` — the converter llama-server itself uses for its
 * `json_schema` field. Sampling is greedy (temperature 0), as ADR-030 measured. The envelope this
 * returns goes through the identical fail-closed decode path (`SlmOutputDecoder`).
 *
 * Same inputs is not same decoding: the built-in `llama_chat_apply_template` may render a model's
 * system turn differently from llama-server's template engine. Until a set-3 eval through THIS path
 * reproduces the ADR-030 row (a device-window measurement), this binding is not a shipped default.
 *
 * ## Fail-closed, never a crash
 *
 * Three absences are stated, each as an [IllegalStateException] that [com.aurocopilot.agent.slm.OnDeviceSlmProvider]
 * maps onto a structured `SlmProviderException` (a MODEL_FAILURE turn, then the knowledge leg's
 * fallback for a question): the model FILE is not where the build says (it is side-loaded, never in
 * the APK); the native LIBRARY is not packaged (a build that did not select this binding — an
 * `UnsatisfiedLinkError` is an Error, which is why it is converted here); the model cannot be
 * LOADED (corrupt file, out of memory). [availability] reports which, for the System screen.
 *
 * Loading is lazy (the first turn pays it, on the turn's own background thread) and happens once, unless
 * [warmUp] did it earlier; [close] frees the native context and model.
 *
 * ## Speed that may not change an answer
 *
 * The native decoder reuses the state of the prompt's fixed opening and checks guesses at the envelope's fixed text
 * (`aurocopilot_decoder.h` says how). Here, an answer is reused when the WHOLE prompt and schema are those of an
 * earlier call. Decoding is greedy, so the same input has the same answer, and the prompt already carries everything
 * that may change it: the request, the conversation, the vehicle state, the time of day. The reused text takes the
 * same decode, validation, policy and verification path as a fresh one. It is held in memory only, until [close].
 */
class InProcessGgufInference(
    private val modelPath: Path,
    /** ADR-164: the answer this model file was trained to write, read from its name. */
    val envelope: EnvelopeShape = EnvelopeShape.forModel(modelPath.fileName.toString()),
    private val systemPreamble: String = LlamaServerInference.preambleFor(envelope),
    private val jsonSchema: String = LlamaServerInference.schemaFor(envelope),
    private val maxTokens: Int = LlamaServerInference.DEFAULT_MAX_TOKENS,
    private val contextTokens: Int = DEFAULT_CONTEXT_TOKENS,
    private val threads: Int = defaultThreads(),
    private val native: NativeGgufEngine = NativeGgufEngine.Jni,
    /** ADR-134: asked before each load attempt. Null (the default) loads without asking, as measurements must. */
    private val memoryProbe: (() -> DeviceMemory)? = null,
    /** How many whole-prompt answers are kept. Zero, for a measurement, asks the model every time. */
    private val rememberedAnswers: Int = DEFAULT_REMEMBERED_ANSWERS,
) : OnDeviceLlmInference, AutoCloseable {

    /** What the engine can do right now — the System screen's model line. */
    enum class Availability { MODEL_FILE_ABSENT, NATIVE_ENGINE_ABSENT, NOT_ENOUGH_MEMORY, NOT_LOADED, READY, LOAD_FAILED, CLOSED }

    // Volatile, so [availability] reads them WITHOUT the lock: the lock is held for a whole decode,
    // and a status line must never wait behind an inference (plan Phase 6, the System surface).
    @Volatile private var handle: Long = 0
    @Volatile private var loadFailure: String? = null
    @Volatile private var closed = false

    fun availability(): Availability = when {
        closed -> Availability.CLOSED
        handle != 0L -> Availability.READY
        loadFailure != null -> Availability.LOAD_FAILED
        !Files.isRegularFile(modelPath) -> Availability.MODEL_FILE_ABSENT
        !native.isAvailable() -> Availability.NATIVE_ENGINE_ABSENT
        !memoryAllowsLoading() -> Availability.NOT_ENOUGH_MEMORY
        else -> Availability.NOT_LOADED
    }

    /** ADR-134. A probe that cannot answer has not shown the model fits, so it refuses, and the next attempt asks again. */
    private fun memoryAllowsLoading(): Boolean {
        val probe = memoryProbe ?: return true
        return try {
            ModelMemoryBudget.fits(Files.size(modelPath), probe())
        } catch (_: RuntimeException) {
            false
        } catch (_: java.io.IOException) {
            false
        }
    }

    /** Guarded by this object's lock, as every decode is. The least recently used answer goes first. */
    private val answers = object : LinkedHashMap<Pair<String, String>, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, String>): Boolean = size > rememberedAnswers
    }

    /**
     * Loads the model and prepares the prompt's fixed opening, so the first request does not pay for either. Call it off
     * the main thread. A request that arrives meanwhile waits for the rest of it, work it would have had to do itself.
     * Every absence [run] would state makes this false instead: nobody has asked for anything yet, and the next request
     * states it. A model that will not load is recorded, as on a first turn.
     */
    @Synchronized
    fun warmUp(): Boolean {
        if (availability() != Availability.NOT_LOADED) return false
        return try {
            native.warmUp(loadedHandle(), systemPreamble, WARM_UP_REQUESTS.first, WARM_UP_REQUESTS.second, jsonSchema, LlamaServerInference.envelopeDrafts(envelope))
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun run(prompt: String): String = complete(prompt, jsonSchema)

    /** ADR-129: the same decode, with `requestedTool` narrowed to [candidateTools] when given. */
    override fun run(prompt: String, candidateTools: List<String>?): String =
        complete(prompt, if (candidateTools == null) jsonSchema else LlamaServerInference.responseSchemaNarrowedTo(candidateTools, envelope))

    @Synchronized
    private fun complete(prompt: String, schema: String): String {
        val engine = loadedHandle()
        answers[prompt to schema]?.let { return it }
        val text = native.complete(engine, systemPreamble, prompt, schema, maxTokens)
        check(!text.isNullOrBlank()) { "in-process engine produced no text" }
        answers[prompt to schema] = text
        return text
    }

    /**
     * ADR-104 (ACR-C1): free text for the grounded chat leg — the SAME loaded model, decoded without a
     * grammar (an empty schema tells the native bridge to skip it). Greedy and bounded like [run].
     */
    @Synchronized
    fun generateText(system: String, user: String, maxTokens: Int): String {
        val engine = loadedHandle()
        val text = native.complete(engine, system, user, "", maxTokens)
        check(!text.isNullOrBlank()) { "in-process engine produced no text" }
        return text
    }

    /** This engine as the chat leg's [com.aurocopilot.agent.chat.TextGenerationPort]. */
    fun textGeneration(): com.aurocopilot.agent.chat.TextGenerationPort =
        com.aurocopilot.agent.chat.TextGenerationPort { system, user, maxTokens -> generateText(system, user, maxTokens) }

    private fun loadedHandle(): Long {
        check(!closed) { "in-process engine used after close()" }
        if (handle != 0L) return handle
        loadFailure?.let { throw IllegalStateException("in-process engine failed to load earlier: $it") }
        // The file name only — the absolute path names the app's private directory (§22).
        check(Files.isRegularFile(modelPath)) { "model file absent: ${modelPath.fileName}" }
        check(native.isAvailable()) { "native engine library not packaged in this build" }
        // ADR-134: not recorded as a load failure, because free memory changes and the next turn may fit.
        check(memoryAllowsLoading()) { "not enough free memory to load ${modelPath.fileName}" }
        val loaded = native.load(modelPath.toString(), contextTokens, threads)
        if (loaded == 0L) {
            loadFailure = "model could not be loaded (${modelPath.fileName})"
            throw IllegalStateException(loadFailure)
        }
        handle = loaded
        return loaded
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        answers.clear()
        if (handle != 0L) runCatching { native.free(handle) }
        handle = 0
    }

    companion object {
        /**
         * The default side-loaded model: the ADR-030 MEASURED binding. The engine is model-agnostic
         * (the GGUF carries its own chat template); a build may name another file
         * (`-Paaos.slmModelFile=…`), but rebinding the production model is a measured decision
         * (roadmap §30.7) — Qwen2.5-1.5B, measured 2026-10-10 at 4/12, was not selected.
         */
        const val MODEL_FILE_NAME: String = "gemma-2-2b-it-Q4_K_M.gguf"

        /**
         * Prompt + envelope budget. The context pack and the preamble are bounded upstream
         * (ContextAssembler); 2048 leaves headroom while keeping the KV cache small on a head unit.
         */
        const val DEFAULT_CONTEXT_TOKENS: Int = 2048

        /** Small: a prompt is a few kilobytes, and only an identical one can use an entry. */
        const val DEFAULT_REMEMBERED_ANSWERS: Int = 16

        /**
         * Two requests as `SlmPromptRenderer` opens them, differing from the first letter a driver would say: what they
         * share is what every prompt shares. If the renderer changes, the decoder finds the shared part by itself from
         * the second request on, so a stale value here costs one turn's speed and never an answer.
         */
        val WARM_UP_REQUESTS: Pair<String, String> = "[USER REQUEST]\nAC" to "[USER REQUEST]\nvolume"

        private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

/**
 * The native seam, an interface so the JVM tests can drive [InProcessGgufInference]'s fail-closed
 * logic without a device. [Jni] is the real binding to `libaurocopilot_llm.so`.
 */
interface NativeGgufEngine {
    fun isAvailable(): Boolean
    fun load(modelPath: String, contextTokens: Int, threads: Int): Long
    fun complete(handle: Long, system: String, user: String, jsonSchema: String, maxTokens: Int): String?
    fun free(handle: Long)

    /**
     * Prepares what [userA] and [userB] share, and takes [drafts] as envelopes to guess from. False when nothing was
     * prepared, which is the default: a seam without it only starts slower.
     */
    fun warmUp(handle: Long, system: String, userA: String, userB: String, jsonSchema: String, drafts: List<String>): Boolean = false

    /** The JNI binding. The library is loaded once, lazily; its absence is a state, not a crash. */
    object Jni : NativeGgufEngine {
        private val loaded: Boolean by lazy {
            try {
                System.loadLibrary(LIBRARY)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        override fun isAvailable(): Boolean = loaded
        // A library that loaded but lacks a symbol, or exports it with another signature (the class
        // renamed without the C++), throws a LinkageError — an Error, which the provider's
        // `catch (Exception)` would not catch. Converted here into the stated failure shape.
        override fun load(modelPath: String, contextTokens: Int, threads: Int): Long =
            linked { nativeLoad(modelPath, contextTokens, threads) }

        // Bytes, decoded here: the native side never builds a Java string (see the bridge's note on
        // modified UTF-8 and a generation cut mid-character).
        override fun complete(handle: Long, system: String, user: String, jsonSchema: String, maxTokens: Int): String? =
            linked { nativeComplete(handle, system, user, jsonSchema, maxTokens) }?.toString(Charsets.UTF_8)

        override fun free(handle: Long) = linked { nativeFree(handle) }

        override fun warmUp(handle: Long, system: String, userA: String, userB: String, jsonSchema: String, drafts: List<String>): Boolean =
            linked { nativeWarmUp(handle, system, userA, userB, jsonSchema, drafts.toTypedArray()) }

        private inline fun <T> linked(call: () -> T): T = try {
            call()
        } catch (e: LinkageError) {
            throw IllegalStateException("native engine library does not match this build: ${e.javaClass.simpleName}")
        }

        @JvmStatic private external fun nativeLoad(modelPath: String, contextTokens: Int, threads: Int): Long
        @JvmStatic private external fun nativeComplete(handle: Long, system: String, user: String, jsonSchema: String, maxTokens: Int): ByteArray?
        @JvmStatic private external fun nativeFree(handle: Long)
        @JvmStatic private external fun nativeWarmUp(handle: Long, system: String, userA: String, userB: String, jsonSchema: String, drafts: Array<String>): Boolean

        /** `libaurocopilot_llm.so`, built by `:aaos-shell` only when the build selects IN_PROCESS_GGUF. */
        const val LIBRARY: String = "aurocopilot_llm"
    }
}
