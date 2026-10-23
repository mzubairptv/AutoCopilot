# ADR-101 — Cloud test plan findings: ACR-I1 (opt-in network for the device SLM binding) and the platform-API floor

**Date:** 2026-10-23
**Status:** ACCEPTED. ACR-I1 is the user's decision of 2026-10-23. Implemented and host-verified; the
device evidence is the cloud run recorded in `docs/qa/` once the full plan (`docs/qa/TEST_PLAN.md`)
passes.
**Context:** the first full cloud run of the test plan (GitHub Actions run 39946200055: JVM job, four
emulator jobs, real-SLM eval job) — the first time the suite ran on an Android 13 head-unit-class
emulator and on a `userdebug` AAOS image.

## Decisions

- **D1 — ACR-I1: network only where a build asks for the network SLM, and only in debug.**
  - Finding: `RealSlmAttemptDeviceTest` (opt-in, `realSlmAttempt=1`) failed in 188 ms with
    `AI_ERROR`. The app has no `INTERNET` permission (the offline guarantee, Phase 0 §20), and Android
    refuses every socket — loopback and the emulator's `10.0.2.2` included — without it. So the
    `LLAMA_SERVER_DEVICE` binding (ADR-060) could never reach its server on any build.
  - Decision (the user's): `src/llamaServerDevice/AndroidManifest.xml` adds `INTERNET` and a network
    security config permitting cleartext to `10.0.2.2`, `127.0.0.1` and `localhost` only. It is merged
    into the **debug** source set **only** when the build selects `-Paaos.slmBinding=LLAMA_SERVER_DEVICE`.
  - Verified merges (2026-10-23): default debug — no INTERNET; default release — none;
    LLAMA_SERVER_DEVICE debug — INTERNET + loopback-only cleartext; LLAMA_SERVER_DEVICE release — none
    (the release cannot reach a server, by design; the build says so).
  - Guard: `OfflineGuaranteeManifestTest` (INTERNET never in `src/main`, either permission form; the
    overlay adds INTERNET and nothing else; cleartext to the three loopback hosts only, no base config;
    the overlay wired to `debug` inside the binding guard, in one place; the URL host check present).
  - Hardening from the guardian review: INTERNET itself is not host-limited (only cleartext is), so the
    build now **fails** when `aaos.slmBaseUrl` or `aaos.asrBaseUrl` names a host other than the three
    loopback hosts; and the CI JVM job checks the **packaged** release, SIMULATED and head-unit APKs
    with `aapt2 dump permissions` — none may request INTERNET.

  **ACR-I1 in the freeze §15 form:**

  | | |
  |---|---|
  | Change | `INTERNET` + a network-security config allowing cleartext to `10.0.2.2`, `127.0.0.1`, `localhost`, merged into `debug` only when `aaos.slmBinding=LLAMA_SERVER_DEVICE`; configured SLM/ASR URLs must name one of those hosts |
  | Reason | The ADR-060 device transport (`LLAMA_SERVER_DEVICE`) is the only way to measure the real model from a device; it could never connect |
  | Problem | Android refuses every socket, loopback included, without `INTERNET`; the app declares none (Phase 0 §20) |
  | Impact | One opt-in debug variant. `src/main`, every release build and every other binding are unchanged and offline |
  | Migration | None — an additive overlay; no existing build changes |
  | Risk | In that variant every library in the APK can open sockets; mitigated by the debug-only scope, the loopback URL check, and the packaged-APK check on every shipped variant |
  | Validation | The four merged manifests (2026-10-23), `OfflineGuaranteeManifestTest`, the CI `aapt2` check, and `RealSlmAttemptDeviceTest` passing against llama-server through this build |
- **D2 — Our code may not call a platform API above the build's minSdk.**
  - Finding: on Android 13 the head-unit build (minSdk 31) threw `NoSuchMethodError` for
    `java.nio.file.Path.of` while building the graph. A dexdump scan of the APK against the SDK's
    `api-versions.xml` then found three more, including two that also break the **AAOS** build:
    `Files.readString` / `Files.writeString` exist only from **API 36.1**, and the trip-history,
    maintenance and dashboard-preference stores (and the OKF reader/writer) called them. On the API-35
    image those stores would throw an `Error` their `catch (Exception)` does not catch.
    `Stream.toList()` (API 34, OKF bundle) was the fourth.
  - Fix: writes use `kotlin.io.path` `writeText` (UTF-8, same create/truncate semantics, API 26);
    reads use a **strict** UTF-8 decode (`readUtf8Strict`, REPORT on malformed input) so a corrupt
    store is still reported as a load problem — `readText` would have substituted U+FFFD and loaded
    it (guardian review; pinned by `JsonTripHistoryStoreTest`, mutation-checked against a lenient
    read). Plus `Paths.get` and `Collectors.toList()`. The JVM-only eval mains were changed the same
    way so the scan stays clean without exceptions for them.
  - Guard: `tools/qa/api_level_check.py` runs in the CI JVM job on the head-unit APK at minSdk 31
    (the strictest floor). Allowed by design: `android/car/` (the AAOS platform library, never bound
    by the head-unit build) and `java/net/http/` (the JVM eval transport; devices bind
    `HttpURLConnection`). Android lint could not see these: the calls live in plain JVM modules.
- **D3 — Test-harness defects the cloud exposed (fixed in the tests, not by loosening them).**
  - `DrivingStateDeviceTest` passed `2>&1` to `UiAutomation.executeShellCommand`, which runs no shell;
    `inject-vhal-event` counts arguments, so it injected the zone (`0`) as the gear and left a
    `userdebug` image in DRIVING (AAOS then blocked the shell for later classes). stderr is now read
    with `executeShellCommandRwe`.
  - `ShellOnDeviceProofTest` typed before the bind settled (the field is not rendered while the mode
    is still UNKNOWN, ADR-064); it now waits for the bind and the field.
  - `TelemetryCollectorTest` waited for "no current trip", which is also true before the first sample
    arrives; it now waits for the ended trip itself.
  - **The intermittent §28 device stall** (15 min with nothing logged, in both audio-on and audio-off
    runs; very likely rung 27's "~16 minute" stall as well). A watchdog thread dump put it in
    scenario 10 with every thread idle. Cause: the demo's `GatedSpeaker` parks the FIRST chunk it
    sees, and a voice turn returns `Speaking` when its playback is launched, not when it runs — so a
    barge-in that cancelled speech 1 before it played left the gate unengaged, the interrupting
    speech was parked instead, and `awaitSpeechEnd()` waited forever. Fix: the gate flag is atomic
    and exposes `holding`; scenario 10 awaits it (bounded) before barging in.
  - Test code on the Android 12+ head unit: `Stream.toList()` (`MockRungDeviceTest`) replaced; the
    API-34 `executeShellCommandRwe` is `SDK_INT`-guarded. The CI scan now covers the instrumentation
    APK too (one allowed, guarded call).
  - A clean `assembleRelease` failed: the release signs with the debug key as a fallback, and
    `~/.android/debug.keystore` exists only after a debug build. `validateSigningRelease` now depends
    on `validateSigningDebug` (which creates it) whenever that fallback is taken.
  - The screen tour captures as the shell user (`screencap` via `UiAutomation`) into
    `/data/local/tmp`: app-private files were unreachable on AAOS, where apps run as the driver user.
- **D4 — The layout floors, and the input row's minimum field width.** `LayoutRegressionDeviceTest`
  failed at 1408x792 (launch 147.4 dp vs 200, mic card 39.8 dp vs 127) on **both** the plain and the
  Play API-35 images, so the image was not the cause (a first hypothesis that it was is withdrawn;
  the full suite stays on the Play image only because the developer AVD uses it). Both images render
  the panel at density ~1.43 (a 983.8 dp window, a ~796 dp input row). The device-measured buttons
  and gaps take ~622 dp, leaving the field ~174 dp; D5's first-draft minimum of 200 dp therefore
  wrapped the row, and the 88 dp second line is the whole regression: 147.4 + 88 = 235.4 dp, the
  floors' own reference measurement (235.46 dp). So the floors were measured on this density with a
  single-line row, and `INPUT_FIELD_MIN_WIDTH` is now **160 dp** — below the ~174 dp field that
  reference layout had, so it stays one line, while any row too narrow for the buttons themselves
  (1024x768: ~528 dp) still wraps. `AdaptiveInputRowTest` pins the reference panel (796 dp → one
  line). The 1024x768 list heights remain a recorded limitation (TEST_PLAN §7).

- **D5 — The Copilot input row adapts to its width (commits `8fc8fa7`, `7effebd`).** The first cloud
  run on the 1024x768 Automotive profile showed the plain `Row` squeezing the Analytics toggle into one
  letter per line and the text field to zero width. `AdaptiveInputRow` measures every control at its
  natural width; the row stays one line when it fits with the field at ≥ 160 dp (D4), otherwise the
  language/Memory/Analytics toggles move to a second line. Pinned by `AdaptiveInputRowTest` (pure
  plan, device-measured dp) and `InputRowLayoutDeviceTest`. The second line costs list height on
  narrow or dense displays — which is what `LayoutRegressionDeviceTest` measures (D4). Lowering the
  constant also lowered `InputRowLayoutDeviceTest`'s field floor (it asserts ≥ the constant), so
  `AdaptiveInputRowTest` now holds an independent floor: ≥ 150 dp, from the hint's measured width
  (~121 dp + 2 × 16 dp padding). In Urdu chrome at 1408x792 the row stays on one line (tour
  screenshot 20, run 39968197384), and its wider labels leave the field narrower, so the Urdu hint
  wraps to two lines inside it (cosmetic: input stays single-line). The layout floors are measured
  in English only.
- **D6 — The release build, and the JVM-only transport.** A clean `assembleRelease` failed twice in
  the cloud: first on signing (D3), then in R8 — "Missing class java.net.http.*", referenced from
  `LlamaServerInference`, the JVM-host transport. Android ships no `java.net.http` and AGP 8+ makes a
  missing class fatal, so release had been red unnoticed since that reference reached the
  composition root. `proguard-rules.pro` gains `-dontwarn java.net.http.**` (the `android.car`
  pattern). Because R8 no longer stands between an APK and that transport, the shell build now
  **refuses** `-Paaos.slmBinding=LLAMA_SERVER_JVM` at configuration time (an APK built with it threw
  `NoClassDefFoundError` while building the graph — a launch crash, not the promised AI_ERROR turn);
  `ShellTransportConfigTest` guards the refusal. Verified: release builds with R8 (3.1 MB) and
  `aapt2` shows no INTERNET in it.

## Not claimed

- No real vehicle, head unit, ELM327 adapter or real speech was used; all device evidence is emulator
  evidence.
- ACR-I1 does not make any release build networked, and does not change what the default debug build
  can do.
