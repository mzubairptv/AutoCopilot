---
name: aaos-feature-rung
description: Build one AuroCopilot feature end to end on a low-RAM host with no emulator - inspect the repo and the ADR record, place the code in the right module without new edges, implement pure model first, cover it with JVM and Robolectric/Roborazzi host tests, look at the renders, pass every gate, get an architecture-guardian audit, fix its findings, file the ADR, and commit locally without pushing. Use when the user asks to "make other features", "add a screen/feature to the cockpit", "complete the open tasks/limitations", "implement features inspired by app X", or to finish, test and commit a post-roadmap extension rung - even if they don't say "rung" or "ADR". Not for numbered roadmap sprints (use aaos-sprint), model benchmarking alone, or one-line fixes.
---

# AAOS feature rung (no-emulator)

A rung is one coherent, reviewable step on the post-roadmap extension ladder: a few features, their
tests, their ADR, one local commit. The work is judged on three things the user keeps asking for —
it works, it is honest about data, and every claim in the report is backed by a command that ran.

This host usually has 0.4–3 GB of free RAM out of 7.4 GB. The AAOS emulator does not fit, so device
proofs are written but never run here; everything else is proven on the JVM. Never start an emulator
or AVD, and never run a command that would start one (`connectedAndroidTest`, `installDebug`).

## 1. Inspect before deciding

Start from the repository, not from the user's description of it — the user's summary is often a
commit or two behind.

```bash
git status --short && git log --oneline -5
tail -4 docs/adr/ADR_INDEX.md          # last ADR number; the next rung gets the next one
```

Then read the code you will touch and its neighbours. Prefer extending what exists over inventing a
parallel path: the analytics ports (`AnalyticsUiState`, `VehicleRepository`, `VehicleDataProvider`,
`DiagnosticsSource`, the store ports), the cockpit surfaces in `:ui-analytics`
(`CockpitSurfaces.kt`, `DashboardFeatureSurfaces.kt`, `TripTrendsSurfaces.kt`), the tokens in
`theme/AuroTokens.kt`, and the shell wiring (`CockpitScreen.kt`, `AuroCopilotActivity.initializeAnalytics`).

**Trace every figure the user asks for to its producer** before planning anything around it: which
vehicle property, metric binding, engine computation or store fills it, and whether the stock image
actually publishes it. Fields that exist but are never filled are common here (a per-trip figure whose
input signal nothing publishes); finding that early decides whether a feature is buildable, needs a
new read-only binding, or must be declined.

If the user names reference apps, research their public feature pages, pick the few features this
app's data can honestly support, and say which ones you are leaving out and why (no data source, no
licensed source, adapter-only, ACR needed). Fewer, complete features beat many half-built screens.

**When the request itself breaks a rule below** (an app-made warning threshold, an estimate with no
source, a manifest change), say so at the top of the plan, build the honest version that delivers
most of the value, and name the path to the rest — a new ADR when an earlier ADR decision is being
reversed, an ACR for a frozen boundary — so the user decides. Do not silently comply and do not just
refuse: e.g. "a coolant warning above 110 °C" becomes a vehicle-raised overheat signal plus a
labelled simulator demo, with the app-threshold option offered as an explicit ADR reversal.

## 2. Place the code — and know when it is an ACR

| Piece | Lives in | Why |
|---|---|---|
| Pure model, rules, ports | `:domain-analytics` | no Android, testable on plain JVM |
| File stores, platform/sim sources | `:vehicle-integration-analytics` | existing home of `JsonTripHistoryStore` |
| Composables + pure presentation functions | `:ui-analytics` | reads ports only, never a vehicle API |
| Wiring | `:app` `AuroCopilotGraph` (params → stores), `:aaos-shell` (session, rail) | composition root and L1 |
| A new vehicle property | `:vehicle-integration` catalog + carStubs | the only `android.car` importer |

Stay inside existing module edges. Anything that adds a module edge, a dependency on a production
classpath, a manifest permission, a wire-spec field, a tool-catalog entry, or an authorization path is
an **ACR** (freeze §15): stop and ask the user. Everything else is **ADR-recordable**. A vehicle
property bound read-only and used as telemetry/context is not a tool and not an ACR.

## 3. Honesty rules (these are the review's first questions)

- Never fabricate a reading, code, trip, warning, threshold, interval or estimate. If the data source
  does not exist, show a stated unavailable state or leave the feature out.
- A derived figure must be as precise as its inputs. Do not compute one from signals too coarse or
  unconfirmed to support it (L/100km from a 1 %-step fuel gauge and an assumed tank size, range from
  fuel level × a guessed consumption); use the vehicle's own figure or state it is unavailable. Every
  derived figure states its basis and how many records it covers.
- Only warnings the **vehicle** raises are warnings. A low numeric value is not a warning.
- Every value carries its `DataStatus`; an undeclared origin is "Current", never "Live from the car";
  an unsupported signal is never drawn as zero; a stale value is not a current fact.
- A headline never says "all clear" — the calmest honest statement is scoped ("Nothing reported").
- Simulated data stays in labelled debug builds; a SIMULATED graph writes `.simulated` sibling files.
- User-entered data is labelled as the user's ("your schedule"), and app reminder windows are on the
  user's own intervals.
- Closed enums reject unknowns; nothing is coerced to a default.

## 4. Implement

Work in this order, because each step is cheap to verify before the next one depends on it:

1. **Pure model + JVM test.** Put every rule (due states, gaps vs zeros, status tables, parsing) in a
   pure function and test it directly. Composables only draw what these functions return.
2. **Persistence**, when the feature stores user data — follow the store convention exactly:
   versioned JSON (`formatVersion`), temp-file-then-rename, **strict** decode (a wrong type fails the
   entry, never becomes a default), a lossy load keeps the original as `<file>.unreadable-backup`
   before the first overwrite, a closed `StoreProblem` kind for the UI, exception **class name only**
   (a message can carry a path). Controllers persist before they publish; I/O runs on
   `StoreDispatcher` (off main, one write at a time), read in composables via `LocalStoreDispatcher`.
3. **Surface.** Read state from ports; collect each flow once; give every section a stated empty
   state (`SectionScaffold`); 76 dp touch targets (`AuroShape.MinTouchTarget`); tokens, not literals;
   stable test tags. Gate it yourself with the driving lock — `liveShowsFullView(mode)` for parked-only
   reading surfaces, `drivingSurfaceLockFor(mode).textInput` for forms — and default an absent mode to
   `UxMode.UNKNOWN`. Do not rely on the shell's rail alone.
4. **Strings.** EN and UR in the same commit, every new key in both. Phrase counts as `Label: N` so
   lint's PluralsCandidate does not fire. Units come from resources. Append each new UR string to
   `docs/urdu-native-review-2026-10-01.md` (it is not native-reviewed — say so).

## 5. Test without an emulator

- **JVM tests** for every rule and store, including the failure paths (unknown version, malformed
  entry, save failure leaving the screen unchanged, backup written once).
- **Host render tests** in `ui-analytics/src/test/.../CockpitSurfacesHostTest.kt`: Robolectric +
  Roborazzi (test scope of `:ui-analytics` only). Build a fake `AnalyticsUiState`, render, assert on
  the semantics tree, then `capture("name")`. One `setContent` per test — change state through the
  fake (e.g. `updateDrivingMode`) instead of rendering twice.
- **Open every new PNG** in `ui-analytics/build/outputs/roborazzi/` and look at it. Renders have caught
  real bugs (a health card denying the codes it listed, an older trip titled "Latest trip"). Archive
  new renders in a new dated folder under `docs/evaluation/host-renders/` with a README saying what
  they are not (not an AAOS display, approximate theme, no rail).
- **Mutation-check** the one or two safeguards that matter most: revert the protection, confirm a
  test fails, restore it, and say so in the report.
- Device tests may be **written** (`aaos-shell/src/androidTest`) and must **compile**
  (`:aaos-shell:compileDebugAndroidTestKotlin`), but are reported as "compiled, not run".

## 6. Gates (run every one; report the numbers)

Run Gradle one task chain at a time — parallel builds exhaust this host's memory.

```bash
./gradlew test --rerun-tasks --continue -q      # --continue: a failure must not leave stale XML
python .claude/skills/aaos-feature-rung/scripts/count_tests.py   # reconcile: total/failed/skipped
./gradlew :app:run -q | grep "scenarios passed"                   # must stay 16/16
./gradlew :aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest -q   # build, never install
./gradlew :ui-analytics:lintDebug -q            # 0 errors, no NEW warnings
sh tools/verify-setup.sh && git diff --check
```

Reconcile the count: new total = previous total + the tests you added. If the arithmetic is off,
find out why before reporting. If you touched `knowledge/okf/`, regenerate the asset
(`OKF_REGENERATE=1 ./gradlew :app:test --tests '*ShippedKnowledgeBundleTest*' --rerun-tasks`) and run
`KnowledgeAnswerEvalTest`; never lower its floor — if accuracy drops, revert the content.

## 7. Guardian audit, then fix

Run the `aaos-architecture-guardian` agent on the uncommitted diff, telling it what changed and what
the gates showed. Treat its DESIGN CLARIFICATION items as real work when they touch honesty or data
safety (data loss, a stale message, zero shown as missing, a fail-open default). Fix them in a
separate pass, add a test per fix, and re-run the gates. Items you deliberately leave go into the ADR
as "Recorded, not fixed" — never silently.

## 8. ADR and commit

Draft the ADR (next number) with: status, one D-item per feature, what was fixed after the audit,
what is recorded but not fixed, privacy posture of any new store, what is owed to a device window, and
the gate numbers. `docs/adr/**` is write-gated: file it, its `ADR_INDEX.md` row and its
`GETTING_STARTED.md` ladder row only when the user says so. Commit locally only when asked (or when
the user already chose an option that includes committing), end the message with the attribution
line, and **never push**.

## 9. Report

Keep it short and verifiable: the features (one line each, with the data source), what the review
found and what you fixed, every command run with its result, tests **passed vs compiled vs not run**,
render paths, files changed, and limitations split into "needs a device" and "everything else".

## Pitfalls seen on this host

- Git Bash `sed -i` silently converts CRLF files to LF. Edit with the bundled
  `scripts/edit_preserving_newlines.py` (or Python that reads/writes with `newline=""`).
- Heredocs that contain backtick-quoted Kotlin test names can break the shell; write the script to the
  scratchpad and run it.
- A text replacement applied at several call sites with one fixed indent trips lint's
  `SuspiciousIndentation` — match each site's indent.
- `./gradlew --stop` before a model run or any memory-heavy step frees about 2 GB.
- Importing the bundled scripts writes `scripts/__pycache__/`, which git ignores but verify-setup
  reports as mirror drift. Run edit scripts with `python -B`, or delete the folder before the gates.
- A model evaluation never downloads a model; only files already on disk are measured.
