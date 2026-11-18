# Home dashboard (ADR-144), host renders, 2026-11-18

Robolectric and Roborazzi, from `HomeOverviewHostTest`:

- `home_parked_top.png` — parked: the speed gauge, tiles with two-minute shapes (fuel, coolant; range has no history and
  ignition is a code, so neither has one), the "See all" links in the headers, and the trip strip.
- `home_parked_trip_week.png` — the trip strip and the last 7 days' distance.
- `home_driving.png` — driving: figures only, no shapes, no trip, no links.

They are not an AAOS display: an approximate theme on a 1240x792 dp window with no rail, English only. The readings and
trips are fixtures.
