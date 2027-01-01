# ADR-090 — The UI rung: a Home overview, an icon rail, and colour that means what it says

> **Amended by ADR-165 (2027-01-01):** five rail buttons with tabs; the lit car on Home.

> **Amended by ADR-167 (2027-01-01):** each signal once on Live, one health report, one button per service item.

**Date:** 2026-10-17
**Status:** ACCEPTED — implemented, JVM + host-render tested; layout floors owed to the Firebase batch
**Depends on:** ADR-049 (palette meanings), ADR-075/076 (cockpit frame, data-status vocabulary), ADR-089 (Drivers/Activity)
**Note on the 2026-10-14 plan's non-goal** ("no UI redesign without a device measurement"): the user
asked for improved UI/UX on 2026-10-17. This rung changes no device-measured layout on the
Copilot surface (its rows, floors and controls keep their sizes) and states every layout change it
does make as owed to the device batch.

## Context

The user asked for "clean dashboards showing vehicle sensors data ... and activity" and improved
UI/UX. A review of the renders and the theme found the cockpit plain (text-only rail, flat headers,
no single at-a-glance screen) and, more importantly, **colours that did not mean what they said**.

## Decisions

- **D1 — FIXED: the verified colour was everywhere.** The shell scheme's `primary` was
  `ShellVerified`. Material paints every filled button, selected chip and focused field with
  `primary`, so Mic, Send, the selected rail item and five dashboard titles all wore the one colour
  ADR-049 reserves for "done and verified". `primary` is now a neutral light-steel
  `AuroColors.Accent` (`#DDE3EA`, dark text on it — high contrast in glare); the verification badge
  names `ShellVerified` explicitly; caveat stays `tertiary`, failure `error`. One scheme,
  `auroColorScheme()` in `:ui-analytics`, is used by the shell AND by the host-render tests, so a
  render now shows the colours a driver sees (before, renders used Material's default purple).
  A test pins that the accent equals no verdict and no data-status colour (mutation-checked).
- **D2 — FIXED: normal readings drawn like alarms.** The category palette drew POWERTRAIN in red
  (`#EF5350`, a shade from Error), so a normal 88 °C coolant reading or 50 km/h sat in a large red
  arc; ENERGY and ENVIRONMENT were verified-like greens and CHASSIS amber. Only warnings the vehicle
  raises are warnings here, so categories now use cool hues only; a test pins that no category hue
  is red, amber or green (mutation-checked).
- **D3 — section headers** are structure, not verdicts: an accent bar + on-surface title, marked
  as a heading for TalkBack (previously `primary`, i.e. verified-green in the shell).
- **D4 — Home.** A new `HOME` destination (`OverviewSurface`): the driver, the speed gauge beside
  up to four key signals (energy first), each with its data status; a vehicle-warnings headline
  that is SCOPED (closed `WarningHeadline`: no warning signals offered / reported N / nothing
  reported but some unknown / nothing reported — never "all clear"); the trip in progress or the
  latest one; the latest activity. Named links ("See all signals", "See diagnostics", …) lead to
  the surfaces. It computes nothing of its own. While the mode is restrictive it shows the glance
  set and the warnings only. COPILOT stays the launch destination (every device proof starts there).
- **D5 — the rail**: icon-over-label items (hand-drawn 24-unit stroke glyphs — no icon library,
  which would be an ACR), the selected item in the accent's container, labels kept as the accessible
  names, 76 dp touch floor kept, 8 dp gaps so nine items fit the measured 792 dp window (772 dp by
  `CockpitTokensTest`'s arithmetic), and the rail scrolls rather than clip on a shorter display.
- **D6 — Copilot**: the Mic and Send buttons gain their glyphs beside the existing words; sizes,
  accessible names and the measured 76 dp row are unchanged.

## Guardian pass (2026-10-17): CLEAR TO PROCEED — three clarifications fixed

- **The badge still painted two non-failures in the error colour** (pre-existing): a pending
  confirmation and a plain read fell into `else -> error`. The colour is now a closed `BadgeTone`
  mapped EXHAUSTIVELY from the outcome (a new arm is a compile error): verified only for a claiming
  MATCHED record; caveat for CLOSE_MATCH, executed-unconfirmed and waiting-for-confirmation; failure
  for denials, refusals and a non-claiming record; no verdict for a read. `VerificationBadgeToneTest`.
- **TRIP's accent sat 18° of hue from Verified** — the hue pin is now a minimum 30° DISTANCE from
  every verdict colour (not a fixed band); TRIP moved to a light sky blue.
- **The 132 dp rail would have cut "Diagnostics" to "Diagnost…"** — labels now wrap to two lines at
  the smaller label size (centred), the rail is 140 dp, and each item carries the Tab role for
  TalkBack (the old Button role was lost with `Surface(onClick)`).
- Noted, not changed: Mic/Send gain ~30 dp of WIDTH each (heights unchanged); Home reads its driving
  mode from the analytics state while the rail uses the shell's (any disagreement falls back to the
  restricted view).

## Tests

`OverviewModelTest` (3: hero only when speed exists, tiles discovered-only/priority/bounded, the
scoped headline), 6 Home cases in `CockpitSurfacesHostTest` (parked, reported warning, no warning
signals, stale warning ⇒ "some unknown", driving ⇒ glance + warnings only, links lead where they
say), and the colour pins in `CockpitPresentationTest` (accent vs verdict/status; category hues).

## Gates

- `./gradlew test --rerun-tasks --continue`: **1747 tests / 0 failures / 0 errors** — 1735 (ADR-089) + 12
  (`OverviewModelTest` 3, 6 Home host cases, `VerificationBadgeToneTest` 3; the colour pins are assertions
  inside an existing test)
- §28 demo **16/16**; `:aaos-shell:assembleDebug` + `assembleDebugAndroidTest` OK (device tests compiled, **not run**)
- `:ui-analytics:lintDebug` 0 errors, 4 warnings (all pre-existing)
- **Mutation checks:** accent set to the verified colour ⇒ the accent pin fails; POWERTRAIN set back to
  red ⇒ the hue pin fails; both restored
- Host renders: `docs/evaluation/host-renders/2026-10-17-ui/` (shell scheme; not an AAOS display)

## Owed to the device batch (Firebase) — not claimed here

- The 140 dp rail's two-line labels in EN and UR chrome (no host render includes the rail).

- The nine-item rail on the 792 dp window and in UR chrome (Nastaliq labels may need the scroll).
- Home's layout floors in both chrome languages; the 132 dp rail width with UR labels.
- `LayoutRegressionDeviceTest` re-measurement of the Copilot surface (its controls only gained
  glyphs; sizes unchanged by construction).

## Not changed

No module edge, dependency, manifest, wire type, tool or policy path. No new figure is computed.
