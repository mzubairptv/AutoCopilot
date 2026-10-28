# AuroCopilot: technical review pack

Prepared 2026-10-28 for an outside reviewer planning four things: improving the app, adding real
vehicle sensor inputs, adding on-device ML for sensor-based predictions, and running on both AAOS and
aftermarket Android head units in Pakistani cars.

**Method.** Everything below was checked this session against the code or a command's output.
Anything that couldn't be checked is marked **UNVERIFIED**. Paths are relative to the repo root.
Verbatim code is in [`APPENDIX_CODE.md`](APPENDIX_CODE.md), cited as A1–A10. This pack reports facts
only and makes no recommendations.

---

## 1. Repository state

**Branch:** `sprint27-device-proof-closure` (`main` is the PR base).

**Last 15 commits** (`git log -15 --format='%h %ad %s' --date=short`):

```text
99f7cff 2026-10-27 PlatformAsrAudioDeviceTest: a test name without a comma (DEX cannot represent it)
343cba5 2026-10-27 Urdu chat and a spoken test corpus in English, Urdu and Urdu-English mix (ADR-106, ADR-107)
b28ebee 2026-10-27 Hands-free voice conversation: voice is the default mode, text stays on (ADR-105, ACR-V2)
41c3ee7 2026-10-27 Chat eval: Kotlin path I/O instead of API-36 Files.readString/writeString (head-unit minSdk 31)
9e71ff0 2026-10-27 Grounded on-device chat: the SLM answers questions from the OKF bundle (ADR-104, ACR-C1)
803729a 2026-10-27 QA report 2026-10-27: final full test plan, all gates passed (run 40372024031)
8c86d09 2026-10-26 ADR-103: compact input row closes the 1024x768 layout-floor limitation
4386e13 2026-10-26 Compact Copilot input row for narrow car displays (WIP, device check pending)
0ff1c8b 2026-10-26 QA report 2026-10-26: full test plan, all gates passed (run 40358618391)
32ed64c 2026-10-26 CI: reach the real model over adb reverse, not the emulator's route to the host
0224052 2026-10-26 Copilot: the knowledge citation heads the reply bubble
690cf2e 2026-10-26 README: real-emulator footage from the passing demo run 40351718363
c749853 2026-10-26 Fix a telemetry crash the demo footage found; guardian follow-ups for ADR-102
6b23339 2026-10-26 Demo footage: record from inside the walk, plot the pull-away, show the agent path; tonal secondary buttons
0960343 2026-10-26 Product README with animated media; ADR-102; compact Graphs controls
```

**Is 99f7cff pushed?** No. `git log origin/sprint27-device-proof-closure..HEAD` lists only
`99f7cff`. The remote-tracking ref is at `343cba5`, as of the last fetch; no fetch was run this session.

**`git status --short`:**

```text
 M aaos-shell/src/main/res/values-ur/strings.xml
 M aaos-shell/src/main/res/values/strings.xml
 M agent/src/main/kotlin/com/aurocopilot/agent/chat/GroundedChatLeg.kt
 M agent/src/main/kotlin/com/aurocopilot/agent/conversation/RagKnowledgeTurnLeg.kt
 M agent/src/test/kotlin/com/aurocopilot/agent/chat/UrduChatTest.kt
 M app/src/main/kotlin/com/aurocopilot/app/engine/LocalAsrServerInference.kt
 M app/src/test/kotlin/com/aurocopilot/app/ExplanationRoutingTest.kt
 M app/src/test/kotlin/com/aurocopilot/app/LocalAsrServerInferenceTest.kt
 M rag/src/main/kotlin/com/aurocopilot/rag/RagOrchestrator.kt
 M rag/src/main/kotlin/com/aurocopilot/rag/UrduQueryBridge.kt
 M rag/src/test/kotlin/com/aurocopilot/rag/UrduQueryBridgeTest.kt
?? aaos-shell/src/test/kotlin/com/aurocopilot/aaos/DeviceTestNameDexGuardTest.kt
?? docs/product-intelligence/
```

(`docs/review-pack/` is this pack.) `git diff --stat`: 11 files, +131 / −19.

| File | Uncommitted change (from `git diff`) |
|---|---|
| `aaos-shell/.../values/strings.xml`, `values-ur/strings.xml` | `shell_agent_graph_body` reworded: "live answers do not go through it yet" became "Every question the car is asked goes through it to find the manual sections an answer may use" (EN and UR). |
| `agent/.../chat/GroundedChatLeg.kt` | The reply register now comes from `RagKnowledgeTurnLeg.replyRegisterFor(...)` and the first passage's text, so a MIXED/ROMAN_UR question answered from an Urdu-script section is answered in Urdu script. |
| `agent/.../conversation/RagKnowledgeTurnLeg.kt` | New `replyRegisterFor(asked, sourceText)`; the quoted framing and `language` follow it. |
| `agent/.../chat/UrduChatTest.kt` | +1 test pinning `replyRegisterFor`. |
| `app/.../engine/LocalAsrServerInference.kt` | New `withoutNonSpeechMarkers()`, which strips whisper.cpp tags matching `\[\s*[A-Z][A-Z_ ]*\s*]` (`[BLANK_AUDIO]`, `[MUSIC]`). A marker-only transcript becomes blank and fails closed. |
| `app/.../LocalAsrServerInferenceTest.kt` | +2 tests: marker stripping, and the `language` multipart field. |
| `app/.../ExplanationRoutingTest.kt` | +1 test: "idle time کا حساب کیسے ہوتا ہے؟" is answered from `analytics/trip-metrics`. |
| `rag/.../RagOrchestrator.kt` | The section language is now decided from the original question (`UrduQueryBridge.sectionLanguage`); `null` means both bundles are searched. |
| `rag/.../UrduQueryBridge.kt` | New `sectionLanguage(question)`: `"EN"`, `"UR"`, or `null` when Urdu script is mixed with English words. |
| `rag/.../UrduQueryBridgeTest.kt` | +1 test. |
| `aaos-shell/src/test/.../DeviceTestNameDexGuardTest.kt` (new) | JVM guard that every backtick test name under `src/androidTest` uses only DEX-legal characters (the run-40561240221 failure class). |
| `docs/product-intelligence/` (new) | 8 Markdown files: `AI_VOICE_URDU_AND_SAFETY.md`, `ARCHITECTURE_AND_DATA_FLOWS.md`, `CHATGPT_HANDOFF.md`, `FEATURES_AND_SCREENS.md`, `KNOWN_GAPS_AND_ROADMAP.md`, `PRODUCT_BRIEF.md`, `README.md`, `TESTING_CI_AND_EVIDENCE.md`. |

### 1.1 Test and build runs this session

`./gradlew test --continue`: **BUILD SUCCESSFUL in 1m 35s** (96 s wall, exit 0), with 37 tasks
executed and 77 up to date. The test tasks for `:domain-analytics`, `:testing`, `:tooling`,
`:vehicle-integration` and `:vehicle-integration-analytics` were **UP-TO-DATE**: their inputs had
not changed, so the counts below come from their last XML results. Every other module re-ran.

| Module | Tests | Failed | Skipped | Kind |
|---|---:|---:|---:|---|
| `:domain` | 205 | 0 | 0 | JVM |
| `:domain-analytics` | 40 | 0 | 0 | JVM (up to date) |
| `:tooling` | 140 | 0 | 0 | JVM (up to date) |
| `:vehicle-integration` | 213 | 0 | 0 | JVM (up to date) |
| `:vehicle-integration-analytics` | 131 | 0 | 0 | JVM (up to date) |
| `:agent` | 274 | 0 | 0 | JVM |
| `:agent-analytics` | 95 | 0 | 0 | JVM |
| `:memory` | 102 | 0 | 0 | JVM |
| `:rag` | 118 | 0 | 0 | JVM |
| `:voice` | 53 | 0 | 0 | JVM |
| `:safety` | 29 | 0 | 0 | JVM |
| `:ui` | 30 | 0 | 0 | JVM |
| `:ui-analytics` | 145 | 0 | 3 | AGP unit (63 Robolectric, rest JVM) |
| `:app` | 264 | 0 | 0 | JVM |
| `:aaos-shell` | 148 | 0 | 0 | AGP unit (`testDebugUnitTest`) |
| `:testing` | 35 | 0 | 0 | JVM (architecture guards; up to date) |
| **Total** | **2,022** | **0** | **3** | |

The 3 skipped tests are all in `ReadmeShowcaseHostTest`: "graphs overlay scrolling through a drive",
"graphs stacked scrolling through a drive" and "live gauges following a drive". They are
`assumeTrue`-gated on `-Paaos.showcase` (`ui-analytics/build.gradle.kts`). **No failing tests.**

`./gradlew :aaos-shell:lintDebug` passed in 66 s with **0 errors and 2 warnings**:
- `OldTargetApi` at `aaos-shell/build.gradle.kts:101` (`targetSdk = 35`).
- `UnusedResources`: `R.string.shell_conversation_mode_title` at `values/strings.xml:335`.

`./gradlew :aaos-shell:assembleDebugAndroidTest :aaos-shell:assembleDebug` passed in 11 s.
`packageDebugAndroidTest` was UP-TO-DATE and `packageDebug` ran. No emulator was running, and no
device tests were run.

---

## 2. Build and platform matrix

**Toolchain** (`gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `java -version`):

| Component | Version |
|---|---|
| Gradle | 9.6.0 |
| AGP | 9.4.0 (built-in Kotlin support, no `kotlin-android` plugin) |
| Kotlin | 2.4.10 (compose-compiler plugin at the same version) |
| Compose BOM | 2026.09.00, which resolves to compose ui/foundation/runtime/animation 1.12.1 and material3 1.4.0 |
| JDK running Gradle | OpenJDK 21.0.9 |
| Source/target bytecode | Java 17 in every module (`JvmTarget.JVM_17` / `JavaVersion.VERSION_17`) |
| Gradle JVM args | `-Xmx2g -XX:MaxMetaspaceSize=768m`, `org.gradle.parallel=false` (`gradle.properties`) |

**Modules.** Only two modules apply AGP. The other 14 are `kotlin-jvm` (no Android SDK).

| Module | Plugin | compileSdk | minSdk | targetSdk | applicationId |
|---|---|---|---|---|---|
| `:aaos-shell` | `com.android.application` | 37 | **35**, or **31** when `aaos.vehicleSource=OBD_ADAPTER` | 35 | `com.aurocopilot.aaos` (no suffix on debug) |
| `:ui-analytics` | `com.android.library` | 37 | 31 | n/a | n/a (namespace `com.aurocopilot.ui.analytics`) |
| `:domain`, `:domain-analytics`, `:tooling`, `:vehicle-integration`, `:vehicle-integration-analytics`, `:agent`, `:agent-analytics`, `:memory`, `:rag`, `:voice`, `:safety`, `:ui`, `:app`, `:testing` | `kotlin-jvm` | n/a | n/a | n/a | n/a |

**Variants.** There are **no product flavours**. The build types are `debug` and `release`.
Release has R8 on (`isMinifyEnabled = true`, `isShrinkResources = true`) and signs with
`aaos.release.*` properties if given, otherwise with the local debug keystore (with a warning).
Each "variant" is a set of Gradle `-P` properties, validated at configuration time; an unknown
value fails the build (`aaos-shell/build.gradle.kts:30-79`, A10):

| Property | Allowed values | Default | Effect |
|---|---|---|---|
| `aaos.vehicleSource` | `PLATFORM`, `SIMULATED`, `OBD_ADAPTER` | `PLATFORM` | Picks the vehicle adapter. `OBD_ADAPTER` sets minSdk 31. Release forces `SIMULATED` to `PLATFORM` (line 199-206); `OBD_ADAPTER` stays. |
| `aaos.slmBinding` | `FAKE`, `LLAMA_SERVER_DEVICE`, `LLAMA_SERVER_JVM`, `IN_PROCESS_GGUF` | `FAKE` | `LLAMA_SERVER_JVM` is rejected for APKs. `LLAMA_SERVER_DEVICE` merges INTERNET plus a loopback cleartext config into **debug only**. `IN_PROCESS_GGUF` adds the NDK/CMake build. |
| `aaos.asrBinding` | `FAKE`, `LOCAL_SERVER`, `PLATFORM_ON_DEVICE` | `PLATFORM_ON_DEVICE` | ASR transport. |
| `aaos.simScenario` | `STANDARD`, `LOW_FUEL`, `LOW_OIL` | `STANDARD` | Simulator start state; release pins `STANDARD`. |
| `aaos.slmModelFile` | file name | `""` (engine default) | GGUF name under `files/models/`. |
| `aaos.slmBaseUrl`, `aaos.asrBaseUrl` | URL | `""` | Must be `10.0.2.2`, `127.0.0.1` or `localhost` when `LLAMA_SERVER_DEVICE` is set. |
| `aaos.release.storeFile` / `storePassword` / `keyAlias` / `keyPassword` | strings | unset (debug keystore used) | Release signing. |
| `aaos.renders`, `aaos.showcase` | `true` / `false` | `true` / `false` | `:ui-analytics` Roborazzi recording and showcase tests. |

**ABI filters and native code.** No `abiFilters` is set unless
`aaos.slmBinding=IN_PROCESS_GGUF`. That build sets `ndk { abiFilters += listOf("arm64-v8a", "x86_64") }`,
`ndkVersion = "28.2.13676358"`, CMake `3.31.6`, `-DANDROID_STL=c++_shared` and `-DCMAKE_BUILD_TYPE=Release`.
The native target is `aurocopilot_llm` (`aaos-shell/src/main/cpp/aurocopilot_llm.cpp`, 163 lines),
linked statically against llama.cpp from the git submodule `third_party/llama.cpp`
(`git describe --tags`: **b11539**), with `GGML_OPENMP OFF` and `GGML_NATIVE OFF`.
**No armeabi-v7a (32-bit) build of the llama.cpp engine exists.** The default debug APK built this
session contains **no** llama library. Its only `.so` is `libandroidx.graphics.path.so` (from
`androidx.graphics:graphics-path:1.0.1`), for arm64-v8a, armeabi-v7a, x86 and x86_64. A build
without `IN_PROCESS_GGUF` therefore puts no ABI restriction on the APK. Whether an
`IN_PROCESS_GGUF` APK has ever been built and run on a device is **UNVERIFIED**; `README.md:404` says
"not yet device-proven".

**APK sizes** (`ls -l aaos-shell/build/outputs/apk/**`):

| APK | Bytes | Built |
|---|---:|---|
| `debug/aaos-shell-debug.apk` (PLATFORM, FAKE SLM, PLATFORM_ON_DEVICE ASR) | 33,970,100 | this session |
| `androidTest/debug/aaos-shell-debug-androidTest.apk` | 4,406,861 | 2026-10-27 23:39, up to date this session |
| `headunit/aaos-shell-headunit-debug.apk` | 33,057,891 | 2026-10-22, **predates HEAD**, not rebuilt |
| `release/aaos-shell-release.apk` | 3,118,008 | 2026-10-23, **predates HEAD**, not rebuilt |

Sizes for SIMULATED, a current OBD_ADAPTER build, a current release and `IN_PROCESS_GGUF` are
**UNVERIFIED**. The default APK ships one asset, `assets/okf/knowledge.okf.json` (108,394 bytes).

**Third-party runtime dependencies** (`./gradlew :aaos-shell:dependencies --configuration
releaseRuntimeClasspath`, 98 resolved coordinates). Direct catalog entries: compose-bom 2026.09.00,
compose ui 1.12.1, material3 1.4.0, activity-compose 1.13.0, kotlinx-coroutines-core 1.10.2 and
kotlinx-serialization-json 1.7.3. Full resolved list:

```text
androidx.activity:{activity,activity-ktx,activity-compose}:1.13.0
androidx.annotation:annotation(-jvm):1.9.1, annotation-experimental:1.4.1
androidx.arch.core:core-common/core-runtime:2.2.0      androidx.autofill:autofill:1.0.0
androidx.collection:collection(-jvm,-ktx):1.5.0
androidx.compose.{animation,animation-core,foundation,foundation-layout,material:material-ripple,
  runtime,runtime-annotation,runtime-retain,runtime-saveable,ui,ui-geometry,ui-graphics,ui-text,
  ui-unit,ui-util}(-android):1.12.1
androidx.compose.material3:material3(-android):1.4.0   androidx.compose:compose-bom:2026.09.00
androidx.concurrent:concurrent-futures:1.1.0
androidx.core:core:1.18.0, core-ktx:1.18.0, core-viewtree:1.0.0
androidx.customview:customview-poolingcontainer:1.0.0  androidx.emoji2:emoji2:1.4.0
androidx.graphics:graphics-path:1.0.1                  androidx.interpolator:interpolator:1.0.0
androidx.lifecycle:{lifecycle-common(-java8,-jvm),livedata-core,process,runtime(-android,-compose,
  -compose-android,-ktx,-ktx-android),viewmodel(-android,-ktx,-savedstate,-savedstate-android)}:2.9.4
androidx.navigationevent:navigationevent(-android,-compose,-compose-android):1.0.0
androidx.profileinstaller:profileinstaller:1.4.0
androidx.savedstate:savedstate(-android,-compose,-compose-android,-ktx):1.3.2
androidx.startup:startup-runtime:1.1.1   androidx.tracing:tracing:1.2.0
androidx.versionedparcelable:versionedparcelable:1.1.1
androidx.window:window(-core,-core-android):1.5.0      com.google.guava:listenablefuture:1.0
org.jetbrains.kotlin:kotlin-stdlib:2.4.10
org.jetbrains.kotlinx:kotlinx-coroutines-{android,bom,core,core-jvm}:1.10.2
org.jetbrains.kotlinx:kotlinx-serialization-{bom,core,core-jvm,json,json-jvm}:1.7.3
org.jetbrains:annotations:23.0.0   org.jspecify:jspecify:1.0.0
```

**Test and tooling dependencies:** kotlin-test / kotlin-test-junit 2.4.10, Robolectric 4.17,
Roborazzi 1.76.0, androidx.test junit 1.3.0, runner/core/rules 1.7.0, compose ui-test-junit4 and
ui-test-manifest (from the BOM), and detekt 1.23.8 (root project only, `ignoreFailures = true`).
`android.car` is **not** a dependency of any module's classpath. `:vehicle-integration` compiles
against hand-written stubs in `src/carStubs` (10 files), and `aaos-shell/libs/android.car.jar` is
present on disk but wired into nothing.

---

## 3. Android API-level dependencies

API levels below come from `$SDK/platforms/android-37/data/api-versions.xml`, queried this session.

| API | Needs level | Where | Runtime fallback |
|---|---|---|---|
| `SpeechRecognizer.createOnDeviceSpeechRecognizer` | 31 | `aaos-shell/.../AndroidSpeechRecognitionEngine.kt:66` | Yes. `unavailableReason()` returns "on-device voice input needs Android 13 or later" when `SDK_INT < TIRAMISU`, before any call. |
| `SpeechRecognizer.isOnDeviceRecognitionAvailable` | 31 | same file, `:46` | Only reached on 33+. Returns "this system image has no on-device speech recognizer" when false. |
| `RecognizerIntent.EXTRA_AUDIO_SOURCE` (+ `_CHANNEL_COUNT`, `_ENCODING`, `_SAMPLING_RATE`) | 33 | same file, `:74-77` | Guarded by the same `< TIRAMISU` check (`@SuppressLint("InlinedApi")`). |
| `Manifest.permission.BLUETOOTH_CONNECT` | 31 | `ObdBluetooth.kt:64,116,128`, `AuroCopilotActivity.kt:270-307`, manifest | None in code. Behaviour on 29/30, where the permission does not exist, is **UNVERIFIED**. The manifest declares no legacy `BLUETOOTH` permission. |
| `TextToSpeech.synthesizeToFile(CharSequence, Bundle, File, String)` | 21 | `app/.../AndroidPlatformTts.kt:350` | n/a |
| `KeyGenParameterSpec` (Keystore AES/GCM) | 23 | `app/.../AndroidKeystoreKeySource.kt:134-141` | Activity-log custody failure means no activity log, stated on the surface (`AuroCopilotActivity.kt` `activityKey = try {…} catch → null`). |
| `java.nio.file.Files`, `java.time` | 26 | across `:vehicle-integration-analytics`, `:app` | n/a |
| `Files.readString/writeString` | 36.1 | **removed** in commit `41c3ee7` ("head-unit minSdk 31") | n/a |
| `android.car.*` (CarPropertyManager, CarUxRestrictionsManager) | AAOS image only | `:vehicle-integration/aaos/*` | A head-unit build never constructs `AaosVehicleAdapter` (`AuroCopilotActivity.kt` `constructGraph`, A8). |
| `<queries>` element | 30 | manifest | Ignored below 30. |
| `android:dataExtractionRules` | 31 | manifest | `allowBackup="false"` covers ≤ 30. |
| No foreground-service types, location, sensor, or BLE scan APIs are used | n/a | grep of `*/src/main` for `FOREGROUND_SERVICE`, `SensorManager`, `LocationManager`, `BLUETOOTH_SCAN`: 0 hits | n/a |

**Compose and library floor.** The resolved AAR manifests give these minSdk values:
`androidx.compose.ui:ui-android:1.12.1` minSdk 23, `material3-android:1.4.0` 21,
`activity-compose:1.13.0` 23, `androidx.core:1.18.0` 23. `compileSdk 37` is needed by the BOM;
that is a compile-time requirement (build-script comment line 83-85).

**Lowering minSdk** (derived from the table; no build at minSdk 29 or 30 was attempted, so
**UNVERIFIED** by build):
- **31** (today's head-unit floor): voice input is stated as unavailable, because
  `EXTRA_AUDIO_SOURCE` needs 33. Everything else listed has 31 or lower. CI runs
  `tools/qa/api_level_check.py` against the head-unit APK for minSdk 31 (workflow lines 93-113).
- **30**: `BLUETOOTH_CONNECT` does not exist, so the OBD permission path in `ObdBluetooth.kt` and
  `HeadUnitPermissionState` has no defined meaning. `:ui-analytics` declares `minSdk = 31`, so it
  would also need changing.
- **29**: as for 30, and `<queries>` package visibility is ignored. No other API above 29 was found
  by the targeted grep. A full `NewApi` lint at 29 was **not** run.

---

## 4. Manifests

The full source and merged manifests are in A9. Summary of the **merged debug** manifest
(`aaos-shell/build/intermediates/merged_manifest/debug/...`). The release merged manifest is
identical apart from `android:debuggable`, confirmed by `diff`.

- **uses-sdk:** min 35, target 35 (default PLATFORM build).
- **Permissions:**
  - Car: `android.car.permission.CAR_INFO`, `CONTROL_CAR_CLIMATE`, `CAR_SPEED`, `CAR_POWERTRAIN`,
    `CAR_ENGINE_DETAILED`, `CAR_ENERGY`, `CAR_EXTERIOR_ENVIRONMENT`, `CAR_ENERGY_PORTS`.
  - Android: `android.permission.RECORD_AUDIO`, `android.permission.BLUETOOTH_CONNECT`.
  - Library-merged: `com.aurocopilot.aaos.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`
    (signature-level, from androidx.core).
  - **No INTERNET** in any build except debug with `LLAMA_SERVER_DEVICE`, whose
    `src/llamaServerDevice/AndroidManifest.xml` adds INTERNET plus a cleartext config for
    `10.0.2.2`, `127.0.0.1` and `localhost`.
- **uses-feature:** only `android.hardware.bluetooth` with `required="false"`. **There is no
  `android.hardware.type.automotive` uses-feature.**
- **Activities:** one, `.AuroCopilotActivity`, with `exported="true"`,
  `launchMode="singleTask"`, `configChanges="orientation|screenSize|keyboardHidden"`, and an intent
  filter for `MAIN` / `LAUNCHER`. It sets no `screenOrientation` and no `resizeableActivity`.
- **Services:** none. **Receivers:** only the library-merged
  `androidx.profileinstaller.ProfileInstallReceiver`. **Providers:** only the library-merged
  `androidx.startup.InitializationProvider`.
- **Meta-data:** none for the car. **There is no `distractionOptimized` meta-data and no
  car-application metadata.** `<uses-library android:name="android.car">` is deliberately absent
  (the manifest comment explains this). The `androidx.window` libraries are present with
  `required="false"`.
- **Backup:** `allowBackup="false"`, plus `data_extraction_rules.xml`, which excludes `root`, `file`,
  `database`, `sharedpref` and `external` from both cloud backup and device transfer.

**Driving-state source per build.** In every build, `UxMode.UNKNOWN` is treated as
`DRIVING` (`ui/.../DrivingSurfaceLock.kt:71-76`).

| Build | Source | Mapping |
|---|---|---|
| PLATFORM (AAOS) | `CarUxRestrictionsManager` via `AaosUxModeBinding` (`vehicle-integration/.../aaos/AaosUxModeBinding.kt`) | `isRequiresDistractionOptimization()` true → DRIVING, false → PARKED. A null manager, null restrictions or any exception → UNKNOWN. A lost connection (lifecycle `onLost`) → UNKNOWN. The listener is registered via `registerListener`. |
| SIMULATED | `ScriptedDriveVehicleAdapter` | DRIVING exactly while the simulated gear is not PARK (class KDoc). |
| OBD_ADAPTER (head unit) | `ObdLiveVehicleAdapter`, derived from PID 0x0D speed (ACR-H1, ADR-099) | A fresh speed of exactly 0 held for `DEFAULT_PARKED_AFTER = 5 s` → PARKED. Any fresh speed > 0 → DRIVING. No speed, or a speed older than `DEFAULT_MAX_SAMPLE_AGE = 10 s` → UNKNOWN. No reading for `DEFAULT_MAX_READING_GAP = 4 s` (checked by a 1 s watchdog) → the stream goes UNKNOWN. Within the hold window the state stays DRIVING if it was DRIVING, otherwise UNKNOWN. |

What DRIVING / UNKNOWN restricts (`DrivingSurfaceLock` RESTRICTED): `textInput = false`,
`memoryControl = false`, `pushToTalk = true`, `confirmationControls = true`, `navigation = false`.
With navigation off, the rail is hidden and the Copilot surface is forced
(`CockpitScreen.kt` `effectiveDestination`).

---

## 5. Vehicle integration layer

### 5.1 The port

`com.aurocopilot.domain.VehicleAdapter` (`domain/.../VehicleAdapter.kt`, A1) has these members:
- `getCapabilities()`, `getProperty(id)`, `setProperty(id, value)`, `subscribeToProperty(id): Flow<Value>`
- `subscriptionErrors: SharedFlow<VehicleError>`
- `executeCommand(cmd)`, `getVehicleState(): Map<String, VehicleState>`
- `drivingState(): UxMode` (defaults to UNKNOWN) and `drivingStateUpdates: StateFlow<UxMode>`
  (defaults to a shared constant-UNKNOWN flow)

Reads that fail throw `VehicleAdapterException(VehicleError)`. Writes return a
`VehicleCommandResult` with `REPORTED_FAILURE` plus `errorRef`. "Unavailable" is represented in
four ways: a capability absent from `getCapabilities()`, a thrown `VehicleError`, an error on
`subscriptionErrors` (the last-known-good value is kept, never fabricated), and `StateStatus.STALE`
in snapshots.

### 5.2 Implementations

| Implementation | File | Reads | Writes | Delivery | Rate | Threading | Bound by the shell? |
|---|---|---|---|---|---|---|---|
| `MockVehicleAdapter` | `vehicle-integration/.../MockVehicleAdapter.kt` (532) | 4 capabilities: `HVAC_TEMPERATURE_CONTROL`, `HVAC_POWER_CONTROL`, `HVAC_FAN_CONTROL`, `AUDIO_VOLUME_CONTROL` | All 4, in memory, apply-then-verify | flows | n/a | caller | No. It is the JVM default in `AuroCopilotGraph(adapter = MockVehicleAdapter())`, and the SIMULATED adapter delegates comfort writes to it. |
| `AaosVehicleAdapter` | `vehicle-integration/.../aaos/AaosVehicleAdapter.kt` (953) | Catalog bindings (5.3) via `CarPropertyManager.getProperty` | HVAC bindings via `CarPropertyManager.setProperty` (`:401`, `:506`) | **subscription** via `registerCallback(callback, propertyId, UPDATE_RATE_HZ)` | `UPDATE_RATE_HZ = 1.0f` for every property | No `Handler` is passed to `registerCallback`; delivery thread is **UNVERIFIED** | PLATFORM builds (`aaosVehicleAdapterFromContext`) |
| `ScriptedDriveVehicleAdapter` | `vehicle-integration/.../ScriptedDriveVehicleAdapter.kt` (354) | 12 telemetry ids plus the mock's 4 | Comfort writes only (delegated to the mock) | flows, advanced by `run(periodMs)` | `DEFAULT_TICK_MS = 1_000` | coroutine | SIMULATED builds |
| `ObdLiveVehicleAdapter` | `vehicle-integration/.../obd/ObdLiveVehicleAdapter.kt` (556) | Up to 8 mode-01 PIDs (5.4) | **None**: `setProperty`/`executeCommand` return `REPORTED_FAILURE` with `CAPABILITY_ERROR` | **polling** (`poll()`), republished on `MutableSharedFlow(replay = 0, extraBufferCapacity = 64)` | `OBD_POLL_INTERVAL_MS = 1_000L`; reconnect every `OBD_RECONNECT_INTERVAL_MS = 5_000L` (`aaos-shell/.../ObdHeadUnit.kt`) | Blocking I/O on the IO dispatcher under `ioLock`; reads take only `stateLock` | OBD_ADAPTER builds |
| `FakeVehicleHardware` | `vehicle-integration/.../aaos/FakeVehicleHardware.kt` (244) | test double behind the AAOS adapter | n/a | n/a | n/a | n/a | No (tests) |

**AAOS error and disconnect handling** (A4):
- A non-`STATUS_AVAILABLE` change event, or an `onErrorEvent`, becomes a `VEHICLE_ERROR` on
  `subscriptionErrors` and the last value is kept.
- A malformed value is reported the same way.
- `registerCallback` returning false or throwing becomes a `VehicleAdapterException`.
- The value flow is `MutableSharedFlow(replay = 1, extraBufferCapacity = 64, DROP_OLDEST)`, seeded
  from a real read. It replaced a `StateFlow` that dropped equal values, per the code comment
  measured on emulator 2026-10-03.
- The `onChangeEvent` handler does not compare `value.areaId` with the binding's `areaId` (lines
  288-325).
- `close()` unregisters all callbacks.
- In the shell, the first bind retries `CONNECTION_RETRY_COUNT` times before reporting
  `VEHICLE_BIND_FAILURE_CAUSE` (`AuroCopilotActivity.kt` `constructGraph`).

### 5.3 AAOS properties (`AaosCapabilityCatalog.DEFAULT`, A4)

Property IDs are the stub values in `vehicle-integration/src/carStubs/kotlin/android/car/VehiclePropertyIds.kt`.
Tiers come from `AaosPermissions.TIER`, and the catalog refuses to construct if a binding's tier
and permission disagree. Every binding is subscribed at 1.0 Hz. **Change mode
(ON_CHANGE / CONTINUOUS) is not recorded in code** (UNVERIFIED).

| Capability id | VehiclePropertyIds | ID | Area | R/W | Permission (tier) | Unit in binding | contextOnly |
|---|---|---|---|---|---|---|---|
| `HVAC_TEMPERATURE_CONTROL` | `HVAC_TEMPERATURE_SET` | 358614275 (0x15600503) | `0x0001` SEAT_ROW_1_LEFT | R/W | `CONTROL_CAR_CLIMATE` (signature\|privileged) | null | no |
| `HVAC_POWER_CONTROL` | `HVAC_POWER_ON` | 354419984 (0x15200510) | 0x0001 | R/W | CONTROL_CAR_CLIMATE (sig) | null | no |
| `HVAC_FAN_CONTROL` | `HVAC_FAN_SPEED` | 356517120 (0x15400500) | 0x0001 | R/W | CONTROL_CAR_CLIMATE (sig) | null | no |
| `VEHICLE_SPEED` | `PERF_VEHICLE_SPEED` | 291504647 (0x11600207) | 0 GLOBAL | R | `CAR_SPEED` (dangerous) | null | no |
| `ENGINE_RPM` | `ENGINE_RPM` | 291504901 (0x11600305) | 0 | R | `CAR_ENGINE_DETAILED` (sig) | null | no |
| `FUEL_LEVEL` | `FUEL_LEVEL` | 291504903 (0x11600307) | 0 | R | `CAR_ENERGY` (dangerous) | mL | no |
| `INFO_FUEL_CAPACITY` | `INFO_FUEL_CAPACITY` | 291504388 (0x11600104) | 0 | R | `CAR_INFO` (normal) | mL | no |
| `GEAR_SELECTION` | `GEAR_SELECTION` | 289408000 (0x11400400) | 0 | R | `CAR_POWERTRAIN` (normal) | null | no |
| `IGNITION_STATE` | `IGNITION_STATE` | 289408009 (0x11400409) | 0 | R | CAR_POWERTRAIN (normal) | null | no |
| `RANGE_REMAINING` | `RANGE_REMAINING` | 291504904 (0x11600308) | 0 | R | CAR_ENERGY (dangerous) | m | no |
| `ENGINE_OIL_LEVEL` | `ENGINE_OIL_LEVEL` | 289407747 (0x11400303) | 0 | R | CAR_ENGINE_DETAILED (sig) | null | no |
| `FUEL_LEVEL_LOW` | `FUEL_LEVEL_LOW` | 287310853 (0x11200405) | 0 | R | CAR_ENERGY (dangerous) | null | no |
| `HVAC_TEMPERATURE_CURRENT` | same | 358614274 (0x15600502) | 0x0001 | R | CONTROL_CAR_CLIMATE (sig) | °C | **yes** |
| `ENV_OUTSIDE_TEMPERATURE` | same | 291505923 (0x11600703) | 0 | R | `CAR_EXTERIOR_ENVIRONMENT` (normal) | °C | **yes** |
| `EV_BATTERY_LEVEL` | same | 291504905 (0x11600309) | 0 | R | CAR_ENERGY (dangerous) | Wh | **yes** |
| `EV_CHARGE_PORT_CONNECTED` | same | 287310603 (0x1120030B) | 0 | R | `CAR_ENERGY_PORTS` (normal) | null | **yes** |
| `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE` | same | 291504908 (0x1160030C) | 0 | R | CAR_ENERGY (dangerous) | mW | **yes** |
| `INFO_EV_BATTERY_CAPACITY` | same | 291504390 (0x11600106) | 0 | R | CAR_INFO (normal) | Wh | **yes** |

**Recorded as candidates but not bound** (catalog comment): `PARKING_BRAKE_ON`, `TIRE_PRESSURE`
(needs a wheel-area decision), `ODOMETER` (needs a DOUBLE value type) and `INFO_MAKE/MODEL/MODEL_YEAR/FUEL_TYPE`
(need a STRING data type). **Audio volume has no AAOS binding** (catalog KDoc: it is a CarAudioManager
concern, not a VHAL property).

### 5.4 OBD-II

| Aspect | Fact (file) |
|---|---|
| Transport | **Bluetooth Classic RFCOMM / SPP** to an adapter already paired in system settings: `createRfcommSocketToServiceRecord(UUID 00001101-0000-1000-8000-00805F9B34FB)` (`aaos-shell/.../ObdBluetooth.kt`). No BLE, Wi-Fi or USB. No scanning (`BLUETOOTH_SCAN` is not declared). The chosen adapter is stored in SharedPreferences `obd_adapter` (`address`, `name`). |
| I/O loop | Writes `command + "\r"` in US-ASCII and reads byte by byte until `>`. It polls `available()` every `POLL_MS = 20L`, with `REPLY_TIMEOUT_MS = 10_000L` per command and no retry within a command. |
| Init | `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP0` (reset, echo off, linefeeds off, spaces off, headers off, automatic protocol). The same list is defined twice: `ObdLiveVehicleAdapter.SETUP` and `ObdCommandPolicy.SETUP`. |
| Protocol selection | `ATSP0` (automatic) only. No `ATDP`, `ATI`, `ATST` or `ATAT` is sent (grep: 0 hits). |
| Discovery | Mode 01 PIDs `00`, `20`, `40`. The 32-bit masks from several ECUs are OR-ed together, and discovery continues to the next block only if its bit is set. Only PIDs in the table below become capabilities. |
| Command policy | Live adapter: `SETUP` or `Regex("01[0-9A-F]{2}")` only. Borrowed link and `ObdCommandPolicy`: `SETUP` or `Regex("0[123][0-9A-F]*")`. **Mode 04 (clear DTCs) and above are refused before any byte is written**, in three places (adapter, `PolicedObdTransport`, `BluetoothObdTransport.send`). |
| Clone-ELM327 handling | The only check: any setup reply containing `?` puts the link in `UNREADABLE`. Replies have `SEARCHING...` stripped and are split on `\r \n >`. Decoders accept only an exact `41 <pid> <n bytes>` line; anything else is "no reading". No version or clone identification is done. |
| DTCs | **Mode 03 only** (`ObdCommandPolicy.READ_STORED_CODES = "03"`), decoded by `Mode03Decoder`: CAN count-byte form, pre-CAN 3-pairs-per-frame form, and ISO-TP multi-frame. `NO DATA` → `OBD_NO_RESPONSE` (never "no codes"). `?`, `UNABLE TO CONNECT`, `ERROR`, `STOPPED`, `BUFFER FULL`, `BUS BUSY`, `FB ERROR`, `DATA ERROR` → `OBD_UNREADABLE_RESPONSE`. **Mode 07, 0A and 02 are never sent; mode 04 does not exist.** Codes are read on demand (`AuroCopilotGraph.refreshObdDiagnostics()`), not polled. |
| Failure states | `ObdLinkState { NO_ADAPTER_CHOSEN, CONNECTED, PERMISSION_NEEDED, UNREACHABLE, UNREADABLE }`. A PID that starts failing emits one `VEHICLE_ERROR`, not one per poll. A lost link closes the socket, reports, and the loop reconnects after 5 s. |
| Head unit with no adapter chosen, or no permission | `obdLiveStep` → `WAIT`. Nothing is sent. |

**PIDs decoded** (`ObdLiveVehicleAdapter.PIDS`):

| Mode+PID | Capability id | Bytes | Formula (as coded) | Unit |
|---|---|---|---|---|
| 01 04 | `ENGINE_LOAD` | 1 | `b[0] * 100.0 / 255.0` | % |
| 01 05 | `COOLANT_TEMP` | 1 | `b[0] - 40.0` | °C |
| 01 0C | `ENGINE_RPM` | 2 | `(b[0] * 256 + b[1]) / 4.0` | rpm |
| 01 0D | `VEHICLE_SPEED` | 1 | `b[0] / 3.6` (km/h to m/s) | m/s |
| 01 11 | `THROTTLE_POSITION` | 1 | `b[0] * 100.0 / 255.0` | % |
| 01 2F | `FUEL_LEVEL` | 1 | `b[0] * 100.0 / 255.0` | % |
| 01 46 | `AMBIENT_TEMP` | 1 | `b[0] - 40.0` | °C |
| 01 5E | `ENGINE_FUEL_RATE` | 2 | `(b[0] * 256 + b[1]) / 20.0` | L/h |

One poll sends one request per supported PID, in sequence. At most 8 requests per 1 s cycle;
whether a real adapter completes them within 1 s is **UNVERIFIED** ("HARDWARE DEPENDENT", per the
`DEFAULT_MAX_READING_GAP` KDoc). Every OBD capability is `writable = false`,
`safetyLevel = SAFETY_RESTRICTED`, `contextOnly = true`, `protectionLevel = DANGEROUS` (from
BLUETOOTH_CONNECT), and `source = SYSTEM`.

**Unit mismatch to note.** The AAOS `FUEL_LEVEL` binding has unit `mL`, while the OBD `FUEL_LEVEL`
capability uses `%`. Both use the same capability id.

### 5.5 Domain signal model and data flow

- **`Value`** (A1): `StringValue(String)`, `NumberValue(Double)`, `BooleanValue(Boolean)`, `NullValue`.
  There is no unit, timestamp or quality field on `Value` itself.
- **`VehicleState`**: `schemaVersion`, `propertyId`, `desired?`, `current`, `reported?`,
  `verified?`, `consistent`, `freshness: Instant` and `status: StateStatus {FRESH, STALE, UNKNOWN}`.
- **`VehicleCapability`**: `schemaVersion`, `id`, `category`, `readable`, `writable`, `supported`,
  `protectionLevel {NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED}`, `safetyLevel {NON_CRITICAL, SAFETY_RESTRICTED}`,
  `grantableToThisApp`, `dataType {FLOAT, INT, BOOLEAN, ENUM}`, `unit?`, `source {SYSTEM, VENDOR}` and `contextOnly`.
- **`VehicleEvent`**: `schemaVersion`, `eventId`, `propertyId`, `value`, `correlationId?` and `timestamp`.
- `CURRENT_SCHEMA_VERSION = 1`. Any other value throws (`requireSchemaVersion`).
- **Analytics layer** (`domain-analytics/.../AnalyticsModels.kt`, A2):
  - `MetricDescriptor` has `schemaVersion`, `id`, `label`, `category`, `dataType`, `unit`,
    `propertyId`, `source {VEHICLE, DERIVED}`, `minSampleIntervalMs`, `supportsSubscription` and
    `conceptualObd2Pid`.
  - `MetricValue` is `Success(value, timestamp)`, `Unavailable(reason, timestamp)` or
    `Error(VehicleError, timestamp)`. This is the closest thing to a quality flag.
  - Also: `TelemetrySnapshot`, `MetricAggregates`, `DerivedMetric` (with `ConfidenceLevel {HIGH, MEDIUM, LOW, UNAVAILABLE}`),
    `TripSummary`, `DrivingScore` and `DrivingScoreComponent`.
  - Origin is declared per binding, not per value: `VehicleDataOrigin {PLATFORM, SIMULATED, OBD_ADAPTER}`.
- **Flow** (`AuroCopilotGraph.kt:584-688`, A8):
  1. `adapter` → `CapabilityRegistry.refresh(adapter.getCapabilities())`, read **once at
     construction**.
  2. → `AdapterVehicleDataProvider` (capability-driven `MetricBinding` table;
     `minSampleIntervalMs` default `1_000`, and `200` for speed).
  3. → `TelemetryCollector`: one coroutine per metric on `Dispatchers.Default`, plus an empty
     "clock tick" snapshot every `DEFAULT_TICK_INTERVAL_MS = 5_000`.
  4. → `InMemoryVehicleRepository`: history, trips and derived metrics.
  5. → `DeterministicAnalyticsEngine`, then out to three consumers:
     - the UI (`DefaultAnalyticsUiState` in `:ui-analytics`);
     - the agent (`AnalyticsQueries`, the `query_vehicle_analytics` tool);
     - JSON persistence (trips).
  `minSampleIntervalMs` does **not** throttle ingestion. Its only uses are freshness windows
  (`× 10`) in `agent-analytics/.../AnalyticsQueries.kt:184,362`.

### 5.6 Other sensor sources

grep of all `*/src/main` for `SensorManager`, `LocationManager`, `android.location`,
`android.hardware.Sensor` and `CameraManager` found **0 hits**. No location permission is
declared. **No GPS, accelerometer, gyroscope, phone sensor, TPMS, camera, raw CAN, canbox, or
manufacturer head-unit API is read today.** The only vehicle sources are CarService (AAOS), the
ELM327 over SPP, and the simulator.

### 5.7 What is writable, per build

| Build | HVAC temp / power / fan | Audio volume |
|---|---|---|
| JVM / mock | Writable in memory | Writable in memory |
| SIMULATED | Writable (mock-backed, "simulated cabin") | Writable (mock-backed) |
| PLATFORM (AAOS shell) | The binding is writable, but its tier is `SIGNATURE_PRIVILEGED`, and the shell's `PlatformShellPermissionState.systemSignedOrOemAllowlisted()` returns `null` (`AuroCopilotActivity.kt:1917-1934`). So `computeGrantability` is false and the policy denies with `PERMISSION_ERROR` (PolicyEngine step 4). Whether a platform-signed or privileged install can write is **UNVERIFIED**. | **No capability**, so DENY with `CAPABILITY_ERROR` |
| OBD_ADAPTER (head unit) | **No HVAC capability exists.** The registry only holds discovered PIDs. | No capability |

**A temperature request on the OBD head-unit build.** `set_hvac_temperature` targets capability
`HVAC_TEMPERATURE_CONTROL`, which is absent from the registry. `PolicyEngine` step 2 ("unknown /
unsupported capability → DENY (CAPABILITY_ERROR)") then applies. Even if a call reached the
adapter, `setProperty` returns `REPORTED_FAILURE` with `CAPABILITY_ERROR` (pinned by
`ObdLiveVehicleAdapterTest` "writes and commands are refused as read-only"). **No end-to-end test of
this utterance on a head-unit graph was found**, so the exact user-facing wording is UNVERIFIED.

---

## 6. Data recorded today (potential ML training data)

All files sit in the app's private `filesDir`; paths are from `AuroCopilotActivity.kt` `constructGraph`.
A SIMULATED graph appends `.simulated` to the trip, maintenance and activity file names
(`AuroCopilotGraph.kt:510-520`). Backup and device transfer are excluded (section 4).

| Store | File / location | Content | When written | Format | Encryption | Retention / bound |
|---|---|---|---|---|---|---|
| Raw telemetry history | **in memory only** (`InMemoryVehicleRepository`) | per-metric `MetricValue.Success(value, timestamp)` and error history | every delivered sample | Kotlin objects | n/a | `maxHistoryDuration = 24 h`, `maxDataPointsPerMetric = 10_000`; **lost on process death** |
| Completed trips | `analytics_trips.json` | `formatVersion: 1`; per trip: `tripId`, `vehicleScope`, `startTimeEpochMs`, `endTimeEpochMs`, `distanceKm`, `durationSeconds`, `avgSpeedKph`, `maxSpeedKph`, `idleSeconds`, `hardAccelerationEvents`, `hardBrakingEvents`, `speedConsistency`, `fuelConsumptionLPer100Km`, `energyConsumptionWhPerKm`, `drivingScore{overall, coverage, components…}` | when a trip ends | JSON, temp file then atomic rename | **plaintext** (no cipher parameter) | `maxTrips = 200` (store) / `maxStoredTrips = 200` (repo config); retention default `DAYS_90` (choices 7/30/90/365) |
| Maintenance log | `maintenance.json` | user-entered service entries | on edit | JSON, `FORMAT_VERSION = 1` | plaintext | n/a |
| Activity log | `activity.json` + key in `activity-custody/` | closed values only (kind, outcome, subject, profile), never words | per turn / trip | JSON | **AES-256-GCM**, Keystore-wrapped key (ADR-092) | `DAYS_30` default |
| Driver roster, retention policy, dashboard pins | `drivers.json`, `retention.json`, `dashboard_pins.json` | profiles, choices, pinned ids | on edit | JSON | plaintext | n/a |
| Conversation memory | `l4-memory/` | the 4 memory stores (only if the driver keeps conversations) | per turn | codec in `:memory` | at-rest encryption, Keystore custody (ADR-040) | `DAYS_30` default |
| DTCs | **not persisted**; last reading held in `Obd2DiagnosticsSource.last` | codes, origin, timestamp | on demand | n/a | n/a | process lifetime |

**Bytes per hour of driving: UNVERIFIED** (not measured). Structurally, the only persisted driving
record is **one `TripSummary` per trip**. Raw time series are never written to disk, so the
on-device data today is per-trip aggregates, not samples.

**Trip definition** (`VehicleRepositoryConfig`): starts at the first speed > `startSpeedMps = 0.3`.
Ends after `endHoldDuration = 60 s` at or below that speed, or when `maxTripDuration = 2 h` is
reached. Trips shorter than `minTripDuration = 30 s` are discarded. Gaps over `maxSampleGap = 10 s`
are not integrated.

**Driving score** (`domain-analytics/.../AnalyticsEngine.kt`, `vehicle-integration-analytics/.../DeterministicAnalyticsEngine.kt`, A6):

| Component | Weight | Formula (verbatim string in code) | Inputs / thresholds |
|---|---:|---|---|
| `smooth_acceleration` | 0.25 | "100 − 25 × hard acceleration events/hour, clamped to [0, 100]" | event when Δv/Δt ≥ `hardAccelerationThresholdMps2 = 2.5` m/s² |
| `braking_behavior` | 0.25 | "100 − 25 × hard braking events/hour, clamped to [0, 100]" | event when Δv/Δt ≤ `hardBrakingThresholdMps2 = -2.5` m/s² |
| `speed_consistency` | 0.20 | "100 − (speed CV / target CV) × 50, clamped to [0, 100]" | CV over samples > 0.3 m/s; `speedConsistencyTargetCv = 0.35`; needs ≥ 3 moving samples |
| `idle_time` | 0.15 | "100 − 200 × (idle seconds / trip seconds), clamped to [0, 100]" | idle = both gap endpoints ≤ `idleSpeedMps = 0.3` |
| `efficiency` | 0.15 | "100 × (reference consumption / actual consumption), clamped to [0, 100]" | needs `referenceFuelConsumptionLPer100Km` or `referenceEnergyConsumptionWhPerKm`, both **default null**; ≥ `minEfficiencySamples = 5`; distance ≥ `minTripDistanceKm = 0.05` |

- Events of the same kind within `eventDebounce = 2 s` count once.
- The acceleration and braking components are unavailable below `minScorableTripDuration = 60 s`.
- Overall score = Σ(score × weight) / Σ(available weights). `coverage` = Σ(available weights).
- **There is no speeding component** (grep for "speeding" or "speed limit" found 0 hits).
- The shell never passes `vehicleType` or a reference consumption (`AuroCopilotGraph` default
  `VehicleType.UNKNOWN`), so **the efficiency component is always unavailable in the shipped
  app**. Coverage is therefore at most 0.85.
- Fuel consumption = mean `ENGINE_FUEL_RATE` (L/h) × trip hours ÷ km × 100.

**Simulator** (`ScriptedDriveVehicleAdapter`): deterministic, no randomness.
- `STANDARD_LOOP` is 600 s with 12 segments, including a pull-away of about 2.7 m/s², a 60 km/h
  cruise with ±0.8 m/s sine "wobble" (20 s period), a hard stop of about −2.8 m/s², and parked
  head and tail.
- Derived signals: RPM = `IDLE_RPM 800` + `110` × m/s, capped at `3_500`. Fuel drops by
  `0.14` %/km of a `50` L tank. Coolant warms from `25` °C toward `90` °C with τ = `240` s.
  Odometer starts at `12_000` km. Scenarios: `LOW_FUEL` starts at `12` %, `LOW_OIL` sets oil code 1.
- **It cannot replay recorded data**, and nothing in `aaos-shell`, `ui-analytics`,
  `vehicle-integration-analytics` or `app` exports telemetry or trips as CSV or JSON (grep for
  export, csv, share intent: no hits). Getting `analytics_trips.json` off a device would take
  `adb`/`run-as` on a debuggable build; this was not tested this session.

**Existing ML, statistics or anomaly code.** None beyond the deterministic thresholds above, the
5-minute rolling efficiency window (`ROLLING_WINDOW`), and min/max/avg aggregates. There is **no
TFLite, ONNX, LiteRT or MediaPipe dependency**: those names appear only in comments, and
`testing/.../SlmEngineBoundaryTest.kt` **forbids** importing `llama|llava|gguf|mediapipe|litert|onnx|tensorflow` in
`domain, tooling, testing, agent, memory, rag, voice, safety, ui`.

---

## 7. AI and voice runtime footprint

**Model location.** `InProcessGgufInference.MODEL_FILE_NAME = "gemma-2-2b-it-Q4_K_M.gguf"`,
expected under `filesDir/models/` (`MODEL_DIRECTORY_NAME = "models"`). It is side-loaded by
`adb push` and never shipped in the APK (ADR-074 D4). ADR-030 records the file as "~1.59 GB".
`DEFAULT_CONTEXT_TOKENS = 2048`, threads = `availableProcessors().coerceIn(1, 4)`. **Load time and
RAM (PSS) idle, loaded and generating: UNVERIFIED.** No measurement was found; grep of
`docs/qa/*.md` and the ADRs found no PSS or `meminfo` record. The QA PDFs and three PNGs matched
"PSS" in a binary grep and were not read.

**Latency records found** (all host-side, none on a head unit):

| What | Number | Source |
|---|---|---|
| Intent parsing, gemma-2-2b-it via `llama-server`, CPU | p50 19.2 s (set 5) | `docs/adr/ADR-087-ninth-tool-analytics-query.md` Measurement table |
| Same, earlier base model | p50 25.1 s | ADR-030 |
| AI eval, dev host | p50 20.4 s | `docs/qa/TEST_PLAN.md:142` |
| LFM 350M run | p50 2,822 ms | ADR-081 |
| Grounded chat (EN) | "p50 ≈ 5 s on the dev laptop" | ADR-104 |
| Urdu grounded chat | "≈ 8–16 s on the dev laptop" | ADR-106 |
| ASR (platform or whisper) | **not measured.** ADR-088 D6 gate: WER EN ≤ 0.15 / UR ≤ 0.25, p95 ≤ 2 s, "still unmeasured" (build.gradle.kts comment) | ADR-088, `aaos-shell/build.gradle.kts:59-63` |
| TTS | **not measured** | `docs/product-intelligence/TESTING_CI_AND_EVIDENCE.md` ("Not measured for content") |

**Behaviour when something is missing:**
- SLM `IN_PROCESS_GGUF`: `Availability { MODEL_FILE_ABSENT, NATIVE_ENGINE_ABSENT, NOT_LOADED, READY, LOAD_FAILED, CLOSED }`.
  The System surface maps these to separate strings (`ModelStatus.ON_DEVICE_MODEL_ABSENT`,
  `ON_DEVICE_ENGINE_ABSENT`, `ON_DEVICE_NOT_LOADED`, `ON_DEVICE_UNAVAILABLE`).
- SLM `LLAMA_SERVER_DEVICE` without a server: AI_ERROR turn (ADR-101 records "AI_ERROR in 188 ms"
  before INTERNET was added).
- SLM `FAKE`: scripted `DemoSlmScripts.standard()`, shown as `shell_status_model_demo`.
- ASR `PLATFORM_ON_DEVICE` (the default): `unavailableReason()` gives "needs Android 13 or later"
  or "this system image has no on-device speech recognizer". It is never silently swapped for the
  fixture (ADR-088).
- ASR `LOCAL_SERVER`: a blank or marker-only transcript, or an unreachable server, throws and
  fails closed (`LocalAsrServerInference`, including the uncommitted change).

**Is the on-device recognizer available for ur-PK / en-US on the CI AAOS image? UNVERIFIED.**
`PlatformAsrAudioDeviceTest` appears in **no** CI matrix class list (grep count 0 in
`.github/workflows/aaos-cloud-test.yml`), so it can only run through the `smoke` suite's
`test_classes` input. `TESTING_CI_AND_EVIDENCE.md:77` records it as "Never ran". The platform
binding's locale is `ur-PK` for Urdu and `en-US` otherwise (ADR-088).

---

## 8. Agent, tools and safety

**The catalog has 9 tools, not 8.** `tooling/.../MvpToolCatalog.kt` `ALL` (verbatim in A5) holds
the 8 frozen entries of spec §3.1 plus `query_vehicle_analytics`, accepted as ACR-N1 and
implemented by ADR-087. Tests pin `assertEquals(9, MvpToolCatalog.ALL.size)`
(`tooling/.../ToolRegistryTest.kt:22`, `ToolProtocolIntegrationTest.kt:206,221`).

| Tool | Args (type, range) | Capability | Classification | Execution | Verification | Confirmation |
|---|---|---|---|---|---|---|
| `get_vehicle_capabilities` | none | `*` | READ_ONLY | GET_PROPERTY | NONE / EXACT_MATCH | no |
| `get_vehicle_state` | none | `*` | READ_ONLY | GET_PROPERTY | NONE / EXACT_MATCH | no |
| `get_hvac_state` | none | `HVAC` | READ_ONLY | GET_PROPERTY | NONE / EXACT_MATCH | no |
| `get_audio_state` | none | `AUDIO` | READ_ONLY | GET_PROPERTY | NONE / EXACT_MATCH | no |
| `set_hvac_temperature` | `temperature` NUMBER req 16.0–30.0; `zone` ENUM opt (VehicleZone wires) | `HVAC_TEMPERATURE_CONTROL` | COMFORT | SET_PROPERTY | EVENT_DRIVEN / NUMERIC_TOLERANCE | no by default |
| `set_hvac_power` | `power` BOOLEAN req; `zone` ENUM opt | `HVAC_POWER_CONTROL` | COMFORT | SET_PROPERTY | EVENT_DRIVEN / EXACT_MATCH | no by default |
| `set_fan_speed` | `speed` NUMBER req 0.0–7.0; `zone` ENUM opt | `HVAC_FAN_CONTROL` | COMFORT | SET_PROPERTY | EVENT_DRIVEN / EXACT_MATCH | no by default |
| `set_audio_volume` | `level` NUMBER req 0.0–100.0 | `AUDIO_VOLUME_CONTROL` | INFOTAINMENT | SET_PROPERTY | BOUNDED_POLLING / EXACT_MATCH | no by default |
| `query_vehicle_analytics` | `kind` ENUM req: `VEHICLE_STATUS, CURRENT_SPEED, CURRENT_RPM, LAST_TRIP, AVERAGE_SPEED, EFFICIENCY, DRIVING_SCORE, SCORE_EXPLANATION, TRIP_COMPARISON, DISTANCE_OVER_PERIOD, TREND, VEHICLE_HEALTH` | `*` | READ_ONLY | GET_PROPERTY | NONE / EXACT_MATCH | no |

Confirmation (`domain/.../PolicyDecision.kt:118`, `confirmationRequired`):
- READ_ONLY, COMFORT, INFOTAINMENT and CONVENIENCE → false.
- SAFETY_RESTRICTED → true.
- SAFETY_CRITICAL → throws.
- `PolicyConfiguration.confirmationRequiredOverrides` can switch on COMFORT, INFOTAINMENT or
  CONVENIENCE. The graph uses the default (empty).

The range bounds are commented as "spec §3.1 placeholder sanity bounds".

**What adding a read-only tool such as `get_tyre_pressure` or `predict_service_due` touches** (facts
from the code and docs; the procedure is the freeze's, not this pack's):
- Freeze §15 (`PHASE_0.8_ARCHITECTURE_FREEZE.md`): "Changes are still possible, but only through
  an Architecture Change Record (ACR)", with fields change, reason, problem, impact, migration,
  risk and validation. The catalog KDoc calls it "a closed catalog". The ninth tool needed ACR-N1
  plus ADR-087.
- Pinned by tests:
  - the `9` count asserts above;
  - `SlmContractArtifactTest.kt:91` and `LlamaServerInferenceTest.kt:149`, which compare the
    grammar's `requestedTool` enum with `MvpToolCatalog.ALL` names;
  - the `:agent-analytics` test pinning `QUERY_VEHICLE_ANALYTICS_KINDS` to `AnalyticsQueryKind`
    (ADR-087 D1).
- The SLM grammar and eval set versions changed for the ninth tool (`GRAMMAR_ITERATION = 3`,
  `EVAL_SET_VERSION = 5`), and ADR-087 set a ship rule (S1: no regression on the 8, ≥ 11/12; S2:
  no substitution) measured on gemma-2-2b.
- Telemetry so far has landed as **context, not tools**. Every OBD and vendor binding carries
  `contextOnly = true` (ACR-070), and the catalog constructor rejects a vendor binding without it.
- `TIRE_PRESSURE` is recorded as needing an area-id decision first, and adding `STRING` or
  `DOUBLE` data types is a spec §4 change (catalog comment).
- ADR-008: no tool may carry `SAFETY_CRITICAL`.

**Adding a module (e.g. `:sensors`, `:ml`).** These are enforced by `testing/.../ModuleBoundaryTest.kt` (650 lines):
- `:domain` has zero Android or AI-framework imports.
- Nothing outside `:vehicle-integration` imports `android.car`.
- Production edges are pinned exactly for these modules: `:agent` → `{:domain, :tooling,
  :safety, :memory, :rag}`; `:voice` → `{:agent}`; `:tooling` → `{:domain, :safety}`;
  `:memory`/`:rag` → `{:domain}`; and the four analytics modules.
- These "core modules" get no network imports or libraries: domain, safety, tooling, testing,
  agent, memory, rag, voice, domain-analytics, agent-analytics, ui-analytics and
  vehicle-integration-analytics.
- The SLM-runtime import ban covers the nine modules listed in section 6.

A new module is not in any of these lists, so no existing guard would pin or forbid its edges. The
precedents: each new module so far came with its own ADR (for example, the analytics modules carry
"post-Sprint-27 extension rung" comments in `settings.gradle.kts`), and the edges were added to
`ModuleBoundaryTest`. CLAUDE.md states that a frozen-boundary change needs an ACR accepted by a
human. Which specific additions count as "changing a boundary" is a judgement for the project
owner (see section 13).

---

## 9. UI inventory

There is one Activity (`AuroCopilotActivity`) with Compose content. Destinations come from
`ShellDestination { COPILOT, HOME, LIVE, GRAPHS, DIAGNOSTICS, TRIPS, SERVICE, ACTIVITY, DRIVERS, SYSTEM }`
(`aaos-shell/.../CockpitScreen.kt:53`).

| Destination | Entry composable(s) | Shows | Depends on |
|---|---|---|---|
| COPILOT | `copilot()` → `AuroCopilotScreen.kt` (1,595 lines), `AdaptiveInputRow` | conversation, confirmations, mic/hands-free, text input | agent graph, voice, `UxMode` |
| HOME | `com.aurocopilot.ui.analytics.OverviewSurface` | overview tiles | analytics UI state |
| LIVE | `VehicleSurface` → `LiveSurface` (`:ui-analytics`) | gauges plus every discovered signal with data status; pinned tiles | discovered metrics |
| GRAPHS | `VehicleSurface` → `GraphsSurface` (630 lines) | time-series plots | in-memory history |
| DIAGNOSTICS | `obdCard()` (OBD adapter card, when present) + `VehicleSurface` → `DiagnosticsSurface` | stored codes or the stated reason; data health; adapter picker | `DiagnosticsSource`, BLUETOOTH_CONNECT |
| TRIPS | `VehicleSurface` → `TripsSurface` | trip history and the score breakdown | trip store |
| SERVICE | `MaintenanceSurface` | maintenance schedule | `maintenance.json` |
| ACTIVITY | `ActivitySurface` | activity log | encrypted log |
| DRIVERS | `DriversSurface` | driver profiles | roster |
| SYSTEM | `SystemSurface` containing `AgentGraphCard` and `DataPrivacyCard` | vehicle link and origin, driving mode, model status, knowledge sections; agent-graph probe; retention / erase | graph status, retention |

**Parked / driving.** While DRIVING or UNKNOWN, the rail is not offered and COPILOT is shown
(`effectiveDestination`); push-to-talk and confirmation stay available. The analytics surfaces
"gate [their] own content while driving" (comment at `CockpitScreen.kt` ~line 339). The exact
per-surface content while driving was not enumerated (UNVERIFIED).

**Breakpoints in code:**
- `FULL_INPUT_ROW_MIN_WIDTH = 783.dp`: below it the input row is `COMPACT` (ADR-103).
- `WIDE_LAYOUT = 900.dp`: at or above it, tile grids use 3 columns, otherwise 2 (`CockpitSurfaces.kt:544`).

**Resolutions tested:**
- CI emulator jobs at `1408x792` (`full-1408x792`, `real-slm-on-emulator`), `1024x768`
  (`responsive-1024x768`, `smoke`), and the head-unit job `headunit-obd-android13-1024x600`
  (API 33 `google_apis`, profile "7in WSVGA (Tablet)", `display: default`). That this profile
  renders at 1024x600 is inferred from the job id (UNVERIFIED).
- AVD profile `automotive_1024p_landscape`.
- Robolectric qualifiers `w1240dp-h792dp-land-mdpi` (4 uses) and `w1240dp-h1600dp-land-mdpi` (1 use).

**Orientation, split-screen, small heights, night mode:**
- No `screenOrientation` lock. The activity handles `orientation|screenSize` itself. Portrait is not
  tested in CI (UNVERIFIED for portrait).
- No `resizeableActivity` attribute. Split-screen behaviour is **UNVERIFIED** (no test found).
- Heights ≤ 600 px are covered only by the head-unit job above.
- The colour scheme is **dark-only**: `auroColorScheme()` = `darkColorScheme(...)`
  (`ui-analytics/.../theme/AuroScheme.kt:16`). There is no `isSystemInDarkTheme`, no
  `values-night`, and the app theme is `Theme.DeviceDefault.NoActionBar`. The app does not follow
  system night mode.
- Languages: `values` (EN) and `values-ur` (UR), switched at runtime; bundle language split is disabled.

---

## 10. Tests and CI

**Counts by kind** (`@Test` annotations this session match the XML counts in section 1):

| Kind | Count | Where |
|---|---:|---|
| JVM unit / integration | 1,959 | 15 modules (`:ui-analytics` excluded) plus `:aaos-shell` unit tests |
| Robolectric | 63 | 6 files in `ui-analytics/src/test` |
| Roborazzi captures | 13 `captureRoboImage` calls | 5 of those 6 files |
| Device (instrumented) | 66 `@Test` | 23 files in `aaos-shell/src/androidTest` |

**CI**: `.github/workflows/aaos-cloud-test.yml` (377 lines), triggered by `workflow_dispatch`
only, with suite `smoke`, `full` or `demo`.
- `jvm` (ubuntu, 100 min timeout, Temurin 21) runs, in order:
  - `./gradlew test --continue`;
  - lint for `:ui-analytics` and `:aaos-shell`;
  - the §28 demo (gate 16/16);
  - assemble release, SIMULATED debug, OBD_ADAPTER debug and androidTest;
  - `api_level_check.py` at minSdk 31;
  - an offline check (no INTERNET in any shipped APK).
- `device` matrix (140 min, x86_64, `swiftshader_indirect`):
  - `full-1408x792`: `android-automotive-playstore` image, API 35 / image `35-ext15`, 18 classes,
    audio on, 3072M RAM.
  - `responsive-1024x768`: 6 classes.
  - `real-slm-on-emulator`: `RealSlmAttemptDeviceTest`, `-Paaos.slmBinding=LLAMA_SERVER_DEVICE`, 2560M RAM.
  - `headunit-obd-android13-1024x600`: API 33 `google_apis`, OBD_ADAPTER build, 3 classes,
    `automotive: false`.
  - `demo-video` (SIMULATED) and `smoke`.
  - Defaults: `AAOS_API_LEVEL: 35`, `AAOS_SYSTEM_IMAGE_API_LEVEL: 35-ext15`,
    `AAOS_TARGET: android-automotive`, `AAOS_PROFILE: automotive_1024p_landscape`.
- `ai-eval` (170 min): llama-server, `RealSlmEvalMain`, `ChatEvalMain` plus `chat_gate.py`,
  whisper-server (`large-v3-turbo-q5_0`) running `VoiceAudioEvalMain` at `--noise-snr-db=15`
  plus `audio_gate.py`, the real-model demo, and `ai_gate.py`.

**Last recorded results** (from `docs/product-intelligence/TESTING_CI_AND_EVIDENCE.md`, which is
itself uncommitted; **not checked against GitHub this session**):

| Run | Commit | Recorded result |
|---|---|---|
| 40524185583 | b28ebee | "All jobs green on attempt 2" |
| 40561240221 | 343cba5 | Failed. All 4 emulator jobs failed at APK build (a comma in a test name). The JVM job failed on the same packaging plus one `VoiceSessionBargeInCutTest` failure ("passed 5/5 local reruns"). In the AI eval, the SLM and chat gates passed and the spoken-corpus gate failed. |

No run exists for `99f7cff` or the current working tree (the doc says so, and the commit is
unpushed). Per-job durations are **UNVERIFIED**; the only one recorded is "Ran (38 min)" for the
recognition step.

**S3 audio-gate failure, A1 vs A2: UNVERIFIED.** No artifact or log for run 40561240221 exists
locally. A repo-wide grep for `40561240221` found only the four `docs/product-intelligence/*.md`
files. The gate's thresholds (`.github/scripts/audio_gate.py`) are `MAX_WRONG_ACTIONS = 0` (A1,
clean + noisy) and `MIN_CLEAN_TRANSCRIBED_SHARE = 0.8` (A2).

---

## 11. Codebase metrics and debt

**Kotlin lines** (`find … -name '*.kt' | xargs cat | wc -l`; "other" means every non-`main`
source set, including test, androidTest and stubs):

| Module | Production lines (files) | Other lines (files) |
|---|---:|---:|
| `:app` | 7,412 (32) | 6,437 (44, incl. `mediaStubs`) |
| `:ui-analytics` | 6,447 (34) | 3,059 (15) |
| `:aaos-shell` | 5,798 (16) | 6,377 (49, incl. androidTest) |
| `:agent` | 5,339 (29) | 6,697 (35) |
| `:vehicle-integration` | 3,782 (14) | 5,743 (33, incl. 10 `carStubs` files) |
| `:rag` | 3,002 (19) | 2,690 (15) |
| `:vehicle-integration-analytics` | 2,815 (12) | 2,655 (14) |
| `:agent-analytics` | 2,398 (8) | 1,848 (9) |
| `:tooling` | 2,124 (10) | 3,968 (17) |
| `:domain` | 1,960 (20) | 2,843 (17) |
| `:memory` | 1,703 (10) | 2,038 (9) |
| `:domain-analytics` | 1,599 (12) | 603 (5) |
| `:voice` | 1,494 (13) | 1,477 (9) |
| `:ui` | 597 (4) | 470 (5) |
| `:safety` | 486 (4) | 544 (5) |
| `:testing` | 0 | 1,360 (7) |
| **Total** | **46,956** | **48,809** |

Plus C++: `aaos-shell/src/main/cpp/aurocopilot_llm.cpp`, 163 lines.

**TODO / FIXME / HACK / XXX:** grep over `*.kt`, `*.kts`, `*.cpp` and `*.py` (excluding build/ and
third_party/) found **0 hits**. **"not claimed":** 3 hits in Kotlin:
- `LayoutRegressionDeviceTest.kt:334` (a layout limitation recorded rather than hidden);
- `AndroidAudioBindingTest.kt:34` (real mic/speaker not covered);
- `carStubs/.../VehiclePropertyIds.kt:109` (a property's exposure question).
ADRs have their own "Not claimed" sections; those were not enumerated.

**Open-marker comments in production sources** (`OPEN — …`, `EXPERIMENT REQUIRED`, `REQUIRES
BENCHMARK`, `HARDWARE/AAOS DEPENDENT`, `UNVERIFIED`, `UNMEASURED`), by module: `domain` 6,
`app` 9 (6 "OPEN — MODEL BENCHMARK", 3 "UNVERIFIED"), `rag` 6 ("OPEN — MODEL BENCHMARK"), `safety` 4,
`agent` 3, `vehicle-integration` 4 (2 AAOS DEPENDENT, 1 HARDWARE DEPENDENT, 1 REQUIRES BENCHMARK),
`voice` 2, `tooling` 1, `domain-analytics` 1, `ui-analytics` 1, `aaos-shell` 1.

**Largest production files:**

| File | Lines |
|---|---:|
| `aaos-shell/.../AuroCopilotActivity.kt` | 1,952 |
| `app/.../AuroCopilotGraph.kt` | 1,595 |
| `aaos-shell/.../AuroCopilotScreen.kt` | 1,595 |
| `vehicle-integration/.../aaos/AaosVehicleAdapter.kt` | 953 |
| `agent-analytics/.../AnalyticsNarrator.kt` | 897 |
| `agent/.../CommandTurnProcessor.kt` | 817 |
| `vehicle-integration-analytics/.../DeterministicAnalyticsEngine.kt` | 751 |
| `app/.../eval/RealSlmEvalMain.kt` | 640 |
| `ui-analytics/.../GraphsSurface.kt` | 630 |
| `tooling/.../CommandExecutor.kt` | 624 |

**Duplicated logic and unused items (fact):**
- The ELM327 `SETUP` list is defined twice, identically: `domain-analytics/.../Obd.kt:30` and
  `vehicle-integration/.../obd/ObdLiveVehicleAdapter.kt:471`.
- `"SEARCHING..."` stripping and the reply split appear 3 times: `PidDecoder.dataBytes`,
  `PidDecoder.supportMask` and `Mode03Decoder.decode`.
- Mode 01–03 allowlist regexes appear in two places: `ObdCommandPolicy.READ_ONLY_OBD` and
  `ObdLiveVehicleAdapter.BORROWED`.
- Lint `UnusedResources`: `shell_conversation_mode_title`.
- `aaos-shell/libs/android.car.jar` is present but referenced by no build script (the
  ModuleBoundaryTest guard asserts the shell declares no android.car classpath entry).
- `MetricBinding.conceptualObd2Pid` names PIDs such as `"01A6"` (`AdapterVehicleDataProvider.kt:151`)
  that `ObdLiveVehicleAdapter.PIDS` does not decode.

---

## 12. Appendix

See [`APPENDIX_CODE.md`](APPENDIX_CODE.md): 41 verbatim blocks in sections A1–A10, each labelled
with its file path and line range.

---

## 13. Open questions

**Couldn't be determined this session:**
1. RAM (PSS) idle, with the model loaded, and during generation; model load time; on-device token
   rate. There is no record, and no device was available.
2. Whether `IN_PROCESS_GGUF` has ever been built and run on any device or emulator.
3. Whether the platform on-device recognizer exists for `ur-PK` and `en-US` on
   `android-35-ext15` automotive images. `PlatformAsrAudioDeviceTest` is in no CI matrix.
4. Run 40561240221's audio gate: A1 or A2, with the numbers. The artifact isn't local.
5. Per-job CI durations and results, checked against GitHub (no network calls were made).
6. Whether `99f7cff` plus the current working tree pass CI. No run exists.
7. Real ELM327 behaviour: how long an 8-PID poll takes, clone-adapter quirks, and slow protocol
   searches (K-line / ISO 9141 / KWP2000) against the 10 s reply timeout. No hardware test is
   recorded in the repo.
8. Change mode (ON_CHANGE / CONTINUOUS) of each bound VHAL property, and which thread delivers
   CarPropertyManager callbacks (no `Handler` is passed).
9. Whether a platform-signed or privileged install can actually perform HVAC writes on a real AAOS
   vehicle (`systemSignedOrOemAllowlisted` returns `null` in the shell).
10. Bytes per hour of driving for the trip store, and APK sizes for every variant except the
    default debug build.
11. Behaviour below API 31 (BLUETOOTH_CONNECT absent, no legacy BLUETOOTH permission declared). No
    build at minSdk 29 or 30 was attempted.
12. Split-screen, portrait, and per-surface driving-mode content.
13. The user-facing wording for "set the temperature to 22" on a head-unit graph (no end-to-end test).

**Decisions for the project owner:**
1. Whether a new sensor source or prediction is **context** (`contextOnly`, as all telemetry is
   today) or a **tool**. The tool route goes through the closed catalog, pinned count tests, the
   grammar/eval version bump, and ADR-087-style ship rules.
2. Whether a `:sensors` or `:ml` module is a frozen-boundary change needing an ACR, and which
   `ModuleBoundaryTest` edges and bans (network, SLM-runtime imports) it should be held to.
3. Whether raw time series may be **persisted** at all (today only trip aggregates are), in what
   form, and whether plaintext JSON is acceptable for driving data. Trips are unencrypted; the
   activity log and memory are encrypted.
4. Whether an export path (CSV/JSON) off the device is wanted, given the offline/no-backup
   posture in `data_extraction_rules.xml`.
5. Whether the head-unit floor stays at Android 12 (minSdk 31), and whether voice must work on
   Android 12 head units (it currently needs 33).
6. Whether a 32-bit `armeabi-v7a` build of the llama.cpp engine is in scope (only arm64-v8a and
   x86_64 are configured).
7. Whether DTC modes 07/0A, freeze frame (02), VIN (09) or more mode-01 PIDs are wanted. Each is
   inside or outside ACR-O1's read-only line (01–03 allowed; 04+ refused).
8. Whether the driving score should gain a speeding component and a configured efficiency
   reference / `vehicleType` (efficiency is always unavailable in the shipped app).
9. The `FUEL_LEVEL` unit difference (AAOS `mL` vs OBD `%`) under one capability id.
10. Whether `uses-feature android.hardware.type.automotive`, `distractionOptimized` metadata, or
    other car-app metadata are intended (none are declared).
11. Whether to commit or push the 11 modified files, the new guard test, and `docs/product-intelligence/`,
    and whether to push `99f7cff`.
