# UI audit, first fixes, 2026-12-29

Drawn on the development computer by `ShellAuditHostTest` with made-up data. They are not photographs of a car display: no system bars, an
approximate window size, and the test tool's fonts. Findings: `docs/evaluation/ui-audit-2026-12/README.md`.

- `a1408_en_home_parked_empty.png`: the fallback sentence is readable (F01) and says where to look (F20).
- `a1408_en_trips_parked_failing.png`: unreadable trips are stated, not counted as zero (F02).
- `tall_ur_home_parked_full.png`: Urdu dates and day names (F03); the gauge runs from 0 on the left (F05).
