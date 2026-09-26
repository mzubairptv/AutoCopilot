# ADR-057: Production-readiness pass P8 — a spoken confirmation is answerable, and the shell still cannot invent a token

- **Status:** Accepted (2026-09-26). **Rung P8 of the production-readiness pass** (new rung,
  ADR-055 numbering).
- **Introduced by:** the audit finding the pass's gap report called a dead end: a voice turn
  that raised a §13.2 pending produced an answerable surface for TEXT turns only — the code
  stated the limitation ("a §13.2 confirmation raised by a voice turn is next-wiring work",
  ADR-045 D3's named follow-up), so a driver who SPOKE a gated command had a confirmation the
  Yes/No controls would never render and no way to answer.
- **Does NOT need an ACR.** The new `:voice` method sits beside the existing push-to-talk path
  in the same session class; the `:ui` seam gains an additive interface beside
  `PushToTalkController` (same ADR-045 D1 pattern: declared in `:ui`, implemented in `:app`,
  no dependency-set widening); `UiPushToTalkOutcome`'s new fields are additive with defaults.
  No wire shape, module edge or frozen boundary moves.
- **Amends:** ADR-045 D3 (the stated limitation is discharged), ADR-027 / spec §13.2 (the
  single-authority rule is extended to the spoken channel *by construction*, not by trust).

## Decisions

### D1 — The display facts cross the seam; the token never does

`UiPushToTalkOutcome` carries `pendingToolName` / `pendingArgumentsSummary` / `pendingLanguage`
— the same display-only facts the mapper's prompt carries — and nothing else. The correlation
token and target value stay in the voice session, where the registry put them. The first
draft of this rung **synthesized a shell-side `PendingConfirmation` with a zeroed token so the
existing Yes/No path could render** — caught in self-review and reverted before commit: a
fabricated token is precisely the out-of-band approval route §13.2 correlation exists to
prevent (ADR-027). The shipped design renders the prompt from the display facts and submits
the answer through the session-backed path.

### D2 — The answer path is session-backed, and fail-closed with nothing pending

`VoiceSession.answerPendingConfirmation(answer)` drives the delegate's `processConfirmation`
against the session's OWN held pending — the shell submits the WORD only. With no pending
held, the call throws (refused, never executed). The answer's ASR-confidence is 1.0: the gate
exists to filter misrecognized SPEECH, and a button press never passed through ASR (the same
reasoning the text path's `processConfirmation` uses). The reply returns to the shell as a
conversation turn, so the confirmation's outcome renders in the same surface as every other
turn.

### D3 — The mirror is a mirror

`lastPendingConfirmation` / `lastPendingLanguage` are refreshed from every turn outcome (set
when a turn gates, cleared when one resolves) — the registry's consume-once rule stays the
authority that retires a token; a second "yes" after consumption hits the fail-closed refusal,
which the composed-rung test pins.

## Results

- JVM gate +4 (`VoiceConfirmationAnswerTest`, in `:app` — the composed voice session is only
  nameable there; `:voice` cannot see `:app`, by design), all green; every touched module
  compiles; instrumented suite not re-run (RAM-gated).
- **Not claimed** — no device proof of the spoken-confirm-then-press flow (owed to the next
  device pass); the voice-raised prompt's L1 render reuses the text-path mapping (a scripted
  voice turn on-device produces `unsupported` on this image — the rung-27 posture — so the
  device test would need the mock rung). No frozen boundary, wire shape, module edge or
  dependency set moved — **no ACR**.
