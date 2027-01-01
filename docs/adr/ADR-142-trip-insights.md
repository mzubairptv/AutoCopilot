# ADR-142 — Trip insights: the Trips screen as tiles and charts

> **Amended by ADR-168 (2027-01-01):** the totals come first, and the latest trip follows the week.

**Status:** accepted 2026-11-18. The owner asked for "more graphs and visualizations" and a better UI ("take it to next
level"), and chose "Trips + history charts" as the first rung, built and tested on this host.
**Kind:** ADR. Presentation only, in `:ui-analytics`. No module edge, dependency, manifest change, wire field, tool, vehicle
property or store. Every figure comes from the recorded `TripSummary` list the Trips surface already reads.

## Decisions

- **D1 — The trip computer as four tiles** (`TripKpiRow`, replacing the text `TripTotalsCard`; `TRIP_TOTALS_TEST_TAG` kept):
  trips, distance, driving time, and average score with its band. Each tile states how many trips its figure covers ("Trips
  with a distance: 5 of 6"). A total that no trip carried shows a dash and "No figure recorded yet", never 0.
  `TripTotals` gains `tripsWithDuration` so the time tile states its own coverage.
- **D2 — Distance per day** (`dailyDistance`, `DailyDistanceCard`): the last 7 calendar days, by the local day a completed
  trip STARTED. Three kinds, never conflated: no trip recorded (a ring — not 0 km, because the app may not have been
  running), trips with no distance (a dashed mark), and a value (a bar, labelled). A day where only some trips carried a
  distance is marked `*` and explained. A negative distance counts as no figure. With no trip in the 7 days the card shows
  only its sentence.
- **D3 — Moving and idle** (`timeSplit`, `TimeSplitCard`): a ring over the completed trips that carried both a duration and
  an idle time, with the idle share in its centre and the coverage stated. A trip whose times do not add up (idle longer
  than the trip, or a negative time) is left out and counted, never clamped. Covered trips that add up to no time say so.
  Idle takes the neutral token `AuroColors.Neutral`: idling is not a warning, so it gets no verdict colour.
- **D4 — The trend as a line** (`trendPoints`, `trendRuns`, `trendAxis`, `TrendLineChart`): score, fuel use and energy use
  per trip are drawn as a line with labelled gridlines. A score uses its fixed 0–100 scale, with dashed lines at the
  existing band thresholds (85, 70, 50, now `internal` so the chart reuses them). The line BREAKS at a trip with no value,
  which shows as a grey ring on the baseline; a real zero is a filled point. Distance per trip stays a bar per trip.
- **D5 — Driving habits** (`habitRates`, `HabitsCard`): hard brakings and accelerations over the completed trips that
  carried a distance and both counts, with the counts and the distance stated. A rate per 100 km appears only once those
  trips cover `MIN_RATE_KM` = 10 km. Below that, one event would read as an alarming rate from a few hundred metres. No
  colour, no warning words.
- **D6 — Recent trips** (`RecentTripRow`): distance and time, the start in the app's language and the configured zone,
  and the score as a badge in its band colour with the band word. The badge text is white or near-black, whichever passes
  4.5:1 (the FAIR orange needs dark text), and the badge and its word are one announcement.
- **D7 — Layout and order:** tiles, latest trip, distance per day beside moving and idle (stacked below 900 dp), the trend,
  habits, recent trips, insights. The surface's own parked-only gate is unchanged and still comes first.

## Product choices recorded (not frozen tolerances)

- `DISTANCE_CHART_DAYS` = 7 and `MIN_RATE_KM` = 10 km are this rung's choices, with no external source. They are named
  constants in `TripInsights.kt`; changing either is a product decision, not a fix.

## Fixed after the guardian audit (CLEAR TO PROCEED)

- **F1:** the time tile's "Of it idle" line could join two different sets of trips. It now states its own coverage, and the
  idle share lives in the ring, over its own trips.
- **F2:** the new charts first used the brand gradient and `StatusLive` on recorded history, against ADR-102 D2. They now
  use the plotted-series palette (`graphSeriesColor`), which ADR-102 D3 already keeps away from the verdict colours.
- **F3:** the skipped-trip sentence named only one of its causes, and a zero-time total said no trip had the figures. Both
  have their own true sentence now.
- **F4:** a negative distance was summed by the day chart but rejected by the habits. It is now no figure in both.
- **F5:** FAIR badge contrast (3.4:1) and a double announcement. Fixed and pinned by a contrast test over every band.
- **F6:** the trip start ignored the app's language. Now read from the configuration, observably.
- **F7:** the percentage and the day-chart description came from resources instead of literals; the idle grey moved to a
  token; the habit labels reuse the existing strings; the caption names the ring and the dashed mark.
- **Driving-lock test:** the three new chart tags are now asserted absent while DRIVING and UNKNOWN.

## Recorded, not fixed

- The charts do not mirror under RTL. The Urdu caption says oldest-left, newest-right, as the existing trend card's does.
- The partial-day marker `*` is drawn as a literal on the chart. Its explanation is a localised sentence.
- The latest-trip card is still the plain label/value list. It is not part of this rung.

## Strings and privacy

36 EN+UR keys added and 7 old `analytics_totals_*` line keys removed (the header kept). Every new Urdu string is in
`docs/urdu-native-review-2026-10-01.md`, agent-written and **not native-reviewed**. No new store, file, permission or data
leaves the device.

## Proofs

- JVM: `TripInsightsTest` (20). Host renders: `TripInsightsHostTest` (5), `CockpitSurfacesHostTest` trips tests updated.
  Renders archived in `docs/evaluation/host-renders/2026-11-18-trip-insights/`, each one looked at.
- Mutation check: making a no-trip day a 0 km value fails 5 tests; restored.
- Gates on this host, 2026-11-18, after the audit fixes: `./gradlew test --rerun-tasks --continue` **2539 tests, 0 failed,
  3 skipped** (2502 at the last CI run + 12 committed since + 25 in this rung); `:app:run` 16/16 scenarios;
  `:aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest` built (not installed); `:ui-analytics:lintDebug` 0 errors,
  4 warnings, all pre-existing (one `NonObservableLocale` error found during the rung and fixed); `verify-setup.sh` PASS;
  `git diff --check` clean.
- **Owed to a device window:** the Trips screen on an AAOS display at 1408x792 and 1024x768, and in Urdu with RTL. Not run;
  this host runs no emulator.
