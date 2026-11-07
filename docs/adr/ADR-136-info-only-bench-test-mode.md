# ADR-136 — INFO_ONLY bench test mode (debug only, not for driving)

**Date:** 2026-11-06
**Status:** Accepted. ACR-H4 was **explicitly accepted by the owner on 2026-11-06**, in answer to the proposal recorded
below. It does not rest on any standing or other ACR approval.
**Approval evidence:** the owner's answer "Approve, implement now" to the ACR-H4 proposal question asked in the
Claude Code session of 2026-11-06, which described this scope. That answer is the only record. There is no PR
review, signed note or other artifact in this repository; attach one here if the project requires it. If that answer
did not come from the owner, this status must read PROPOSED, and the code must not be merged.
**Built and unit-tested on the JVM on 2026-11-08; never installed.** The owner's PC ran: the default `./gradlew test
--continue` (2470 tests, 0 failed, 3 opt-in skips); INFO_ONLY `assembleDebug`, whose APK aapt2 reports as `minSdkVersion:'29'`;
INFO_ONLY `assembleDebugAndroidTest`; `:aaos-shell:testDebugUnitTest` at 178/0 both without and with bench mode; and lint at
minSdk 29 on `:aaos-shell` and `:ui-analytics` with 0 errors and no `NewApi`. No device or emulator has run any of it. The gates
table at the end records each result.
**Amends:** ADR-064 (the driving-surface lock), and the contract spec's rule on `uxMode` (spec §5, line 451, from ADR-062):
"a consumer gating on uxMode treats UNKNOWN like DRIVING, never collapses it to PARKED". `uiGateMode` makes exactly that
collapse, for the shell's UI gates only. Both are amended for one build only: INFO_ONLY, debug, opted in. The observed mode
stays UNKNOWN for the adapter, the graph, the agent and analytics, and the spec text itself is not edited. **Follows:** ADR-135
D6.

## Why

An INFO_ONLY unit (ADR-135) has no driving-state source, so its observed mode is UNKNOWN for good. UNKNOWN is
restrictive (ADR-062/063/064):
- the text field and the cockpit rail are hidden;
- Android 10 has no usable recognizer, so the app cannot be exercised on the bench at all.

The owner ruled out the shortcuts:
- treating GPS speed 0 as parked;
- silently turning UNKNOWN into PARKED;
- weakening the production lock;
- a driver's "I'm parked" confirmation.

## ACR-H4

| | |
|---|---|
| **Change** | A build-time opt-in, `-Paaos.benchMode=true`. It is active only when the flag is set, the build is DEBUG and the origin is INFO_ONLY (`benchModeActive`). When active, the shell's UI gates (text field and Send, suggestions, the cockpit rail, the shown destination, the §20 memory control) are computed from `uiGateMode(observed, bench)`. That returns PARKED **only for an observed UNKNOWN** and returns every other mode, DRIVING above all, unchanged. A persistent `BENCH TEST MODE — NOT FOR DRIVING · driving state unknown` banner (error role, own resources, own test tag) replaces the driving-mode badge on the conversation surface and on every cockpit page header. The System status line reads "Driving state: unknown — BENCH TEST MODE, text input open for stationary testing only". |
| **Reason** | Controlled stationary testing of the typed rules, RAG and the unavailable-state surfaces on the real unit, without inventing an observation. |
| **What it never changes** | The observed driving state. The adapter, the graph and the agent's context keep UNKNOWN, and `analyticsUiState.updateDrivingMode` is still fed the observed mode. So every vehicle dashboard surface keeps its own fail-closed gate and its "driving state unknown" banner, and the collapsed overview card never says "Parked". Also unchanged: capabilities, permissions, policy, execution, the tool catalog and INFO_ONLY's deny-all, no-vehicle binding. Nothing says "parked" anywhere. |
| **Isolation** | Refused at configuration time unless `aaos.vehicleSource=INFO_ONLY`. The value is closed (`true`/`false` only) and defaults to false. A bench build refuses to produce a release artifact through three independent walls. **(1) Requested task names:** `producesReleaseArtifact` matches `assembleRelease`, `bundleRelease`, `packageRelease[Bundle\|UniversalApk]`, `installRelease`, `signRelease*`, `extractApksForRelease`, `makeApkFromBundleForRelease` and `publish*Release*`. **(2) The resolved task graph** (`gradle.taskGraph.whenReady`): the same rule over every `:aaos-shell` task that will run, which catches aggregates (`assemble`, `build`, `bundle`) and abbreviations (`aR`). **(3) Release BuildConfig** pins `BENCH_MODE=false`, and the runtime also requires `BuildConfig.DEBUG`. Release unit tests and lint produce no artifact and are not refused. The release variant itself is kept, so normal release builds (without the flag) are unchanged. |
| **Impact** | `aaos-shell` only: `build.gradle.kts`, the new `BenchMode.kt`, `AuroCopilotScreen.kt` (banner, gate), `CockpitScreen.kt` (gate for rail and destination, banner in headers, bench status line), `AuroCopilotActivity.kt` (`BENCH_MODE_ACTIVE`, passed to the two screens and the System memory control), strings EN/UR. No other module changes, and a source guard pins that. PLATFORM, SIMULATED and OBD_ADAPTER builds cannot enable it, and their screens get `benchMode = false`, so their behaviour is unchanged. |
| **Risk** | A bench APK installed in a car that is then driven: text input is open while moving. Mitigations: it is debug-signed and never a release; the warning is on every page and in the System status; the build must be produced deliberately with the flag. **Residual: a person can still ignore the warning. That is why it is debug-only and labelled NOT FOR DRIVING, and why no release can carry it.** |
| **Migration** | None. |
| **Validation** | `BenchModeTest` (activation table, gate table, DRIVING never relaxed, production stays locked, System line, isolation source guards, build-script refusals), `InfoOnlyDeviceTest` (bench and non-bench cases). **None has run yet.** |

## Boundaries checked for this rung

- Dashboards: in bench mode the rail opens, but the Live, Trips and other vehicle surfaces still show their own
  "driving state unknown" gating. That is deliberate: they read the observed mode. On INFO_ONLY they would have no
  data to show anyway.
- The bench banner takes up to two lines, so it may cost the conversation list a few dp against the layout floors
  (ADR-046/050). That is acceptable for a debug bench build, and it is not measured.

## Gates (to run — none has run)

Every gate runs on GitHub-hosted runners in `.github/workflows/info-only-android10.yml` (jobs A–E), so the
developer's PC (about 1 GB free) is not needed. The two `aaos-shell` JVM tests that used to fail by design on a
non-default build (`ShellTransportConfigTest`'s PLATFORM default and `BenchModeTest`'s "bench mode off") now assert
that BuildConfig is **exactly what the run requested**. The build hands them `aaos.test.vehicleSourceRequested`
and `aaos.test.benchModeRequested`, and they pin the script defaults by text. So **no** configuration has an
expected failure, and any red test is a real one. The abbreviation `aR` was refused by the wall on 2026-11-08, with
ADR-136's message; it stays outside the CI gate because Gradle could report it as ambiguous first.

| Gate (workflow job) | Expected | Result |
|---|---|---|
| A: `./gradlew test --continue` (default build) | all pass | 2470/0, 3 opt-in skips (owner's PC) |
| B: `:aaos-shell:assembleDebug -Paaos.vehicleSource=INFO_ONLY`; packaged minSdk 29, no INTERNET; platform-API check at minSdk 29 | pass | built, minSdk 29 (PC); API check not run |
| B: `:aaos-shell:lintDebug :ui-analytics:lintDebug -Paaos.vehicleSource=INFO_ONLY` | no lint errors | 0 errors (PC) |
| B: `:aaos-shell:testDebugUnitTest -Paaos.vehicleSource=INFO_ONLY` | all pass | 178/0 (PC) |
| B: `:aaos-shell:assembleRelease -Paaos.vehicleSource=INFO_ONLY` (no bench) | builds, minSdk 29 | built (PC) |
| C: the same build, lint, API check and unit tests with `-Paaos.benchMode=true` added | all pass | build and unit tests 178/0 (PC); lint and API check not run |
| D: controls (`--dry-run`): INFO_ONLY `assembleRelease` / `bundleRelease`, bench `assembleDebug`, PLATFORM `assembleRelease` | succeed | not run |
| D: bench `assembleRelease`, `bundleRelease`, `installRelease`, `assemble`, `build` | refused, ADR-136 message in the log | `assembleRelease`, `bundleRelease`, `assemble` and `aR` refused with the message (PC); `installRelease` and `build` not run |
| D: bench on PLATFORM, OBD_ADAPTER, SIMULATED | refused, "allowed only with aaos.vehicleSource=INFO_ONLY" | PLATFORM refused (PC); the others not run |
| E: `InfoOnlyDeviceTest`, API 29 google_apis x86_64, 7in WSVGA (1024x600), normal build | 0 failed, exactly 2 skipped | not run |
| E: the same, bench build | 0 failed, exactly 1 skipped | not run |
| Guardian | CLEAR TO PROCEED | CLEAR TO PROCEED (2026-11-08) |
