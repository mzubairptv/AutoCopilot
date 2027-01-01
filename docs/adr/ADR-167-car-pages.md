# ADR-167 — The Car pages: one place per signal, one report, one button

**Status:** accepted 2027-01-01 by the owner (approval of the UI redesign plan, which names this record). **Kind:** ADR.
It **amends** ADR-090 (Live, Diagnostics and Service layouts) and ADR-102 (Graphs: the chart's direction and its controls).
No module edge, library, permission, manifest entry, wire field or tool-catalog entry changes.

## Context

- On Live, one signal could stand in four places: pinned, as a dial, as a tile and as a chart (UI audit F16).
- Diagnostics had two health cards that counted differently (F10).
- On Graphs the first chart started below the controls and chips, and in Urdu time ran right to left (F22). Axis labels
  were 11 and 12 sp, under the app's own 16 sp floor.
- On Service, "Remove" stood next to "Mark done today" and deleted at once (F15). "Due soon" looked like "OK" (F17).

## Decision

- **D1. Live: each signal once.** Pinned first, else a dial, else a tile under "Other signals". Dials are in one row of up
  to four and open the signal's detail, as tiles do. Number tiles carry their last two minutes as a line. The "Live charts"
  section is gone: Graphs and the detail view have the charts. What may be shown while driving is unchanged.
- **D2. "Set temperature".** The metric label "Cabin temperature" named a setpoint. It now says what it is, as Home does.
- **D3. Graphs.** From 760 dp the signals stand in a list beside the charts. Below that they stay in one row that scrolls
  sideways, and so do the controls. Time runs left to right in every language; the words follow the language. Axis and
  value labels are 16 sp, and the left margin is as wide as the widest label.
- **D4. Diagnostics: one report.** The report names the stale signals and those with no value next to their counts, from the
  same rule that counts them, and it states a trip-file problem. Why a signal has no value
  is in its detail view. The second health card left this page. The report stands beside the car's own warnings where the
  page is wide enough.
- **D5. Service: one button.** "Mark done today" is the only button on an item. "Remove" is behind a "more" button and asks
  first; it is offered only while parked. "Due soon" is amber and "Overdue" is red, both in words too. Dates follow the
  chrome language.
- **D6. Room.** Body text on these pages is 20 sp: at 24 sp it was larger than the headings over it. The space around a page
  went from 24 dp to 8 dp at the top and 12 dp at the bottom, because the window is only 417 dp high on one display.

## Recorded, not fixed

- With a pinned signal, the dials on Live start inside the first screen but end below it.
- Seven new Urdu strings have not been checked by a native reviewer.

## Evidence

- Screen suite on GitHub (run 53180763697): 488 of 491 passed, 0 failed, 3 skipped. All modules (run 53180769891): 2745 of
  2748, 0 failed, 3 skipped. Both trees also held ADR-166 and a rule change that is recorded separately.
- **Emulator, 1024x768** (run 53180708872): 35 of 35 device tests passed, and Live, Graphs, Diagnostics and Service were
  looked at. The stock image offers 4 signals, so dials were seen only in host renders.
- Broken on purpose (run 53183858579): letting a pinned signal also be a dial, and leaving waiting signals out of the named
  gaps, each failed its test.
- The guardian's audit found no blocker. Its notes on these pages (the headline above an unreadable trip file, a dial's
  "beyond the gauge scale" not being spoken, the untested "Remove") are fixed in the next step, ADR-168.
- Renders: `docs/evaluation/host-renders/2027-01-01-ui-step4-car/`. Nothing here has run on a real head unit.
