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

    /**
     * Plan Phase 2 (J-1): llama.cpp IN the APK over JNI ([InProcessGgufInference]) — no server
     * process, no socket. Needs the side-loaded GGUF at the build-supplied path and a build that
     * packaged the native library; either absence is a stated MODEL_FAILURE, never a crash.
     */
    IN_PROCESS_GGUF,
    ;

    companion object {
        /**
         * P13 (ADR-060): the wire name → transport mapping the shell's config seam needs.
         *
         * The shell cannot name the members directly — two of them contain a token the
         * release-shell boundary guard forbids in `:aaos-shell` `src/main` (ADR-046 D8) — so
         * the shell passes the *string* its build produced and this closed enum decides what
         * it means. Closed, not coercing: an unrecognised name is REJECTED (spec §0), never
         * silently aliased to [FAKE]. The Gradle side validates the same name at build time,
         * so the throw is unreachable in a shipped artifact; it exists so a future third
         * entry point cannot invent a value this enum does not carry.
         */
        fun parseWire(value: String): SlmBinding =
            entries.firstOrNull { it.name == value }
                ?: throw IllegalArgumentException(
                    "SlmBinding.parseWire: unknown transport '$value' — expected one of " +
                        entries.joinToString(", ") { it.name },
                )
    }
}
