# ADR-074: Review-plan phase 2 — an in-process llama.cpp engine behind the existing model seam, a measured verdict on Qwen2.5-1.5B, and the dev experiment server

- **Status:** Accepted (2026-10-10, user decision J-1 — "in-process llama.cpp", llama.cpp as a git
  submodule — recorded in the build session; filed with the user's standing direction to complete
  the plan). Implemented in commit `dcd0a14`; guardian verdict CLEAR TO PROCEED (follow-ups A, C,
  D1–D4, E, F, I, K applied before commit). **ADR-recordable, not an ACR**: no module edge, wire
  shape, port, tool or policy path moved.
- **D1 — The engine.** `SlmBinding.IN_PROCESS_GGUF` (a transport, ADR-052 D1): llama.cpp (MIT,
  submodule `third_party/llama.cpp`, pinned at commit `10a60cf` / tag `b11539`, shallow) built by
  `:aaos-shell`'s CMake into `libaurocopilot_llm.so` (arm64-v8a + x86_64, NDK r28c) **only** when a
  build selects that binding; called from `:app`'s `NativeGgufEngine.Jni` (`:app` is a JVM module
  and cannot host a native build — the APK module is the only place the library can be packaged).
  CMake builds `llama` + `llama-common` with server/tools/tests/TLS off; the built library carries
  no socket/httplib symbols (`llvm-nm`). The default build stays FAKE and compiles no native code.
  (ggml's backtrace-on-abort helper accounts for the `fork`/`execlp` imports.)
- **D2 — The decode contract.** The JNI bridge applies the GGUF's own chat template and llama.cpp's
  own `json_schema_to_grammar` to the SAME preamble, response schema and token budget as the
  measured llama-server transport, greedy sampling, KV cleared per call, a duplicate BOS dropped,
  output crossing as UTF-8 **bytes** (never `NewStringUTF`). **Same inputs is not proven-identical
  decoding** (built-in template vs llama-server's template engine) — so this binding is **not a
  shipped default** until a set-3 eval through the JNI path reproduces the ADR-030 row.
- **D3 — Fail-closed.** Missing model file, missing library, a linkage mismatch (`LinkageError`
  converted) and a failed load are stated `IllegalStateException`s → structured MODEL_FAILURE turns;
  `availability()` is lock-free so a status read never waits behind a decode; the engine is closed
  by the graph, and the session closes the graph off the main thread.
- **D4 — The model.** Side-loaded (`adb push` to `files/models/`), never in the APK. Default file:
  the ADR-030 measured `gemma-2-2b-it-Q4_K_M.gguf`; `-Paaos.slmModelFile` overrides (reduced to a
  bare file name). Phase 0 §9's open engine cell ("LiteRT-LM vs llama.cpp — REQUIRES BENCHMARK") is
  decided by the user as llama.cpp (J-1); device latency and memory remain HARDWARE DEPENDENT.
- **D5 — Measurement.** Qwen2.5-1.5B-Instruct Q4_K_M (the user's first choice) measured on set 3
  twice: 4/12 tool selection, 0/4 reads, 3/8 refusals met — **NOT SELECTED**; gemma stays bound
  (roadmap §30.7). The harness gained `--preamble-file` (experimental prompts named `iterx<sha8>`),
  `--print-preamble`, and `_limit<N>` tagging; default report names unchanged.
- **D6 — Dev experiment server.** `tools/mcp/aaos_eval_mcp.py` (stdlib-only MCP over stdio,
  registered in `.mcp.json`): local llama-server on 127.0.0.1, path confinement, provenance from the
  real file's size + SHA-256, never edits committed evaluation files. Host tooling; not in the app.
- **Amends:** ADR-028 D3 (a native dependency now exists, confined to an opt-in build); ADR-052 D1
  (a new `SlmBinding` member); **re-argues ADR-046 D8** — the engine is named only in the bridge
  directory `aaos-shell/src/main/cpp`, the shell's Kotlin names no engine type, and the endpoint ban
  is extended to native sources (`NativeEngineBridgeGuardTest`, which also pins the C++ export names
  to the Kotlin FQN). `THIRD_PARTY_LICENSES.md` carries the MIT notices (feasibility §17).
- **Validation done:** JVM fail-closed tests (fake native seam), the bridge guard, `llvm-nm`
  exports, `javap` natives, default build without native code, the IN_PROCESS_GGUF APK builds.
- **Owed (device window):** a set-3 eval through the JNI path vs ADR-030 run 3; device latency/RSS;
  `Car`-stub descriptors are ADR-073's; a native abort or OOM while mapping a 1.6 GB model kills the
  process (HARDWARE DEPENDENT); barge-in cannot interrupt a native decode (recorded limit).
