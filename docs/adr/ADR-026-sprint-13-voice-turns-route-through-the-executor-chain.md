# ADR-026: Sprint 13 — voice turns route through the executor chain (VoiceTurnProcessor delegates to CommandTurnProcessor after the ASR-confidence gate)

- **Status:** Accepted (Sprint 13 planning; grounded in freeze §3/§8/§17, roadmap §24/§25/§28,
  Phase 0.2 Part 27, contract spec §10/§11/§12, ADR-020/022/023/025, and the repo state after
  Sprint 12)
- **Introduced by:** Sprint 13 planning (user direction: close the voice-execution seam now;
  the SLM stays on the deterministic fake per the ADR-025 D2 gate)
- **Source:** this record

## Background (repo state discovered at Sprint 13 kickoff)

Sprint 12 (ADR-025) composed the full graph and closed the frozen chain for **text** turns:
`CommandTurnProcessor` runs normalize → turn → assemble → model → decode+validate → policy →
authorize → execute → observe → verify → deterministic reply, with success wording licensed
only by a `VerificationRecord` (ADR-022 D4) and §23 audits attached at every gate. The §28
demo runs 16/16 on the composed graph.

One recorded seam remained, documented in `DemoRunner.kt`'s own header and ADR-025 D4:
**voice turns stopped at the Sprint-6 reply leg.** `VoiceTurnProcessor` (ADR-020 D2, Option A)
runs normalize → turn → assemble → model → reply, and its `TurnResponder.respondTo` leg can
never execute anything — a spoken "set the temperature to 22" got a scripted
"Understood: …" reply and **the vehicle was never touched**. In a car, voice is the primary
channel; that is the largest honest gap in the composed graph.

Three facts pin the design:

1. **The executor chain is channel-agnostic past validation.** `CommandExecutor.execute`
   (ADR-022 D1) takes a validated `ToolCall` — it does not know or care whether the utterance
   was typed or spoken. Nothing in the frozen chain needs a voice-specific execution path.
2. **`:voice` depends on `:agent`'s turn API only** (Phase 0.2 Part 27; ADR-020 D2). Whatever
   change closes the seam must not add a module edge or change the `VoiceTurnProcessor`
   constructor surface `:voice` already consumes.
3. **The two processors duplicate the pipeline spine only up to the model.**
   `CommandTurnProcessor.process()` already owns normalize → startTurn → assemble → generate →
   attachIntent → route → completeTurn, including the §23 MODEL_FAILURE audit — the exact
   stages `VoiceTurnProcessor` re-implements before stopping.

## Decision

### D1 — Voice turns delegate to the production orchestrator: `VoiceTurnProcessor` gains an optional `delegate: CommandTurnProcessor?`

After the ASR-confidence gate (the voice-specific L2 concern — "was anything actually
captured?" — which opens no turn on failure, §30), a bound delegate receives the raw ASR
transcript via `CommandTurnProcessor.process(sessionId, text, language)` and its outcome is
returned as the `VoiceTurnOutcome`. From the gate onward there is **one** turn lifecycle, one
normalization pass (the `TextNormalizer` rule set is word-boundary-safe and idempotent on
canonical text, verified against its own rule table), one model seam, one validation gate, one
execution chain, one audit surface — for both channels.

- **Null delegate (default) keeps the Sprint-6 reply leg** unchanged, so every existing
  reply-only test rung (`VoiceTurnProcessorTest`, `VoiceTurnProcessorAuditTest`,
  `AdversarialTurnTest`, the `:voice` session/benchmark suites, the profiling/benchmark
  harnesses) constructs and passes exactly as before. The legacy leg remains the documented
  reply-only path; it executes nothing.
- **No new module edge, no API change:** both processors live in `:agent`'s conversation
  package; `:voice` still depends on `:agent` only and its call surface
  (`process(sessionId, text, confidence, language) → VoiceTurnOutcome`) is byte-identical.
- **Voice source stays L2:** ASR confidence, barge-in state, VAD, wake-word, audio focus, and
  TTS cancellation remain entirely in `:voice`/`VoiceSession` (§22.2 untouched — TTS cancel
  never touches any vehicle/command path). Nothing about the voice pipeline's *audio* half
  changes; only what happens *after* the transcript exists.

### D2 — The composition root binds the SAME `CommandTurnProcessor` instance for both channels

`AuroCopilotGraph` binds `voiceTurns.delegate = textTurns` — not a second orchestrator. One
composed graph has one `CommandTurnProcessor`; the voice channel is a second *entry* into it,
not a parallel pipeline. This keeps the single-flight execution lock (ADR-023 D3), the audit
log, the conversation manager, and the turn store shared across channels by construction.

### D3 — Scenario 10 upgrades at the composed rung

§28 scenario 10 (TTS interruption) keeps its barge-in machine (Speaking → USER_INTERRUPT →
TTS_CANCELLED → new Speaking, §13.4/§22) but its first turn now **executes a verified SET**
through the delegation path: the runner asserts the `Done — ` success family (wording licensed
by the `VerificationRecord`, ADR-022 D4), the commanded value on the adapter, and the barge-in
event sequence — on the same gated speaker, deterministically. The `Understood: ` reply-family
assertion is gone because that reply family is no longer what a command turn produces.

### D4 — What deliberately does NOT change

- No contract-spec change, no new wire shapes, no new tool-catalog entries, no `:domain`
  change, no change to the freeze-§8 chain itself (ADR-008 exclusion untouched).
- No voice-specific execution shortcut: there is still no path from a voice utterance to an
  execution claim that bypasses policy, lifecycle, or verification — voice now simply *has*
  the same guarded path text always had.
- The real SLM/ASR/TTS engines stay out (ADR-025 D2 gate): the fake providers are the bound
  seams; this sprint changes routing, not model bindings.
- The group-read path is NOT extended by this sprint (voice reads ride the same `readRoute`);
  the ADR-025 D5 spec-addition documentation debt is therefore not blocking here and remains
  open documentation work.

## Impact

- `VoiceTurnProcessor` (+1 optional constructor parameter, +1 delegation branch, KDoc);
  `AuroCopilotGraph` (+1 binding line); `DemoRunner` scenario 10 + header; `DemoScenarios`
  row 10. No module's build file changes; `:voice` source is untouched.
- Voice commands now produce `CommandResult` outcomes (`Verified`/`Denied`/
  `ExecutedUnverified`/`Refused`/`ConfirmationRequired`) surfaced through
  `TurnResponder.respondToCommand` — verification-gated wording for speech, same as text.
- §23 audits (MODEL_FAILURE, PERMISSION_DENIAL, POLICY_DENIAL, VERIFICATION_MISMATCH) now fire
  for voice-initiated turns through the same emitters.

## Migration / Risk / Validation

- **Migration:** none for callers — the new parameter is optional and defaults to the legacy
  behavior. `:voice` recompiles against an unchanged surface.
- **Risk:** double normalization (voice leg once, delegate again) → mitigated by the
  normalizer's idempotency (word-boundary-safe rules; canonical text re-normalizes to itself —
  covered by a test); duplicated pipeline drift if the legacy leg is "kept fresh" by hand →
  accepted: the legacy leg is a reply-only test rung, explicitly documented as not the
  production path, and the composed graph never selects it; a voice turn executed without
  verification → impossible by construction (the delegate IS the gated chain; the only
  success wording is `VerificationRecord`-licensed).
- **Validation:** new delegation test suite (verified SET through voice, unsupported/clarify/
  not-understood families, group read, low-confidence gate opens no turn, MODEL_FAILURE
  fallback); full test suite green; `:app` demo 16/16 PASS exit 0 with the upgraded scenario
  10; guardian audit (module edges, `android.car` containment, fail-closed invariants,
  no-success-without-verification).
