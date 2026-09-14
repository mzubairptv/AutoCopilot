# ADR-028: Sprint 15 — Real SLM rung: base Gemma 3n E2B-it bound directly (SFT track paused), llama-server dev/eval binding

- **Status:** Accepted (Sprint 15, 2026-09-12; user decision — the ADR-025 D2 / ADR-024 gate
  was a human gate, and the human resolved it)
- **Introduced by:** Sprint 15 planning (user direction: "leaving fine-tuning SLM Gemma 3n E2B,
  we will use it directly, integrate the SLM and plan the current sprint")
- **Amended by:** ADR-030 D2 (bound artifact → `gemma-2-2b-it`), ADR-031 (Gemma 3n artifacts
  removed; the bound model benchmarked)
- **Source:** this record

> **Amendment (2026-09-14, post-acceptance — the seam decisions are unchanged).** This record's
> subject line names a model the platform no longer binds: ADR-030 moved the bound artifact to
> `gemma-2-2b-it` Q4_K_M and ADR-031 removed the Gemma 3n track. **What this record decided about
> the SHAPE of the rung still governs in full** — D1 the `OnDeviceLlmInference` seam, D3 the
> llama.cpp `llama-server` dev/eval rung with the device rung deferred, D4 the live
> decoder-rule-strict harness, D5 the `FakeSlmProvider` default on deterministic rungs. The
> Gemma 3n-specific artifacts this record references (`GEMMA3N_NAN_DIAGNOSIS.md`, the notebooks)
> no longer exist in the tree; the measured E2B numbers this sprint produced were carried in
> `MODEL_SELECTION_SCORECARD.md` until ADR-031 replaced them with the bound model's.

## Background

Sprint 12 (ADR-025 D2) composed the full frozen graph with every model-backed port bound to
deterministic fakes and recorded the deferred real-SLM rung: "the real engine replaces
`FakeSlmProvider` at the same port in a later, scorecard-gated sprint." The scorecard gate
pointed at ADR-024's SFT track (train → frozen-test eval → scorecard → bind). The SFT track
itself has been repeatedly blocked by runtime crashes (NaN loss, matmul shape mismatch,
Unsloth internal bugs — `GEMMA3N_NAN_DIAGNOSIS.md`), and the fine-tuned artifacts were the
only intended path to the first real binding.

The user resolved the gate differently: **pause the SFT track and bind the BASE model
directly.** This is legal under the freeze — ADR-025 D2 named no mandatory path, only that a
real binding would be "scorecard-gated"; rule §30.7 requires *measurement*, not *fine-tuning*.
What changes is the order: measure the base model first, decide fine-tuning after.

## Decisions

### D1 — SFT track (ADR-024) paused, not cancelled

The ADR-024 artifacts (generator, frozen-test discipline, notebooks, corrections) stay in the
repo untouched; no notebook or generator change is in this sprint's scope. Resuming the track
is a later human decision, informed by the base-model measurements this sprint produces. If
the base model meets the envelope-accuracy bar on the live eval (D4), SFT becomes an
accuracy-upgrade option rather than an integration prerequisite — which was always its honest
role.

### D2 — Base `gemma-3n-E2B-it` is bound directly at the `LocalModelProvider` port

Via the existing `OnDeviceSlmProvider` shell (`:agent`) and its `OnDeviceLlmInference` seam:
the engine adapter renders the `SlmPromptRenderer` prompt inside the model's own chat
template, applies a fixed deterministic instruction preamble enforcing the decoder envelope
(intent / requestedTool / target / confidence / language / ambiguityState / responseMode /
scalar-only arguments, closed enums), constrains sampling (temperature 0.0–0.2, max tokens
capped), and stops at `<end_of_turn>`.

The **user decision** here — the part that is new authority, not re-derivation — is binding
the base model at the port without the ADR-024 training track. Everything else is existing
frozen surface: the port, the shell, the decoder's fail-closed rejection, the L5 validator,
the §23 audit, all unchanged and model-blind.

### D3 — Dev/eval rung binds llama.cpp `llama-server` over localhost; device rung later

The adapter (`:app`, composition root) speaks HTTP to a locally-started `llama-server`
running the base GGUF. Rationale: current llama.cpp applies Gemma 3n's chat template natively
(no hand-rolled template — the failure class that consumed the SFT track), the adapter is a
plain JDK `HttpClient` call with **no native dependency anywhere in the repo**, the server can
be CPU or CUDA indifferently (the adapter is build-agnostic), and localhost-only transport
keeps ADR-005 intact (fully local; the server is a local process, not a remote endpoint — no
remote fallback ever exists at the provider seam; engine unreachability fails CLOSED with the
structured `AI_ERROR`).

Engine choice on **this** rung is not the Phase 0 §9 "OPEN — REQUIRES BENCHMARK" selection:
that decision is the emulator/device rung's (LiteRT-LM vs llama.cpp-on-device), which stays
open. This sprint selects only the dev/eval binding.

**Device rung (later sprint, emulator-gated):** the same `OnDeviceLlmInference` seam binds
LiteRT-LM (or on-device llama.cpp) — a separate adapter in `:app`/the future AAOS shell module,
selected at the composition root. No boundary moves; freeze principle 10 (provider
replaceability) is the design center. This sprint adds a boundary test pinning that the
engine adapter lives in `:app` and no core module grows an engine/network import.

### D4 — The binding is measured, not assumed (rule §30.7)

This sprint ships a **live eval harness** (`RealSlmEvalMain`, `:app`, separate eval track per
ADR-024 D5 — never merged into the Gradle gate): it drives the §28 demo utterances and the
SFT eval corpus through the real binding, scores decoder-rule-strict (PARSED/REJECTED, tool
selection, closed-enum validity, scalar-argument validity), and appends honest results to
`MODEL_SELECTION_SCORECARD.md`. The scorecard's SLM row moves from
"OPEN — MODEL BENCHMARK" to "BENCHMARKED — BASE E2B-it (Sprint 15), production selection
still open". This is the FIRST entry in the SLM family row; other candidates (Phi, Qwen,
Llama-class) may be measured on the same harness later.

**Production selection is still NOT made.** What this sprint decides is that a real engine is
*integrated and measured*. Whether base E2B-it is production-adequate is the scorecard's
verdict, and the numbers are recorded whatever they are — including "not adequate".

### D5 — Deterministic rungs stay deterministic (the demo and CI never touch the model)

`AuroCopilotGraph` gains an additive optional override (`slmOverride`); the default binding
remains `FakeSlmProvider` and `DemoMain` defaults to it. The real binding is opt-in via an
explicit system property. This preserves every existing deterministic test and the 16/16 demo
as a model-independent gate — the two-track discipline of ADR-024 D5 and roadmap §18.

## Impact

- **New:** `app/src/main/kotlin/com/aurocopilot/app/engine/LlamaServerInference.kt` (the
  `OnDeviceLlmInference` adapter, JDK `HttpClient`); `RealSlmEvalMain` + scoring; a boundary
  test pinning engine-code confinement to `:app`; unit tests (scripted local HTTP server,
  connection-refused fail-closed, graph override wiring). **Changed:** `AuroCopilotGraph`
  (additive optional `slmOverride`), `DemoMain` (opt-in system property), the scorecard SLM
  row, ADR_INDEX.
- **Not changed:** any wire shape, contract-spec section, module dependency edge, or the
  `LocalModelProvider` port itself (spec §12 stays exactly as pinned). The engine adapter is
  per freeze §3 `:app` "DI wiring, nothing else" — provider selection at the composition root.
- **Model artifact:** ~3 GB GGUF (Q4_K_M), downloaded by the user, path passed via env/CLI;
  never committed. The notebooks' `unsloth/...-bnb-4bit` artifact is a transformers 4-bit
  format unusable with llama.cpp — the eval README names the exact repo/quantization to fetch.

## Migration / Risk / Validation

- **Migration:** none — additive; deterministic rungs unchanged.
- **Risk:** base (non-SFT) E2B-it may produce envelope errors (unregistered tool names, enum
  drift, missing confidence) at meaningful rates → these become REJECTED intents fail-closed
  and appear as honest eval numbers, not crashes; English may outperform ROMAN_UR/UR_SCRIPT —
  recorded, not hidden (the §29 register plan expects this); HTTP transport costs a few ms per
  turn (eval harness measures it); the deterministic CI gate stays model-free so no flake
  enters the gate.
- **Validation:** the boundary test + unit tests run in the Gradle gate; the eval harness runs
  only with a real model + server, is documented in `tools/notebooks/README.md` (where the
  notebook track already lives), and its numbers land in the scorecard with the run's
  provenance (model repo, quantization, llama.cpp build, date, machine).
