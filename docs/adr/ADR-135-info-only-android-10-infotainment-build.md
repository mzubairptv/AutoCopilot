# ADR-135 — INFO_ONLY: an Android 10 infotainment build with no vehicle

**Date:** 2026-11-06
**Status:** Accepted. ACR-H3 (D1: a new member of the closed `VehicleDataOrigin` enum and a new adapter binding)
was **explicitly accepted by the owner on 2026-11-06**, as a decision of its own. The owner asked that it not rest on
the 2026-10-26 standing approval, or on any other ACR's approval (ACR-G1 included). D2–D6 are ADR-level. D6's open
decision is answered for debug bench testing only by ADR-136 (ACR-H4); the production posture below is unchanged.
**Approval evidence:** the owner's answer "Accepted by me today" to the ACR-H3 status question asked in the Claude
Code session of 2026-11-06. That answer is the only record. There is no PR review, signed note or other artifact
in this repository; attach one here if the project requires it. If that answer did not come from the owner, this
status must read PROPOSED.
**Built and unit-tested on the JVM on 2026-11-08; never installed.** The owner's PC ran: the default `./gradlew test
--continue` (2470 tests, 0 failed, 3 opt-in skips); INFO_ONLY `assembleDebug`, whose APK aapt2 reports as `minSdkVersion:'29'`;
INFO_ONLY `assembleDebugAndroidTest`; `:aaos-shell:testDebugUnitTest` at 178/0 both without and with bench mode; and lint at
minSdk 29 on `:aaos-shell` and `:ui-analytics` with 0 errors and no `NewApi`. No device or emulator has run any of it. The gates
table at the end records each result.
**Amends:** ADR-100 (the head-unit minimum stays Android 12; INFO_ONLY is a separate build on Android 10),
ADR-072 D2 (a fourth declared origin). **Related, not implemented:** the ACR-H2 build-flavours draft
(`docs/review-pack/proposals/ACR-H2-build-flavours.md`) — INFO_ONLY keeps the existing `-Paaos.vehicleSource`
switch and changes nothing that draft proposes.

## Why

The first deployment target is an aftermarket Android infotainment unit common in Pakistani cars (initially the
Nakamichi TS7: Android 10 / API 29, quad-core SL8141E, reported ARMv7, 32 GB, RAM unknown). It has no
`android.car`, no CarService, no VHAL, no CAN access, and the first tests have no OBD-II adapter. No existing
build can install on it: PLATFORM and SIMULATED are minSdk 35, OBD_ADAPTER is minSdk 31. SIMULATED would also be
the wrong thing to ship there: it presents a simulated car, and its release is forced back to PLATFORM.

## D1 — ACR-H3: `VehicleDataOrigin.INFO_ONLY` and `InfoOnlyVehicleAdapter`

| | |
|---|---|
| **Change** | `INFO_ONLY` is added to the closed `VehicleDataOrigin` enum (`:domain-analytics`). `InfoOnlyVehicleAdapter` (`:vehicle-integration`, pure JVM) is its binding: no capabilities, every read refused with CAPABILITY_ERROR, every write REPORTED_FAILURE, no state, empty streams, and the port's default driving state UNKNOWN. |
| **Reason** | "There is no vehicle" needs its own name. Undeclared (`null`) states "connected"; SIMULATED states a simulation; neither is true here. |
| **Problem solved** | The app can run on a unit with no vehicle connection without inventing one. |
| **Impact** | Every exhaustive `when` over the enum gains a branch (graph diagnostics, shell status line, first-run card, data status, DTC status, source label). The graph enforces the pairing **both ways**: INFO_ONLY requires `InfoOnlyVehicleAdapter`, that adapter requires INFO_ONLY; INFO_ONLY refuses `GrantAllPermissions` and any `obdAdapters` factory. The shell binds `DenyAllPermissions`. No wire type changes: `VehicleDataOrigin` is a binding declaration, not a field of a frozen shape. No new module edge. |
| **Migration** | None. Existing builds name no new value. |
| **Risk** | A future contributor could bind a real adapter under INFO_ONLY to "get some data". The construction guards refuse it, and `InfoOnlyWiringTest` pins them. |
| **Validation** | `InfoOnlyVehicleAdapterTest`, `InfoOnlyWiringTest`, `InfoOnlyShellTest`, `ShellTransportConfigTest`, `FirstRunLinesTest`, `SystemStatusLabelTest`, `CockpitPresentationTest`; `InfoOnlyDeviceTest` on an API 29 image. **None has run yet.** |

Safety: the frozen chain is unchanged. With an empty capability registry the PolicyEngine denies every tool call
at its step 2 (unknown capability, CAPABILITY_ERROR) before the executor or the adapter is reached. The deny-all
permission gate is a second wall, and the adapter's own refusal is a third. No tool catalog entry is added
(ADR-008 untouched). IntentValidator, PolicyEngine and CommandExecutor are not modified.

## D2 — The build: `-Paaos.vehicleSource=INFO_ONLY`, minSdk 29

- `vehicleSourceNames` gains `INFO_ONLY` (still validated at configuration time; an unknown name fails the build).
- `minSdk` is `when (source) { OBD_ADAPTER -> 31; INFO_ONLY -> 29; else -> 35 }`. PLATFORM and SIMULATED keep 35.
  `compileSdk` 37 and `targetSdk` 35 are unchanged.
- A release keeps INFO_ONLY. Only SIMULATED is overridden to PLATFORM, as before. A PLATFORM release could not
  run on the INFO_ONLY target anyway.
- `:ui-analytics` minSdk 31 → 29, after inspection: its main sources import no `android.*` platform class (Compose
  and androidx only, BOM 2026.09), and its Robolectric host tests pin `sdk = [35]`, so their environment does not move.
- The manifest is unchanged: no INTERNET (offline guarantee intact), no new permission. Car permissions and
  `BLUETOOTH_CONNECT` stay declared; on API 29 an undefined permission is inert, and INFO_ONLY never asks for one.
  `OBD_PATH` is false for INFO_ONLY, so the OBD-II card and its Bluetooth request are never shown.

## D3 — What every surface says

- Copilot badge row and every cockpit page header: an `INFO ONLY · VEHICLE DATA UNAVAILABLE` chip, with its own
  resources and test tag. It is never the simulated chip.
- System status: "Vehicle data: unavailable (info-only build, no vehicle connection)". It is never "connected".
- First-run card: "No vehicle connection — this build reads no car data and controls nothing in the car", plus the
  questions line. No climate, audio or vehicle-read promise.
- Sensor detail source: "Source: none — this info-only device has no vehicle connection".
- Data status: an INFO_ONLY reading maps to UNAVAILABLE, never LIVE or SIMULATED. A DTC under INFO_ONLY maps to
  UNAVAILABLE. Both are unreachable: nothing is discovered and there is no diagnostics source.
- Replies: a vehicle read or control denied for a missing capability now says "This device isn't connected to the
  car's data, so I can't read or control %s — nothing was changed." (EN / Roman Urdu / Urdu script, not
  native-reviewed). `TurnResponder` gains one constructor flag, `noVehicleConnection`, checked before ADR-111's
  read-only wording.
- Analytics answers over INFO_ONLY are never labelled simulated (`simulatedData` stays false) and can never be
  grounded, because there is no metric.

## D4 — Android 10 compatibility fixes (all builds benefit; INFO_ONLY needs them)

1. **Speech recognition.** `AndroidSpeechRecognitionEngine` reaches `createOnDeviceSpeechRecognizer` and
   `isOnDeviceRecognitionAvailable` (API 31) only behind explicit Android 13 guards lint recognises: an early return
   in `unavailableReason`, an early return in `recognize`, and a re-check inside the posted block. The recognizer
   now lives in a `@RequiresApi(TIRAMISU)` method. On Android 10 voice is stated unavailable ("on-device voice input
   needs Android 13 or later") and nothing API 31 is invoked. Before this change the `when`-branch form was
   correct at runtime but not provably so to lint, and `recognize` relied on its caller's check alone.
2. **GPS listener.** `AndroidMotionSensorSource`'s `LocationListener` was a SAM lambda. Against compileSdk 37 that
   compiles to a class implementing only `onLocationChanged`. On API 29/30 the other three callbacks are
   **abstract** on the device, so the platform calling `onProviderDisabled` (GPS turned off while "GPS for speed" is
   on) would throw `AbstractMethodError`. It is now an object overriding all four. The same defect class bit
   `UtteranceProgressListener` in ADR-046 D7.

3. **Microphone (added 2026-11-06 review).** On INFO_ONLY with the platform recognizer below Android 13,
   `voiceInputUnavailable` (pure, `MicPermission.kt`) is checked first in `onMicPressed` and again in
   `startMicInteraction`, which the permission-result callback also reaches. The press then asks for **no**
   RECORD_AUDIO permission, opens **no** AudioRecord, stops a running hands-free loop if one exists, and states
   "MIC — voice input is not available on this device (it needs Android 13 or later). Nothing was recorded."
   Before this, an Android 10 unit asked for the permission, recorded an utterance, and only then said recognition
   was unavailable. Scoped to INFO_ONLY, so PLATFORM (minSdk 35, never below 13) and OBD_ADAPTER (which keeps
   ADR-100's behaviour on Android 12) are unchanged. Applying it to OBD_ADAPTER would be a separate decision.

Checked and found compatible, with no change needed:
- `:app`'s Android surface (AudioRecord, AudioTrack, TextToSpeech `synthesizeToFile`, Keystore AES-GCM) is API ≤ 23.
- TTS opens lazily with a bounded init, and a missing engine or voice is stated, not thrown.
- Keystore refusals fall back as stated.
- The window theme is the platform `Theme.DeviceDefault`, using only API-23 attributes.
- The adaptive icon needs API 26.
- `ChromeLanguage`'s `Configuration.setLocale` / `createConfigurationContext` are API 17.
- The pure-JVM modules avoid Java 11+ library calls (ADR-101).

## D5 — The model stays optional

Nothing changes in model loading.
- The default FAKE binding packages no native library and loads no model; its replies are the scripted demo set,
  and the System line says so.
- IN_PROCESS_GGUF stays lazy and behind ADR-134's memory check.
- A missing file is MODEL_FILE_ABSENT at the turn, never at startup.
- No model ships in the APK.
- **No ARMv7 llama.cpp work was attempted.** The default `aaos.slmAbi` filter is arm64-v8a and x86_64, and with it
  set, *every* native library is filtered to those ABIs. So an IN_PROCESS_GGUF APK will not install on a 32-bit-only
  unit (`INSTALL_FAILED_NO_MATCHING_ABIS`). Use FAKE on the TS7 until its ABI list is known.
- No LFM or Granite compatibility with 32-bit ARM is claimed.

## D6 — Driving state on INFO_ONLY: recorded as an open decision, not resolved

INFO_ONLY has no driving-state source, so the mode is UNKNOWN for the whole session. The fail-closed rule
(ADR-062/063/064) treats UNKNOWN as DRIVING. On the real unit that means:
- the text field and Send are hidden;
- the cockpit rail is hidden, so the dashboards cannot be opened;
- voice is unavailable on Android 10.

The INFO_ONLY build therefore **installs, launches and states its posture honestly, but a driver cannot type to it
on the head unit.** This rung does not weaken the lock. The options, for the owner:

- **(a) Recommended: ACR-H4, device-GPS driving state for INFO_ONLY only.** It mirrors ACR-H1's OBD exception: a
  fresh GPS speed under a stationary threshold, held for N s, is PARKED; anything else, including no fix, is
  UNKNOWN. It needs the location permission at first run and a measured stationary-jitter threshold on the TS7.
  Indoors with no fix it stays locked.
- **(b) A head-unit vendor parking-brake signal.** Many aftermarket units wire one for video lockout. It is
  vendor-specific and has to be measured per unit.
- **(c) Rejected: a driver-asserted "I'm parked" toggle.** That is a parked state nobody observed: the aaos-monitor
  defect.

Until one is accepted, typed and dashboard flows are proven through the existing test seam
(`installDrivingModeTestSeam`) on an API 29 emulator, and on the JVM through the graph.

**2026-11-06 follow-up (ADR-136):** none of (a)–(c) was taken. The owner accepted ACR-H4 instead: a DEBUG-only
INFO_ONLY *bench test mode* for controlled stationary testing. It opens the shell's UI gates under a persistent
warning and leaves the observed state UNKNOWN. A production INFO_ONLY build, and every release, keeps the posture
described above. (a) remains the recommended path to a usable production unit.

## Recorded, not fixed

- The OBD-II code in the shell (`ObdBluetooth.kt`) is unreachable on INFO_ONLY: `OBD_PATH` is false, so `computeObdState`
  returns null and the card and its Bluetooth request are never shown. Lint at minSdk 29 reports 3 `InlinedApi` warnings on
  `BLUETOOTH_CONNECT` there (`AuroCopilotActivity.kt` twice, `ObdBluetooth.kt` once). They are not runtime paths for this build,
  and the permission is not widened.
- Lint reports `DataExtractionRules`: that attribute applies only from Android 12. `android:allowBackup="false"` already turns
  backup off on Android 10, so nothing is backed up.
- The motion card (ADR-120) and the opt-in GPS speed stay active. They are the device's own sensors, labelled as such, and
  make no vehicle-data claim.
- The first-run card reuses `shell_first_run_ask`, which offers "what your trip used", and an INFO_ONLY unit has no trip data.
- The knowledge bundle's "data origin" section does not describe INFO_ONLY.
- The new Urdu and Roman-Urdu strings are not native-reviewed.
- The first-run title "What this car can do" is shared by every build.

## Fixed after the guardian audit (2026-11-08)

- **N1:** the microphone card's "Allow microphone" button now stops at `voiceInputBlocked()`, as a press does, so an INFO_ONLY
  unit below Android 13 asks for no microphone permission from either place.
- **N2:** the Android 10 workflow builds the device-test APK in jobs B and C, so a run without the emulator still proves
  `InfoOnlyDeviceTest` compiles at minSdk 29.
- **N7:** `DtcRow` has no default status. The old default read LIVE for every origin but SIMULATED, INFO_ONLY included. Both
  callers already passed `dtcStatus`, so nothing shown changes.
- **Not taken:** N4 (fail the workflow if a FAKE INFO_ONLY APK carries native code), N5 (the bench banner's wording when a test
  forces a mode), N6 (DEX 035 also refuses some non-ASCII spaces; every current name is plain ASCII).

## Device tests on Android 10: a separate folder (found 2026-11-08)

DEX before format 040 (API 30) cannot hold a space in a class or method name, and a test method's lambdas take its name.
Every shared device test (25 files) uses spaced backtick names, so at minSdk 29 the device-test APK failed in
`dexBuilderDebugAndroidTest` ("Space characters in SimpleName"). So:
- `InfoOnlyDeviceTest` lives in `aaos-shell/src/androidTestInfoOnly/kotlin`, with underscore names.
- `BindSettled.kt`, a helper both builds use, moved to `src/androidTestShared/kotlin`.
- `aaos-shell/build.gradle.kts` builds INFO_ONLY's device tests from InfoOnly plus Shared, and every other build's from
  `src/androidTest` plus Shared.
- `DeviceTestNameDexGuardTest` holds the InfoOnly and Shared folders to DEX 035: no space either.

**What it costs:** an INFO_ONLY device-test APK contains `InfoOnlyDeviceTest` only. None of the 25 shared suites can run on
API 29, so layout floors, input row, accessibility and push-to-talk are unchecked there. A 1024x600 unit is about 500 dp
tall after its bars, less than the window the floors were measured on (about 554 dp), and it carries the INFO_ONLY chip.
The way to close it is to give the shared suites DEX-035-safe names, so one folder serves every build (EXPERIMENT REQUIRED).

## First CI run: 42404670958 (2026-11-07, `fbee995`)

Run <https://github.com/SaadInnovates/AutoCopilot/actions/runs/42404670958> concluded failure. Every failure was in the workflow or
the infrastructure, none in the app:

- **E, the API 29 emulator: the app ran on Android 10, and every real check passed.** The normal build passed 6 of 6, with 2 skipped
  by design. The bench build passed 7 of 7, with 1 skipped. The gate miscounted, because the instrumentation runner records an
  assumption stop as a failure. It now counts `AssumptionViolatedException` as a skip, and only that. Replayed on this run's
  results, both pass.
- **B and C, the APK check:** aapt2 writes `minSdkVersion:'29'`, and the check looked for `sdkVersion:'29'`, which never matches.
  Fixed. The packaged APKs do report minSdk 29.
- **B, the release APK:** "Keystore file '/home/runner/.android/debug.keystore' not found". That runner had no debug key, so the
  step now creates one the way the SDK does.
- **A, default JVM tests:** 2293 of 2293 passed. `:ui-analytics` did not run, because Maven Central answered 429 Too Many Requests
  for a Robolectric jar. That is infrastructure.
- **D, release protection:** passed.
- **The APK carries native code for `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`,** so a 32-bit ARM unit is not refused for its ABI.

## Owed

- An API 29 emulator run of `InfoOnlyDeviceTest` (workflow job E).
- The shared device suites on API 29, after the renaming above.
- On the TS7: `getprop ro.product.cpu.abilist`, RAM, and an install of the FAKE INFO_ONLY debug APK; then
  `dumpsys meminfo` as the first head-unit memory figure.
- The D6 decision.

## Gates (2026-11-08, on the owner's PC)

| Gate | Result |
|---|---|
| `./gradlew test --continue` (default build) | 2470 tests, 0 failed, 3 opt-in skips; the first run found 1 failure, the DEX guard, now fixed |
| `:aaos-shell:testDebugUnitTest -Paaos.vehicleSource=INFO_ONLY` | 178 tests, 0 failed; the test is configuration-aware now, so no failure is expected |
| `:aaos-shell:assembleDebug -Paaos.vehicleSource=INFO_ONLY` | built; aapt2: `minSdkVersion:'29'`, `targetSdkVersion:'35'` |
| `:aaos-shell:assembleDebugAndroidTest -Paaos.vehicleSource=INFO_ONLY` | built, after the device-test split above |
| `:aaos-shell:assembleDebugAndroidTest` (default) | built, all shared suites |
| `:aaos-shell:assembleRelease -Paaos.vehicleSource=INFO_ONLY` | built |
| `:aaos-shell:lintDebug :ui-analytics:lintDebug -Paaos.vehicleSource=INFO_ONLY` | 0 errors, no `NewApi`; 3 `InlinedApi` and 1 `DataExtractionRules` warning, recorded above |
| `./gradlew :app:run` (demo) | 16/16 |
| `tools/verify-setup.sh` | PASS |
| `connectedDebugAndroidTest`, API 29 (`InfoOnlyDeviceTest`) | **not run** |
| Guardian | CLEAR TO PROCEED (2026-11-08). M2 and M3 are fixed here; M1 is in ADR-136 |
