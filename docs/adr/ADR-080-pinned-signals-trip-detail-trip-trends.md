# ADR-080: Pinned signals, trip detail, trip trends — and the store I/O and localisation follow-ups

- **Status:** Accepted (2026-10-11, the user's direction to file it and complete the non-device
  limitations). Guardian verdict CLEAR TO PROCEED; strict decode, backup-before-overwrite, stale load problem, zero-vs-gap and the chart's
  accessibility description fixed before review. ADR-recordable, not an ACR: no module edge,
  dependency, manifest, wire shape, tool, policy or authorization path moved.
- **D1 — Pinned signals (Live).** `DashboardPreferences` (≤ 6, distinct, ordered) behind a
  `DashboardPreferencesStore` port; `JsonDashboardPreferencesStore` (versioned JSON, strict decode, a
  rejected file kept as `.unreadable-backup` before the first overwrite). Pins are a PRESENTATION
  preference: they reorder the PARKED full view only — the driving glance stays the fixed safety set
  (speed, fuel, coolant) — and a pin of a signal this car does not offer is counted, never drawn.
  **One file for every data origin** (unlike trips and the service log, ADR-079 D5): a pin holds
  only a metric id, no vehicle data, so a demo build cannot pass anything off as real. A pins load
  problem is stated on Live itself.
- **D2 — Trip detail (Trips).** Recent trips open their full summary and score breakdown; an older
  trip is titled "Trip details", never "Latest trip".
- **D3 — Trip trends (Trips).** The last 12 completed trips, oldest first, for score, distance and —
  only when a recorded trip has the figure — fuel or energy use. No value is a grey baseline mark; a
  real zero is a coloured baseline line; the coverage ("N of M trips") and the range are stated in
  text, and the chart's accessibility description names the metric, the units and "no value".
- **D4 — Follow-ups completed (supersede ADR-079's recorded F4/F7 for the service schedule, and this
  rung's own):**
  - **Store I/O off the main thread.** The service-schedule and pins controllers are constructed on
    `StoreDispatcher` (`Dispatchers.IO.limitedParallelism(1)`) inside the analytics scope, and every
    save runs there — one at a time, in order (pinned by a JVM test of the production dispatcher). The
    surfaces read the dispatcher through `LocalStoreDispatcher`, which the host tests set to inline.
  - **Localised problems.** Load results carry a closed `StoreProblem` kind (UNREADABLE,
    UNSUPPORTED_VERSION, ENTRIES_SKIPPED); the screen shows only its localised sentence, and a save
    failure shows only the exception class name. The English `problem` string remains as the
    diagnostic detail.
  - **Localised trend units** (`analytics_unit_km`, `_l_per_100km`, `_wh_per_km`).
  - **Zero vs gap tested as geometry.** `trendBars()` returns GAP / ZERO / VALUE with heights, and the
    Canvas draws exactly that, so the distinction is tested on the JVM, not only via the a11y text.
- **Still recorded:** Trips relies on the shell's lock for its driving gate (ADR-075 D2) — if it is
  ever hosted elsewhere it needs its own guard. The trip-history problem text (pre-existing) is
  still English.
- **Privacy:** metric ids only, plaintext in filesDir, outside ADR-040 and the §20 toggles; no agent,
  SLM or memory component reads the pins (if one ever does, that is an ACR).
- **Gates:** `./gradlew test --rerun-tasks --continue` (see the commit); `:app:run` 16/16.
- **Owed (device window):** layout floors for the parked Live view with the Pinned section and for
  the 76 dp trip rows; the six-item rail (ADR-079).
