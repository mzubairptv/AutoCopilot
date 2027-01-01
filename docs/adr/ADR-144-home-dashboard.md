# ADR-144 — Home dashboard: tile sparklines, links in the headers, a trip strip and the week

> **Amended by ADR-165 (2027-01-01):** the lit car replaces the gauge and tiles on Home.

**Status:** accepted 2026-11-18. The owner asked to continue the UI ladder ("continue from where we left"); Home was the
next rung after ADR-142 (Trips) and ADR-143 (Copilot). Built and tested on this host; no device run.
**Kind:** ADR. Presentation only, in `:ui-analytics`. No module edge, dependency, manifest change, wire field, tool, vehicle
property, store or string.

## Decisions

- **D1 — A tile's last two minutes as a shape** (`sparkline`, `MetricTile(spark = …)`). While parked, a tile whose metric
  is charted (`chartableMetrics`: an enum code has no slope) draws its readings of the last 120 s, placed by their time
  (a series that began 20 s ago fills only the right of the box) in the metric's identity hue, with the newest reading
  dotted. It is a shape, not an axis, and it is guarded:
  - only **distinct, finite** readings count: the live feed re-appends a slow signal's latest reading whenever any signal
    changes, so copies with one timestamp count once;
  - at least `MIN_SPARK_POINTS` = 3 of them, or no line;
  - a **noise floor**: the box spans at least `SPARK_MIN_SPAN_FRACTION` = 3 % of the mean, centred on the range (Graphs'
    own trend floor), so a 0.5 % fuel drift is a gentle slope, never a full-height plunge;
  - the window ends at the newest reading when that is later than the 10 s ticking `now`, so the line never ends older
    than the number beside it;
  - none beside a value that is not current (`STALE` excluded by name).
  While driving or in an unknown mode the glance stays figures only.
- **D2 — No hole in the grid.** A last single tile spans its row.
- **D3 — The "See all …" links sit in their section headers** (`SectionScaffold(action = …)`), not on rows of their own;
  same conditions as before, same 76 dp touch floor. The heading semantics moved to the title text, so the link is not
  announced as part of a heading.
- **D4 — The trip as a strip** (`TripGlanceCard`): the open or latest trip, its start (the app's language, the configured
  zone), distance, duration, average speed and idle time (a dash when not recorded, never a zero; an ellipsis when a value
  does not fit; one announcement per figure), and its score as the shared `ScoreBadge` (ADR-142 D6, now one
  implementation used by Trips' rows too). The full list stays on Trips.
- **D5 — The last 7 days** (ADR-142's `DailyDistanceCard`, unchanged) follow the trip strip when trips exist.

## Product choices recorded (not frozen tolerances)

`SPARK_WINDOW_MS` = 120 s, `MIN_SPARK_POINTS` = 3, `SPARK_MAX_POINTS` = 40, `SPARK_MIN_SPAN_FRACTION` = 0.03.

## Fixed after the guardian audit (CLEAR TO PROCEED)

F1 duplicate readings, F2 the noise floor, F3 the window's end, F4 STALE by name, F5 infinities, F6 the heading on the
title, F7 ellipsis and merged figures, F8 the Home KDoc, F10 the driving test now covers UNKNOWN and all four links, and an
enum metric with history is shown to get no sparkline. Mutation check: dropping the parked-only gate on sparklines fails
the driving test; restored.

## Recorded, not fixed

- The sparkline and the week chart do not mirror under RTL (as ADR-142 records for its charts).
- Not measured on an AAOS display: the taller header rows when a link is present, the 96 dp sparkline beside the tile's
  text, the full-width last tile (also while driving), and the four-across trip strip at 1024x768 and in Urdu.

## Proofs

- Tests: `OverviewModelTest` (+7), `HomeOverviewHostTest` (2). Renders `home_parked_top`, `home_parked_trip_week`,
  `home_driving` looked at; archived in `docs/evaluation/host-renders/2026-11-18-home/`.
- Gates on this host, 2026-11-18, after the audit fixes: `./gradlew test --rerun-tasks --continue` **2565 tests, 0
  failed, 3 skipped** (2556 after ADR-143 + 9 in this rung); `:app:run` 16/16; `:aaos-shell:assembleDebug
  :aaos-shell:assembleDebugAndroidTest` built (not installed); `:ui-analytics:lintDebug` 0 errors, 4 pre-existing
  warnings; `verify-setup.sh` PASS; `git diff --check` clean.
