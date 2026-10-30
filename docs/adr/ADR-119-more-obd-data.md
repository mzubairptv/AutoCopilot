# ADR-119 — ACR-D2: more OBD-II data — 13 mode-01 PIDs, pending codes, the VIN and the adapter's voltage

**Status:** accepted 2026-10-30. **ACR-D2 was accepted by the owner** ("I accept ACR-D2, implement
it"). The draft is `docs/review-pack/proposals/ACR-D2-more-obd-data.md`.
**Kind:** an ACR implementation. It moves ACR-O1's read-only command allowlist, widened by exactly the
four accepted reads. No module edge is added, no tool is added, and nothing is ever written to the car.

## Decisions

- **D1 — The allowlist (`ObdCommandPolicy`, the one copy since ACR-P1).**
  - Allowed: AT setup + modes 01-03 (unchanged), plus exactly `07`, `0900`, `0902` and `ATRV`.
  - Refused: mode 04, `0701`, `0901`/`0903`-`090A`, every other mode, `ATRV1`/`AT RV` and every
    other AT command.
  - The live adapter's own narrowing allows setup, mode-01 PIDs and ATRV. Its borrowed link follows
    the one policy.
- **D2 — 13 mode-01 PIDs (SAE J1979), decoded only when the car's own support masks list them.**

  | PIDs | Signals | Units |
  |---|---|---|
  | 06-09 | fuel trims, banks 1/2 | % |
  | 0B | intake manifold pressure | kPa |
  | 0E | timing advance | ° |
  | 0F | intake air temperature | °C |
  | 10 | mass air flow | g/s |
  | 1F | run time since engine start | s |
  | 21 | distance with the check-engine light on | km |
  | 33 | barometric pressure | kPa |
  | 42 | control module voltage | V |
  | 5C | engine oil temperature | °C |

  - 5C uses the PID-40 mask, which was already read.
  - Every one is `writable = false`, `contextOnly = true` and `SAFETY_RESTRICTED`.
- **D3 — The poll budget.** `MAX_REQUESTS_PER_CYCLE = 8` (ACR-O1's 8 per second, HARDWARE DEPENDENT).
  - **FAST**: speed, RPM, throttle and load are polled every cycle. Speed also drives the driving state.
  - **MINUTE**: 1F and 21 are polled once every 60 s.
  - **ROTATING**: everything else takes turns in the remaining slots.
  - When everything a car supports fits in 8 (the usual car, and every earlier test), everything is
    polled every cycle, exactly as before.
  - Each tier ages out on its own clock: FAST at the configured 10 s, ROTATING at 30 s, MINUTE at 150 s.
    A slow signal is not called stale between its turns, and is never served beyond its tier's limit.
- **D4 — ATRV**, `ADAPTER_SUPPLY_VOLTAGE` (V).
  - It is probed once at connect and offered only if the adapter answers a plain voltage. Then it is
    polled in rotation.
  - It is labelled everywhere as "battery voltage at the OBD port (measured by the adapter)", never as
    the car's reading.
- **D5 — Pending codes (mode 07).**
  - They are read in the same session as the stored codes, by the same decoder with the response
    prefix `47` and every fail-closed rule.
  - They go in `DiagnosticsReading.Codes.pendingCodes`. **Null means not read or unreadable, never
    "none"**; empty means the car answered with none pending.
  - Diagnostics shows them as their own list: "Pending codes (detected once, not yet confirmed by the
    car)".
- **D6 — The VIN (mode 09 PID 02).**
  - It is read in the same session and decoded from either the CAN ISO-TP form or the pre-CAN
    five-line form.
  - `Vin.validated` requires 17 characters from the VIN alphabet (no I, O or Q). A North American VIN
    (first character 1-5) must also pass its check digit. Anything else is no VIN, never a partial one.
  - It is shown **masked** (`1HG**********4352`) and **not stored**: the vehicle profile ACR-D2 named
    as the place to keep it is ACR-D4, which has not been accepted.
- **D7 — Each extra fails on its own.** Pending codes or a VIN that cannot be read cost only
  themselves, never the stored codes. A policy refusal stays loud.
- **D8 — Names everywhere a signal is named.**
  - The 14 new `MetricIds` have bindings (units equal to the capability's, so ADR-094's unit check
    passes) and reply names in `:agent-analytics`, which `MetricLabelsCoverageTest` pins.
  - They have UI labels in EN and UR.
  - They are not added to `KNOWN_VEHICLE_METRICS`: an OBD-only signal is not listed as "unsupported"
    on an AAOS build, the same as ENGINE_FUEL_RATE.

## Pinned tests changed, and why

| Test | Was | Now |
|---|---|---|
| `Obd2DiagnosticsSourceTest` allowlist | "07" refused; only setup + 01-03 | exactly the four ACR-D2 reads added. Mode 04, `0701`, `0901`, `0903`-`090A`, `ATRV1`, lower-case `atrv` and injected `07\r04` are still refused |
| `Obd2DiagnosticsSourceTest` "a full read…" | the last command was `03` | the last three are `03`, `07`, `0902`; still no mode 04, and the adapter is closed |
| `ObdLiveVehicleAdapterTest` "only the setup list and mode-01…" | setup + mode 01 | setup + mode 01 + ATRV |
| `ObdLiveVehicleAdapterTest` borrowed link | `0902` refused | `07` and `0902` allowed through the one policy; `04`, `0904` and `0A` refused, and none of them is ever sent |

## Tests added

- **`ObdMoreDataTest` (5).**
  - Every new PID is decoded at both ends of its range, and a wrong-length reply is no reading.
  - ATRV parses a plain voltage only.
  - An unsupported PID is never offered or polled; ATRV is probed once and never polled when it gives
    no answer.
  - With all 21 supported: at most 8 requests a cycle, FAST every cycle, every signal reached,
    1F/21 once in 12 s, and nothing beyond mode 01 + ATRV.
  - A rotating reading is fresh for its own cadence and refused past its limit.
- **`PendingCodesAndVinTest` (5).**
  - Mode 07 with its own prefix.
  - The VIN from CAN multi-frame and from pre-CAN lines.
  - Rejected: 16 or 18 characters, an `O`, a failed check digit, or a missing frame; masking; a
    Pakistani (WMI region M) VIN needs no check digit.
  - One session reads all three.
  - An unreadable pending list or VIN keeps the stored codes.
- **`CockpitSurfacesHostTest` (+2).**
  - Pending is its own section, and the VIN is masked, never full (render
    `cockpit_diagnostics_pending_vin.png`).
  - Unread pending codes are never shown as "none pending".

## Results

- JVM: `:vehicle-integration` 219, `:vehicle-integration-analytics` 156, `:ui-analytics` 149,
  `:agent-analytics` 95 (labels coverage); every other module unchanged and green.
- `lintDebug` and `compileDebugAndroidTestKotlin` pass.

## Evidence level

JVM and host-rendered against scripted ELM327 replies. **Not proven on a real adapter or car.** Real
clone adapters' timing under 8 requests per second, and real ECUs' mode 07 and 09 answers, are
HARDWARE DEPENDENT. ACR-D5 (the ELM327 emulator CI job) is the planned proof.

## Guardian audit (2026-10-30): CLEAR TO PROCEED. Follow-ups applied

- **F1, applied.** The D3 claim "unchanged when everything fits" did not hold for sample age: ROTATING
  signals were always given 30 s.
  - Now a ROTATING signal keeps the configured 10 s limit whenever the last cycle did not need to
    rotate. Only a car whose supported signals exceed one cycle's budget (for example, all 8 original
    PIDs plus ATRV) earns the 30 s limit.
  - The request ORDER did change (FAST first), and that is stated here.
  - Test: `ObdMoreDataTest` F1.
  - **For the owner to confirm:** 30 s (ROTATING, when rotation is active) and 150 s (MINUTE counters).
- **F2, applied.** The ATRV probe no longer swallows a policy refusal. In the diagnostics source,
  `readExtra` already re-throws `ObdCommandRefusedException`, and the borrowed link checks the same
  policy first.
- **F3, applied.** `DiagnosticsReading.Codes.toString()` masks the VIN, so a logged reading never
  carries it. Test added.
- **F5, applied.** `MA3…` is an Indian (Maruti Suzuki) VIN, not Pakistani; the wording is corrected.
- **Recorded, not changed:**
  - F4: the check digit is enforced for North America only. The other regions are accepted without
    one, because there is no verified rule per region.
  - The VIN is read on each refresh, not once per connection.
  - F6: `AnalyticsModels.kt` had a line-ending rewrite.

