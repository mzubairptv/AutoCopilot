# ADR-103 — A compact Copilot input row for narrow car displays: the 1024x768 floors met

> **Amended by ADR-166 (2027-01-01):** `CopilotInputRow` replaces `AdaptiveInputRow`.

**Status:** accepted 2026-10-26 (the user: "fix it", after the limitation was reported; standing
delegation of decisions and ACRs, 2026-10-26)
**Kind:** ADR-recordable — no ACR. No frozen boundary, wire shape, module edge, dependency, tool or
policy path moves. Closes the open product item ADR-101 D4 / TEST_PLAN §7 recorded.

## Context

On the 1024x768 Automotive profile (density ~1.43: a ~715 dp window, a ~528 dp Copilot row) the
FULL input row — Mic and Send with their words plus the language, Memory and Analytics toggles —
needs 623 dp of buttons and gaps before the field. `AdaptiveInputRow` (ADR-101 D5) therefore wrapped
the toggles onto a second, 88 dp line, and the conversation list fell under every
`LayoutRegressionDeviceTest` floor: 130.7 / 23.1 / 86.6 dp against 200 / 127 / 99 (run 39942303520).

## Decision

- **D1 — Two modes, chosen by width.** `inputRowMode(rowWidth)`: FULL at or above
  `FULL_INPUT_ROW_MIN_WIDTH` = 783 dp (the measured 623 dp + the 160 dp field minimum), COMPACT
  below. The 1408x792 panel's ~796 dp row stays FULL — exactly the layout its floors were measured
  on; nothing about that display changes.
- **D2 — COMPACT.** Mic and Send become 76 dp icon buttons with the SAME spoken names; the three
  toggles fold into ONE 76 dp "More" button (three-dot glyph, spoken "More controls: language,
  memory and analytics") whose menu items keep each toggle's words, spoken name and a 76 dp target,
  offered under the same conditions as inline (Memory only where the driving lock allows; Analytics
  only when a dashboard exists). The row is 76 + field + 76 + 76 + 3 x 12 dp — one line at 528 dp,
  the field ~280 dp. `AdaptiveInputRow` still plans the row, so a display narrower still wraps
  rather than squeezes.
- **D3 — Padding.** The compact panel is also ~16 dp shorter (768 vs 792 px at the same density), so
  the COMPACT surface pads 16 dp instead of 24 and the row's top gap is 8 dp instead of 12.
- **D4 — The floors are now guarded on both displays.** `LayoutRegressionDeviceTest` joins the
  responsive 1024x768 job; `InputRowLayoutDeviceTest` asserts whichever mode the display chose (in
  COMPACT: Mic, Send and More one line high, inside the window, on one line; the menu's three items
  at the 76 dp target).

## Validation

- `suite=smoke` on the 1024x768 profile, run 40369221451: `LayoutRegressionDeviceTest`,
  `InputRowLayoutDeviceTest`, `ScreenTourDeviceTest` all pass. Measured list heights **238.3 / 130.7
  / 106.2 dp** against 200 / 127 / 99; mode COMPACT; field 279.5 dp; menu items at target. The
  screenshots show the one-line row in English and mirrored under Urdu chrome.
- JVM: `AdaptiveInputRowTest` pins the threshold (= 623 + 160), FULL at 796 dp, COMPACT at 528 dp,
  the edges, both paddings, and the COMPACT plan (one line, field 264 dp at 528; mic + More only while
  locked). `:aaos-shell` and the string guards green.
- **Full test plan, run 40372024031 on `8c86d09`: ALL GATES PASSED** - JVM 1930/1933 (the 3 not run are the opt-in README renderers), 85/85 device tests on four emulator configurations (the 1408x792 job proves FULL is unchanged; the 1024x768 job now asserts the floors), AI quality gate PASS. Report: `docs/qa/QA_REPORT_2026-10-27.pdf`.

## Not claimed

- Floors are measured in English chrome only (as on 1408x792).
- Device tests that address the toggles by their spoken names (Accessibility, AnalyticsDashboard,
  DrivingModeSurface) run on the 1408x792 job, where the toggles are inline; on a COMPACT display a
  caller opens More first.
