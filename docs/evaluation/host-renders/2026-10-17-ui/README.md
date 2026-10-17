# Host renders — the UI rung (ADR-090, 2026-10-17)

Captured by Roborazzi from `CockpitSurfacesHostTest` and `ProfileSurfacesHostTest` (Robolectric, JVM),
now rendered in the SHELL'S OWN colour scheme (`auroColorScheme()`), so the colours are the ones a
driver sees: a neutral light-steel accent for actions and selection, verdict colours only where a
verdict is stated, cool category accents.

What these are NOT: an AAOS display. There is no rail (the shell's frame is not part of these
surfaces), no car service, and the 1240x792 dp window is an approximation. Layout floors, the
nine-item rail and real rendering stay device proofs (the Firebase batch).

- `home_overview_parked.png` — Home: speed gauge, key signals with their status, a scoped warnings
  headline ("Nothing reported by the vehicle."), the latest trip; named "See …" links.
- `home_overview_warning.png` — a vehicle-raised low-fuel warning counted in the headline (error colour).
- `home_overview_driving.png` — while driving: the glance set and the warnings only.
- `cockpit_live_parked.png`, `cockpit_trips.png` — existing surfaces under the new scheme and palette.
- `drivers_parked.png`, `activity_log.png`, `data_privacy.png` — ADR-089's surfaces under the new scheme.
