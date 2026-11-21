# ADR-146 — Driving patterns on the Graphs screen: engine speed against road speed, and time at each speed

**Status:** accepted 2026-11-21. The owner asked for "more graphs and visualizations" and then to follow the suggested
order, whose next UI step was the live graphs. Built and tested on this host; no device run.
**Kind:** ADR. Presentation only, in `:ui-analytics`. No module edge, dependency, manifest change, wire field, tool, vehicle
property or store. Telemetry stays context: no tool or catalog entry (ADR-008 untouched).

## Decisions

- **D1 — Engine speed against road speed** (`pairSpeedWithRpm`, a scatter). Each distinct, finite speed reading is paired
  with the RPM reading nearest in time, only within `PAIR_TOLERANCE_MS` = 1.5 s; a reading without a partner is counted
  and stated, never filled in. No gear is inferred and no reference line or verdict is drawn. At least
  `MIN_SCATTER_POINTS` = 5 pairs, else the card says there are too few. Offered only when the car publishes both signals
  and their display units are km/h and rpm.
- **D2 — Time at each speed** (`speedBandTime`, bars). Closed bands — stopped (< 1 km/h), 1–20, 20–40, 40–60, 60–80,
  80–100, 100+ km/h. Each distinct reading counts for the time to the next one, capped at `MAX_READING_WEIGHT_MS` = 5 s,
  so a recording gap is never counted as driving; the newest reading counts nothing; fewer than two readings is no
  chart. The caption states the time counted and the span it was taken from: the app holds only its most recent
  readings (600 per signal), so the chart never claims to cover "the session". A non-zero share that rounds to 0 %
  keeps a 2 % sliver so it stays visible.
- **D3 — One rule for a negative speed.** AAOS reports reverse as a negative speed. A reading at or below
  −`REVERSE_FROM_KMH` (−1 km/h) is reverse: left out of both charts and counted in both captions. A smaller negative is
  sensor noise around standing still and counts as 0 km/h in both.
- **D4 — Placement and lock.** Both cards render under a "Driving patterns" header on the Graphs screen, after the
  plotted charts and also when no signal is selected; both sit after the screen's parked-only gate (UNKNOWN locks too).
  Colours from the plotted-series palette (ADR-102 D3); no verdict colour.

## Product choices recorded (not frozen tolerances)

`PAIR_TOLERANCE_MS` = 1.5 s, `MAX_READING_WEIGHT_MS` = 5 s, `MIN_SCATTER_POINTS` = 5, `REVERSE_FROM_KMH` = 1 km/h, and
the band edges.

## Fixed after the guardian audit (CLEAR TO PROCEED)

F1 "this session" wording replaced by the span actually held; F2 one negative-speed rule for both charts; F3 offered only
in km/h and rpm; F5 the Urdu band range uses "سے" instead of a bidi-neutral en dash; F6 the ADR-145 index row now says
600 dp; the model KDoc no longer says the dots "show how the gears are used". A test pins that copies of one reading
never stretch the band time.

## Recorded, not fixed

- No Urdu / RTL render of these cards yet; the 120 dp band-label column may wrap longer Urdu labels.
- A car that delivers speed less often than every 5 s is under-counted by the cap (the caption states the cap); confirm on
  a device.
- The pre-existing Graphs subtitle still says "this session"; out of this rung's scope.

## Proofs

- Tests: `DrivingPatternsTest` (10 JVM), `DrivingPatternsHostTest` (4 host). Renders `patterns_speed_rpm` and
  `patterns_speed_bands` looked at; archived in `docs/evaluation/host-renders/2026-11-21-driving-patterns/`.
- Gates on this host, 2026-11-21, after the audit fixes: `./gradlew test --rerun-tasks --continue` **2580 tests, 0 failed,
  3 skipped** (2565 after ADR-144 + 1 for ADR-145's 650 dp render + 14 in this rung); `:app:run` 16/16;
  `:aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest` built (not installed); `:ui-analytics:lintDebug` 0
  errors, 4 pre-existing warnings; `verify-setup.sh` PASS; `git diff --check` clean.
