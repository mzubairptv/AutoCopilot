# ADR-120 — ACR-D3: the device's motion sensors and GPS speed as context-only metrics

**Status:** accepted 2026-10-30. **ACR-D3 was accepted by the owner** ("i accept adr-d3"). The draft is
`docs/review-pack/proposals/ACR-D3-phone-sensors.md`.
**Kind:** an ACR implementation. It moves three frozen things:
- the vehicle context engine gains a non-vehicle context source;
- the permission posture gains location (runtime, foreground only);
- the driving score definition gains a speeding component.

No module edge is added. Nothing here is a tool, a policy input or a command input.

## Decisions

- **D1 — Ports in `:domain-analytics`** (`Motion.kt`):
  - `RawMotionReading`: linear acceleration, gravity, gyroscope, GPS speed and GPS accuracy.
    **There is no position field.** An absent sensor is null, never 0.
  - `MotionSensorSource`, `MotionSettings` (GPS off by default; the speed limit from the closed set
    50/60/80/100/120 km/h, or none), `MotionSettingsBook` / `MotionSettingsStore`, `MotionReport`
    and `MotionReporter`.
- **D2 — The Android source (`:aaos-shell` `AndroidMotionSensorSource`).**
  - Linear acceleration, gravity and gyroscope at `SENSOR_DELAY_GAME`, emitted at 10 Hz.
  - GPS uses `GPS_PROVIDER` only, at 1 Hz. It is registered only while the driver has chosen GPS for
    speed AND precise location is granted.
  - From each fix the source reads **only `speed` and `accuracy`**; the position is never read.
  - No sensor at all is stated ("This device has no motion sensor").
- **D3 — The pure pipeline (`:vehicle-integration-analytics` `MotionAnalytics`).**
  - **Calibration.**
    - Down: 2 s parked (speed ≤ 0.3 m/s) with a steady gravity vector.
    - Forward: a straight speed-up (horizontal ≥ 2 m/s² for 0.5 s, yaw < 5°/s, measured speed
      rising). Never without a rising measured speed, because braking would read as accelerating.
    - Until calibrated, harsh events are null and the card says what to do.
  - **Harsh events.** Braking is longitudinal ≤ −0.35 g; cornering is |lateral| ≥ 0.40 g. Each must
    be held 300 ms, with a 2 s debounce. A candidate with a vertical jolt > 0.30 g is a bump or
    pothole and is not counted.
  - **Road roughness** is the vertical RMS in 1-s windows: < 0.05 g smooth, < 0.15 g moderate,
    otherwise rough.
  - **The GPS gate:** used only when accuracy ≤ 10 m with ≥ 4 fixes in the last 5 s. GPS stands in
    for speed only when the vehicle reports none.
  - **The speeding measure:** seconds above the driver's limit this drive. It is null with no limit,
    never "0 seconds".
  - **A drive ends** after 3 minutes parked; the counters then start over.
  - The thresholds are configuration (`MotionConfig`), to be measured on real roads.
- **D4 — The graph (`:app` `GraphMotionReporter`).**
  - It feeds the pipeline with the vehicle's own FRESH speed (≤ 3 s old) and the driver's settings.
  - It starts with the bind and stops with `graph.close()`.
  - `motion_settings.json` holds the settings. A SIMULATED graph keeps its own file. An unreadable
    file or an out-of-set limit falls back to GPS off and no limit, and the card states it.
- **D5 — Speeding in the driving score.**
  - `TripSummary.speedingSeconds` is computed at finalization from the vehicle's speed samples
    (sample-hold; a gap over `maxSampleGap` counts nothing), only when a limit is set. It is stored
    with the trip; older trips read as not measured.
  - The `speeding` component scores 100 − 400 × (seconds above ÷ moving seconds), clamped to
    [0, 100].
  - **The component is additive:** its 0.10 weight sits outside the five-way partition, which still
    sums to 1.0 and still defines coverage. A trip without a limit has exactly the score, components
    and coverage it had before ACR-D3. No pinned score test changed.
  - The sensor harsh events are NOT scored (the ACR's risk note: real-road measurement first).
    The card says "not part of the driving score yet".
- **D6 — Permissions.**
  - `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` are declared. Lint rule CoarseFineLocation:
    Android 12+ requires both, because the driver may choose approximate.
  - Both are requested together, only when the driver turns GPS speed on.
  - **GPS speed turns on only with PRECISE location.** Approximate location gives no usable speed,
    and the 10 m gate would refuse it anyway. Approximate-only is stated as "Precise location was
    not allowed".
  - No background location, no `HIGH_SAMPLING_RATE_SENSORS`. GPS, accelerometer and gyroscope are
    `uses-feature required=false`, so the app still installs without them.
- **D7 — The surface.**
  - "Motion and speed" on the System surface (it scrolls, unlike Diagnostics' fixed chrome).
  - It shows the calibration state, the harsh counts, road surface, speeding with its source (the
    car's speed or GPS speed), the limit chips, and the GPS switch (with a precise-location refusal
    and "not accurate enough" stated).
  - EN and UR. The settings follow the driving lock.

## Deviation from the draft, and why

- **COARSE is declared** (the draft forbade it). Android 12+ and lint require it next to FINE. The
  behaviour the draft intended still holds, because GPS speed needs precise location.
- **Raw device-frame vectors cross the port.** The draft's `MotionSample` with already-aligned axes
  could not be produced before calibration, so the pure pipeline does the alignment.
- **The narrator does not read the motion report yet.** The cockpit card does, and nothing reaches a
  tool or policy. The narrator is a separate change, if wanted. The narrator does see the `speeding`
  score component (through `DrivingScore.components`, derived from vehicle speed), named "time above
  your speed limit", never the raw id.
- **The sensors run while the app is in front, not "only during an active trip".** They start with
  the bind and on `onStart`, and stop on `onStop` (the ADR-105 microphone precedent) and on
  `graph.close()`. Calibration needs the parked period, so they also run while parked.

## Guardian follow-ups (audit of 239c172)

- **B1 (blocker), fixed.**
  - The source held the latest GPS fix and re-emitted it on every 100 ms tick. One real fix
    therefore passed "4 fixes in 5 s" within 0.4 s, and a lost fix (a tunnel) read as live speed
    forever.
  - Now the source emits each fix ONCE and clears it.
  - The pipeline keeps the last real fix with its arrival time and uses its speed only while it is
    ≤ 1.5 s old (`MotionConfig.gpsFixFresh`). Fixes dated in the future after a backward clock jump
    are evicted from the gate.
  - Pinned by a new `MotionAnalyticsTest` case that replays the 10 Hz pattern with a lost-fix tail.
- **Close race:** `removeUpdates` is now unconditional on close.
- **Foreground only:** motion and GPS listeners stop on `onStop` and resume on `onStart`.
- **Narrator:** `speeding` has a spoken label.
- **KDoc:** `eventRateComponent`'s KDoc is back above its function.
- **Left as recorded clarifications:**
  - the position guard's regex does not catch member access without a dot or `Location.toString()`
    (the code is clean today);
  - a precise-location downgrade in system settings shows "not accurate enough" instead of "precise
    not allowed";
  - a malformed (non-integer) settings field falls back to off without stating why;
  - a mid-trip limit change applies to the whole trip.

## Tests

| Test | Cases | Covers |
|---|---|---|
| `MotionAnalyticsTest` | 8 | calibration at 0/25/60/90° mountings; never without a rising speed or while turning; harsh braking held, debounced, a pothole rejected, a 50 ms blip ignored, cornering; roughness bands; speeding with vehicle speed, GPS only when chosen + accurate + vehicle-less, never inaccurate GPS, null without a limit; a new drive resets; no sensor; the source's 10 Hz pattern (one fix never passes the gate, a lost fix stops counting within the freshness window) |
| `SpeedingScoreTest` | 5 | no limit gives the identical score and no component; with a limit, 570 s measured, the component scores 0, coverage is unchanged and the overall goes down; under the limit scores 100; the trip store round-trip, and older trips read as not measured; settings round-trip, and out-of-set or unreadable falls back to off |
| `NoPositionGuardTest` (`:testing`) | 3 | no main source reads latitude, longitude, altitude, bearing, last-known location, or the fused or network provider, or asks for background location (a planted `l.latitude` failed it); the manifest asks for foreground location only and no high-rate sensors; `RawMotionReading` has no position field |
| `MotionCardHostTest` | 3 | nothing shown as a number before calibration or without a limit; counts, road and speeding with its source, a limit chip saves, the GPS switch defers to the shell; driving-locked, with a refusal stated. Render: `motion_card.png` |

## Results

- Full JVM suite green (`:vehicle-integration-analytics` 169, `:testing` 40, `:ui-analytics` 152,
  `:aaos-shell` 149; every other module unchanged).
- `lintDebug` passes for `:aaos-shell` and `:ui-analytics`.
- The API-31 platform check passes on a freshly built head-unit APK and on its instrumentation APK.

## Evidence level

JVM, host render and the static API check. **Not device- or road-verified.** The sensor rates, the GPS
gate on real fixes, and every threshold are HARDWARE DEPENDENT and need real-road measurement before
the score uses the sensor events.
