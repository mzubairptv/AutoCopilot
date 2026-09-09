# ADR-025: Sprint 12 composition rung — `:app` composition root, thin `:ui`, runnable §28 demo on the mock-VHAL rung, all model seams mocked

- **Status:** Accepted (Sprint 12 planning; grounded in freeze §3/§8/§17, roadmap §22/§28/§29/§31,
  Phase 0.2 Part 26/27, contract spec §10/§12, ADR-020/021/022/023/024, and the repo state
  after Sprint 11)
- **Introduced by:** Sprint 12 planning (user direction: build the composition rung now; where
  the SLM is required, bind the existing deterministic fakes and integrate the real engine
  later)
- **Source:** this record

## Background (repo state discovered at Sprint 12 kickoff)

Sprints 1–11 closed the deterministic spine: every layer L2–L8 exists as tested Kotlin, the
freeze-§8 chain (policy → authorize → execute → observe → verify) is closed by the `:tooling`
`CommandExecutor` (ADR-022), group reads and confirmation correlation are bound (ADR-023),
audit emitters attach at the executor and the L3 boundaries (ADR-021 D2), success wording is
verification-gated (ADR-022 D4 / ADR-017), and the offline guard is structural (Sprint 8). The
§28 Final Demo Scenario Set (16 scenarios) has so far been demonstrated **only as test
transcripts** (`Sprint10ScenarioSuiteTest`).

Three facts pin this sprint's scope:

1. **No composition root exists.** ADR-021: "No composition root (`:app`) exists yet";
   ADR-022 D4: "No `:app`/UI exists and none is invented". `settings.gradle.kts` includes 9
   pure-JVM modules; AGP has never been applied; there is no Android module and no emulator
   loop yet.
2. **Every model-backed port already has a deterministic fake.** `FakeSlmProvider` (`:agent` —
   raises on unseen utterances, never guesses), `FakeStreamingAsrProvider` / `FakeTtsProvider` /
   `FakeWakeWordDetector` (`:voice`), `MockSlmOutput` (`:tooling`), `HashingEmbeddingProvider`
   (`:rag`). `OnDeviceSlmProvider` (`:agent`) is a fail-closed shell (`modelHandle == null` →
   `SlmProviderException`). Nothing in the frozen chain branches on *which* provider implements
   a port (freeze principle 10).
3. **The real-model gate is the ADR-024 data track.** Its frozen-test metrics feed the
   scorecard (rule §30.7) before any engine binding; that work is in flight in the notebooks,
   not in Kotlin.

## Decisions

### D1 — Sprint 12 builds the composition rung: `:app` (pure-JVM composition root) + `:ui` (thin presentation layer)

- **`:app`** (freeze: "thin entry point, DI wiring, nothing else") — a pure-JVM module that
  constructor-wires the entire frozen graph: `AaosVehicleAdapter` over `FakeVehicleHardware`
  (the Sprint-3 "AAOS adapter + Fake VHAL" rung, JVM-proven; `MockVehicleAdapter` is the
  fallback if the `android.car` stub classpath fights the pure-JVM app), the `:tooling`
  executor chain, `:agent`'s `ConversationManager` / `ContextAssembler` /
  `MultiSourceAgentGraph` / `TurnResponder`, `:safety` audit, `:memory` / `:rag`, the `:voice`
  session, and — per D2 — every model port bound to its fake. The wiring is exposed as a
  plain constructible graph factory (not only a `main()`), so the future shell module (D4)
  can reuse it without touching this module's pure-JVM posture. No Android dependency, no
  AGP: this rung stays on the JVM test rungs (Phase 0.2 Part 26) exactly like Sprints 1–11.
- **`:ui`** (L1, Part 27: `:ui → :agent` only, read-only surfaces; NEVER
  `:vehicle-integration`) — the presentation state/event layer: screen state derived from the
  pinned §10 turn shapes (`ConversationTurn`, `VerificationRecord`, response text from
  `TurnResponder` — ADR-020 D2 register-adaptive families, ADR-023 executor-outcome
  routing), a vehicle-state snapshot surfaced through the agent's read path (never a direct
  adapter touch), and a **shell port** (`UiHost`-shaped interface) that the future AAOS
  activity implements. `:ui` renders nothing this sprint; the demo runner in `:app` is the
  "screen".

### D2 — Every model-backed port binds to the existing deterministic fakes at the composition root; the real SLM/engine binding is a LATER sprint, gated on the ADR-024 scorecard

| Port | Bound in Sprint 12 | Later (Sprint 13+, gated) |
|---|---|---|
| `LocalModelProvider` | `FakeSlmProvider` (scripted; raises on unseen) | trained Gemma 3n E2B through `OnDeviceSlmProvider` after scorecard bars are met |
| `StreamingAsrProvider` | `FakeStreamingAsrProvider` | engine binding, same gate |
| `TtsProvider` | `FakeTtsProvider` | engine binding, same gate |
| wake-word | `FakeWakeWordDetector` | engine binding, same gate |
| `EmbeddingProvider` | `HashingEmbeddingProvider` (deterministic) | real embeddings (Phase 0.6 §22 DATA row) |

`OnDeviceSlmProvider` is **unchanged** — it stays the fail-closed production path and the
composition root simply does not select it yet. No llama.cpp / LiteRT / engine code appears in
Sprint 12. Rationale: building the composition root against the fakes proves every non-model
integration (wiring, lifecycle, state flow, audit, offline, scenario coverage) now, without
waiting on model artifacts; swapping the provider later is exactly the replaceability the
freeze guarantees (principle 10, ADR-006).

### D3 — The §28 demo becomes a runnable artifact: `:app` `main()` walks the 16-scenario Final Demo Scenario Set and exits non-zero on any failure

The `Sprint10ScenarioSuiteTest` transcripts graduate from test-only proof to a runnable demo:
a `main()` (shared scenario definitions, deduplicated with the suite) drives the full
16-scenario set — EN/RU/UR/MIXED commands, relative/contextual, capability query, unsupported,
permission denial, verification failure, TTS interruption, ambiguous, multi-turn, RAG
knowledge, preference, offline, LangGraph multi-source — through the composed graph on the
mock-VHAL rung. Voice-bearing scenarios run through `VoiceSession` (fake ASR script → VAD /
wake word → agent → fake TTS); the rest through the text turn API. The runner writes a
JSON-lines transcript (scenario id, intent, expected outcome, actual outcome, PASS/FAIL). Success wording comes **only** from `VerificationRecord`
(ADR-022 D4); `CLOSE_MATCH` is a caveat, never success (ADR-017); a scenario that claims
success without verification FAILS the run. The transcript header prints that all model seams
are mocked (honesty rule — mirrors ADR-024 D2's `source: synthetic` discipline).

### D5 — Group-label reads bind at the L3 seam through the Sprint 11 `GroupReadExecutor` (ADR-023 D1 exercised — spec addition ACR accepted 2026-09-09, filed in the contract spec §10/§15)

The frozen catalog's READ_ONLY tools all carry GROUP capability specifiers (`"HVAC"` /
`"AUDIO"` / `"*"` — spec §3.1, Tool.kt keeps the spec's own wording); concrete property ids
appear only on writable entries. A single-capability GET cannot serve them (policy DENies a
category label — ADR-023 D1 is precisely the binding that closes that seam). So
`CommandTurnProcessor`'s read branch routes through `GroupReadExecutor`: the group resolves
against the `CapabilityRegistry` (deterministic discovery, freeze principle 2), one READ_ONLY
`ToolCall` per readable+supported member runs the executor's gated read branch, and the
per-member outcomes ride the turn outcome as `GroupReadOutcome` (observed = null for a
denied/refused member — never a synthesized value). Nothing is executed, no single
`CommandResult` exists for a group read, and the reply is the read register ("Currently — …").

**Escalation — recorded gate, not a silent change:** ADR-023 D1 pins the `GroupReadResult`
vocabulary internal to `:tooling` ("a spec addition would be required before any consumer
outside `:tooling` may receive it"). The Sprint 12 orchestrator IS that outside consumer.
There is no other path for the frozen §28 capability-query scenario at the composed rung
(the SLM envelope names `get_hvac_state`, whose frozen capability is the `"HVAC"` group).
This ADR therefore records the crossing as a decision of THIS sprint and flags the required
INTERFACE_SCHEMA_CONTRACT_SPECIFICATION addition (a `:domain`-free, L3-internal read-out
shape) as an ACR for human sign-off — either accept the crossing as scoped here, or direct a
replacement design (e.g. an ACR for a pinned read-out wire shape) before Sprint 13. The
guardian audit's `ARCHITECTURE BLOCKER` verdict on this item is expected and is part of the
sprint's honest output.

> **Decision (recorded 2026-09-09):** the human **accepted the crossing as scoped here** —
> the Sprint 12 group-read branch stands as implemented (fail-closed `requireNotNull`
> binding, denied members carried with `observed = null`, never synthesized). The
> INTERFACE_SCHEMA_CONTRACT_SPECIFICATION addition (pinning the L3 read-out shape) remains
> open documentation debt and should be filed before the Sprint 13 composition rung extends
> the group-read path further.
>
> **DEBT CLOSED (2026-09-09):** the required spec addition is filed —
> `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION` §10 now pins
> `GroupReadOutcome { capabilityId: String, observed: Value? }` (the L3 group read-out
> member, fail-closed semantics) and §15 records the ACR bullet. The `:tooling`
> `GroupReadResult`/`GroupEntry` vocabulary stays internal to `:tooling`; consumers outside
> `:tooling` receive the §10 shape only. (Sprint 13 did not extend the group-read path —
> its voice delegation rides the same `readRoute` unchanged — so this filing precedes any
> such extension, as the decision required.)

### D4 — The AAOS shell (first AGP module) is OUT of Sprint 12; `:ui` defines its port now

A Compose-for-Automotive activity, the emulator rung, and benchmark environment B (Phase 0.6
§3) arrive in a later sprint that also needs the human's Android Studio / AVD setup
(GETTING_STARTED §3). The shell lands as **its own module — not `:app`** — implementing
`:ui`'s port and reusing `:app`'s graph factory, so `:app`'s pure-JVM demo posture survives
that rung. `:ui` ships the shell port + state model so the shell sprint is pure rendering.
Recorded here so the next rung is a conscious decision, not an accident (the same
prove-and-seam pattern as ADR-021 D2 / ADR-020 D3).

## Impact

- `settings.gradle.kts` gains `:app` and `:ui`; two new module dirs. `:app` is the ONE allowed
  fan-in (it may depend on every module); `:ui` depends on `:agent` only via `api()`-exposed
  types. No other module gains an edge — the guardian's module-graph check enforces this.
- No contract-spec change, no new wire shapes, no new tool-catalog entries (ADR-008
  safety-critical exclusion untouched), no changes to `:domain` or the freeze-§8 chain.
  EXCEPTION: D5's group-read seam crosses ADR-023 D1's `:tooling`-internal gate at the L3
  call site — recorded in D5 as the spec-addition ACR pending the human's decision.
- New runnable demo artifact + transcript output (repo-carried scenario definitions shared
  with `Sprint10ScenarioSuiteTest`).
- ADR-024's D5 separation (data/eval track vs deterministic CI) is unaffected; the scorecard
  is not touched by this sprint.

## Migration / Risk / Validation

- **Migration:** none — additive modules; existing modules untouched except where a test
  transcript is deduplicated against the shared scenario definitions.
- **Risk:** `:ui` state model drifts from the pinned §10 shapes → mitigation: map only from
  spec shapes, tests assert field names; `:app` ballooning past "thin" → guardian smell scan
  (Part 27 edges, no logic-in-wiring rule); fake-bound demo misread as real-model proof →
  transcript header + D2's gate stays binding (rule §30.7).
- **Validation:** `./gradlew build` + full test suite green; `:app` demo `main()` exits 0 with
  16/16 scenarios and the transcript asserts verification-gated wording; guardian audit ends
  `CLEAR TO PROCEED` (module edges, `android.car` containment, closed enums, fail-closed
  invariants, no success-without-verification).