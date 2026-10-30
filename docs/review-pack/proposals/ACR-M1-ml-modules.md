# ACR-M1 — On-device ML modules: `:ml-features` (pure Kotlin) and `:ml-runtime` (Android, LiteRT); predictions as estimates only

**Status:** DRAFT, waiting for the owner's decision. Not implemented.

## Change

1. **`:ml-features`, pure Kotlin/JVM.** Feature extraction from the analytics history (and the
   ACR-D1 archive when it is enabled), for example:
   - per-trip aggregates: idle share, speed percentiles, harsh-event rates (ACR-D3), coolant
     warm-up time, fuel-trim drift (ACR-D2);
   - windowed series for anomaly scoring.
   - Deterministic, and JVM-tested with golden feature vectors.
2. **`:ml-runtime`, an Android library.** It wraps LiteRT (TensorFlow Lite) `Interpreter` for models
   bundled as APK assets (`assets/ml/*.tflite`, sha256-pinned in a manifest).
   - It does not download models, and it has no network: no `INTERNET`, and an `OfflineGuaranteeTest`
     entry.
   - CPU delegate only at first.
3. **Exposure: only as `DerivedMetric` with `ConfidenceLevel`.** Examples:
   - `ESTIMATED_RANGE_KM`;
   - `COOLANT_WARMUP_ANOMALY`;
   - `FUEL_TRIM_DRIFT_ESTIMATE`;
   - `NEXT_SERVICE_ESTIMATE_KM` (it combines with ACR-D4 intervals when set).
   - `computation = "model:<name>@<sha256-8>"`.
   - `confidence` is mapped from the model's calibrated output (calibrated on a held-out set, as
     recorded in the model card). The default is LOW, never HIGH, until calibration is shown.
4. **New closed `query_vehicle_analytics` kinds**, added to the ACR-N1 closed set:
   - `RANGE_ESTIMATE`, `SERVICE_ESTIMATE`, `ENGINE_HEALTH_ESTIMATE`.
   - The tool stays the one read-only tool, with its `kind` enum widened. No new tool.
5. **Predictions never act.**
   - No ML output is an input to `PolicyEngine`, `CommandExecutor`, verification, or any write path.
   - They are worded as estimates in all three registers, for example "Estimated range: about
     180 km (an estimate from your recent trips)" / "اندازاً 180 کلومیٹر (حالیہ سفروں سے اندازہ)".
   - A narrator guard forbids estimate metrics in sentences without the estimate marker.

## Module edges (for `ModuleBoundaryTest`)

| Module | May depend on | Must never depend on |
|---|---|---|
| `:ml-features` | `:domain`, `:domain-analytics` | Android, `:ml-runtime`, `:vehicle-integration`, `:agent` |
| `:ml-runtime` | `:ml-features`, `:domain-analytics`, LiteRT | `:vehicle-integration`, `:agent`, `:tooling` |
| `:agent-analytics` | `:ml-features` (feature/estimate types only) | `:ml-runtime` |
| `:app` | `:ml-runtime` (composition root wiring only) | |

`:vehicle-integration` remains the only `android.car` importer. `:ml-runtime` imports no
`android.car`.

## Frozen boundaries touched

- **The module graph** (roadmap §15/§16, freeze §17): two new modules and their edges.
- **The ACR-N1 analytics tool's closed `kind` set**, widened.
- **The SLM / engine boundary** (`SlmEngineBoundaryTest`): a second on-device inference runtime that
  is not the SLM. It must stay out of the language path.
- **The offline guarantee:** bundled models only.

## Tests it adds or changes

- `ModuleBoundaryTest`: the edges above, plus "no module except `:app` depends on `:ml-runtime`".
- `OfflineGuaranteeTest`: `:ml-features` and `:ml-runtime` are included.
- `FeatureExtractionTest` (`:ml-features`): golden vectors from fixture trips; a missing input gives a
  missing feature, never 0.
- `ModelManifestTest`: every bundled `.tflite` matches its pinned sha256; a mismatch refuses to load
  (stated as unavailable).
- `EstimateWordingTest`:
  - every estimate kind in three registers carries the estimate marker;
  - no estimate sentence uses success or certainty wording.
- `EstimatesNeverActTest`: a structural test that no `:ml-*` type is referenced from `:tooling` or the
  policy and verification packages.
- `QueryVehicleAnalyticsKindsTest`: the closed set is extended, and unknown kinds are still rejected
  (spec §0).
- Model-quality evaluation is a separate track (Phase 0.6): an eval harness with a held-out set and
  its own report and gate, never mixed into the deterministic JVM suite.

## Risks

- **No training data yet.** ACR-D1 (opt-in archive) is a prerequisite. Until enough data exists,
  every estimate is LOW or unavailable.
- **APK size** (the LiteRT runtime is ≈ 1–2 MB plus models). The head-unit build has to absorb it.
- **Over-trust.** Drivers may read an estimate as a fact. The estimate marker is enforced by test,
  and estimates are never shown in the verification badge.
- **Model drift between car types.** The `computation` field carries the model hash, so every
  estimate can be traced to its model.
