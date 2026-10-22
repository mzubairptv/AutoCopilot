# ADR-097 — Gear codes decoded with the platform's VehicleGear values (PARK no longer reads "R")

**Date:** 2026-10-22
**Status:** ACCEPTED. Implemented and tested; guardian **CLEAR TO PROCEED** (its one follow-up, the ADR-084 amendment, applied).
**Found during:** the head-unit work. The simulator's `GEAR_PARK = 4` disagreed with the UI table's
`PARK = 8`.

## Decision

The platform's own `android.car.VehicleGear` (the API-35 jar, `~/aaos-eval/cardump.txt`) defines
NEUTRAL 1, REVERSE 2, **PARK 4**, **DRIVE 8**, FIRST 16 … NINTH 4096. Two tables were shifted one bit:

| Table | Was | Now |
|---|---|---|
| `GearLabels` (`:ui-analytics`, every gear tile and the sensor detail) | N 2 · R 4 · P 8 · D 16 · 1st 32 … 9th 8192 | N 1 · R 2 · P 4 · D 8 · 1st 16 … 9th 4096 |
| `CodeWords.GEARS` (`:agent-analytics`, spoken replies; ADR-082) | the same shift, copied from `GearLabels` | the platform values |

On a real car, PARK displayed **"R"** and DRIVE displayed **"P"**. A parked simulated car showed "R"
too, because the simulator was right.

The shift came from the 2026-10-03 "supported values [2, 4, 8, 16, 32, 64]" that were attributed to
the gear; ADR-094 showed those were IMPACT_DETECTED's location flags.

`DrivingContext.gear` passes the raw code to the model prompt with no table, so it is unaffected. A
code outside the table still stays "unrecognised" (closed enum, spec §0). 0 and 8192 are not gears.

## Tests

- `AnalyticsPresentationTest` pins the platform values and the simulator's PARK, replacing the
  shifted pins.
- `CockpitPresentationTest` is updated.
- New narrator test pins the gear words.
- Fixture comments that called 4 "REVERSE" now say PARK.

## Gates

- `:agent-analytics` 95/0, `:ui-analytics` 120/0, `:app` 237/0.
- The full multi-module gate was not run (host memory; the user asked to skip full runs).
