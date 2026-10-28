# ADR-109 — FUEL_LEVEL keeps one id; every consumer states the source's unit

**Status:** accepted 2026-10-28 (Phase 1, step 1b; review-pack open question 9).
**Kind:** ADR. No frozen boundary moves: no catalog id is added or renamed, and no wire type changes.

## Problem

`FUEL_LEVEL` is millilitres on AAOS (`VehiclePropertyIds.FUEL_LEVEL`, catalog unit `mL`). Over OBD-II
it is a percentage (PID 01 2F, `b[0] × 100 / 255`, unit `%`). Both use one capability id.

## Options weighed

1. **Normalise to % in the AAOS adapter** with `INFO_FUEL_CAPACITY`. The adapter would then report a
   value the vehicle never published, computed from two reads at different times. The catalog's `mL`
   unit and the ADR-094 conversion (with its "above its own capacity is refused, never clamped" rule)
   would move out of the analytics layer. Pinned adapter tests (`getProperty` returns the raw VHAL
   value) would have to change. Rejected: it is larger and less honest.
2. **Split the ids** (`FUEL_LEVEL_ML`, `FUEL_LEVEL_PERCENT`). That changes the capability vocabulary
   every module matches on: analytics bindings, narrator words, gauges and the knowledge bundle. It
   needs an ACR. Rejected as not the smallest fix.
3. **Keep one id; the unit travels with it.** Chosen. The contract already carries it:
   `VehicleCapability.unit` (spec §4) is per source.

Measured against option 3, the consumers were:

- Analytics (`AdapterVehicleDataProvider.sourceForm`, ADR-094): already unit-aware. A `%` source is
  read as is. An `mL` source becomes `level / INFO_FUEL_CAPACITY × 100` only when the capacity is
  readable in `mL`. Any other unit is UNUSABLE and the metric is not offered. Covered by
  `SourceUnitTest` and `ObdLiveAnalyticsTest`.
- **The SLM prompt (`SlmPromptRenderer`, `[VEHICLE STATE]`)**: dropped the unit. It rendered
  `FUEL_LEVEL: current=NumberValue(v=32000.0)` for AAOS and `…45.0` for OBD. This is the defect fixed
  here.
- Driver-facing read replies (`GroupReadExecutor`): the unit is shown by the capability display table
  of the U1 wording rung (ADR-113), from the same `VehicleCapability.unit`.

## Decision

`[VEHICLE STATE]` lines carry `unit=<unit>` when the capability names one:
`FUEL_LEVEL: current=NumberValue(v=32000.0) unit=mL status=FRESH`. A capability with no unit renders
exactly as before. The served eval prompt (`SlmContractArtifactTest`, vehicle context null) is
unchanged.

## Tests

- New: `SlmPromptRendererUnitTest` (2): mL and % are both labelled; a unitless capability is
  unchanged.
- `:agent:test` green. No pinned test changed.

## Evidence level

JVM only.
