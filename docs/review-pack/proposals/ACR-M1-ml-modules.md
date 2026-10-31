# ACR-M1 — On-device ML for vehicle and sensor data (AAOS-first, fully offline): `:ml-features` and `:ml-runtime`; predictions as estimates only

**Status:** DRAFT (revision 2, 2026-10-31), waiting for the owner's decision. Not implemented.

**Revision 2:**
- re-targeted at Android Automotive with no OBD-II adapter. The car's own VHAL signals and the
  device's motion sensors are the inputs; OBD-II readings are only an optional extra;
- the offline rule is stated for training, shipping and updating;
- the first three features are named, statistics first;
- how models improve without a network is defined.

Revision 1 leaned on OBD-only signals (fuel-trim drift, coolant warm-up).

## Why

AuroCopilot's main goal is that every feature works offline. Today the vehicle analytics are
deterministic rules: fixed thresholds, a fixed driving score. Machine learning can:
- learn each car's own "normal";
- estimate range from the driver's real consumption;
- separate harsh braking from potholes better than a fixed threshold.

All of it can be done on the device with no network, if the predictions stay estimates that never
act.

## Inputs (no OBD required)

| Source | Signals | Already read by |
|---|---|---|
| The car (VHAL) | speed, RPM, gear, ignition, fuel level and capacity, low-fuel flag, range, EV battery level and capacity, charge rate, charge port, oil level, outside temperature, cabin temperature (current, set), fan, HVAC power, driving state | `:vehicle-integration` (AAOS rung), as analytics samples |
| The device | linear acceleration, gravity, gyroscope; GPS speed and accuracy only (never position) | `AndroidMotionSensorSource` (ACR-D3, ADR-120) |
| The app's history | trip summaries; the opt-in archive (ACR-D1, ADR-118), only when the driver enabled it | `:vehicle-integration-analytics` |
| OBD-II (optional) | fuel trims, MAF, coolant… (ADR-119) | Used as extra features **only when present**; no feature may require them |

A signal the car does not share makes its feature missing, never 0. A model whose required inputs are
missing answers "not available".

## Change

1. **`:ml-features`, pure Kotlin/JVM.**
   - Deterministic feature extraction:
     - per-trip aggregates (idle share, speed percentiles, harsh-event rates, consumption per km,
       HVAC duty, outside temperature);
     - fixed-length windows of motion samples (2–5 s at 10 Hz);
     - multi-signal VHAL windows for anomaly scoring.
   - **Per-car baselines:** robust running statistics (median/MAD, exponentially weighted mean and
     spread), updated after each trip and stored on the device, encrypted with the trip history.
   - JVM-tested with golden feature vectors.
2. **`:ml-runtime`, an Android library.**
   - It wraps LiteRT (TensorFlow Lite) for models bundled as APK assets (`assets/ml/*.tflite`,
     sha256-pinned in a manifest), int8-quantised, CPU only.
   - **No download path, no `INTERNET`.** Both modules are added to `OfflineGuaranteeTest`.
3. **The first three features, in order:**

   | # | Feature | Method | Training data | Output (estimate) |
   |---|---|---|---|---|
   | F1 | **Anomaly detection**: this car's normal | Per-car robust statistics first (no model, no training); a 1-D conv autoencoder later, behind the same port | none at first; per car, unlabelled | `VEHICLE_ANOMALY` with the signal and how unusual, e.g. "fuel dropped faster than your usual", "the cabin took twice as long to cool" |
   | F2 | **Range and consumption** | Gradient-boosted regression, then a per-car residual correction | Vehicle Energy Dataset (offline training), then self-labelled on the device: each prediction is checked against the real level drop | `ESTIMATED_RANGE_KM`, `TRIP_CONSUMPTION_ESTIMATE` |
   | F3 | **Learned harsh events**: pothole vs braking | 1-D CNN on motion windows; ACR-D3's rules stay as the fallback | UAH-DriveSet (offline training), plus labelled own drives | `HARSH_EVENT_ESTIMATE` beside ADR-120's rule counts, until it beats them on the eval |

   Later candidates, each needing its own decision: road-surface CNN, driving-context recognition
   (city, highway, traffic), sensor-fault detection, EV battery-health trend, driving-style
   classification. Out of scope: camera-based monitoring, CAN intrusion detection, map or position
   features, driver identification as an authorization input, fatigue alerts that act.
4. **Exposure: only as `DerivedMetric` with `ConfidenceLevel`.**
   - `computation = "model:<name>@<sha256-8>"`, or `"baseline:<name>"` for F1's statistics.
   - Confidence starts LOW and rises only with shown calibration (a held-out set off device; the
     device's own prediction-vs-outcome record for F2).
5. **New closed `query_vehicle_analytics` kinds:** `RANGE_ESTIMATE`, `ANOMALIES`,
   `HARSH_EVENT_ESTIMATE`. The tool stays the one read-only tool, with its `kind` enum widened. No
   new tool.
6. **Predictions never act.**
   - No ML output is an input to `PolicyEngine`, `CommandExecutor`, verification, or any write path.
   - They are worded as estimates in all three registers, for example "Estimated range: about
     180 km (an estimate from your recent trips)" / "اندازاً 180 کلومیٹر (حالیہ سفروں سے اندازہ)".
   - A narrator guard forbids estimate metrics in sentences without the estimate marker.

## Staying accurate as the data changes, offline

- **Loop 1, on the device (automatic):**
  - per-car baselines update after every trip, with older data fading, so seasons and ageing are
    followed;
  - F2 records each prediction against what really happened and fits a bounded per-car correction;
  - a driver "Was this expected?" answer on an F1 alert is stored as a label.
  - Adaptation is bounded, so one odd trip cannot swing it, and it is reset when the driver profile
    or its data is erased.
- **Drift → confidence down:**
  - the runtime compares today's feature distribution with the model's training summary (PSI) and
    tracks its recent error;
  - past a threshold, the estimate drops to LOW or "not available". It never stays confident on
    data it was not built for.
- **Loop 2, safe switching on the device:**
  - an adapted correction replaces the current one only if its error on recent trips is lower;
  - the last good one is kept for rollback.
- **Loop 3, better base models in app updates:**
  - retrained off device from public datasets, simulator drives, test drives, and data a driver
    chose to export (the ACR-D1 CSV export);
  - a new model ships only after passing a frozen evaluation gate (see Tests);
  - it is delivered inside an app update, never fetched.
  - Federated learning is excluded: it needs a network.

## Module edges (for `ModuleBoundaryTest`)

| Module | May depend on | Must never depend on |
|---|---|---|
| `:ml-features` | `:domain`, `:domain-analytics` | Android, `:ml-runtime`, `:vehicle-integration`, `:agent` |
| `:ml-runtime` | `:ml-features`, `:domain-analytics`, LiteRT | `:vehicle-integration`, `:agent`, `:tooling` |
| `:agent-analytics` | `:ml-features` (feature/estimate types only) | `:ml-runtime` |
| `:app` | `:ml-runtime` (composition root wiring only) | |

`:vehicle-integration` remains the only `android.car` importer. `:ml-runtime` imports no `android.car`.

## Frozen boundaries touched

- **The module graph** (roadmap §15/§16, freeze §17): two new modules and their edges.
- **The ACR-N1 analytics tool's closed `kind` set**, widened by three.
- **The SLM / engine boundary** (`SlmEngineBoundaryTest`): a second on-device inference runtime that
  is not the SLM. It must stay out of the language path.
- **The offline guarantee:** bundled models only, extended to two new modules.
- **Privacy (Phase 0.5):** a new on-device store, the per-car baselines and corrections. It is
  encrypted, covered by retention, and erased with the profile.

## Tests it adds or changes

- `ModuleBoundaryTest`: the edges above, plus "no module except `:app` depends on `:ml-runtime`".
- `OfflineGuaranteeTest`: `:ml-features` and `:ml-runtime` are included.
- `FeatureExtractionTest`: golden vectors from fixture trips; a missing VHAL signal gives a missing
  feature, never 0; no feature requires an OBD-only input.
- `BaselineTest`: robust statistics on synthetic series; a single outlier trip moves the baseline
  only within its bound; reset on profile erase.
- `ModelManifestTest`: every bundled `.tflite` matches its pinned sha256; a mismatch refuses to load
  (stated as unavailable).
- `DriftTest`: a shifted feature distribution lowers confidence to LOW or unavailable.
- `EstimateWordingTest`:
  - every estimate kind in three registers carries the estimate marker;
  - no estimate sentence uses success or certainty wording.
- `EstimatesNeverActTest`: a structural test that no `:ml-*` type is referenced from `:tooling` or the
  policy and verification packages.
- `QueryVehicleAnalyticsKindsTest`: the closed set is extended, and unknown kinds are still rejected
  (spec §0).
- **Model quality is a separate track (Phase 0.6), never in the JVM suite:**
  - an `ml-eval` harness with held-out sets per feature: UAH-DriveSet splits for F3, VED splits plus
    simulator drives for F2, injected anomalies on simulator series for F1;
  - its own committed report and a frozen gate, run in CI like the SLM and audio evals.

## Risks

- **Little real data.** F1 needs none to start. F2 and F3 start from public data and stay LOW
  confidence until on-car results exist.
- **Cars share different signal sets.** Features degrade to "not available" instead of guessing.
  Some VHAL signals need permissions a regular app may not hold.
- **APK size.** The LiteRT runtime is ≈ 1–2 MB; the F2 and F3 models are expected to be well under
  1 MB each when int8.
- **Over-trust.** Drivers may read an estimate as a fact. The estimate marker is enforced by test,
  and estimates are never shown in the verification badge.
- **On-device adaptation drift.** Mitigated by bounds, the error-checked switch, rollback, and a
  reset control.

## Not in this ACR

A fast on-device intent classifier for common commands (the latency fix) touches the language path,
so it needs its own ACR. So do any speech-side models (neural VAD, noise suppression, wake word).
