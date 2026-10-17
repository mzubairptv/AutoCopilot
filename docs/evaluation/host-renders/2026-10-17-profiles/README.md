# Host renders — driver profiles, activity, data and privacy (ADR-089, 2026-10-17)

Captured by Roborazzi from `ProfileSurfacesHostTest` (Robolectric, JVM). They show the composed
surfaces with test data so a reviewer can see what the semantics assertions assert.

What these are NOT: an AAOS display. The theme is an approximation (a Material dark scheme with
the shell's palette; accents are Material defaults), there is no rail and no car service, and the
1240x792 dp window is an approximation of the automotive window minus the rail. Layout floors and
real rendering stay device proofs (the Firebase batch).

- `drivers_parked.png` — two drivers, the active one marked, the add form (parked).
- `activity_log.png` — three entries: a denied voice request (error colour), a verified typed
  request, a trip; filter chips per driver. No words, only closed values.
- `data_privacy.png` — retention periods per store, the last cleanup's counts, the erase action.
