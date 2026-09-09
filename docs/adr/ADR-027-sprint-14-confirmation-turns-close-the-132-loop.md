# ADR-027: Sprint 14 — Confirmation turns close the §13.2 loop at the composed rung

- **Status:** Accepted (Sprint 14, 2026-09-09)
- **Context:** Sprint 11 (ADR-023 D2) built the §13.2 confirmation machinery in `:tooling` —
  `ConfirmationCorrelationRegistry` (single-use, discard-on-mismatch, expiry-on-clock) and
  `ConfirmationExecutor` (re-drive from policy with `confirmationSatisfied = true`;
  `denyConfirmed` with the §23 POLICY_DENIAL row) — but it was proven only at the `:tooling`
  test rung, exactly like the executor chain before Sprint 12 (ADR-022) and voice routing
  before Sprint 13 (ADR-026). At the composed rung a `CommandResult.ConfirmationRequired`
  produced the confirmation-pending reply while its correlation was silently dropped: no
  "yes" in any conversation could re-drive a pending command. The Sprint 14 audit also found
  the pending entry was *never registered* on the main path (`registerPending` had no
  production caller).
- **Decision:**
  - **D1 — the pending arm registers and carries.** `CommandTurnProcessor`'s SET route, on a
    `ConfirmationRequired` outcome, registers the pending entry (decision + toolCall) with the
    bound `ConfirmationCorrelationRegistry` and carries the additive turn-outcome field
    `pendingConfirmation: PendingConfirmation?` (`correlationId`, `toolName`,
    `argumentsSummary`, `targetValue` — the re-drive's verification target, exactly the value
    the original request carried, never re-invented). The outcome's `result` is null on this
    arm (nothing executed); the reply stays the ADR-023 D4 confirmation-pending family.
    Unbound registry → structural-defect throw (fail closed).
  - **D2 — the confirmation turn is a deterministic state-machine entry, never an SLM turn.**
    `processConfirmation(sessionId, utterance, pending, language)` classifies the answer
    against a CLOSED exact-match set (EN / Roman Urdu / Urdu script affirmations and
    negations). CONFIRM consumes the pending entry and re-drives the FULL frozen chain from
    policy via `ConfirmationExecutor.executeConfirmed` (every gate re-runs — the "yes"
    satisfies exactly the confirmation gate, never a cached ALLOW); the reply wording is
    whatever the re-driven outcome licenses. DENY consumes and acknowledges via the new
    `TurnResponder.confirmationDenied` family (nothing executed; POLICY_DENIAL audited by the
    executor's `denyConfirmed`). NOT_A_CONFIRMATION runs the ordinary full pipeline in the
    same turn slot; the registry keeps the entry until consumed or expired on the injected
    clock (ADR-023 D2 — no "yes?" loop). The classification set is closed per spec §0:
    unknown text is never coerced to an answer; extending it is a code change, not model
    behavior.
  - **D3 — one §13.2 authority per graph, both channels.** `AuroCopilotGraph` binds a single
    `ConfirmationCorrelationRegistry` + `ConfirmationExecutor`; the text processor receives
    them and the voice processor delegates (ADR-026), so both channels ride the same machine.
    The voice path (added in the post-audit fix pass, after the guardian flagged the text-only
    wiring as a D3 overclaim): `VoiceTurnOutcome` carries the same additive
    `pendingConfirmation` field, and `VoiceTurnProcessor.processConfirmation` applies the SAME
    ASR-confidence gate first (a mis-heard answer must never confirm a vehicle command — gate
    opens no turn and consumes nothing), then passes through to the delegate's deterministic
    confirmation entry. The voice leg adds no confirmation logic of its own; the closed-set
    classification, registry consume, and re-drive all live in `CommandTurnProcessor`.
  - **D4 — no wire-boundary change.** `PendingConfirmation` is an in-process L2→L3
    turn-outcome channel (same posture as `GroupReadOutcome`, ADR-025 D5): pinned here, no
    `schemaVersion` per ADR-015's scope, `:domain` gains no type, the `:tooling` registry and
    `CommandResult` vocabulary stay internal. The closed answer set is register content,
    not a wire shape. If the turn outcome ever leaves the process, it gains `schemaVersion`
    at that point.
- **Alternatives considered:** routing confirmation answers through the SLM as intents
  (rejected — §13.2 correlation is a deterministic state machine; an SLM in the loop would
  make "yes" guessable and the anti-wrong-action guarantee unprovable); a per-session pending
  slot in the processor (rejected — the registry already owns single-use/expiry/match
  semantics; duplicating them invites drift); carrying the whole `PolicyDecision` on the
  outcome (rejected — the L1 surface needs the id and a summary, not policy internals).
- **Impact:** `CommandTurnProcessor` (+ `processConfirmation`, classification set, pending
  arm), `TurnResponder` (+ `confirmationDenied` family and per-register texts, defaulted —
  additive), `AuroCopilotGraph` (registry + executor binding). No module-dependency change,
  no contract-spec change (the §13.2 machine was already pinned; this composes it), no new
  tool-catalog entries (ADR-008 untouched), demo set unchanged at 16 scenarios.
- **Migration / Risk / Validation:** additive and defaulted — existing constructions compile
  unchanged. Risks: a pending confirmation expiring mid-conversation is answered by the
  ordinary pipeline (the user may need to repeat the request — accepted MVP posture, recorded
  in D2); the closed answer set is fixture-grade register content pending the Phase 0.6
  l10n track (same disclaimer as `RegisterTexts`); voice confirmation answers depend on ASR
  transcribing the answer verbatim (the confidence gate protects against mis-transcription
  slipping through as a confirm). Validation: composed-rung suite (yes → verified with
  licensing record; no → denied + audited; garbage-while-pending → ordinary turn, entry
  stays pending; replayed/expired id → discard), full suite green, demo 16/16 unchanged.
