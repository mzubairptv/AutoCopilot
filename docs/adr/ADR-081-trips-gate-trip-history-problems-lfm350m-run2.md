# ADR-081: Trips gates itself, localised trip-history problems with a backup, and a second LFM2.5-350M run

- **Status:** Accepted (2026-10-12, the user's direction to complete the open tasks and evaluate the
  model). ADR-recordable, not an ACR: no module edge, dependency, manifest, wire shape, tool, policy or
  authorization path moved; no production binding changed.
- **D1 — Trips gates itself (closes ADR-080's recorded item).** `TripsSurface` shows only a stated
  "Trip history is available while parked." unless the mode is PARKED (`liveShowsFullView`; UNKNOWN
  locks too). It no longer relies on the shell's rail lock alone, so the trip history, detail view,
  totals and trend chart are never composed for a moving driver wherever the surface is hosted.
- **D2 — Trip-history problems localised (closes ADR-080's other recorded item).** `TripHistoryProblem`
  (closed: UNREADABLE, UNSUPPORTED_VERSION, ENTRIES_SKIPPED, SAVE_FAILED). It is carried by
  `TripHistoryLoadResult.kind` and the new `VehicleRepository.getTripHistoryProblemKind()` (a default
  method, so existing implementations stay source-compatible). The health card shows only the
  localised sentence, or a generic one when the kind is unknown. The English string stays as
  diagnostic detail, including in the agent's analytics facts, which are unchanged. Exception messages
  no longer travel (class name only).
- **D3 — Trip-history backup.** `JsonTripHistoryStore` keeps an unreadable or partly unreadable file
  as `.unreadable-backup` before the first overwrite, the same convention as the service schedule and
  pins (ADR-079 D5 and ADR-080 D1). A lossy load no longer means the next saved trip destroys the
  history.
- **D4 — LFM2.5-350M second run (discharges ADR-077's "a second run is owed").** The same file,
  harness, preamble, grammar and set. Parsed 15/20 (run 1: 12), tool selection 5/12 (5), refusals 0/8
  (0), latency p50 2,822 ms. **Not deterministic:** 7/20 rows differ. The newly decoded rows choose
  `get_vehicle_capabilities`, which L5 rejects. **Verdict unchanged: NOT SELECTED;** `gemma-2-2b-it`
  stays bound. Report: `docs/evaluation/slm_eval_LFM2.5-350M_2026-10-12_iter2_grammar2_set3_run2.json`;
  scorecard addendum in `MODEL_SELECTION_SCORECARD.md`.
- **Not measured:** the user's `LFM2.5-350M-QAD-Q4_0.gguf` (not on disk; no downloads by policy).
- **Gates:** `./gradlew test --rerun-tasks --continue` 1596/0/0; `:app:run` 16/16; assembleDebug +
  assembleDebugAndroidTest built (not run); `:ui-analytics:lintDebug` 0 errors / 4 pre-existing
  warnings; verify-setup PASS.
