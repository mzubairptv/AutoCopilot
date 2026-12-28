# First real-car test: checklist (prepared 2026-11-22)

**Who this is for:** the owner, on the day the app first meets a real car. Plain steps, in order; each one says what
to look at and what to send back. The developer-side details (device-test classes, logcat tags) are in
`docs/DEVICE_SESSION_RUNBOOK.md`.

**What is true today:** the OBD-II / ELM327 code, the head-unit build and in-app speech are built and tested on
GitHub's emulators. **None of it has touched a real adapter, a real car or a real head unit.** This test is that proof.
Anything that fails here is a finding to fix afterwards, not a reason to change code in the car.

**Safety, always:** the app only **reads** the car over OBD-II. It refuses to clear codes or write anything before a
byte is sent (ADR-091). Do every step **parked**, engine running or ignition on, except step 7, which needs a
second person driving while you watch.

---

## 0. What you need

| Item | Notes |
|---|---|
| An Android **10 or newer** head unit, or an Android phone/tablet to start with | A phone is the easier first test: same app, same adapter. Write down the Android version and the model. |
| An **ELM327 Bluetooth** adapter (classic Bluetooth, not BLE-only) | v1.5 or a good clone. Some very cheap "v2.1" clones answer badly — if one fails, try another before blaming the app. |
| A car from **2008 or later** (OBD-II port under the steering wheel) | Petrol cars almost always answer; for diesel/hybrid, note it. |
| A USB cable and this PC (for installing) | Or copy the APK to a USB stick if the head unit cannot connect to the PC. |
| The model files, on the PC | `ggml-small-urdu-cs-round4-q5_1.bin` (speech, 190 MB, `round4/` of the private `aurocopilot-whisper` repository, ADR-160) and the Granite `.gguf` (language, ~900 MB), only if testing voice / the model. |

## 1. Build the app (on this PC; Claude can do it)

```bash
# Android 13+ (voice through the device's own offline recognizer, if it has one):
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER

# Android 10, 11 or 12, or a unit with no offline recognizer (speech inside the app):
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER -Paaos.asrBinding=IN_PROCESS_WHISPER

# Optional, the language model inside the app as well:
#   add  -Paaos.slmBinding=IN_PROCESS_GGUF -Paaos.slmModelFile=granite-4.0-h-1b-Q4_K_M.gguf
```

The APK is `aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk`. It runs on 64-bit ARM, 32-bit ARM and x86.

## 2. Install, and put the models in place

```bash
adb install -r aaos-shell-debug.apk
# Models (only for the builds that use them) go into the app's own folder:
adb push ggml-small-urdu-cs-round4-q5_1.bin /data/local/tmp/
adb shell run-as com.aurocopilot.aaos sh -c 'mkdir -p files/models && cp /data/local/tmp/ggml-small-urdu-cs-round4-q5_1.bin files/models/'
# the same two lines for the .gguf file
```

**Look at:** the app opens. The status line reads "Vehicle data: from the OBD-II adapter".
**Send:** a photo of the first screen, the Android version and the head-unit model.

## 3. Pair the adapter

1. Plug the ELM327 into the car's OBD-II port. Ignition **on** (engine may run). The adapter's light comes on.
2. In **Android's Bluetooth settings**, pair it (PIN is usually `1234` or `0000`). The app never scans or pairs itself.
3. In the app, allow the Bluetooth permission when it asks, then choose the adapter on the OBD card.

**Look at:** within about 5 seconds the Live tiles fill in (speed 0, RPM, coolant, fuel % if the car reports it).
**Send:** a photo of the Live screen; if nothing fills in after 30 s, a photo of the OBD card's message.

## 4. Live data, parked

With the engine running: RPM near idle (600–900), coolant rising as the engine warms, speed 0.

**Look at:** do the numbers look like the car's own gauges? Does the rail (the side menu) **unlock about 5 s** after
the car is still?
**Send:** the RPM and coolant the app shows next to a photo of the car's own dashboard.

## 5. Trouble codes

Open **Diagnostics → Read codes now**.

**Look at:** the codes arrive, or "no stored codes"; the live tiles keep updating meanwhile. "The car did not answer"
is a different message from "no codes" on purpose.
**Send:** a photo of the result. If a garage scanner is at hand, its codes for the same car.

## 6. Voice and typed questions (parked)

Type, then say, each of these:
- "AC on kar do" → on OBD the app must answer that this connection **can read the engine but can't control
  climate, nothing was changed** (ADR-111). That is correct behaviour, not a bug.
- "what is my speed" / "fuel kitna hai" → a reading from the car.
- "how is idle time calculated" / "کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے؟" → an answer from the app's own knowledge.

**Look at:** voice heard you correctly (the transcript is shown); how many seconds from the end of speaking to the
answer.
**Send:** a short screen video, or the transcript and the seconds for each.

## 7. Moving (second person drives; you only watch)

**Look at:** the moment the car moves, the rail **locks** and text input locks ("DRIVING — text input locked, use
the mic"). Speed follows the car's speedometer. When the car stops for 5 s, it unlocks.
**Send:** what you saw, and the speed difference against the speedometer at about 40 km/h.

## 8. Unplug test (parked)

Pull the adapter out with the app open.

**Look at:** within 5 s the app goes back to locked (it does not know the car is still), and the tiles turn **stale**
after about 10 s. Plug it back: it recovers by itself or after choosing the adapter again.
**Send:** what happened and how long it took.

## 9. Ten-minute run

Leave it running 10 minutes on the Live screen.

**Look at:** the app stays responsive; nothing freezes; the head unit does not get very hot.
**Send:** anything odd, and whether the app was still running at the end.

---

## What to send Claude, in one message

| Step | Result (OK / problem) | Photo or note |
|---|---|---|
| Device: model, Android version, adapter brand | | |
| 2 install | | |
| 3 pairing + live tiles | | |
| 4 live numbers match the gauges | | |
| 5 trouble codes | | |
| 6 voice: heard right? seconds? | | |
| 7 lock while moving | | |
| 8 unplug | | |
| 9 ten minutes | | |

If the app closes by itself, run `adb logcat -d > car-log.txt` right after and send that file too.

## Known limits before you start

- **With an ELM327 the app can only read.** Climate, fan and volume control need the AAOS version of the app on an
  Android Automotive car, where it talks to the car through VHAL.
- Each car reports different data; a missing tile means the car does not report it, not that the app is broken.
- Speed and memory on a real head unit have never been measured; step 6's seconds are the first real figure.
