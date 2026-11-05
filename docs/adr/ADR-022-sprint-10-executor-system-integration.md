# ADR-022: Sprint 10 system integration — the `:tooling` `CommandExecutor` closes the frozen chain; verification-gated success wording

> **Amended by ADR-133 (2026-11-04):** `CommandResult.Verified` now means MATCHED only, against a baseline read, after
> bounded settling.

- **Status:** Accepted (Sprint 10 planning, roadmap §14 Phase 10 "System Integration" + §28 "Final
  Demo Scenario Set"; grounded in freeze §8's Frozen Safety Architecture, Phase 0.5 §4/§5/§7/§14,
  Phase 0.2 Part 27's module map, ADR-020 D2's OPEN note, ADR-021 D2's DESIGNED emitter rows,
  and the repo state after Sprint 9)
- **Introduced by:** Sprint 10 planning
- **Source:** this record

## Background (repo state discovered at Sprint 10 kickoff)

Freeze §8 pins the chain every command must travel — "SLM proposal → Validate → Policy →
Capability → Authorize → Execute → Observe → Verify → Respond. No shortcut may be introduced
during implementation." Roadmap §28's Final Demo Scenario Set (16 scenarios, incl. permission
denial #8, verification failure #9) presupposes that chain RUNS. After Sprint 9, every
component exists and is tested, but the **middle is unassembled in production code**:
`PolicyEngine`, `VerificationEngine`, and `CommandLifecycleTracker` have **no production
callers**; the L3 turn loop (`VoiceTurnProcessor`) stops at deterministic reply text. The
Sprint 2 integration test hand-rolls the chain per test — proof it can run, not a production
path. Two open records anticipated exactly this sprint: ADR-021 D2 (policy/permission-denial and
verification-mismatch §23 audit events are `DESIGNED — NOT YET EMITTED` because no caller drives
the gates) and ADR-020 D2's note (command-*outcome* speech stays OPEN until the L5→L7
execution/verification path exists).

## Decisions

### D1 — Build the `CommandExecutor` in `:tooling` (L5); it is the frozen chain's production caller

`:tooling`'s production dependency set stays `{ :domain, :safety }` (Part 27 + ADR-021 D3): the
executor composes only domain gates (`PolicyEngine`, `VerificationEngine`, `VehicleCommand`,
`VehicleAdapter` port), the tooling lifecycle (`CommandLifecycleTracker`), and the `:safety`
audit port. The concrete `VehicleAdapter` and `PermissionState` are **constructor-injected
ports**, caller-bound (mock in tests; the future `:app` binds AAOS/OEM) — exactly the Sprint-6
caller-binds pattern; no `:vehicle-integration` dependency enters `:tooling` production.

For one validated `ToolCall` the executor drives, in order, the freeze-§8 gates: policy
(capability/permission/authorization, §5) → NEEDS_CONFIRMATION handled as such (§7 correlation
kept for a future UI) → `VehicleCommand` carrying the `authorizationRef` FK + timestamp +
timeout → lifecycle register/advance (replay/expiry refused, §4) → `adapter.executeCommand` →
fresh observe → `VerificationEngine` against the requested target → record. Read-only (GET)
requests take the read branch (no execution, no write lifecycle).

### D2 — The executor is where ADR-021 D2's DESIGNED audit rows attach

The executor audits at the caller side of the gates it drives (ADR-021 D2's rule — `:domain`
never depends on `:safety`): `PolicyEngine` DENY with `PERMISSION_ERROR` → §23
`PERMISSION_DENIAL`; other DENY reasons → `POLICY_DENIAL` (+ invariant rows where a §4/§26 row
applies); a verification outcome other than MATCHED/CLOSE_MATCH after execution →
`VERIFICATION_MISMATCH`. Replay/expiry refusals are audited by `CommandLifecycleTracker`
itself (Sprint 8), not double-emitted. This closes both DESIGNED rows of ADR-021 D2.

### D3 — Verification-gated success wording (Phase 0.5 §14; closes ADR-020 D2's OPEN note)

§14: "The response generator cannot choose its own success state." The executor's result
exposes whether a `VerificationRecord` licenses success (`licensesSuccessClaim` — MATCHED /
CLOSE_MATCH only). Downstream response layers (the L3 responder, Sprint 6) may produce
command-*outcome* success wording ONLY from the `Verified` result; every other outcome
(`ExecutedUnverified`, `Denied`, `ConfirmationRequired`, `Refused`) maps to the existing
deterministic fallback/denial families. The repo's first-ever success wording is thereby
structurally gated behind a licensing verification state — never behind the ACK.

### D4 — The §28 demo runs on the self-contained mock-VHAL rung (roadmap §29 MVP posture)

The 16-scenario demonstration is assembled at the test rungs the dependency graph permits
(`:tooling` with `MockVehicleAdapter` via the ADR-019 test edge for the execution/verification/
permission/knowledge scenarios; the `:voice` fixture loop for the voice scenarios), each with a
printed Phase-0.7-§13-style transcript (input → intent → tool → policy → command → execution →
observation → verification → response). No `:app`/UI exists and none is invented; roadmap §29
explicitly allows a self-contained, mock-VHAL, research-grade MVP demonstration. Engine/AAOS
bindings remain post-MVP.

## Impact

- New `CommandExecutor` + result vocabulary in `:tooling` main; executor + demo unit tests;
  ADR-022 + `ADR_INDEX.md`. No `:domain`/`:safety`/module-boundary change; no engine binding;
  `:tooling` deps unchanged at `{ :domain, :safety }`.

## Migration / Risk / Validation

- **Migration:** none — additive; existing callers unaffected.
- **Risk:** confirmation UX and multi-command concurrency stay un-driven (no UI/executor
  orchestrator beyond one-call-at-a-time) — recorded; adversarial demo asserts no shortcut and
  no success wording without a licensing record.
- **Validation:** full `./gradlew test`; the §28 scenario run green; ModuleBoundaryTest pins
  unchanged and green.
