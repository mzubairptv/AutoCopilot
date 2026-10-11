# Host-side renders: favourites and trip trends (2026-10-11)

Captured by `CockpitSurfacesHostTest` (Robolectric 4.17 native graphics, SDK 35,
`w1240dp-h792dp-land-mdpi`; Roborazzi 1.76.0); each image comes from a test that also asserts on the
semantics tree. Same caveats as `../2026-10-11/README.md`: not an AAOS display, approximate theme,
no rail, no car service.

| File | State |
|---|---|
| `cockpit_live_pinned.png` | Live with a pinned signal first and one pin the car does not offer (counted, not drawn) |
| `cockpit_trip_detail.png` | an older recorded trip opened from the list ("Trip details", not "Latest trip") |
| `cockpit_trip_trends_score.png` | Trips scrolled to the score trend; the trip without a score is a baseline gap, coverage 3 of 4 |
