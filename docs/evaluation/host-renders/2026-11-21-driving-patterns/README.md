# Driving patterns (ADR-146), host renders, 2026-11-21

Robolectric and Roborazzi, from `DrivingPatternsHostTest`, on a fixture drive of 3 minutes (stop, pull away, cruise,
slow down; RPM recorded 300 ms after each speed reading):

- `patterns_speed_rpm.png` — engine speed against road speed: 180 paired readings, none unpaired, none in reverse.
- `patterns_speed_bands.png` — time at each speed, with the span of readings it was taken from.

They are not an AAOS display: an approximate theme on a 1240x792 dp window with no rail, English only. The readings are
fixtures, not a drive.
