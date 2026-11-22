# Device session runbook — Firebase Studio / Test Lab (prepared 2026-10-17)

**Status:** everything below is BUILT and JVM/host-tested on the dev host; NOTHING here has run on a
device. This is the one list the device session works through (the FEATURE_PLAN §4 deferral
protocol: nothing is silently dropped). Tick items off in the rung ADR that owns them.

## 0. Where the tree stands

| | |
|---|---|
| Last commit before the session | `9d3a6a0` on `sprint27-device-proof-closure`, plus the uncommitted ADR-092 pre-session pass (commit it before the session) |
| JVM gate | `./gradlew test --rerun-tasks --continue` → **1805 / 0 / 0** (ADR-092, 2026-10-18) |
| Lint | `./gradlew lintDebug` → **0 errors** (`:aaos-shell` keeps one intentional `OldTargetApi` warning; `:ui-analytics` clean) |
| §28 demo | `./gradlew :app:run` → **16/16** |
| Device tests | 19 instrumented classes under `aaos-shell/src/androidTest` (incl. ADR-092's `BluetoothPermissionDeviceTest`) — **compiled and dexed, never run since ADR-068** |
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
Climate writes need a privileged install: see `docs/PRIVILEGED_DEV_IMAGE.md`.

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
- **ADR-091 (OBD-II):** does the image expose a Bluetooth adapter to apps? Pairing an ELM327 and
  "Read codes now" on a real car (manual — no Compose rule can drive pairing or the system dialog).
- **ADR-092 (pre-session pass):**
  - `BluetoothPermissionDeviceTest` — ACR-D's audit for BLUETOOTH_CONNECT, **written** (no grant
    helper): derived state without a grant, ask-once, and blocked → settings. Collect its three
    `DEVICE_PROOF|BLUETOOTH_PERMISSION|…` lines from logcat (tag `AAOS_BT_PERMISSION_DEVICE_PROOF`).
    Run it on a FRESH install — a reused emulator that already granted Bluetooth fails proof 1 by design.
  - Manual: tap "Allow Bluetooth" → the system dialog appears; deny twice → the card shows the
    settings route and opens this app's settings page.
  - The activity log on the device: `files/activity.json` is ciphertext (`adb shell run-as
    com.aurocopilot.aaos cat files/activity.json` shows no readable entry), and
    `files/activity-custody/` holds the wrapped key. If the image's Keystore refuses, the Activity
    surface must say the log is off — never show a plaintext log.
  - Analytics on the image's permission states: ask "what is my current speed" and "how is my car";
    with a car permission denied, the answer must be the stated "not permitted" line (all three
    registers), and a roll-up must omit the denied signal.

### Added after the push (ADR-093, 2026-10-18)
- **Decode grammar iteration 4 on the device:** with `IN_PROCESS_GGUF`, one turn that carries
  arguments ("set the temperature to 22") must decode and verify. This checks llama.cpp's in-process
  `json_schema_to_grammar` on the closed `arguments` object, which was only proven on the host's
  llama-server. Repeat with `LLAMA_SERVER_DEVICE` if that rung is used.
- **The lighter model:** side-load `LFM2.5-1.2B-Instruct-Q4_K_M.gguf` (`-Paaos.slmModelFile`) and
  measure turn latency and memory against `gemma-2-2b-it` on the SoC. On the host it was ~2.6x faster
  with weaker reads (1/6 against 4/6); the device numbers decide whether that trade is worth it.

### Added by ADR-094 (2026-10-22) — the corrected property ids
- **Read the corrected ids on the image**: `adb shell dumpsys car_service` → PropertyHalService, and
  match by the PLATFORM ids now in `VehiclePropertyIds` (RPM 0x11600305, fuel 0x11600307, capacity
  0x11600104, gear 0x11400400, ignition 0x11400409, low fuel 0x11200405) — by number, never by the
  row's neighbour. Record which are published.
- On a debug-signed install: RPM and oil level must read "not available to this app"; speed and
  fuel must read; gear and ignition must READ (CAR_POWERTRAIN is normal — ADR-095 corrects ADR-094);
  outside temperature and the EV charge port must read where the image publishes them (ADR-095
  declared CAR_EXTERIOR_ENVIRONMENT and CAR_ENERGY_PORTS).
- Known gap (not a regression): the shell has no runtime request path for CAR_SPEED / CAR_ENERGY;
  those grants come from the image or `adb shell pm grant`. Fuel must show as a percentage of the image's own capacity (or be absent
  when the image has no capacity), never millilitres under "%".
- Activity-write latency on the SoC (host: 8 ms p50 for a full sealed log).
- Re-run the set-5 eval under normalizer v2 (`اے سی بائیس پر کر دو` and friends).

### Carried from earlier rungs (FEATURE_PLAN_2026-10-14 §4)
- ACR-D per-permission device audit (F-4); `AnalyticsDashboardDeviceTest` (F-5).
- ADR-076: rail re-measurement, `CockpitDeviceTest` for every destination, all Maestro flows, app-level
  `CarDiagnosticManager` access staying off the image.
- ADR-078: Maestro flow 08 and its proofs. ADR-079/080: rail and pinned-section / trip-row floors.
- ADR-082: range / oil exposure on the image. ADR-083/084/085: vendor and EV property exposure re-verify.
- ADR-068 residue: UR-chrome layout floors; ADR-067's DENIED-badge wrap test.

## 4. Decisions — all resolved by the user (2026-10-17, ADR-092)

1. **Voice default:** scripted (FAKE) stays the default per ADR-058; the on-device recognizer stays
   opt-in. Not reopened in the session.
2. **Activity log:** independent of Save Conversations, **sealed at rest** (AES-256-GCM,
   Keystore-wrapped key), pruned on its own retention period — implemented.
3. **Analytics authorization:** every answer is scoped to the exact sensors it reads, on the tool
   path AND the rule leg — implemented.
4. **Rule-based analytics fallbacks:** retained until the ninth tool passes the full analytics
   evaluation with no regression on the set-3 tool rows (12/12), recorded in an ADR.

## 5. What the session must not change

No emulator was ever started on the dev host and none is needed to build. Every result goes into the
owning ADR with the command and the image it ran on; a failing device proof is a finding for a
separate fix turn, never patched in the session that measured it.

## Head-unit build (ADR-100) — needs an Android 10+ head unit or phone and an ELM327

The owner's step-by-step version for the first real car, with what to send back: `docs/REAL_CAR_TEST_CHECKLIST.md`.

Build it with `./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER`. Then check:

1. It installs and launches with no `android.car` present. The status line reads "Vehicle data: from
   the OBD-II adapter".
2. Grant BLUETOOTH_CONNECT, pair the ELM327 in system settings, then choose it on the OBD card. The
   live tiles fill in within about 5 s.
3. With the ignition on and the car still, the rail unlocks after about 5 s. Once moving, it locks at
   once.
4. Pull the adapter's power. The lock re-engages within 5 s (a 4 s gap plus one 1 s watchdog
   tick; the pass bound is 5 s or less), and the tiles go stale after 10 s.
5. Read the stored codes. They arrive over the shared link, and the live tiles keep updating.
6. On Android 12 (API 31/32), voice says "on-device voice input needs Android 13 or later", unless the build
   uses `-Paaos.asrBinding=IN_PROCESS_WHISPER` (ADR-140). Typed turns work.
7. Measure the PID round time. If it is regularly above 3 s, revisit `DEFAULT_MAX_READING_GAP` (4 s).
