# Host-side renders: dashboard features (2026-10-11)

Captured by `ui-analytics/src/test/.../CockpitSurfacesHostTest.kt` (Robolectric 4.17, native
graphics, SDK 35, `w1240dp-h792dp-land-mdpi`; Roborazzi 1.76.0). Every image comes from a test that
also asserts on the composed semantics tree. Same caveats as `../2026-10-11/README.md`: not an AAOS
display, shell theme approximated, no rail or frame header, no car service.

| File | State |
|---|---|
| `cockpit_live_sensor_detail.png` | Live → coolant tile opened: value, Live status, freshness, source, 5-minute min/avg/max, chart |
| `cockpit_diagnostics_health_report.png` | PLATFORM, vehicle-raised low-fuel warning: "Needs attention", codes stated unavailable |
| `cockpit_service_schedule.png` | the driver's schedule against a SIMULATED odometer: overdue, due soon, cannot be judged |
| `cockpit_trips_computer.png` | Trips scrolled to the trip-computer totals over three recorded trips |

## Why these features (reference apps researched)

- **Car Scanner ELM OBD2 / Torque Pro** (store listings, reviews): live readings with a graph per
  sensor, customizable dashboards, trip logging. Taken: the **sensor detail** view, over the signals
  the AAOS binding already discovers. Not taken: custom PIDs, adapter pairing, code clearing
  (OBD-only), freeze frames (no data source).
- **FIXD** (fixdapp.com/features): maintenance schedule, mileage-based reminders, check-engine
  explanations with severity. Taken: a **driver-entered maintenance schedule** with distance and
  calendar-month reminders and a service log. Not taken: make/model intervals (no licensed source)
  and code meanings (J-4 stands).
- **Dash / Carista-style overviews**: a one-glance condition report. Taken: the **health report**,
  whose calmest headline is "Nothing reported" — never an all-clear — scoped to what the car offers.
- **Trip computers**: totals across recorded trips. Taken: the **trip computer**, each figure stating
  how many trips it covers.
