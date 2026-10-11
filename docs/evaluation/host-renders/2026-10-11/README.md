# Host-side renders of the cockpit surfaces (2026-10-11)

**What these are:** Compose renders captured on the development host by Robolectric 4.17 (native
graphics, SDK 35, `w1240dp-h792dp-land-mdpi`) and Roborazzi 1.76.0, from
`ui-analytics/src/test/.../CockpitSurfacesHostTest.kt`. Each image is produced by a test that also
asserts on the composed semantics tree; the PNG is evidence of what was composed, not a pass criterion.

**What these are NOT:** a render on an AAOS display. No emulator, head unit or car service ran. The
theme is the shell palette on a plain Material3 dark scheme (the shell's own theme is internal to
`:aaos-shell`), there is no navigation rail or frame header in the frame, and the window is an
approximation (automotive 1408x792 dp window minus the 168 dp rail). Layout floors, real fonts and
density, and the driving-lock behaviour of the full shell remain device proofs.

| File | State (fake `AnalyticsUiState`) |
|---|---|
| `cockpit_live_parked.png` | PLATFORM, parked: gauges, all signals with Live chips, unsupported list |
| `cockpit_diagnostics_warning_reported.png` | SIMULATED: demo codes + vehicle-reported low-fuel warning |
| `cockpit_diagnostics_no_warning_signal.png` | PLATFORM: no warning signal offered; codes not available |
| `cockpit_diagnostics_warning_no_current_value.png` | PLATFORM: warning last read > 5 min ago -> no current value, Stale |
| `cockpit_trips.png` | latest trip, recent trips, score breakdown |

Regenerate: `./gradlew :ui-analytics:testDebugUnitTest --tests '*CockpitSurfacesHostTest*'` (images land
in `ui-analytics/build/outputs/roborazzi/`; `-Paaos.renders=false` runs the assertions without writing).
