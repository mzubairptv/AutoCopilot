# ADR-020: Sprint 6 voice-loop clarifications (L2→L3 language seam, reply leg, shape placement)

- **Status:** Accepted (accepted by the project owner via directive to draft this record and
  run Sprint 6, 2026-09-05); D2 Option A (deterministic register-adaptive responder) was the
  option selected by the project owner.
- **Introduced by:** Sprint 6 planning (roadmap §24 — "ASR, TTS, VAD, push-to-talk. Then
  integrate language handling."); grounded in Phase 0.3 §2.1/§19–§31, Phase 0.2
  Part 3/14/15/24/27, contract spec §10/§11/§12, and the current repo state after Sprint 5
- **Source:** this record; decisions pin behavior the frozen docs leave unnamed at the
  L2/L3 boundary and name Sprint 6's Milestone-F reply leg

## Background (repo state discovered at Sprint 6 kickoff)

Roadmap §17 Milestone F ("voice → ASR → agent → TTS") presupposes an L3 reply: the Voice
subsystem turns a transcript into a turn and must get response text back to synthesize.
Sprint 5 left no such path: the agent graph's KDoc states `answer_generate` is deliberately
outside orchestration and "happens behind the existing `LocalModelProvider` port in the L3
pipeline" — but that L3 pipeline leg (a Response Generator) was never built. The
`ConversationManager` turn API (spec §10) has **no production callers** (tests only), so
`:voice` is its first consumer. All voice-shaped types (`VoiceInput`, `Transcription`,
`SpeechOutput`, `BargeInEvent` — spec §11) exist only as spec text; `Language` and the
`ASR_ERROR`/`TTS_ERROR` error types already live in `:domain`.

## Decisions

### D1 — The L3 turn API is Sprint 6's L2→L3 boundary and gains an additive language channel

Phase 0.2 Part 27 pins `:voice — L2, depends on :agent's turn API only`. That turn API is
`:agent`'s `ConversationManager` (`startTurn(sessionId, utterance)` per spec §10). Sprint 6's
language handling (Phase 0.2 Part 14: Language ID runs on ASR text; §24 pipeline ASR →
language metadata → normalization → SLM) requires the detected register to cross into L3.
Pinned:

- `startTurn` gains an additive optional `language: Language?` parameter; the returned
  `ConversationTurn` (spec §10 record) gains an additive optional `detectedLanguage:
  Language?` field. ADR-015 governs: additive optional field, **no schemaVersion bump**.
  Existing call sites (tests, text-input callers) are unaffected — `null` means "no voice
  metadata (text input)".
- `ConversationTurnSummary` gains `utteranceLanguage: Language?` so the utterance channel
  that actually reaches the SLM (the last summary in the pack) carries the register that
  intent-language and response-register selection default from (Phase 0.2 Part 15
  normalization placement preserved: LangID at L2, normalization before the SLM at L3).
- Fail-closed rule: `null` language is never coerced to `EN`. Consumers that need a register
  treat `null` as "unknown", which resolves via the §29 response-language priority chain —
  the SLM-declared `Intent.language` remains authoritative once produced.
- No other spec §10 field changes. The spec §11 note in `ConversationWire.kt` about a
  possible future `:domain` promotion of turn shapes is **not** triggered: `:voice` consumes
  these through `:agent`'s `api` surface; promotion happens only when a second module needs
  them (recorded in D3).

### D2 — Sprint 6's reply leg (voice → agent → TTS text)

**DECIDED (Option A, project-owner selected 2026-09-05): a deterministic, register-adaptive
L3 responder.**

- Roadmap §6 names a Response Generator as an L3 component; it was never assigned to a
  sprint's explicit list (Sprint 4 §22 = provider/structured generation/context assembly/
  conversation manager). Milestone F cannot close without some reply source. Pinned scope for
  Sprint 6 (Option A): a small deterministic responder that renders reply text from the
  verified turn outcome + `Intent.responseMode` using localized per-register template tables
  (Phase 0.2 Part 21 template-key pattern applied to replies; §29 register priority: explicit
  request > utterance language > conversation language > preference > TTS availability).
- **No-success-claim rule applies with force:** the responder can only verbalize what is
  verified. Because the L5→L6→L7 execution + verification path is not wired end-to-end yet,
  Sprint 6's responder emits only: clarification requests, unsupported-capability /
  permission-denied framing, low-confidence repeat requests, and read-only answers backed by
  the capability registry. Vehicle-command success wording remains structurally impossible
  (not just forbidden) until verification wiring exists (roadmap §30.6).
- SLM-generated free-form natural-language replies (knowledge answers, conversational text)
  stay **OPEN — REQUIRES BENCHMARK**, deferred to the sprint that binds the reply path to the
  model; nothing in this ADR claims they ship in Sprint 6.

**Option B (considered, rejected):** defer the reply leg entirely — Sprint 6 ships
`:voice` up to the turn seam with no responder; Milestone F's agent→TTS text is left to a
later sprint. Cost: milestone F stays open and the voice loop has no honest end-to-end
assertion.

**Option C (considered, rejected for §24):** additionally wire the full L3 turn
pipeline (Intent validate → policy → capability → execute via `VehicleAdapter` port → verify)
so the responder can speak verified command outcomes. Architecturally sound (all components
exist behind their ports) but pulls the final-integration spine forward and roughly doubles
Sprint 6; recorded here so it is a conscious later decision, not an accident.

### D3 — Voice wire shapes (§11) live in `:voice`, not `:domain`, until a second consumer exists

Spec §11 pins `VoiceInput`/`Transcription`/`SpeechOutput`/`BargeInEvent` shapes
field-for-field with `schemaVersion`; `Language` already lives in `:domain` and is reused.
`:voice` (L2) is the only module that produces/consumes these in Sprint 6 (`:ui`/`:app` do
not exist yet), so — mirroring the `ConversationWire` placement precedent — the shapes are
realized in `:voice` with `CURRENT_SCHEMA_VERSION`/`requireSchemaVersion` discipline
(ADR-015). If a second module needs them later, promote to `:domain` via a new ACR at that
point; no promotion now. The `BargeInEvent` shape is realized but **un-driven**: the
orchestration that emits it (VAD-during-speech → cancel → new ASR session) is roadmap §25
(Sprint 7). Provider ports (`StreamingAsrProvider`, `TtsProvider`, spec §12) live in the
consuming module `:voice` exactly as `LocalModelProvider` lives in `:agent`.

## ACR fields (freeze §15)

- **change** — D1: two additive optional fields on `:agent` turn shapes + an optional
  parameter on `startTurn` (spec §10/§11 gain sentences on acceptance). D2: Sprint 6 builds a
  deterministic register-adaptive L3 responder with verified-safe replies only (option
  recorded). D3: new `:voice` module per Part 27 realizing spec §11/§12 shapes/ports in-module
  (`api(project(":agent"))` only). No `:domain` changes beyond existing types; no
  schemaVersion bumps.
- **reason** — Milestone F and §24's "integrate language handling" name work at the L2/L3
  boundary whose contract the frozen docs leave at the level of prose ("L3 turn API"),
  leaving the language channel, the reply source, and the shape home unspecified.
- **problem with frozen architecture** — spec §10's turn API has no language field and no
  production caller to anchor the seam; spec §12 pins an intent-only `LocalModelProvider`
  with no reply method (so a reply leg cannot be "the model talking" without misusing a
  pinned port); Part 27 names `:voice`'s dependency but not which existing class is the turn
  API or where §11 shapes are realized.
- **impact** — D1: additive edits to `ConversationTurn`/`ConversationTurnSummary`/
  `startTurn` + KDoc citing this record; existing tests untouched (defaults preserve
  behavior). D2 (Option A): new small responder + per-register template tables + tests; no
  existing behavior touched. D3: new module, build wiring, boundary-guard updates in
  `ModuleBoundaryTest`.
- **migration** — D1 lands with Sprint 6's implementer pass; spec §10/§11 sentence edits land
  with acceptance of this record. D2/D3 land with the Sprint 6 implementation.
- **risk** — low. D1 is additive with a fail-closed null rule; D2 speaks strictly less than
  future wiring will allow (no regression surface, and §30.6 is structurally honored); D3 is
  a new leaf module with a single allowed production edge.
- **validation** — D1: turn carries the detected language; null path tests (text input).
  D2: responder tests per register + per §30 failure class; no-success-claim tests (a
  command with no verification record yields no success wording — assertable). D3:
  `ModuleBoundaryTest` (voice deps = `:agent` only; no android.car/LangGraph/vehicle-execution
  imports) + the module's own deterministic tests.
