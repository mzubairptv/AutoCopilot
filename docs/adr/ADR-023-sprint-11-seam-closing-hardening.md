# ADR-023: Sprint 11 seam-closing hardening — group-read L5 binding, §13.2 confirmation correlation, single-flight execution, executor-outcome response routing

- **Status:** Accepted (Sprint 11 planning + implementation; grounded in ADR-022's recorded
  seams and risk notes, spec §13.2, Phase 0.5 §5/§6/§7/§14, and the repo state after Sprint 10)
- **Introduced by:** Sprint 11 planning
- **Source:** this record

## Background (repo state discovered at Sprint 11 kickoff)

Sprint 10 (ADR-022) assembled the freeze-§8 chain into the `:tooling` `CommandExecutor` and
recorded three seams as explicitly not-gaps-in-that-sprint: (a) the MVP catalog's group-level
read tools (`get_vehicle_capabilities` / `get_vehicle_state` cap `"*"`, `get_hvac_state` cap
`"HVAC"`, `get_audio_state` cap `"AUDIO"`) had no L5 binding to concrete property reads;
(b) NEEDS_CONFIRMATION outcomes had no consumer for the §13.2 confirmation-correlation state
machine (a future-UI concern); (c) multi-command concurrency was un-driven (one-call-at-a-time
posture, recorded as a risk). Separately, ADR-022 D3's success-wording gate existed as
`TurnResponder.commandVerified`, but the production mapping of every OTHER executor outcome
onto the fallback families lived only in test code (`Sprint10ScenarioSuiteTest`'s transcript
column), not in production `:agent` code.

## Decisions

### D1 — Group reads bind at L5 through a `GroupReadExecutor` in `:tooling`

The group specifier in a read tool's `capability` field (`"*"` = whole registry; otherwise an
exact `VehicleCapability.category`) resolves against the `CapabilityRegistry` — deterministic
discovery (freeze principle 2), never the SLM/RAG/memory. The executor mints one READ_ONLY
`ToolCall` per readable+supported member and drives each through the `CommandExecutor` read
branch, so every per-capability read traverses the full gate set (policy first; no write
lifecycle; freeze §8). Fail-closed posture: an unknown or zero-member group DENIES
(`CAPABILITY_ERROR`); no value is ever synthesized — a member that fails to read reports
`Refused(OBSERVATION_FAILED)`, a member policy denies reports `Denied(denyReason)`, and one
member's failure does not sink the rest. Per-member denials are audited by the executor's read
branch (the caller that owns them, ADR-022 D2 rule) — the group executor does NOT double-emit.
The `GroupReadResult` vocabulary is internal to `:tooling`; it crosses no wire boundary and
adds no `:domain` type (a spec addition would be required before any consumer outside
`:tooling` may receive it).

### D2 — §13.2 confirmation correlation is production-realized in `:tooling`, and the re-drive satisfies exactly the confirmation gate

`ConfirmationCorrelationRegistry` holds pending confirmations keyed by
`confirmationCorrelationId`: unknown id → DISCARD (never applied to another pending entry —
the §13.2 anti-"wrong action" guarantee); single-use (consume removes; a replayed id then
discards); expiry on the injected clock (MVP constant seam, Phase 0.2 Part 3/21 posture).

`ConfirmationExecutor` consumes the pending entry and re-drives the call through the FULL
frozen chain. The re-drive passes `confirmationSatisfied = true` into `PolicyEngine.evaluate` —
a NEW additive, defaulted-to-false parameter (no wire-object change; no schemaVersion bump) —
because spec §13.2's machine says `USER_CONFIRMS(correlationId) → EXECUTE(A)`, not
re-confirm-forever: without it, a confirmable call loops NEEDS_CONFIRMATION infinitely. The
flag represents exactly the consumed confirmation and nothing else: it is set in production
ONLY by the `internal` `CommandExecutor.executeAfterConfirmation`, whose sole entry is a
`PendingConfirmationResult` that only `consume()` can produce. Every other gate re-runs in
full (capability, permission, argument validation, lifecycle, verification) — the user's "yes"
never caches an ALLOW, and the success claim stays verification-gated. Explicit denial
(`denyConfirmed`) consumes the entry, executes nothing, and audits §23 `POLICY_DENIAL`.
A new `RefusalReason.CONFIRMATION_NOT_PENDING` covers the discard arm.

### D3 — `CommandExecutor.execute` is single-flight

The whole chain — including the adapter call — is serialized on a monitor, so two concurrent
commands can never interleave lifecycle transitions. This is the MVP one-voice-at-a-time
posture (roadmap §29) made structural, closing ADR-022's concurrency risk note; it is NOT a
scheduler. The monitor is reentrant on the confirming thread (D2's re-drive re-enters through
it). Concurrency beyond this (parallel voice sessions, per-capability pipelining) remains
post-MVP and would need its own ADR.

### D4 — Executor-outcome→response mapping moves into production `:agent`

`TurnResponder.respondToCommand(result: CommandResult)` routes deterministically:
`Verified` → success ONLY via the licensed path (a non-licensing record inside a `Verified`
is structurally defused to the unverified family — defense-in-depth, never thrown past the
router); `ExecutedUnverified` → honest unverified family (Phase 0.5 §4/§14); `Denied` →
`VALIDATION_ERROR`→clarification, `PERMISSION_ERROR`/`CAPABILITY_ERROR`→unsupported, else
not-understood; `ConfirmationRequired` → confirmation-pending family (§13.2); `Refused` →
honest refusal family (no success claim, Phase 0.5 §26); `ReadResult` → per-register read-out
of the observed value (a read reports what IS; never an outcome claim). Three new per-register
templates join `RegisterTexts` (defaulted so earlier construction sites compile). No invented
success exists for any executor outcome — ADR-022 D3 now holds in production code for the
whole result vocabulary.

## Impact

- New `:tooling` main classes `ConfirmationCorrelation.kt` (registry + `ConfirmationExecutor`)
  and `GroupReadExecutor.kt`; `CommandExecutor` gains the single-flight monitor, the `internal`
  confirm entry, and one new `RefusalReason`; `:domain` `PolicyEngine.evaluate` gains the
  additive `confirmationSatisfied` parameter; `:agent` `TurnResponder` gains
  `respondToCommand` + three register templates. New test suites for all four decisions.
- No module-dependency change: `:tooling` stays `{ :domain, :safety }`, `:agent` unchanged,
  `:domain` still dependency-free. No wire-object shape change, no schemaVersion bump, no
  contract-spec edit; the group-read result type stays internal to `:tooling` (D1).

## Migration / Risk / Validation

- **Migration:** none — additive; existing callers compile and behave identically
  (`confirmationSatisfied` defaults to false; `RegisterTexts` new fields are defaulted).
- **Risk:** confirmation UX itself (who renders "please confirm", how speech "yes" is parsed)
  remains a future-UI concern — D2 delivers the correlation machine, not the dialog.
  Single-flight serializes throughput (deliberate MVP posture). Group-read membership
  depends on adapter-supplied categories; a mislabeled category denies fail-closed.
- **Validation:** full `./gradlew test` green (651 tests, 0 failures — 22 new across
  `CommandExecutorSingleFlightTest`, `ConfirmationCorrelationTest`, `GroupReadExecutorTest`,
  `TurnResponderCommandOutcomeTest`); `ModuleBoundaryTest` pins unchanged and green;
  new suites deterministic (injected clocks/ids).
