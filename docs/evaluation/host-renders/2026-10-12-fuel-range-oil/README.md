# Host renders — fuel, range and oil rung (2026-10-12)

Robolectric + Roborazzi captures from `ui-analytics/src/test/.../CockpitSurfacesHostTest.kt`.

| File | What it shows |
|---|---|
| `cockpit_live_ignition_oil_range.png` | Live while parked: ignition named "On" (it used to read "R" through the gear table), engine oil level as a word, the vehicle's own range in km |
| `cockpit_diagnostics_oil_low.png` | Diagnostics on a simulated build: the vehicle-reported low oil level as a warning line |
| `cockpit_live_parked.png` | Live while parked, with range and oil named in the "not available to this app" line |

What these are NOT: renders on an AAOS display. The theme is the shell palette on a plain Material3
dark scheme, the window approximates the automotive window minus the rail, and no car service exists.
Every value is a test fixture. Layout floors and real-display rendering remain device proofs.
