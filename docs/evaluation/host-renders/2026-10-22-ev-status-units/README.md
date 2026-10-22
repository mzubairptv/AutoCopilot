# Host render — EV readings carry the build's data status and human units (2026-10-22, ADR-094)

`cockpit_diagnostics_ev_simulated.png`, from `CockpitSurfacesHostTest`: the Diagnostics surface on a
SIMULATED build with EV readings. Each EV row now carries the same status chip rule as every other
surface ("Simulated" here, never a blanket "Live"); the charge rate is stated in kW and the capacity in
kWh (asserted in the test, below the fold of this capture).

What this is NOT: a render on an AAOS display. The theme is the shell palette on a plain Material3 dark
scheme, the window approximates the automotive window minus the rail, and every value is a fixture.
