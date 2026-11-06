package com.aurocopilot.app.engine

/** What the device reports right now. A port, so the rule stays on the JVM: the shell fills it from `ActivityManager`. */
data class DeviceMemory(val availableBytes: Long, val lowMemoryThresholdBytes: Long)

/**
 * ADR-134: whether a model may be loaded now. On a 4 GB head unit, loading a model that does not fit risks Android
 * killing the app the driver is talking to, and everything the rules can answer with it. Refusing costs one reply, and
 * closed commands and state questions need no model.
 *
 * The rule counts the whole file, although the file is mapped and Android can drop its clean pages under pressure,
 * because a model whose pages keep being dropped re-reads them from storage on every decode. So it is deliberately
 * cautious: it may refuse a model that would have limped along, and never admits one by assuming pages are free.
 *
 * It is re-asked before each load attempt, because free memory changes. It says nothing about speed.
 */
object ModelMemoryBudget {

    /**
     * What the engine needs on top of the file: its context, grammar and working buffers. The in-app engine's peak PSS
     * minus its file, on emulators (ADR-134 records the raw numbers): Gemma 2 2B about 396 MiB (ADR-130, run 41679376319),
     * Qwen3 0.6B about 376 MiB and FunctionGemma 270M about 269 MiB (run 42079711234, 4 GB, context 2048). Rounded up to
     * 512 MiB. Those readings include the app's own baseline, which `availMem` already counts, so they overstate the
     * engine; they assume the file was all resident, which would understate it. Overhead grows with context and
     * vocabulary. None is a head unit, whose own figures should replace this.
     */
    const val ENGINE_OVERHEAD_BYTES: Long = 512L * 1024 * 1024

    /** True only when the file and the engine both fit above the level at which Android starts to reclaim memory. */
    fun fits(fileBytes: Long, memory: DeviceMemory, overheadBytes: Long = ENGINE_OVERHEAD_BYTES): Boolean {
        if (fileBytes < 0 || memory.availableBytes < 0 || memory.lowMemoryThresholdBytes < 0) return false
        // Subtracted, not added, so no sum of two large values can overflow into an admission.
        val room = memory.availableBytes - memory.lowMemoryThresholdBytes - overheadBytes
        return room >= fileBytes
    }
}
