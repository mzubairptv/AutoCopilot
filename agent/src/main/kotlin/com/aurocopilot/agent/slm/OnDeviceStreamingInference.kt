package com.aurocopilot.agent.slm

import kotlinx.coroutines.flow.Flow

/**
 * The streaming engine seam (rung 26, ADR-042 D2): prompt in, an ordered stream of model
 * text deltas out. The mirror of [OnDeviceLlmInference] for streaming, and for the same
 * reason that seam exists: the one point where engine-specific code is allowed to live.
 * The pure provider (`OnDeviceSlmProvider`) never names a transport; the real binding
 * follows `LlamaServerInference` into `:app`.
 *
 * Cancellation is part of the contract, not an extra: the collector cancels its own flow
 * (the platform's cooperative cancellation), and an implementation MUST observe that
 * cancellation promptly — barge-in (§22) silences a reply by abandoning it, and an engine
 * that keeps decoding after cancellation spends the car's battery and RAM on speech nobody
 * will hear. On a blocking transport, bounded reads are how the requirement is met.
 */
fun interface OnDeviceStreamingInference {
    fun stream(prompt: String): Flow<String>

    /** ADR-129: as [OnDeviceLlmInference.run]'s candidate form. Null = the full catalog. */
    fun stream(prompt: String, candidateTools: List<String>?): Flow<String> = stream(prompt)
}
