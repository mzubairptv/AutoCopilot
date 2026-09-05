# ADR-021: Sprint 8 hardening — `:safety` module (security audit, privacy controls, at-rest seam), emitter interpretation, prove-and-seam scope

- **Status:** Accepted (Sprint 8 planning, roadmap §26 — "security hardening / privacy controls /
  offline audit / performance profiling / failure injection"; grounded in Phase 0.5
  §4/§20–§23/§26–§28, Phase 0.2 Part 27's module map, Phase 0.7 §11/§12, roadmap §12's Phase-8
  list, and the repo state after Sprint 7)
- **Introduced by:** Sprint 8 planning
- **Source:** this record; it creates the frozen-but-unbuilt `:safety` module and pins the
  interpretation questions the frozen docs leave open at the module/emitter boundary

## Background (repo state discovered at Sprint 8 kickoff)

Roadmap §26's five items map onto content that is **already structurally implemented** across
Sprints 1–7: command authorization references (`VehicleCommand.authorizationRef`, non-nullable),
replay protection and expiry (`:tooling` `CommandLifecycle`), confirmation correlation
(`PolicyDecision.confirmationCorrelationId`), stale-state status (`VehicleState.status`
FRESH/STALE/UNKNOWN), bounded graph execution (`GraphBounds` — step/retry/context-expansion caps,
zero tool-call edge), and per-store memory deletion (`:memory`). Phase 0.5 §27's Security Review
Checklist is therefore not a "write the hardening code" backlog — it is a **prove** backlog, with
two real gaps:

1. **No audit/logging seam exists anywhere** (no `SecurityEvent`, no log store, no content
   policy). Phase 0.5 §23 requires auditable security events; §22 requires privacy-preserving
   log content; `CommandLifecycle`'s KDoc already anticipates "the structured-logging seam";
   `SlmOutputDecoder`'s KDoc already routes decode-failure detail "for the deterministic layer's
   audit".
2. **The frozen module map (Phase 0.2 Part 27) lists a `:safety` module — L6, depends on
   `:domain` only — that has never been built.** Roadmap §26 is its scope.

Also relevant: `PolicyEngine`/`VerificationEngine` (:domain) and `CommandLifecycleTracker`
(:tooling) have **no production callers today** — they are exercised by tests only. The only
assembled production path is L3 (`VoiceTurnProcessor` → `ConversationManager` →
`LocalModelProvider` → `SlmOutputDecoder`). No composition root (:app) exists yet.

## Decisions

### D1 — Build the frozen `:safety` module (L6) now; `:domain`-only, pure JVM

Part 27 names `:safety — L6 — depends on :domain only; nothing depends on :safety except
:tooling/:domain callers`. Sprint 8 creates it (additive — the module map already reserves it)
and gives it exactly the Phase 0.5 content that owns it:

- **Security-event audit (§23):** closed `SecurityEventType` vocabulary (the seven §23 classes),
  `SecurityEvent` records, and a bounded, local, privacy-aware `SecurityAuditLog` port with an
  in-memory bounded implementation. ADR-015 applies — `SecurityEvent` is a cross-boundary value
  and carries `schemaVersion`.
- **Privacy controls (§20):** §20's *Diagnostics* control scope is realized as the bounded audit
  store's view/reset seams (it is the diagnostic data of the system). The **four** L4 stores stay
  four per Phase 0.4 §11–§15 (conversation/preference/vehicle/agentic — their per-store
  view/clear/delete seams already exist from Sprint 5). No fifth `:memory` store is added; a
  cross-module privacy-audit test proves each §20 scope (Conversation / Preference / Vehicle /
  Diagnostics) can view/clear/reset through its real store.
- **At-rest encryption (§21):** the *seam only* — an `AtRestEncryptionProvider` port plus a
  loudly-labeled non-production placeholder so consumers can compile against the contract. The
  cryptographic implementation details are Phase 0.5 §28 `OPEN — EXPERIMENT REQUIRED`; the audit
  records them as such, never as a shipped protection claim.
- **Content policy (§22):** documented on the audit seam — default diagnostic entries carry only
  the §22 field kinds (intent category, selected tool, policy outcome, capability result,
  verification result, latency, error code); the never-log list (raw audio, full transcripts,
  sensitive personal details, location traces) is enforced structurally by `SecurityEvent` having
  **no free-text field** — only closed enums, closed codes, and correlation ids.

### D2 — Emitter interpretation: the deterministic managers that observe decision outcomes consume `:safety`

Part 27's "nothing depends on :safety except :tooling/:domain callers" is read as: the
deterministic gates that *produce* or *observe* refusal/security outcomes may depend on `:safety`.
`:domain` never does (it is below `:safety`; a dependency would cycle), so `PolicyEngine` and
`VerificationEngine` stay pure — their denials/mismatches are audited by their **callers**.

Sprint 8 wires emitters (all an optional `audit: SecurityAuditLog? = null` constructor parameter —
no behavioral change when absent) at exactly these boundaries:

| §23 class | Emitter (module) | Production status |
|---|---|---|
| `REPLAY_REJECTED` | `CommandLifecycleTracker` register-collision (`:tooling`) | gate; test-exercised until the executor lands |
| `POLICY_DENIAL` (invariant `EXPIRED_COMMAND`) | `CommandLifecycleTracker.denyForExpiry` (`:tooling`) | gate; test-exercised until the executor lands |
| `MALFORMED_TOOL_OUTPUT` | `SlmOutputDecoder` decode rejection (`:agent`) | production path (fake and real providers decode through it) |
| `MODEL_FAILURE` | `VoiceTurnProcessor` `SlmProviderException` catch (`:agent`) | production path |
| `UNEXPECTED_GRAPH_TERMINATION` | `MultiSourceAgentGraph.execute` on FAILED/TIMEOUT terminals (the runner-owning layer that holds `AgentGraphRequest.turnId`; `:agent`) | gate; test-exercised until the orchestrator lands |

`PERMISSION_DENIAL` and `VERIFICATION_MISMATCH` event *classes* exist in the closed vocabulary
but have **no emitter yet** — no production caller drives `PolicyEngine`/`VerificationEngine`.
This mirrors the Sprint 6 precedent (`BargeInEvent` shipped un-driven by design, ADR-020 D3):
their emitters attach at the executor that will call the policy/verification gates, and the
record is **DESIGNED — NOT YET EMITTED (no production caller)**, never fake-wired.

### D3 — No relocation

Existing Sprints 1–2 machinery stays where it was built (`PolicyEngine`/`VerificationEngine` in
`:domain`; `CommandLifecycle`/`IntentValidator` in `:tooling`; state machinery in `:domain`).
`:safety` is purely additive; nothing moves. `ModuleBoundaryTest` dependency pins update to match:
`:safety` → `{ :domain }`; `:tooling` → `{ :domain, :safety }`; `:agent` → `{ :domain, :tooling,
:memory, :rag, :safety }`.

### D4 — `SecurityEventType` is closed at §23's seven classes; §4/§26 invariant rows audit under the denial family with an invariant code

No new top-level event classes are invented. Phase 0.5 §4/§26 invariant refusals that §23 does
not name (expired → DENY, stale → REFRESH/DENY, capability/permission unknown → DENY,
invalid argument → DENY, missing authorization → DENY, policy/capability-registry unavailable →
fail closed) audit under `POLICY_DENIAL`/`PERMISSION_DENIAL`/`REPLAY_REJECTED` with a closed
`SecurityInvariant` code transcribed verbatim from §4/§26. The adversarial suite drives each
§26 failure-mode row and asserts the pinned default response (Phase 0.5 §26 table) — that is how
the hardening is *proven*, with or without an emitter on the row's gate.

### D5 — Performance profiling is a deterministic-leg harness, not an evaluation

Roadmap §26's "performance profiling" is delivered as pure-JVM measurement of the deterministic
legs (context assembly, graph run, decode, hybrid retrieval, memory ops) with latency recorded in
the §22 field shape. Phase 0.5/roadmap §20 latency budgets stay `TARGET — NOT MEASURED`; the real
SLM/ASR/TTS benchmarks, RAM profiling, and model-selection scorecards are Sprint 9 / Phase 0.6
(roadmap §27, Milestone G). No model-dependent latency claim is made.

## Impact

- New module `:safety`; `settings.gradle.kts`; `ModuleBoundaryTest` pins updated (D3).
- `:tooling` and `:agent` gain optional audit sinks on the four emitter boundaries (D2).
- New adversarial / privacy / offline-audit / profiling tests; no production behavior changes
  when the audit parameter is absent.
- `docs/adr/ADR_INDEX.md` registry row added.

## Migration / Risk / Validation

- **Migration:** none — additive only; all new parameters default to `null` (no-op), so existing
  call sites compile and behave identically.
- **Risk:** the two un-driven gates' emitters (replay/expiry, graph terminal) fire only when a
  future executor drives them — mitigated by the adversarial tests asserting the *outcomes* at the
  gates directly, and by the honest DESIGNED-NOT-YET-EMITTED record.
- **Validation:** full `./gradlew test`; `ModuleBoundaryTest` green with the D3 pins; the Phase 0.5
  §27 checklist run as the sprint's exit evidence with Phase 0.7 §21 classifications.
