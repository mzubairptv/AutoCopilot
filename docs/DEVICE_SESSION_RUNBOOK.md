# Device session runbook — Firebase Studio / Test Lab (prepared 2026-10-17)

**Status:** everything below is BUILT and JVM/host-tested on the dev host; NOTHING here has run on a
device. This is the one list the device session works through (the FEATURE_PLAN §4 deferral
protocol: nothing is silently dropped). Tick items off in the rung ADR that owns them.

## 0. Where the tree stands

| | |
|---|---|
| Last commit before the session | `3013466` (ADR-091) on `sprint27-device-proof-closure` |
| JVM gate | `./gradlew test --rerun-tasks --continue` → **1782 / 0 / 0** |
| §28 demo | `./gradlew :app:run` → **16/16** |
| Device tests | 18 instrumented classes under `aaos-shell/src/androidTest` — **compiled, never run since ADR-068** |
| Maestro flows | 8 flows under `aaos-shell/maestro/` — **written, never run** |

## 1. Build the artifacts (host — no emulator needed)

```bash
# the deterministic build (FAKE model, FAKE ASR) — what the instrumented suite and the Maestro flows expect
./gradlew :aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest
#   app : aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk
#   test: aaos-shell/build/outputs/apk/androidTest/debug/aaos-shell-debug-androidTest.apk

# real voice (ADR-088): the platform's on-device recognizer instead of the scripted fixture
./gradlew :aaos-shell:assembleDebug -Paaos.asrBinding=PLATFORM_ON_DEVICE

# the drive simulator with its labelled data (ADR-072) — for demos and the SIMULATED Maestro flows
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=SIMULATED            # + -Paaos.simScenario=LOW_FUEL for flow 08
```

The image must be an **Android Automotive (API 35)** system image — the shell's `minSdk` is 35 and it
binds CarService. A phone image will install but every vehicle surface states "not connected".

## 2. Run order (cheapest signal first)

1. **Launch + smoke:** install the deterministic APK, open it, confirm the Copilot surface renders
   and the rail appears while parked (Maestro `01_launch.yaml`, `02_rail_parked.yaml`).
2. **Instrumented suite:** `connectedDebugAndroidTest` against the image (or upload both APKs to
   Test Lab as an instrumentation test). Record pass/fail per class in the owning ADRs.
3. **Maestro flows 03–08** (03/08 need the SIMULATED build).
4. **The manual checks in §3**, newest rungs first.

## 3. Owed device proofs, by record

### This push (2026-10-17)
- **ADR-087 (ninth tool):** analytics-turn latency on the device (the model now decodes before the
  matcher answers; p50 was 19.2 s on the host CPU) against Phase 0.6's budgets.
- **ADR-088 (voice):** with the `PLATFORM_ON_DEVICE` build — does the image ship an on-device
  `RecognitionService`, and for `en-US` / `ur-PK`? (If not, the mic line must read "voice recognition
  is not available right now", never "no speech".) `EXTRA_AUDIO_SOURCE` with 16 kHz mono PCM; recognition
  latency; the new line's UR-chrome floor. Making this binding the DEFAULT is your decision — it would
  supersede ADR-058's benchmark gate (WER EN ≤ 0.15 / UR ≤ 0.25, p95 ≤ 2 s, offline trace).
- **ADR-089 (profiles, activity, retention):** the Drivers / Activity surfaces and the Data-and-privacy
  card in both chrome languages; the chrome switching to the selected driver's language once per
  selection; the 6-hour sweep under real process lifetimes; activity-write latency on the turn thread.
- **ADR-090 (UI):** the nine-item, 140 dp rail with two-line labels on the 792 dp window in EN and UR;
  Home's floors; `LayoutRegressionDeviceTest` on the Copilot surface (Mic/Send gained glyphs and width).
- **ADR-091 (OBD-II):** does the image expose a Bluetooth adapter to apps? The BLUETOOTH_CONNECT
  request (ask → deny → blocked → settings route); pairing an ELM327 and "Read codes now" on a real
  car. **Not yet written:** the ACR-D instrumented audit for this permission (forced-state seam,
  counted-request hook, `DEVICE_PROOF|…` test) — write it before relying on the batch to prove it.

### Carried from earlier rungs (FEATURE_PLAN_2026-10-14 §4)
- ACR-D per-permission device audit (F-4); `AnalyticsDashboardDeviceTest` (F-5).
- ADR-076: rail re-measurement, `CockpitDeviceTest` for every destination, all Maestro flows, app-level
  `CarDiagnosticManager` access staying off the image.
- ADR-078: Maestro flow 08 and its proofs. ADR-079/080: rail and pinned-section / trip-row floors.
- ADR-082: range / oil exposure on the image. ADR-083/084/085: vendor and EV property exposure re-verify.
- ADR-068 residue: UR-chrome layout floors; ADR-067's DENIED-badge wrap test.

## 4. Decisions waiting for you (not blocking the session)

1. **Voice default** (above, ADR-088).
2. **Activity log and the §20 consent gate** (ADR-089): it stores no words, but should it follow the
   conversation-saving switch, or be encrypted at rest like the §20 stores?
3. **Per-kind analytics authorization** (ADR-087): the ninth tool authorizes "any readable signal";
   a kind → capability map would gate each answer on exactly the signals it reads.
4. **Retiring the analytics rule leg** (ACR-N1 migration) once a measured gate proves the tool path —
   on today's bound model the model routes analytics questions to a state read, so the leg still answers.

## 5. What the session must not change

No emulator was ever started on the dev host and none is needed to build. Every result goes into the
owning ADR with the command and the image it ran on; a failing device proof is a finding for a
separate fix turn, never patched in the session that measured it.
