package com.aurocopilot.app.engine

/**
 * P7 (ADR-052): the closed SLM-transport vocabulary the composition root's config seam takes.
 *
 * A closed enum, not a string, per spec §0: an unknown binding is a compile error here rather
 * than a runtime surprise. The members are TRANSPORTS, not models — the bound model identity
 * lives in [LlamaServerInference.MODEL_ID] and changes only through the measured scorecard
 * process.
 */
enum class SlmBinding {
    /** The deterministic scripted fake — the default of every CI and demo rung. */
    FAKE,

    /** llama-server over `HttpURLConnection` — the device-capable transport (rung 27's fix). */
    LLAMA_SERVER_DEVICE,

    /** llama-server over `java.net.http` — the JVM-host eval transport, unchanged. */
    LLAMA_SERVER_JVM,
}
