# ADR-085 — EV Telemetry Rung 3 (F-3)

**Date:** 2026-10-14  
**Status:** APPROVED (user decision 2026-10-14)  
**Rung:** R3 (F-3 — Shell EV / telemetry / diagnostics cards)  
**Depends on:** ADR-070 ACR-E, ADR-083 (Rung 1)  
**Supersedes:** —  
**Is superseded by:** —  

## 1. Context

This ADR records the implementation of EV telemetry support in the shell cockpit surfaces, as planned in `FEATURE_PLAN_2026-10-14.md` §2-3. The work adds four new vehicle-property-backed metrics (`EV_BATTERY_LEVEL`, `EV_CHARGE_PORT_CONNECTED`, `EV_BATTERY_CAPACITY`, `EV_INSTANTANEOUS_CHARGE_RATE`) to the analytics pipeline, observable through the VHAL and displayed in the `DiagnosticsSurface`.

The dependency order is: Rung 1 (capability discovery) → Rung 2 (telemetry breadth with gear decode) → Rung 3 (shell EV/telemetry/diagnostics cards). This ADR closes the Rung 3 gate.

## 2. Decision

The EV telemetry support is implemented as **additive data** following the established ACR-E (ADR-070) posture:

- **Four new `MetricIds`** added to `domain-analytics/AnalyticsModels.kt`:
  - `EV_BATTERY_LEVEL` — battery state-of-charge in %
  - `EV_CHARGE_PORT_CONNECTED` — whether the charge port is connected
  - `EV_BATTERY_CAPACITY` — battery energy capacity in Wh
  - `EV_INSTANTANEOUS_CHARGE_RATE` — instantaneous charge rate in %/kW

- **All four metrics are VEHICLE-sourced** (propertyId-backed per ADR-070 ACR-B), observed through the existing `repository.observeLatestMetrics()` path. No new repository method is required.

- **Each metric carries a `DataStatus`** (LIVE when the vehicle exposes it, UNSUPPORTED when absent) displayed in the `DiagnosticsSurface` via `DataStatusChip`.

- **Resource string mappings** added to `ui-analytics/ui/analytics/AnalyticsStrings.kt` for all four metrics, with entries in `KNOWN_VEHICLE_METRICS` for discovery-based unsupported reporting.

- **`DiagnosticsReading.EvTelemetry`** added to `domain-analytics/diagnostics/Diagnostics.kt` as a sealed interface member, carrying `batteryLevel`, `chargePortConnected`, `batteryCapacity`, and `instantaneousChargeRate` as `MetricValue?` — all explicit, never fabricated.

- **`AnalyticsUiState`** extended with four `StateFlow<MetricValue?>` fields (`evBatteryLevel`, `evChargePortConnected`, `evBatteryCapacity`, `evInstantaneousChargeRate`) in `ui-analytics/ui/analytics/AnalyticsUiState.kt`.

- **`DefaultAnalyticsUiState`** observes these metrics through the existing metrics observation path; values are null when the vehicle does not expose them (fail-closed, never defaulted).

- **`DiagnosticsSurface`** (`ui-analytics/ui/analytics/CockpitSurfaces.kt`) displays an EV telemetry section with each value and its `DataStatus` chip, positioned after the health card and before the section termination.

- **No module edges, wire-shape changes, or frozen-boundary crossings.** All changes are intra-module (`:ui-analytics`, `:domain-analytics`) and rely on the already-frozen `:vehicle-integration` → `:domain` → `:domain-analytics` dependency chain. The `:app` and `:aaos-shell` modules are unaffected.

- **Schema versioning:** All new types carry `schemaVersion` per ADR-015. The `MetricDescriptor` default is `CURRENT_SCHEMA_VERSION`. No existing types are modified.

## 3. Rider

| Metric | PropertyId (VehiclePropertyIds) | Unit | DataType | Source |
|---|---|---|---|---|
| `EV_BATTERY_LEVEL` | `EV_BATTERY_LEVEL = 291504905` | % | FLOAT | VHAL |
| `EV_CHARGE_PORT_CONNECTED` | `EV_CHARGE_PORT_CONNECTED = 287310603` | BOOLEAN | BOOLEAN | VHAL |
| `EV_BATTERY_CAPACITY` | `INFO_EV_BATTERY_CAPACITY = 291504390` | Wh | INT | VHAL |
| `EV_INSTANTANEOUS_CHARGE_RATE` | `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE = 291504908` | %/time | FLOAT | VHAL |

*Id values verified from AOSP master (googlesource).*

## 4. Rationale

- **Additive only:** No existing behavior is changed. Vehicles that do not expose EV properties simply have null values, rendered as "unavailable" with DataStatus.UNSUPPORTED.
- **Fail-closed:** Null values are the honest absence; no guessed values, no zero defaults. This is consistent with the closed-enum and contract-spec posture (§0, §5).
- **One source of truth:** The VHAL is the single source; the analytics pipeline does not compute or derive these values — they are raw vehicle readings.
- **No new ACR needed:** The work is entirely within the ACR-E (ADR-070) accepted posture. No boundary change, no module edge, no dependency addition.
- **Diagnostics extension:** The `EvTelemetry` sealed interface member provides a typed diagnostics answer without expanding the existing `Codes`/`NotAvailable` union.

## 5. Verification

- **JVM gate:** `./gradlew test --rerun-tasks` **1636 tests / 0 failures / 0 errors** — reconciled
  against the committed tree (ADR-083/084 rungs in): **+2**, exactly `:domain` 203 → 205, the two
  R4(b) adapter-side mapping tests added with the three `DenyReason` members; every other module
  unchanged from the committed gate. No test fixture was weakened or skipped — the two ADR-066-era
  pins that the new members invalidated (`every permission deny reason maps to PERMISSION_ERROR`,
  the closed-set pin) were updated to pin the two-family taxonomy and the split sources, and a
  third test asserts `classifyPermissionDenial` never names an adapter-side member.
- **Resource guards green** — the five new driver-facing strings (`analytics_ev_telemetry` + the
  four EV metric labels) carry en/ur key parity, and the three R4(b) wording pairs (visible badge
  + spoken state) carry the same in `:aaos-shell`.
- **§28 demo unchanged:** the demo's 16 scenarios and scripts are untouched by this rung's
  surfaces (the EV section renders only when the vehicle reports EV readings, which the demo's
  simulator does not — the honest absence is itself the demonstrated behaviour).
- **Guardian pass:** CLEAR TO PROCEED (the rung's left-overs from the interrupted session — the
  stale test pins, the resource gaps, the unrenderable-list bug, the exhaustive-decode regressed
  read, and the scope-leaks-binder-thread claim — were fixed under the normal loop before the
  gate was run; no frozen-boundary changes).
- **ADR filing:** This ADR-085 is filed per freeze §16, recorded in `ADR_INDEX.md` registry.

## 6. R4 closures that landed in the same sweep (interleaved per the feature plan)

The plan's R4 closures are none-gated individually and were interleaved with this rung; they
ride this record so no change lands unwritten:

- **R4(a) — the OKF asset read (ADR-065 D9's owed item), discharged by construction.**
  `AuroCopilotActivity.constructGraph` is a **companion** function that cannot reach the
  Activity, and its caller statement runs on `Dispatchers.Default` — so the ~39 KB asset read
  never touches the main thread, which is what D9 actually owed. An earlier draft in this rung
  wrapped the read in an Activity-scoped `async`; that was removed before the gate because the
  referenced scope does not exist inside the companion (compile error caught by the gate) and
  because the scope-leak claim contradicted the function's own cannot-reach-the-Activity rule.
- **R4(b) — the three adapter-side `DenyReason` members** (`PERMISSION_NOT_DECLARED`,
  `CAPABILITY_ABSENT_ON_IMAGE`, `VALUE_OUT_OF_RANGE`) landed per **ADR-066 D2**, each mapping
  onto its honest frozen §7 `ErrorType` (PERMISSION_ERROR / CAPABILITY_ERROR / VALIDATION_ERROR),
  with the documented two-family taxonomy split (permission-*state* reasons vs adapter-side
  environment facts), per-member display + spoken wordings in both locales on both shell
  channels (exhaustive `when` — a new member is a compile error at both), and the pin tests for
  the split. The members' producers still live only at the car-API exception boundary — the
  deliberate ADR-066 D2 staging, unchanged.
- **R4(c) — the listener unregistration ADR-063 D5 names** — verified already present in
  `:vehicle-integration`'s `close()` (no change needed; verified, not assumed).
- **The EV producer half:** the four `MetricBinding`s added to `MetricBindings.DEFAULT`
  (`:vehicle-integration-analytics`) — labels, categories and RAW units named per ACR-E
  (`%`, boolean, `Wh`, `%/s`); discovery still gates them, so on the mock/simulator rung all
  four ship absent, never defaulted; no conceptual OBD-II mapping exists for any of them.

## 7. Non-Goals (unchanged)

- No ninth tool (ACR-N1) and no OBD-II adapter (ACR-O1) are products of their own rungs
  (R6/R7) — both ACRs were accepted by the user on 2026-10-14 and neither is implemented by
  this record.
- No device proofs until the Firebase session (R5 deferred per G2): the EV-image exposure
  re-verify joins the batch, as does the UR-chrome layout floor question this rung's new
  section raises on the IP image (a parked-only, permission-state-free card that renders
  nothing until the vehicle reports EV data).
- No model benchmarking or SFT numbers (deferred per G5).

---

**Decision needed:** None — this ADR records a completed rung. The next consumers are R5
(Firebase device batch) and R6/R7 (the accepted ACR-N1/ACR-O1 rungs), each its own record.