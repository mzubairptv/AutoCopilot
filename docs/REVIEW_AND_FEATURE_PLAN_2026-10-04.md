# Plan — code review, redundancy removal, comments & documentation, and feature rungs

**Status: PLAN ONLY. No code, test, or documentation change was made to produce this document,
and none should start until the Phase 0 decisions in §9 are answered.**

Prepared 2026-10-04 on branch `sprint27-device-proof-closure`. Evidence was gathered the same day
from `git status` / `git log`, `GETTING_STARTED.md` §1 (ladder), `docs/adr/ADR_INDEX.md`,
ADR-065 / ADR-066 / ADR-068 / ADR-070, `docs/BUILD_PLAN_2026-09-30.md`, `docs/FEATURES.md`,
`tools/verify-setup.sh`, and direct scans over all **164 main-source Kotlin files (~31.3k LOC
across 15 implementation modules)**. Where this plan and an accepted ADR disagree, the ADR wins.

---

## 0. Facts the plan rests on

| # | Fact | How it was checked |
|---|---|---|
| F1 | Last verified gate: **1286 JVM tests + shell unit tests, 0 failures, 0 errors**; `sh tools/verify-setup.sh` **PASS**; `git diff --check` clean | full `./gradlew test --rerun-tasks` run in this session (pre-plan), re-confirmed at Phase 1 start |
| F2 | The working tree carries the **in-flight analytics rung**: 39 modified files (+1567/−366) + 17 untracked files, including the deleted `AnalyticsToolDefinitions.kt` and new `docs/FEATURES.md` | `git status --short`, `git diff --stat` |
| F3 | **Zero `TODO`/`FIXME`/`HACK` markers** anywhere in Kotlin sources | `grep -rn "TODO\|FIXME\|HACK" --include=*.kt` → 0 hits |
| F4 | **No static-analysis or doc tooling**: no detekt, ktlint, spotless, dokka, no `allWarningsAsErrors` | grep over root build script + `gradle/` + every module build script |
| F5 | **No module README files** — documentation is deliberately centralized (`docs/`, `AGENTS.md`, the aaos-* skills, `docs/FEATURES.md`) | `ls */README.md` → none |
| F6 | Duplicated utterance literals across **5 files in 2 modules**: `agent/slm/FakeSlmProvider.kt`, `app/demo/{DemoRunner,DemoScenarios,DemoSlmScripts}.kt`, `app/eval/RealSlmEvalMain.kt` (e.g. `"temperature 22 pe set kar do"` ×7, `"turn on the interior lights"` ×5) | literal-frequency grep over `*/src/main` |
| F7 | Unit conversion exists in **two modules**: `agent-analytics/Units.kt` (narration display units, C↔F) and `ui-analytics/AnalyticsPresentation.kt` (`MPS_TO_KPH` card formatting) | targeted grep; no third site, no shared owner |
| F8 | **Three vehicle fakes at three layers**: `FakeVehicleHardware` + `FakeCarPropertyManager` (`:vehicle-integration` JVM), `FakeVhalHarness` (`:aaos-shell` androidTest) | file listing; ADR-038 D2 pins the harness design |
| F9 | The prior pass in this session already removed real dead code: `TripInsights`, `AnalyticsValue.Duration`, `SeriesSummary.unit`, `PeriodSummary.period`, `Units.milesToKm/kmToMiles`, the duplicate `displayMagnitude` conversion, `AnalyticsToolDefinitions.kt` (never registered), 10 root build logs, `.workbuddy-ai/` | session record; do **not** redo |
| F10 | Merge-day orders 2–4 are **unblocked** (ADR-070: ACR-A, ACR-B, ACR-D, ACR-E accepted 2026-10-01) in dependency order **discovery → telemetry**; nothing is implemented by the acceptance | `docs/adr/ADR-070-port-acrs-accepted.md`, `MERGE_DAY_ACR_BLOCKERS.md` |
| F11 | The analytics rung has **no ADR and no ladder row**; its `AnalyticsDashboardDeviceTest` was **written but never run** | `docs/adr/` listing, `GETTING_STARTED.md` §1, no instrumented results for it |
| F12 | Host limits: ~7.4 GB RAM (emulator + model do not co-fit), AVD is `ro.build.type=user` (gear stimulus `SecurityException`-gated), Windows host with **CRLF working-tree files** | ADR-062/068 records; `file`/git line-ending warnings |

---

## 1. Constraints that shape the plan (standing rules, not preferences)

1. **The architecture is frozen.** Any tension on a frozen boundary (dependency direction, layer
   spine, SLM/deterministic split, contract-spec gap, safety-critical tool request) is *escalated
   to the user with draft ACR content*, never resolved inside this plan (freeze §15).
2. **One rung at a time: implement → test → guardian audit → report.** Audit findings are fixed
   in a **separate turn** from the one that produced them. This host has no subagent runner, so
   the three roles run as three clearly-labelled passes (per `aaos-sprint` skill).
3. **Every phase ends on the same gates**: `./gradlew test --rerun-tasks` (count reconciled
   against F1's 1286), `sh tools/verify-setup.sh`, `git diff --check`, and a guardian verdict of
   `CLEAR TO PROCEED`. Wording/demo changes additionally re-run the §28 demo (16/16 is a
   **committed, scored artifact**).
4. **Writes to `docs/architecture/**` and `docs/adr/**` need the user's ACR decision first.**
   This plan file and other `docs/*.md` working documents are not gated.
5. **Documentation stays centralized** (F5): "add documentation" here means KDoc comments,
   `docs/FEATURES.md` rows, ladder/ADR rows, and skill updates — **not** a README per module,
   which would duplicate `FEATURES.md` and the architecture skill.
6. **Line endings**: preserve the working tree's CRLF on edit (convert after write, as prior
   passes did).

---

## 2. Phase 0 — preconditions (small, blocking)

| ID | Step | Done when |
|---|---|---|
| P0-1 | Re-run the full gate to re-confirm F1 on today's tree | `1286+/0/0` + `verify-setup.sh` PASS recorded here |
| P0-2 | Answer **D1** (§9): land the in-flight analytics tree (F2) *before* any review/feature work touches the same files | either (a) the tree is committed as its own record after a guardian pass, or (b) the user defers and Phase 1 reviews it as uncommitted work |
| P0-3 | Answer **D2** (§9): disposition of the four root screenshots (`shot01.png`, `shot10.png`, `shot-analytics-1.png`, `shot-p3.png` — the last is cited by ADR-068) | decision recorded; files moved/deleted/kept |
| P0-4 | Raise the two **record discrepancies** to the user rather than editing ADRs silently: (i) analytics rung has no ADR/ladder row (F11); (ii) ADR-042's "streaming leg has no production caller" is now stale — `decodeProgress` **is** bound at `AuroCopilotActivity.kt:713` | user decides whether the corrections become ACR-gated ADR amendments |
| P0-5 | Mark `docs/BUILD_PLAN_2026-09-30.md` **CONSUMED** (its own status says the Urdu/rung-0′ work was finished as ADR-068/069), same pattern as `PORT_SCREEN_RUNG_PLAN.md` | doc status line updated |

---

## 3. Phase 1 — Review the existing code

**Method.** A read-only, whole-tree audit in dependency order (L9 → L1: `:domain` → `:tooling` →
`:agent`/`:agent-analytics` → `:memory`/`:rag`/`:safety` → `:vehicle-integration`(+`-analytics`) →
`:voice` → `:ui`(+`-analytics`) → `:app` → `:aaos-shell`), one module per pass, findings recorded
with the Phase 0.7 §21 vocabulary (**BLOCKER / non-blocking / refuted claim**) and each carrying
file:line evidence. Fixes never happen in the pass that found them.

**Eight review dimensions per module:**

1. **Freeze conformance** — the 10 freeze-blocker smells, the 9 fail-closed invariants, the
   declared dependency set vs actual imports (`ModuleBoundaryTest` already guards the edges; the
   review checks what a guard *cannot* see: runtime-reflection, string-loaded classes, build
   script drift).
2. **Contract conformance** — every wire-boundary type carries `schemaVersion: Int`, closed enums
   reject unknown values, naming matches `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`.
3. **Redundancy** — dead/unreferenced declarations, duplicated logic, duplicated literals,
   near-duplicate test fixtures (candidate list in §4).
4. **Fail-closed correctness** — every new failure path answers with absence/refusal, never a
   default (the analytics narrator and turn leg were audited for exactly this in the prior pass;
   the same lens now moves to modules the prior pass did not touch).
5. **Comment/KDoc quality** — public API covered, comments state *why and limits* (the repo's own
   convention), no comments that restate code, no commented-out code (delete it instead).
6. **Test honesty** — assertions pin behaviour, not implementation; guards are falsifiable (was
   each guard verified by breaking it?); no test asserts something vacuous (ADR-034 D6 class).
7. **Duplication between EN/UR resources and reply registers** — cross-locale key parity and
   wording-table drift (`AnalyticsRegisterTexts`, `values-ur/strings.xml`).
8. **Documentation truth** — does every KDoc claim match the code (the "documented-behaviour the
   code does not implement" smell ADR-065 caught)? Do `FEATURES.md` rows match the tree?

**Tooling (optional, decision D3):** add **detekt in report-only mode** (no CI gate) to surface
unused members, duplications and long methods mechanically. It is a build-tooling change — new
library, so it is **announced and recorded** per ADR-065 D8's precedent ("recorded because no
guard polices it") and touches no module edge, wire shape or policy path. If declined, dimension
3 runs on scripted usage scans instead (a declaration with zero references outside its own file
and tests is flagged for deletion, then proven dead by removing it and running the gate).

**Output artifact:** `docs/CODE_REVIEW_2026-10-04.md` — findings table, classification, and the
disposition of each (fixed-in-a-later-turn / accepted-with-reason / refuted). This file is not
gated; it is the input the guardian pass re-checks at the end.

---

## 4. Phase 2 — Remove redundant code

**Rules:** delete only what a usage scan **and** the full gate prove dead; one *class* of removal
per commit; never touch a scored artifact (demo scripts, eval reports) without re-scoring it;
record every accepted duplication that is kept and *why*.

| # | Candidate | Evidence (F#) | Proposed action | Risk / note |
|---|---|---|---|---|
| R1 | Shared utterance literals across demo/eval/fake scripts | F6 | Extract **only within `:app`** into one fixture object (`DemoUtterances`), consumed by `DemoRunner`/`DemoScenarios`/`DemoSlmScripts`/`RealSlmEvalMain`. `FakeSlmProvider` lives in `:agent` and **cannot** depend on `:app` — if sharing across that edge is needed, it belongs in a `:agent`-level fixture both can reach, otherwise leave it duplicated | Demo scripts feed the scored §28 transcript: re-run demo (must stay 16/16) after any extraction |
| R2 | Unit conversion in two modules | F7 | Review for a single owner: `:domain-analytics` is the natural home for *conversion constants* (m/s→kph, C→F); `:agent-analytics Units.kt` and `:ui-analytics` formatting then consume. **Only if no module edge moves improperly** (`:ui-analytics`/`:agent-analytics` → `:domain-analytics` must already be declared) | If an edge would be added, that is a boundary change → escalate, do not do it |
| R3 | Three vehicle fakes | F8 | **Keep** — three layers (adapter JVM, CarPropertyManager JVM, VHAL device) is deliberate (ADR-038 D2). Review only for duplicated *tables* (id/metric lists) that could drift from `AaosCapabilityCatalog.DEFAULT`; if any fake copies the catalog by hand, bind it to the catalog instead | A copied table that drifts makes assertions silently vacuous |
| R4 | Shell label-test boilerplate | 9 label test files in `:aaos-shell/src/test` | Check for a shared assertion helper; extract if it removes repetition without hiding which label failed | Cosmetic; low value, do last |
| R5 | Dead declarations across all modules | F4 (no tooling) | Scripted zero-reference scan → delete proven-dead `private`/`internal`/`public` members; re-run full gate per batch | The prior pass already cleaned the analytics modules (F9) — this extends the method to the other 12 modules |
| R6 | Redundant/outdated docs | F5 | `BUILD_PLAN_2026-09-30.md` → CONSUMED (P0-5); check `PORT_ACR_DRAFTS.md` / `MERGE_DAY_ACR_BLOCKERS.md` remain records (keep — they are *records*, not stale docs); ensure `FEATURES.md` has no row contradicting the tree | Never delete an ADR or an ACR record |
| R7 | Commented-out code, dead branches, unreachable `else` arms | Phase 1 dimension 4/5 | delete or, where the branch documents a fail-closed refusal, convert into a test-pinned refusal | Prefer converting to a test over deleting where the path is a safety refusal |

---

## 5. Phase 3 — Comments and proper documentation

**KDoc/comment pass (per module, after that module's Phase 1 findings are dispositioned):**

- **File headers** state purpose, layer position, and which rung/ADR introduced the file (the
  convention already visible across `:app`/`:agent`).
- **Public API KDoc** on every public/internal type and function: *why it exists, what it refuses,
  what it does not guarantee* — never restating the signature (repo convention, see
  `RagOrchestrator`, `ConsentGatedMemoryStorage` for the house style).
- **Inline comments only at decision points** (fail-closed branches, frozen-rule citations like
  "spec §7", ADR references). No narration comments.
- **Delete commented-out code**; keep no stale `// TODO` (F3's zero must survive the pass — a new
  TODO means the work was not planned, it was parked in a comment).
- **Cross-boundary types** get their contract spelled out per the `aaos-contract-spec` skill.

**Documentation updates:**

| Artifact | Update | Gated? |
|---|---|---|
| `docs/FEATURES.md` | add/adjust rows for every rung that lands during this plan (it is explicitly a living document) | no |
| `GETTING_STARTED.md` §1 ladder + `docs/adr/ADR_INDEX.md` | one row per landed rung | **yes — ACR decision** |
| A new ADR per rung (incl. one for the analytics rung itself) | one per rung | **yes — ACR decision** |
| `.claude/skills/*` then mirrored byte-identically to `.cursor` `.zcode` `.verdent` `.agents` | when a rung changes the architecture map | no, but `tools/verify-setup.sh` must PASS afterwards |
| `README.md` | only if a feature rung changes what the README claims | no |
| Module-level READMEs | **explicitly NOT created** — would duplicate F5's centralized docs | — |

**Comment-quality checks (mechanical, cheap):** `grep` for new `TODO/FIXME` (must stay 0),
`git diff --check` (whitespace/CRLF), `verify-setup.sh` (doc paths, frontmatter, cross-host
parity).

---

## 6. Phase 4 — Adding more features (each feature is its own rung)

Features are taken **only from the repo's own recorded, unblocked backlog** — this plan does not
invent scope. Dependency-ordered per ADR-070 ("discovery first: ACR-E's bindings use ACR-B's
scheme and ACR-A's posture"):

| Order | Feature | What it delivers | ACR status | Prerequisite |
|---|---|---|---|---|
| **F-1** | **Capability discovery behind `VehicleAdapter`** (merge-day Order 2) | `CapabilityRegistry.refresh` path with runtime `CarPropertyConfig` discovery; discovered-but-non-catalog properties readable **as context, never as tools** (ACR-A); platform-literal id in the binding table, internal domain id at the boundary (ACR-B) | **accepted** (ADR-070) | Phase 0 |
| **F-2** | **Telemetry breadth** (Order 4): EV property set + gear table + one shared decoder | additive, schema-versioned context fields (ACR-E); `DrivingContext.gear` gets its first real source (the null there is ADR-054 D2's recorded honesty); feeds `:vehicle-integration-analytics` metrics | **accepted** (ADR-070) | F-1 |
| **F-3** | **Shell EV / telemetry / diagnostics cards** | the remaining screens `PORT_SCREEN_RUNG_PLAN.md` named, rendered on the existing dashboard; layout floors re-measured, device proof | rides F-2's posture (no new ACR expected — a surface rung) | F-2 + a device window |
| **F-4** | **ACR-D per-permission device audit** | the standing device-pass rung: forced permission state + counted decision, `DEVICE_PROOF` lines guardian-checked | **accepted** (ADR-070) | a device window |
| **F-5** | **Analytics dashboard device proof** | run the already-written `AnalyticsDashboardDeviceTest` on the API-35 image (F11) | none needed (test-only) | a device window |
| **F-6** | **Small code-side closures already owed in records** | (a) move the OKF asset read **off the main thread** (ADR-065 "not claimed"); (b) the three adapter-side `DenyReason` members once `:vehicle-integration` can produce the car-API exception text (ADR-066 D2); (c) listener unregistration (ADR-063 D5 "owed and named") | none individually | Phase 1 findings may re-order these |
| F-7 | **Human/external-gated (listed so the plan is honest about what it cannot run)** | analytics rung ADR + ladder row (§9 D1); registering analytics wire-queries as tools — **a ninth tool name is a guardian blocker**, ACR-only (ADR-070 ACR-A); ASR/TTS/VAD benchmark candidates (P9 scaffold exists, no candidate run); SFT declared-refusal floor (ADR-047, Colab numbers); native-speaker Urdu review | **requires the user** | — |

**Explicit non-goals** (from `BUILD_PLAN_2026-09-30.md` §0–§4, still true): no web/backend/API
surface, no network integration, no new tools beyond the frozen eight, no UI redesign without a
device measurement, no reordering or parallelizing rungs.

**Sequencing note:** Phases 1–3 are host-local (JVM only) and can proceed module-by-module
interleaved with F-6; F-1/F-2 are JVM-verifiable; F-3/F-4/F-5 need a device window (emulator does
not co-fit with the model on this host — schedule them as one session, as ADR-068's run did).

---

## 7. Gates and definition of done

A phase is done only when **all** hold:

1. `./gradlew test --rerun-tasks` green, test count reconciled against the previous baseline
   (delta explained per module, as every ADR's validation section does).
2. `sh tools/verify-setup.sh` PASS.
3. `git diff --check` clean; CRLF preserved; no new `TODO/FIXME`.
4. A **guardian pass** over that phase's diff ends `CLEAR TO PROCEED`; any `ARCHITECTURE
   BLOCKER(S) FOUND` goes back as fixes in a **separate turn** and the guardian re-runs.
5. §28 demo re-run **16/16** if reply wording, demo scripts or eval fixtures changed.
6. For a feature rung: its ADR written and ladder row added — **after** the user's ACR decision.

## 8. Risks and limits stated up front

- The uncommitted tree (F2) is another writer's live work; re-check `git status` immediately
  before staging and never stage what was not reviewed (standing hazard note).
- Untracked files deleted (logs, `.workbuddy-ai/`) are **not** recoverable via git.
- No device run is claimed anywhere in this plan until a device session actually happens; JVM
  green does not substitute (ADR-038/064 discipline).
- detekt (if chosen) is report-only: it must not be quietly promoted into a gate, and its rule
  set may need per-file baselines on first run — those baselines are findings, not suppressions.
- Dedupe in demo/eval scripts can silently invalidate committed scores; every such change carries
  a demo re-run.

## 9. Decisions needed from you

| ID | Decision | Default if you say "go with the plan" |
|---|---|---|
| **D1** | The in-flight analytics tree (F2): commit it as its own record first (guardian pass → commit → then start Phase 1), and do you want its **ADR + ladder row** filed (gated, needs your ACR decision)? | commit first; file the ADR (yes) |
| **D2** | The four root `shot*.png` screenshots: delete, or move under `docs/evaluation/`? | keep `shot-p3.png` (cited by ADR-068), delete the other three |
| **D3** | Add detekt report-only for the review, or keep the review purely scripted/manual? | add it, announced per ADR-065 D8 |
| **D4** | Which feature rungs to schedule after Phases 1–3: F-1 → F-2 → F-3 as the main line, with F-4/F-5 batched into one device window? | F-1 → F-2 → (F-6 interleaved), device window for F-3/F-4/F-5 |
