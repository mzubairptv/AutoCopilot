# ADR-165 — The lit car: a new look, a five-button rail and a new Home

> **Amended by ADR-166 (2027-01-01):** the car is drawn into a bitmap by the CPU; drawn directly it ended the AAOS emulator.

**Status:** accepted 2027-01-01 by the owner (approval of the UI redesign plan, which names this record). **Kind:** ADR.
It **amends** ADR-049 (type sizes change, the 16 sp floor stays), ADR-090 (rail, Home), ADR-102 (card borders, palette),
ADR-143 (the wording of the mode and data badges) and ADR-144 (Home). No module edge, library, permission, manifest entry,
wire field or tool-catalog entry changes. Two font files are added.

## Context

- The app's real window is smaller than our test pictures were: 984 x 433 dp on the 1408x792 image and 716 x 417 dp on the
  1024x768 one, after Android's own bars.
- In that window five of the ten rail items were hidden, and Home's first card was half a speed gauge.
- Outside bench test mode, Home opens only in a parked car, so its largest figure, the speed, was always 0.
- The wide layout started at 900 dp. No real window gives a page that much, so it was never used.

## Decision

- **D1. The lit car.** Home draws one generic car, side on, in code. Each part stands for one signal: outside temperature
  (sky), climate setpoint (cabin), coolant (engine), fuel or battery (tank), ignition (outline), range (road ahead).
  - A current reading lights its part, a stale one dims it and its number and says when it was read, and anything else
    leaves it dark with its name and status. A missing reading is never 0, and the tank fills only to a percentage the car
    reports.
  - Light means "the car is telling us this", not "this is on": an ignition reported "Off" still lights the outline.
  - The tank turns red, with the words "Low-fuel warning", only when the **vehicle** raises that warning. Low oil marks no
    part, because the engine's number is its coolant; the health panel names it.
  - Lamps, doors and windows are never drawn as on or open: the app cannot read them.
  - The light colour is neither a verdict nor a data status.
- **D2. "Cabin set to".** The signal Home called "Cabin temperature" is `HVAC_TEMPERATURE_SET`, the temperature the driver
  asked for. Home now says so.
- **D3. Five rail buttons.** Copilot, Home, Car (Live, Graphs, Diagnostics, Service), Trips, More (System, Drivers,
  Activity). The pages inside a button are 76 dp tabs in the place of the page title, and a button reopens its last page.
  The ten `ShellDestination` names and all `nav-*` tags stay; `nav-section-car` and `nav-section-more` are new.
- **D4. Home without scrolling.** The car with its six readings, then two panels: the health headline, which is the same
  `healthReport` Diagnostics shows, with its reason under it, and the trip. The week's distance and the activity follow
  below. Speed left Home. So did the two-minute lines; `sparkline` stays for the Live page's step.
- **D5. Look.** True black background, cards and panels without borders, and on Home only what can be pressed is raised.
  Page titles and the numbers on Home and on metric tiles use B612 (SIL OFL 1.1), a typeface made for Airbus cockpit
  displays. Gauges, graphs, other text and all Urdu keep the system fonts.
- **D6. Units in Urdu.** On Home and the metric tiles "22 °C" and "412 km" keep that order inside Urdu text (the owner's
  choice).
- **D7. Plain wording.** The mode and data badges are in sentence case ("Parked", "Simulated data"). Their meaning is the
  same. The bench-test warning keeps its capitals.
- **D8. The wide layout starts at 760 dp.**

What is locked while driving, or when the driving state is unknown, does not change. In those modes Home shows the glance
readings and the vehicle's own warnings only. No new button controls the car.

## Recorded, not fixed

- A car with both a fuel tank and a battery level shows the tank on Home. The battery is on Live.
- The signal is still called "Cabin temperature" on Live and Graphs. That wording belongs to the Car pages' step.
- Urdu trip distances still say "کلومیٹر", and the conversation still shows "C° 22". Those belong to the Trips and Copilot
  steps.
- The "Excellent" trip-score badge is green, as before this record, though green is otherwise kept for a verified success.
- The new Urdu strings have not been checked by a native reviewer.

## Evidence

- All modules on GitHub (run 53171010969): 2718 of 2721 tests passed, 0 failed, 3 skipped; demo 16/16; release, simulated and
  head-unit builds; no INTERNET permission in any of them; lint 0 errors.
- The conversation list's height, in host renders after the type change, stays above its floors: launch 258 dp, microphone
  blocked 150 dp, a question waiting 125 dp (floors 200, 127 and 99).
- Mutation check: lighting a reading the car does not offer, and showing a stale one as current, each fail a test.
- The guardian audit found no blocker. Its findings were fixed or are listed above.
- Pictures: `docs/evaluation/host-renders/2027-01-01-ui-step2-home/`, and `2027-01-01-ui-before/` for comparison.
- **Not yet seen on an emulator or a real display.** The bench-test header was changed and has not been rendered.
