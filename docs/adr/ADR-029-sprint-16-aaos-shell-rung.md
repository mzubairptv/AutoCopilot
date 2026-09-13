# ADR-029: Sprint 16 — AAOS emulator/shell rung: two-tier composition and the `:aaos-shell` Android entry module

- **Status:** Accepted (Sprint 16, 2026-09-13)
- **Introduced by:** Sprint 16 planning (user direction: start the AAOS emulator/shell rung;
  the ADR-025 D4 shell gate and the "AAOS emulator/shell rung waits on your Android
  Studio/AVD setup" note in GETTING_STARTED are resolved by an existing Automotive AVD
  on this machine)
- **Source:** this record

## Background

Sprint 12 (ADR-025) composed the entire frozen graph in `:app` as a pure-JVM constructible
factory and deliberately left two gates closed: the real SLM (opened in Sprint 15, ADR-028)
and the AAOS shell/emulator rung. The vehicle-side stack for that rung already exists and is
JVM-tested: `AaosVehicleAdapter`, `AaosCarConnection`, `AaosCapabilityCatalog`,
`FakeVehicleHardware`, and the build-time `android.car` stubs in `:vehicle-integration`
(Sprint 3, 111 tests). What has never existed is the DEVICE LEG: an installable APK running
on an AAOS image against the real `CarService` + reference VHAL, with a Compose shell
rendering the `:ui` presentation state.

The environment reality checked out before this record: an Automotive system image
(API 35-ext15, Android 15, `android-automotive-playstore`) boots on this machine,
`dumpsys car_service` answers, and `/system/framework/android.car.jar` (1,389,137 bytes)
was pulled byte-exact from the running image — the compile-time artifact IS the runtime
artifact, eliminating the usual stub-vs-runtime drift risk.

## Decisions

### D1 — Two-tier composition: portable factory + platform entry

`AuroCopilotGraph` stays the ONE composition root of the frozen graph — unchanged, pure
JVM, no Android imports. The new **`:aaos-shell`** module is a thin Android entry point
that *depends on* `:app` and constructs the graph with the real rung bindings
(`AaosVehicleAdapter` over `Car.createCar(context)`). This is an additive reading of
Phase 0.2 Part 27's "`:app` is the one allowed fan-in": the dependency direction still
terminates in the composition tier (`:aaos-shell` → `:app` → everything), no production
module now depends on `:aaos-shell`, and the layer spine is untouched. The alternative —
moving the factory into `:aaos-shell` — would fork the composition root and was rejected.

### D2 — AGP 9.4.0, Kotlin 2.4.10 unchanged, JVM gate preserved

`:aaos-shell` applies AGP `com.android.application` 9.4.0 (the latest stable line; AGP 9.4.0
requires Gradle >= 9.6.0, and the wrapper is pinned to 9.6.0) and the existing Kotlin
JVM/serialization toolchain. AGP is applied ONLY in `:aaos-shell/build.gradle.kts`; the other
eleven modules stay `java-library`/`kotlin-jvm`.
`./gradlew test` remains the deterministic gate and its test COUNT is unchanged (750 tests,
0 failures) — but its *character* does shift once an AGP module joins the build; see
"Known deviations and follow-ups" below, which records this honestly rather than claiming
the gate is untouched.
`:aaos-shell` carries NO android.car classpath entry — see the D3 amendment below.

### D3 — android.car at compile time comes from the runtime image

`aaos-shell/libs/android.car.jar` is pulled from the booted AVD via adb and pinned in the
repo. Provenance (image version, pull date, size/sha) is recorded in the module's build
script. The Sprint 3 build-time stubs in `:vehicle-integration` stay untouched and
build-time-only; the shell uses the REAL API jar against the REAL service at runtime.

**Amendment (guardian audit, Sprint 16 close-out).** The jar is *pulled and pinned as
provenance*, but it has **no consumer** and is deliberately **not** on `:aaos-shell`'s
classpath. The original plan put it there via `compileOnly(files("libs/android.car.jar"))`
so the shell could hold a `CarPropertyManager`-typed value through inference. The guardian
flagged that as a violation of Phase 0.2 Part 27 (DECIDED): *":vehicle-integration … this is
the ONLY module allowed to depend on android.car"* (ADR-010, freeze principle 8). The
violation was load-bearing, not cosmetic: `aaosVehicleAdapterFromContext` originally returned
the **concrete** `AaosVehicleAdapter`, whose primary constructor takes
`() -> CarPropertyManager`, so the shell had to resolve that type to type-check the call.

The fix is at the source: the factory now returns `:domain`'s **`VehicleAdapter` port**.
The android.car type is consumed entirely inside `:vehicle-integration` (where the stubs
live) and never appears in the factory's ABI, so `:aaos-shell` needs no android.car
classpath entry at all and the `compileOnly` dependency is dropped. The frozen boundary is
therefore **not** changed and **no ACR is required** — the earlier draft of this ADR
asserted that without earning it; this amendment earns it.

The jar file is retained under `aaos-shell/libs/` as the recorded provenance of the
compile-time/runtime artifact parity check (D3's original observation: the pulled jar is
byte-identical to the runtime artifact). It is inert — nothing depends on it.

### D4 — The shell is a thin L1 surface: text input, verification badge, CarUxRestrictions-aware

`AuroCopilotActivity` binds `AuroCopilotGraph` with the `AaosVehicleAdapter` rung, drives
turns through the existing `CommandTurnProcessor`/`VoiceTurnProcessor` APIs, and renders
via the existing `:ui` `UiStateMapper`: current conversation, current vehicle state, and
the verification result of the last command. Glanceable, large touch targets, minimal text
(respecting `CarUxRestrictions` when driving). Text input only this sprint — on-device
voice capture is a later rung. The SLM seam binds the default deterministic fake on-device;
the real-model path (llama-server) is NOT reachable from the emulator and stays an env-C
tool (a device-local LiteRT binding is a future sprint).

### D5 — Proving is on-device: §28 demo + instrumented tests + VHAL observation

**Status of this decision: PLANNED, not yet executed.** The instrumented-test sources
(`aaos-shell/src/androidTest/`) do **not** exist as of the Sprint 16 close-out — the module
ships `src/main` only, and the declared `androidTestImplementation(libs.androidx.test.junit /
runner)` dependencies are currently unused. The JVM gate proves the composition and the
adapter's JVM behaviour, not the device leg.

The intended proof, when it runs: the §28 16-scenario set on the emulator through the real
CarService rung (transcript recorded with the rung labelled honestly);
`connectedDebugAndroidTest` covering graph boot on-device with the AAOS adapter, one verified
SET through the full chain, one read, and fail-closed behaviour when a component is
unavailable; and the VHAL panel (or adb property injection, given the Play-image root
limitation) demonstrating live state change observed through the adapter's subscription path
(the ADR-019 reactive seam on real CarService).

The device leg is picked up by **Sprint 17**, which needs the same instrumentation for the
device-local SLM rung — see ADR-030.

## Impact

- **New:** `:aaos-shell` module (AGP application, Compose for Automotive UI),
  `aaos-shell/libs/android.car.jar` (pulled artifact — retained as provenance, **not** on any
  classpath; see the D3 amendment), `AaosVehicleAdapterFactory.kt` in `:vehicle-integration`,
  ADR-029 (this file).
- **Changed:** `settings.gradle.kts` (include), `gradle/libs.versions.toml` (AGP + compose
  versions), `gradle/wrapper/gradle-wrapper.properties` (Gradle 9.6.0),
  `ModuleBoundaryTest` (its android.car and carStubs scans now cover `:aaos-shell`),
  `AuroCopilotScreen.kt` (the `CLOSE_MATCH` caveat — see D6 below), ADR_INDEX.
- **Not changed:** any frozen boundary, wire shape, or the portable factory; the Sprint 3
  stub discipline in `:vehicle-integration`; `:vehicle-integration` remains the only
  android.car importer.

### D6 — the L1 verification badge carries the `CLOSE_MATCH` caveat

The guardian audit caught a contract violation on the highest-stakes surface:
`AuroCopilotScreen`'s verification badge rendered any licensing record as unqualified
`"VERIFIED"`. `licensesSuccessClaim` is true for `MATCHED` **or** `CLOSE_MATCH`
(`VerificationEngine.kt:98-99`), so a close match — e.g. requested 22.0, observed 21.5 —
displayed as plain success. ADR-017 and spec §8 require `CLOSE_MATCH` to be worded as a
caveat, never as unqualified success (Phase 0.3 §15.5's worked example; `TurnResponder`
already honours this in the reply text). The badge is the label a driver actually reads, so
the rule was being dropped exactly where it matters most.

Fixed in `AuroCopilotScreen.kt`: the badge now branches on the verification **state** —
`MATCHED` keeps the unqualified success wording, `CLOSE_MATCH` renders as
`CLOSE MATCH — requested … · observed … (close, not exact)` in a distinct (non-success,
non-error) colour, and every other state stays `MISMATCH/FAILED`. This is a local rendering
fix inside `:aaos-shell`; no wire shape, `:ui` model, or frozen contract changed.

## Migration / Risk / Validation

- **Migration:** none — additive module.
- **Risk:** AGP/Gradle/Kotlin matrix friction (mitigate: AGP 9.4.0 is the stable line built
  for this Gradle; fallback documented if the toolchain objects); Compose-for-Automotive
  dependency weight (mitigate: the shell is deliberately thin, no CAL dependency this
  sprint); Play-image root limits blocking VHAL panel edits (mitigate: adb `cmd
  car_service inject-vhal-event` or a test APK path; worst case the demo uses the mock
  adapter on-device for the injection scenario and the real adapter for the verified-chain
  scenarios, recorded honestly); emulator resource pressure during 16 scenarios (mitigate:
  the demo batch runs are the JVM gate's job — on-device runs the same set once).
- **Validation (as executed):** `./gradlew test` green at 750 tests / 0 failures;
  `:aaos-shell:assembleDebug` builds (verified by the module's compiled output);
  `ModuleBoundaryTest` extended to cover `:aaos-shell`; guardian audit run at close-out,
  whose two blockers (the android.car classpath leak and the `CLOSE_MATCH` badge) are fixed
  in this revision. **Not yet executed:** `connectedDebugAndroidTest` and the on-device §28
  transcript — see D5 and the deviations below.

## Known deviations and follow-ups

Recorded at Sprint 16 close-out from the guardian audit, so they are tracked rather than
silently shipped. None of them moves a wire shape, a contract, or a layer edge in the sense
freeze §15 means. Deviation 2 is the honest exception worth naming: it adds a module to the
DECIDED module map and creates a new L1→L8 edge, so it is ACR-adjacent rather than provably
inside the existing decisions. It is recorded and flagged as a follow-up rather than
asserted away.

1. **The JVM gate's *character* changed, though not its count.** `settings.gradle.kts` now
   includes an AGP module, so every `./gradlew test` configures AGP, which requires a
   resolvable Android SDK at configuration time (`sdk.dir` in `local.properties`, which is
   gitignored). A fresh clone or CI host without the Android SDK can no longer run the
   "pure-JVM" gate. The test count is unchanged (750) and the gate is green on this machine.
   Follow-up: either exclude `:aaos-shell` from the root `test` invocation, or document the
   SDK as a prerequisite of the gate.

2. **The shell straddles two roles the frozen design kept separate.** ADR-025 D4 recorded
   the shell as a module *implementing `:ui`'s `UiHost` port* and *reusing `:app`'s graph
   factory* — "pure rendering". As built, `AuroCopilotActivity` both composes the graph and
   renders, giving a direct L1→L8 (`:ui` → `:vehicle-integration`) edge, and `:ui`'s
   `UiHost` port (`UiState.kt:153`) is bypassed. This is defensible — the shell is the
   Android *entry* tier, the analogue of `:app`, where a `:vehicle-integration` edge is
   legal — but the straddle is unrecorded in Part 27, which still reads as one fan-in point.
   Follow-up: either implement `UiHost`, or record the "Android composition root" role in
   Part 27 explicitly.

3. **Instrumented tests are declared but absent.** See D5. The
   `androidTestImplementation` dependencies in `aaos-shell/build.gradle.kts` have no test
   sources behind them yet.
