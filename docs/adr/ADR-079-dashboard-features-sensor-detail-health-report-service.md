# ADR-079: Dashboard features — sensor detail, health report, trip computer, driver-entered service schedule

- **Status:** Accepted (2026-10-11, the user's direction to file it). Guardian verdict CLEAR TO
  PROCEED; F2/F3/F6/F8/F9 fixed before review. ADR-recordable, not an ACR: no module edge,
  dependency, manifest, wire shape, tool, policy or authorization path moved. No OBD-II anything.
- **D1 — Sixth destination (amends ADR-076 D1 additively):** Copilot · Live · Diagnostics · Trips ·
  Service · System, under the unchanged ADR-075 D2 lock. Owed: LayoutRegressionDeviceTest with six items.
- **D2 — Sensor detail (Live):** a tile opens value/unit, status, freshness, declared source, the
  repository's 5-minute min/avg/max and the live chart. Parked full view only.
- **D3 — Health report (Diagnostics):** headlines ATTENTION (vehicle warning or stored code),
  SERVICE_DUE (driver's own overdue reminder), REVIEW, NOTHING_REPORTED — no all-clear member;
  unavailable codes are never 0; scope stated.
- **D4 — Trip computer (Trips):** totals over completed recorded trips; each figure states its coverage.
- **D5 — Service schedule:** driver-entered items (km and/or calendar-month intervals), due soon in
  the last tenth of the driver's interval, distance UNKNOWN without a current odometer; service log.
  Port in :domain-analytics, `JsonMaintenanceStore` in :vehicle-integration-analytics (trip-store
  convention), SIMULATED graphs use a `.simulated` sibling. A lossy load keeps the original as
  `.unreadable-backup` before the first overwrite; strict decode. Plaintext in filesDir like the trip
  history — outside ADR-040 at-rest encryption and the §20 consent toggles; no agent/SLM reads it
  (if one ever does, that is an ACR). The form is composed only when the lock allows text input.
- **Recorded, not fixed:** store I/O runs on the main thread (small file; guardian F4); load/save
  problem sentences are English (precedent: trip history; F7).
- **Measured and rejected:** a knowledge concept for these screens lowered the eval to 0.714 (< 0.74
  floor) and was removed.
- **Gates:** 1569/0/0; :app:run 16/16; assembleDebug + assembleDebugAndroidTest built (not run);
  :ui-analytics:lintDebug 0 errors / 4 pre-existing warnings; verify-setup PASS. No emulator.
