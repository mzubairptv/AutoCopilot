# ADR-058: Production-readiness pass P9 — the ASR benchmark: pre-stated gates, a real bench, and no candidate yet

- **Status:** Accepted (2026-09-26). **Rung P9 of the production-readiness pass** (new rung;
  the user's decision 2026-09-26: real speech recognition is benchmark-gated on-device,
  offline-first — the fixture ASR stays until a candidate passes).
- **Introduced by:** the audit's largest user-facing gap: the "voice-first agent" captures
  real audio but its ASR is the fixture whose transport decodes one ASCII character per
  sample's high byte — real speech decodes to garbage, which fails the model lookup and lands
  in MODEL_FAILURE. The port (`StreamingAsrProvider`) and its consumer path have existed
  since Sprint 6/25; what never existed was the way to swap the fixture for a real engine
  without abandoning the benchmark-first discipline.
- **Does NOT need an ACR.** The scaffold is new `:app` eval code beside the existing SLM eval
  entries; the `StreamingAsrProvider` port is consumed, not changed. No module edge, wire
  shape, dependency set or frozen boundary moves.
- **Amends:** ADR-041 D4's "no model selection" posture (extended to ASR: the scaffold exists
  so a selection can happen when a candidate has been measured).

## Decisions

### D1 — The gates are pre-stated, and the multilingual axis is load-bearing

Three gate families, committed BEFORE any candidate exists (the ADR-047 discipline — the rule
precedes the measurement so the measurement cannot be rationalized after):

- **WER per register**: EN ≤ 0.15, UR_SCRIPT ≤ 0.25, ROMAN_UR ≤ 0.25. The Urdu gates are the
  HARD ones by design: this platform is Urdu/Roman-Urdu first-class, and a candidate that
  wins English while failing Urdu is NOT_BINDABLE — asserted as a test, not a remark.
- **LATENCY**: p95 final-transcript latency ≤ 2s (the Phase 0.6 §16 capture→transcript
  budget), measured on the target device.
- **OFFLINE**: protocol-trace verified, no network transport — a network-backed recognizer
  violates the frozen fully-local guarantee (ADR-005) regardless of its WER.

A missing measurement is **NOT_MEASURED, never a pass** — absence of evidence is not
evidence, and the verdict enum makes that unstateable.

### D2 — The bench drives the production port against versioned fixtures

`measure()` runs a candidate through the real `StreamingAsrProvider` lifecycle
(startSession → pushAudio → endSession → transcriptions) against the fixture set, computes
WER by word-Levenshtein, and emits a `CandidateResult` whose gates are computed values, not
assertions. The fixture set lives with the harness so a candidate cannot be scored against a
kinder corpus than its predecessor (the ADR-039 D4 two-runners-agree lesson).

### D3 — Until a candidate passes, the surface must not imply real recognition

The fixture stays bound; this rung adds no UI wording change (the P12 hardening sweep owns
the surface copy), but the claim is recorded here so the next device pass knows the state:
**no candidate has run**. The named candidates (whisper.cpp / Vosk / sherpa-onnx) need a
device pass with models present; the scaffold is what makes such a run a measurement rather
than an adventure.

## Results

- JVM gate +4 (`AsrBenchmarkScaffoldTest`: bindable-everything, Urdu-gate-not-bindable,
  NOT_MEASURED-never-pass, offline-unverified-not-bindable); `:app` green.
- **Not claimed** — no candidate measured; no device run; no WER numbers of any kind exist
  for any engine; the thresholds are pre-stated constants, not tuned ones. No frozen
  boundary, wire shape, module edge or dependency set moved — **no ACR**.
