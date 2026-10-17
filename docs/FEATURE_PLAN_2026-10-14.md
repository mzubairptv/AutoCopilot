# Feature plan 2026-10-14 — the discovery line, the Firebase device batch, and two new ACR drafts

> **STATUS 2026-10-17:** R6 (ninth tool) landed as ADR-087 and R7 (OBD-II) as ADR-091, alongside the
> user-requested rungs ADR-088 (on-device voice), ADR-089 (profiles, activity, retention) and ADR-090 (UI).
> R5 — the device batch — is consolidated in `docs/DEVICE_SESSION_RUNBOOK.md`; the gate stands at 1782/0/0.

**Status: APPROVED DIRECTION (user decisions recorded 2026-10-14 via the three-question ruling).
No code change has been made by this document; each rung below lands through the normal loop —
implementer pass → tester pass → guardian pass → its own ADR.**

This plan takes over where `REVIEW_AND_FEATURE_PLAN_2026-10-04.md` stopped: that plan's phases 1–6
landed as ADR-071…075, and the OBD-UI feature rungs it ordered landed as ADR-076…082. The tree is
clean at ADR-082 (`4eea704`), last full gate **1609 tests / 0 failures / 0 errors**, §28 demo
**16/16**, `verify-setup.sh` PASS.

## 0. Facts the plan rests on

| # | Fact | Source |
|---|---|---|
| F1 | Tree clean at ADR-082; last gate 1609/0/0; demo 16/16 | `git status`, `git log`, GETTING_STARTED §1 ladder tail |
| F2 | The recorded, unblocked feature backlog is F-1/F-2/F-3 plus the device-window batch (F-4/F-5 and five ADRs' owed device proofs) and F-6 closures | REVIEW_AND_FEATURE_PLAN §6, ADR-076–082 "owed"/"not claimed" lines |
| F3 | ACR-A and ACR-B are **accepted** (ADR-070); F-1 has no ACR gate left | ADR-070 |
| F4 | ACR-D and ACR-E are **accepted** (ADR-070); their rungs are F-4 and F-2 with lists settled at the rungs' own ADRs | ADR-070 |
| F5 | The analytics leg runs on a deterministic rule matcher (`AnalyticsIntentMatcher`) precisely **because** there is no ninth tool; twelve closed `AnalyticsQueryKind`s; a CONTROL_GUARD keeps analytics from shadowing control turns (ADR-034 D6: prompt-level routing refuted twice, so tool routing is the only remaining model-level lever) | `agent-analytics/.../AnalyticsIntentMatcher.kt`, ADR-070 ACR-A |
| F6 | The OBD-II adapter seam — a `VehicleDataOrigin.OBD_ADAPTER` member + Bluetooth permissions — was deliberately **not** built by ADR-076 because it is a frozen-boundary change (an ACR) | ADR-076 preamble |
| F7 | The local emulator is too heavy for this host; the device window moves to **Firebase Test Lab** | user decision 2026-10-14 |
| F8 | Model evals: the LFM QAD-Q4_0 file is unmeasured (ADR-081) and the SFT declared-refusal floor owes a GPU session (ADR-047); both deferred by user decision | ADR-077/081, user 2026-10-14 |

## 1. Decisions settled (user, 2026-10-14)

| # | Decision |
|---|---|
| **G1** | The main line is **F-1 → F-2 → F-3** (capability discovery → telemetry breadth → shell cards), in ADR-070's dependency order (discovery first: ACR-E's bindings use ACR-B's scheme and ACR-A's posture). |
| **G2** | The local emulator is retired for this host. **All device-window work consolidates into one or more Firebase Test Lab sessions** under §4's deferral protocol; recorded device deferrals (rung-27 / ADR-038 / ADR-068 precedent) stay in force until then. |
| **G3** | **Draft ACR-N1 now** (ninth tool: the analytics query tool). Nothing implements until the user accepts it. Draft: `docs/adr/PENDING_ACR_DRAFTS_2026-10-14.md`. |
| **G4** | **Draft ACR-O1 now** (OBD-II adapter seam). Nothing implements until the user accepts it. Same file. |
| **G5** | **Model evals deferred both**: QAD-Q4_0 runs through the dev MCP when the user supplies the file (same decision rule as ADR-076 "Not done": replaces gemma only at gemma's bar); the SFT refusal floor waits for a GPU session. The model-selection cell stays `OPEN — MODEL BENCHMARK`. |

## 2. Rungs (one rung per record, in order)

| Order | Rung | What it delivers | Gate | Device? |
|---|---|---|---|---|
| **R0** | Re-baseline: re-run the full JVM gate + demo at today's tree so every later “+N” reconciles against a number that exists | numbers in the first rung's ADR | — | no |
| **R1** | **F-1 — capability discovery behind `VehicleAdapter`** (merge-day Order 2): a runtime discovery path (real `CarPropertyConfig` listing behind the existing seam); discovered-but-non-catalog properties surface as **context-only** bindings per accepted ACR-A; **platform-literal ids in the binding table, internal domain ids at the boundary** per accepted ACR-B — the exact scheme ADR-070 decided, not a new one. The vendor-id list is **drafted at this rung** (type/unit per id, as ACR-B requires), each entry tested against the fake VHAL, with the image-exposure column recorded `AAOS DEPENDENT` where unmeasured and *no id silently dropped* | accepted (ADR-070 ACR-A/ACR-B) — no new ACR | no |
| **R2** | **F-2 — telemetry breadth** (Order 4): additive, schema-versioned `VehicleState`/`DrivingContext` context fields per accepted ACR-E — the EV set, a gear value whose decode table **rejects unknown values** (spec §0, never defaulted), and **one shared bitmask decoder**. `DrivingContext.gear` gains its first real source, discharging ADR-054 D2's recorded null. The field list is settled **at this rung's ADR** with per-field unit-conversion tests named in the test names; every field names its source binding; a field with no live source ships absent, not defaulted | accepted (ADR-070 ACR-E) — no new ACR | no |
| **R3** | **F-3 — shell EV / telemetry / diagnostics cards**: the remaining `PORT_SCREEN_RUNG_PLAN.md` screens rendered on the existing cockpit surfaces, fed by R1/R2's discovered context; rides R1/R2's posture (surface rung, no ACR expected) | rides F-2 | Firebase |
| **R4** | **F-6 small closures**, interleaved by module rather than a rung of their own: (a) the OKF asset read off the main thread where it still is; (b) the three adapter-side `DenyReason` members once `:vehicle-integration` can produce the car-API exception text (ADR-066 D2); (c) the listener unregistration ADR-063 D5 names | none individually | no |
| **R5** | **Firebase device batch — the one device session** (§4): F-4 (ACR-D audit), F-5 (analytics dashboard proof), and every owed device proof the records name | per ACR / test-only | **yes — Firebase** |
| **R6** | **Ninth tool implementation** — only after the user accepts ACR-N1; implementation is its own rung with its own ADR and a pre-stated ship rule (ADR-047 pattern) | **BLOCKED on user acceptance** | no |
| **R7** | **OBD-II adapter** — only after the user accepts ACR-O1; implementation is its own rung with its own ADR | **BLOCKED on user acceptance** | Firebase |

**Non-goals (unchanged, from `BUILD_PLAN_2026-09-30.md` §0–§4):** no web/backend/API surface, no
network integration, no UI redesign without a device measurement, no reordering or parallelizing
rungs, and the model stays gemma-2-2b-it until a measured candidate clears its bar at the user's
decision.

## 3. Gates and definition of done (unchanged from the standing loop)

1. `./gradlew test --rerun-tasks` — count reconciled against the previous record, every module
   delta explained; instrumented results never enter the JVM count.
2. §28 demo 16/16 when wording or scripts feed the scored artifact.
3. Falsification on every new seam: break the new wiring and watch **exactly its tests** fail.
4. Guardian pass over each rung's diff ends **CLEAR TO PROCEED**; blockers fixed in a separate
   pass, never patched in the producing turn.
5. Each rung files its own ADR + ladder row.

## 4. Firebase device batch — the deferral protocol

Because the local emulator is retired (G2), every device-window item is governed by the
rung-27/ADR-038/ADR-068 deferral precedent, restated for Firebase:

- **Nothing is silently dropped.** Every owed device item stays listed with its record, and a
  rung that cannot run it today re-states the deferral with the **route named** (which Firebase
  step proves it).
- The instrumented suite (`connectedDebugAndroidTest`, currently 28+ classes green on the API-35
  automotive image) and the Maestro flows (`aaos-shell/maestro/`, seven flows **written, never
  run**, plus the ADR-078 flow) are the first Firebase payload. Whether Maestro-on-Firebase is a
  supported route is itself a **first-session fact to rule in or out** (probe, not assumption).
- The batch (owner → proving session):
  - F-4 ACR-D per-permission device audit (ACR-D) → R5
  - F-5 `AnalyticsDashboardDeviceTest` on the image → R5
  - ADR-076 owed: five-item rail re-measurement, `CockpitDeviceTest` for the new destinations, all
    seven Maestro flows, the `AAOS DEPENDENT` re-confirmation that app-level
    `CarDiagnosticManager` access stays off the image → R5
  - ADR-078: the Maestro 08 flow and its device proofs → R5
  - ADR-079: six-item rail floor → R5
  - ADR-080: pinned-section and trip-row floors → R5
  - ADR-082: range/oil exposure on the image → R5
  - ADR-068 not-claimed residue: UR-chrome layout floors; ADR-067's DENIED-badge wrap test → R5

## 5. The two ACR drafts (go together with this plan)

Both drafts follow the `PORT_ACR_DRAFTS.md` pattern — freeze §15 fields (change / reason / problem
/ impact / migration / risk / validation), one **Decision needed** line each, and nothing
implements until the user accepts:

- **ACR-N1 — the ninth tool: the vehicle-analytics query tool** (one read-only entry carrying the
  twelve closed `AnalyticsQueryKind`s as its argument; lifts the analytics leg from the parallel
  rule-router chain onto the frozen §8 chain). Drafted in
  `docs/adr/PENDING_ACR_DRAFTS_2026-10-14.md`. Discharges nothing on its own; R6 is its only consumer.
- **ACR-O1 — the OBD-II adapter seam** (`VehicleDataOrigin.OBD_ADAPTER` + Bluetooth permissions +
  a read-only ELM327-class `DiagnosticsSource`; the platform source keeps answering
  NO_APP_LEVEL_API). Same file. R7 is its only consumer.

## 6. Not claimed by this plan

- No model decision (G5 deferral), no SFT numbers, no QAD-Q4_0 verdict.
- No device proof of any kind until the Firebase session(s).
- No ninth-tool or OBD-II implementation — those are gated on your acceptance of ACR-N1/ACR-O1.
- The Urdu surface stays agent-reviewed (ADR-069 posture); a human native-speaker pass supersedes
  it row-by-row whenever it happens.
