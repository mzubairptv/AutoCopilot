# ACR-D3 — Device sensors as context-only metrics: GPS speed (speeding component), accelerometer and gyroscope (harsh braking, cornering, road roughness)

**Status:** ACCEPTED by the owner 2026-10-30; implemented in ADR-120 (deviations recorded there: COARSE declared beside FINE as Android 12+ requires; precise location still required).
**Owner decisions applied:** GPS (speed, for a speeding component); accelerometer and gyroscope
(harsh braking and cornering, road roughness); context-only metrics.

## Change

1. **A new pure port in `:domain-analytics`:** `MotionSensorSource`. It produces
   `MotionSample(timestamp, gpsSpeedMps?, gpsAccuracyM?, longitudinalG?, lateralG?, yawRateDps?,
   verticalRms?)`. A field is null when its sensor is absent, never 0.
2. **The Android implementation in `:aaos-shell`** (it needs `SensorManager` and `LocationManager`;
   no new edge):
   - `TYPE_LINEAR_ACCELERATION` (or accelerometer + gravity), `TYPE_GYROSCOPE`, at
     `SENSOR_DELAY_GAME`, downsampled to 10 Hz.
   - GPS through `LocationManager` (`GPS_PROVIDER` only; no fused provider, no network location) at
     1 Hz while a trip is active.
   - **Only speed and accuracy are kept. Latitude and longitude are dropped at the source** and are
     never put in a `MotionSample`, so no position can reach any store.
3. **Orientation.** The device's mounting is unknown: a phone on a dash mount, or a head unit at an
   angle. A calibration step aligns the axes:
   - while parked, gravity gives the vertical;
   - during the first straight acceleration above 2 m/s², the forward axis is found.
   - Until calibration is complete, harsh events are not computed, and the cockpit says so
     ("calibrating — drive straight for a moment").
4. **Derived metrics** (`:vehicle-integration-analytics`, as `DerivedMetric` with `ConfidenceLevel`):
   - `HARSH_BRAKING_EVENTS` and `HARSH_CORNERING_EVENTS`: |longitudinal| ≥ 0.35 g or
     |lateral| ≥ 0.40 g, held for ≥ 300 ms, with 2 s debounce. The thresholds are
     configuration, to be measured and tuned.
   - `ROAD_ROUGHNESS`: the RMS of vertical acceleration in 1-s windows, classed
     smooth / moderate / rough.
   - `SPEEDING_SECONDS`: the seconds above a driver-set limit. There is no map, so there are no
     posted limits.
     - The speed comes from the vehicle when available; GPS is used only when the vehicle source has
       none, labelled "GPS speed".
     - It is never shown while GPS accuracy is worse than 10 m, or with fewer than 4 fixes in the
       last 5 s.
   - The driving score gains a speeding component only when SPEEDING_SECONDS is available (review
     pack open question 8). Without it, the score is computed exactly as today and says it has no
     speeding data.
5. **Context-only.** These metrics feed the analytics narrator and the cockpit. They never become a
   tool, and never an input to a policy decision or a command. Permissions:
   - `ACCESS_FINE_LOCATION` is runtime and requested only when the driver enables "Use this
     device's GPS for speed"; it defaults to off;
   - motion sensors need no permission;
   - `HIGH_SAMPLING_RATE_SENSORS` is not requested.

## Frozen boundaries touched

- **The vehicle context engine** (Phase 0 Refinement §7) gets a new context source that is not the
  vehicle.
- **The permission posture.** A new dangerous runtime permission (location) goes into the manifest;
  `CarPermissionManifestTest` and the ADR-066 denial taxonomy get a location case.
- **Privacy (Phase 0.5).** Location data is handled at all, even though only speed is kept.
- **The driving score definition** (ADR-030-era analytics) gains a speeding component.

## Tests it adds or changes

- `MotionSampleTest`: an absent sensor is null, never 0.
- `OrientationCalibrationTest`: synthetic gravity and forward vectors at several mount angles; no
  harsh events before calibration.
- `HarshEventDetectorTest`:
  - recorded-shape fixtures (a 0.5 g stop, 0.2 g traffic, and a pothole spike that is NOT braking);
  - debounce.
- `RoughnessTest`: synthetic RMS bands.
- `SpeedingTest`:
  - the vehicle speed is preferred;
  - GPS is used only when the vehicle has none;
  - nothing when accuracy > 10 m or fixes are missing;
  - the driver limit is applied.
- `NoPositionStoredTest`: a structural test that no `MotionSample` field and no store schema
  carries latitude or longitude, plus a source-text guard on the `:aaos-shell` implementation.
- `DrivingScoreTest`: unchanged when there are no speeding data; the component is added when
  available. This changes a pinned score test, and the implementing ADR must say so.
- `CarPermissionManifestTest`: `ACCESS_FINE_LOCATION` is declared, and nothing broader.

## Risks

- **Phone vs head unit.** Head units often have no accelerometer, or a fixed one with an unknown
  mount. The cockpit states "no motion sensor on this head unit".
- **False harsh events from potholes and speed bumps.** The vertical-spike exclusion and
  fixture-based tuning address it, but real-road measurement is required before the score uses
  these events.
- **GPS speed lag and urban-canyon error.** It is used only as a fallback, with accuracy gating.
- **Battery and thermal cost** of 10 Hz sensors plus 1 Hz GPS on a phone. Both run only during an
  active trip.
