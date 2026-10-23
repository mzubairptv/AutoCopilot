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
  - Guard: `OfflineGuaranteeManifestTest` (INTERNET never in `src/main`; the overlay adds INTERNET and
    nothing else; cleartext to the three loopback hosts only, no base config; the overlay wired to
    `debug` inside the binding guard, in one place).
- **D2 — Our code may not call a platform API above the build's minSdk.**
  - Finding: on Android 13 the head-unit build (minSdk 31) threw `NoSuchMethodError` for
    `java.nio.file.Path.of` while building the graph. A dexdump scan of the APK against the SDK's
    `api-versions.xml` then found three more, including two that also break the **AAOS** build:
    `Files.readString` / `Files.writeString` exist only from **API 36.1**, and the trip-history,
    maintenance and dashboard-preference stores (and the OKF reader/writer) called them. On the API-35
    image those stores would throw an `Error` their `catch (Exception)` does not catch.
    `Stream.toList()` (API 34, OKF bundle) was the fourth.
  - Fix: `kotlin.io.path` `readText`/`writeText` (UTF-8, same create/truncate semantics, API 26),
    `Paths.get`, `Collectors.toList()`. The JVM-only eval mains were changed the same way so the scan
    stays clean without exceptions for them.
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
- **D4 — The layout floors' reference configuration.** `LayoutRegressionDeviceTest` states its
  floors for 1408x792 at mdpi, measured on the developer AVD (`android-automotive-playstore` image).
  The plain `android-automotive` image renders the same 1408x792 panel at density ~1.43 (Compose
  window 983.8 dp), so the full suite now runs on the playstore image — the reference — and the
  1.43-density images are covered by the responsive job and recorded as a known limitation.

## Not claimed

- No real vehicle, head unit, ELM327 adapter or real speech was used; all device evidence is emulator
  evidence.
- ACR-I1 does not make any release build networked, and does not change what the default debug build
  can do.
