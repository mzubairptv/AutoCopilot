# Trip insights (ADR-142), host renders, 2026-11-18

Robolectric and Roborazzi, from `TripInsightsHostTest` and `CockpitSurfacesHostTest`. The Trips surface on a fixed week of
recorded trips (today pinned to Wednesday 2026-11-18, UTC):

- `trips_insights_top.png` — the four trip-computer tiles, the latest trip, distance per day and moving vs idle.
- `trips_insights_charts.png` — the same, scrolled to the two charts. Friday and Sunday had no trip (a ring, never 0 km);
  Tuesday's only trip had no distance (a dashed mark).
- `trips_insights_trend_habits.png` — the score trend as a line with the band thresholds, broken at the trip with no score,
  and the driving habits per 100 km.
- `trips_insights_recent.png` — the recent trips with their start time and score badge.
- `trips_insights_empty.png` — no recorded trip: every card states its empty state; nothing is drawn as zero.
- `cockpit_trip_trends_score.png` — the existing trend test's capture, now drawn as a line.

They are not an AAOS display: approximate theme, a 1240x792 dp window with no rail, English only, and no device run.
The trips are test fixtures, not drives.
