# UI audit of the AuroCopilot shell, 2026-12

> Roman Urdu: har page ke screenshots English aur Urdu mein, teen screen sizes par, khud dekhe gaye. 2 S1 (sab se
> zaroori), 9 S2 aur 12 S3 masle mile. Neeche har masle ka saboot (tasveer), kaunsa rule toota, aur fix ki tajweez hai.
> Is audit mein app ka production code nahi badla.

**Scope:** the 10 shell pages (`ShellDestination`: Copilot, Home, Live, Graphs, Diagnostics, Trips, Service, Activity,
Drivers, System), in English and Urdu (RTL), at the three windows CI's emulators show, parked and driving, with
populated, empty and failing data.

**Outcome:** 23 findings: **2 S1, 9 S2, 12 S3**. There is a proposed order of five fix rungs at the end. No production code
changed. Each fix is its own rung, with its own ADR, later.

## How the evidence was made

- **Host renders, 118 PNGs.** `aaos-shell/src/test/kotlin/com/aurocopilot/aaos/ShellAuditHostTest.kt` (test-only) renders
  the WHOLE `CockpitScreen` (rail, page header and page) under Robolectric and Roborazzi.
  - It uses `ChromeLanguageProvider` + `AuroCopilotTheme`, as the activity does.
  - Windows (mdpi, so 1 px = 1 dp):

    | Capture prefix | Window | What it stands for |
    |---|---|---|
    | `a1408_` | 984 × 554 dp | AAOS 1408×792 at density ~1.43, the measured window |
    | `a1024_` | 790 × 540 dp | AAOS 1024×768 |
    | `hu1024_` | 1024 × 528 dp | Android 13 head unit 1024×600 |
    | `tall_` | 984 × 2400 dp | each page's full length in one image |

  - Variants:
    - every page, EN and UR;
    - Copilot while DRIVING, and while UNKNOWN;
    - at 1408: every page EMPTY (no analytics, no profiles, no service log, vehicle not connected);
    - at 1408: FAILING Home, Diagnostics, Trips, Activity and Drivers (diagnostics not offered by the platform, trip history
      unreadable, activity-log custody unavailable).
  - Run: `./gradlew :aaos-shell:testDebugUnitTest --tests '*ShellAuditHostTest*'`. The PNGs go to
    `aaos-shell/build/outputs/roborazzi/audit/`, the measurements to `aaos-shell/build/outputs/ui-audit/`.
- **Measurements** (`measurements.tsv`, 310 rows). These are reported, never asserted, so the test never fails the build:
  - clickable nodes whose laid-out size is under 76 dp;
  - clickables with no text or description;
  - text that is ellipsized, cut by width or clipped by height;
  - text under 16 sp.
- **Static checks** (`static-checks.md`): string parity EN/UR, `.sp` literals under 16, colour literals outside the theme,
  the dp values in use, and WCAG contrast of every text/surface token pair.
- **Review:** every page was looked at by eye in both languages against the plan's criteria:
  - A: the production checklist in `.claude/skills/aaos-shell-screens/SKILL.md`;
  - B: automotive UX;
  - C: Urdu;
  - D: visual design.
- **Device tour on CI:** run 47188470037 (`suite=full`, `ScreenTourDeviceTest`, 3 displays) was dispatched for this audit.
  It is listed under "Device evidence" below.

**What the host renders are not:**
- not an AAOS display: no system bars, Robolectric's fonts, approximated windows;
- not real data: the fixtures are fakes (`AuditAnalyticsState`, in-memory profile, service and pin stores);
- not the System page's memory and language controls: `systemControls` is an Activity member, so it is empty here and
  the CI tour covers it;
- and the System page's agent-graph card is rendered with no context probe.

Where host and device disagree, the device wins.

## Findings

Severity:
- **S1:** broken or unsafe.
- **S2:** a usability or Urdu defect.
- **S3:** polish.

Rules:
- **A1–A8:** the production checklist.
- **B:** automotive UX.
- **C:** Urdu.
- **D:** visual design.

Evidence paths are under `renders/`.

### S1

| ID | Page | Variant | Rule | Evidence | What is wrong | Proposed fix | Constraint |
|---|---|---|---|---|---|---|---|
| F01 | Home, Live, Graphs, Diagnostics, Trips, Service, Activity, Drivers | any language, any size; EMPTY or FAILING | A7, D | `a1408_en_home_parked_empty.png`, `a1408_ur_drivers_parked_empty.png`, `a1408_en_activity_parked_failing.png`; on a device: `device/headunit1024x600_16-activity.png` | **Every page's fallback sentence is invisible.** Examples: "Vehicle data is not connected.", "Profiles…not available", "The activity log is off…". These are drawn black on the near-black background (~1.1:1). The `Text` calls at `CockpitScreen.kt:263, 284, 293, 304, 309, 389` set no colour, and nothing provides `LocalContentColor` (no `Surface`; Material 3's `MaterialTheme` does not set it), so it stays `Color.Black`. The installed app shows the same (device capture). | Give these texts `color = MaterialTheme.colorScheme.onSurfaceVariant`, or provide `LocalContentColor provides AuroColors.OnSurface` once at the `CockpitScreen` root. Add a host test that the fallback text's colour is not black. | none |
| F02 | Trips | trip history unreadable | A7 | `a1408_en_trips_parked_failing.png` | **A failure is shown as an absence.** When the trip file cannot be read (`TripHistoryProblem`), Trips says "Trips 0 · Completed and recorded" and "No trip recorded yet". The problem is only stated in the Diagnostics health card (`VehicleHealth.kt`). A driver whose trips exist but cannot be read is told none were recorded. | On Trips, and wherever the Home trip section reads the same state, show the localised problem sentence (it already exists for the health card) in place of the zero/empty wording. | none |

### S2

| ID | Page | Variant | Rule | Evidence | What is wrong | Proposed fix | Constraint |
|---|---|---|---|---|---|---|---|
| F03 | Home, Trips, Graphs | UR | C, A5 | `tall_ur_home_parked_full.png` | **Urdu chrome still formats dates and weekdays in the device's locale.** `ChromeLanguageProvider` gives a localised `LocalContext` but not `LocalConfiguration`, so every `LocalConfiguration.current.locales[0]` read gets the device locale. Those reads are `TripInsightsSurfaces.kt:182,452` and `CockpitSurfaces.kt:524`. `TripTrendsSurfaces.kt:155` uses the JVM default. The result is "Sat Sun Mon…" and "Dec 4, 2026, 12:30 AM" in Urdu mode on an English device. | Provide `LocalConfiguration` with the localised configuration in `ChromeLanguageProvider`, and format dates with that locale (`withLocale`). | none |
| F04 | Copilot, Home, Live, Graphs, Activity | UR | C | `a1408_ur_copilot_parked_full.png`, `tall_ur_home_parked_full.png`, `tall_ur_graphs_parked_full.png` | **Numbers with Latin units, negative numbers and timestamps reorder in RTL:**<br>• "22 °C" shows as "C° 22" (also in the "Confirmed by the car" pill);<br>• "412 km" as "km 412";<br>• "41 %" as "% 41";<br>• the graph axis "−15 s" as "15- سیکنڈ";<br>• "2026-12-04 00:49" as "00:49 2026-12-04".<br>The trip card avoids this with Urdu unit words ("12.4 کلومیٹر"), so the pages are also inconsistent with each other. | Wrap each value+unit and each timestamp in a first-strong/LTR isolate (U+2066…U+2069, or `BidiFormatter.unicodeWrap`) where it is formatted. Or use Urdu unit words everywhere, as the trip card does. Pick one. | the owner chooses between Latin units in an LTR island and Urdu unit words |
| F05 | Home, Live | UR | C | `tall_ur_home_parked_full.png`, `a1024_ur_home_parked_full.png` | **The arc gauge contradicts itself in Urdu.** The min/max labels sit in a `Row` and mirror (`GaugeComponents.kt:190`): "240" moves to the left. The arc is drawn on a `Canvas` and does not mirror: the fill still starts at the left. The fill therefore starts at the "240" end. | Keep the instrument left-to-right: provide `LocalLayoutDirection provides Ltr` around the label row, as a physical gauge does not mirror. The bar gauge (`:268`) mirrors both parts and is consistent. | none |
| F06 | rail | 1408×792 and 1024×600 | B, A3 | `a1408_en_home_parked_full.png`, `hu1024_en_copilot_parked_full.png`; on a device: `device/aaos1024x768_10-home.png` | **3 of 10 pages are below the fold with no cue.** The rail scrolls (76 dp floor, 554 dp window), but nothing shows that Activity, Drivers and System are below. On the main AAOS display, System, where the language and memory controls live, cannot be seen. | A fade and chevron at the rail's bottom edge while it can scroll. Or group the rarely used pages (Activity, Drivers, System) under one "More" item. | grouping is a product decision |
| F07 | Home | 1024×768 (790 dp) | A3, C | `a1024_en_home_parked_full.png`, `a1024_ur_home_parked_full.png` | **Tile labels and trip figures are cut with an ellipsis:**<br>• "Coolant tem…" and "ایندھن کی س…";<br>• "Average speed" and "38 کلومیٹر فی گھنٹہ" (`measurements.tsv`, `text_truncated`).<br>Urdu cuts sooner than English. | Let tile labels wrap to two lines. Or below ~800 dp, stack the tiles under the gauge in one column. | none |
| F08 | Copilot | UR, 1408×792, parked | B, C | `a1408_ur_copilot_parked_full.png` | **The text field is the smallest control in a six-control row.** It is ~160 dp wide in Urdu (166 dp in English), among Mic, Send, language, Memory and Analytics. The Urdu placeholder "گاڑی سے پوچھیں…" wraps to two lines and the field grows taller than the row. The 1024×600 head unit (wider content) and the 790 dp compact row are fine. | Give the field the remaining width with a minimum (~260 dp). Move Memory and Analytics into the overflow menu below that, as the compact row already does. | the pinned texts are untouched |
| F09 | Home vs Diagnostics | any | B | `tall_en_home_parked_full.png`, `tall_en_diagnostics_parked_full.png` | **Two pages give different answers to "is anything wrong?"** Home's "Vehicle warnings" says "Nothing reported by the vehicle." under a warning-triangle icon. Diagnostics, for the same data, says "Needs attention" with one stored and one pending code. | Home's section should count stored and pending codes too, or scope its sentence ("No warning lights reported") and add the code count. Use a neutral icon for the all-clear. | wording is the owner's |
| F10 | Diagnostics | any | B | `tall_en_diagnostics_parked_full.png` | **Two different signal counts on one page.** The health report says "Signals — current: 8"; the Vehicle health card says "10 signals fresh". The 8 apparently excludes the 2 warning signals, but the driver is not told. The two cards also cover the same ground. | One count, or label the difference. Fold the Vehicle health card into the health report. | none |
| F11 | Home, Live, Graphs, Trips | any | A4 | `measurements.tsv` (`text_under_16sp`, 228 rows), `static-checks.md` §2 | **Text under the 16 sp floor.** `labelSmall` is not in the shell type scale (`Type.kt`), so Material's 11 sp default is used for gauge ends, min/max captions, "Last 1 min", the score components' details and "Based on 60% of the score's inputs". Seven canvas styles are fixed at 11–13 sp (chart axes and values). | Add `labelSmall` (≥ 14 sp) to the type scale. Raise the canvas text to the same floor. | the owner decides whether chart tick labels get an exception to the 16 sp rule |

### S3

| ID | Page | Variant | Rule | Evidence | What is wrong | Proposed fix | Constraint |
|---|---|---|---|---|---|---|---|
| F12 | Home, Trips, Activity, Service | any | B | `tall_en_home_parked_full.png`, `tall_en_service_parked_full.png` | **Three date formats:**<br>• trips "Dec 4, 2026, 12:30 AM";<br>• activity "2026-12-04 00:49" (`ProfileSurfaces.kt:119`, fixed pattern);<br>• service "2026-08-04". | One formatter in the chrome locale. Do it with F03. | none |
| F13 | Live, Service | any | D | `tall_en_live_parked_full.png`, `tall_en_service_parked_full.png` | "62400 km" has no digit grouping. | Locale-aware grouping. | none |
| F14 | Activity, Drivers, System vs Graphs, Trips | any | B, A4 | `tall_en_activity_parked_full.png`, `tall_en_system_parked_full.png`, `a1408_en_graphs_parked_full.png` | **Two chip styles.** The selection chips (activity filter, driver language, retention days) are square-cornered boxes; the segmented controls on Graphs and Trip trends are pills. Several of the boxes are under 76 dp wide (62–73 dp: "Sam", "سب", "اردو", "7 دن", "30 s"), and the text fields are 73 dp tall. | One chip component with `MinTouchTarget` minimum width; text fields at 76 dp. | none |
| F15 | Service, Drivers | any | B | `tall_en_service_parked_full.png`, `tall_en_drivers_parked_full.png` | **Repeated primary buttons, with destructive buttons beside them.** Service has three filled "Mark done today" buttons, each with "Remove" directly under it at the same size. Drivers offers "Delete profile" on the active driver. Whether these confirm before acting was not checked in this audit. | One action set per item: an overflow menu holding Remove and Delete, with a confirmation step. Check first what they do today. | none |
| F16 | Live | any | B | `tall_en_live_parked_full.png` | The same figure appears up to four times on one page. Coolant temperature, for example, is in Pinned, Gauges, All signals and Live charts. | Leave out of "All signals" what is already shown above, or collapse it. | product decision |
| F17 | Service | any | B, D | `tall_en_service_parked_full.png` | "Overdue" is red (Error), but "Due soon" is plain text and uses no Caveat colour. | Caveat colour for "Due soon". | ADR-049 meaning rule |
| F18 | Activity, Drivers, Diagnostics | any | B | `tall_en_activity_parked_full.png`, `tall_en_drivers_parked_full.png`, `tall_en_diagnostics_parked_full.png` | Section headings repeat the page title: Activity › Activity, Drivers › Drivers, Vehicle health › Vehicle health. | Drop a heading when it repeats the title. | none |
| F19 | System | any | B, A8 | `tall_en_system_parked_full.png` | **The agent-graph card reads as a developer console:** "A bounded, LangGraph-style state graph… Bounds: at most 12 steps · 2 context expansions · 0 tool calls". In the status card, "PARKED" stands alone with no label. | Move the card behind bench/debug mode, or rewrite it for a driver. Label the mode line. | product decision |
| F20 | System, empty states | EMPTY | B | `a1408_en_system_parked_empty.png` | **Unavailable states say what, not what to do:** "Language model: model file not installed", "Knowledge: not loaded", and "Vehicle data is not connected." (once F01 makes it visible). | Add one next-step line each (what the driver or installer can do), in both languages. | none |
| F21 | Drivers | parked | B | `tall_en_drivers_parked_full.png` | "Driving now" under the active profile while the car is parked reads as a motion state. | "Active driver". | none |
| F22 | Home, Trips vs Graphs | UR | C | `tall_ur_home_parked_full.png`, `tall_ur_graphs_parked_full.png` | **Charts mirror inconsistently.** The Graphs time axis mirrors ("now" on the left). The Distance-per-day bars and the Trip trends line do not (oldest on the left). | Pick one rule for time axes in Urdu and apply it everywhere. | product decision |
| F23 | Home | 1408×792, 984 dp tall window | D | `tall_en_home_parked_full.png` | The speed card leaves an empty block under it beside the four tiles, so the "At a glance" row looks unbalanced. | Stretch the speed card to the tile column's height, or put two tiles under it. | none |

## What passed

- **Strings:** 215/215 (shell) and 520/520 (analytics) in both `values/` and `values-ur/`. The Urdu strings that are the same
  as the English ones are the brand, the two language names, pure format strings, and the Urdu example suggestion, all
  intentional.
- **Colours:** no colour literals outside the theme files. The text/surface token pairs in use are ≥ 4.5:1. Close to the
  line: `Outline` and `Error` on raised surfaces, 4.4–4.5. `Neutral` (4.4 and below) is used only as a chart segment
  colour.
- **Controls:** every clickable has a text or a description (`control_without_label`: 0). Every rail item and button
  meets 76 dp. Only the chips and text fields in F14 fall short.
- **Urdu:** the rail moves to the right, headers and cards mirror, Urdu shaping is correct, and the Nastaliq line heights
  hold (`text_clipped_height`: 0).
- **Driving lock:**
  - DRIVING and UNKNOWN hide the rail and reduce the input row to Mic, language and Analytics;
  - the pinned "DRIVING — text input locked, use the mic" pill is shown;
  - UNKNOWN has its own Urdu pill;
  - the verified-result pill keeps its wording.
- **Fail-closed wording:** stated failures read correctly where they are handled. One example is Diagnostics in Urdu with
  diagnostics not offered ("…اس گاڑی کے انٹرفیس سے دستیاب نہیں").

**Measurement note:** the 20 `text_cut_width` rows are all Urdu signal chips on Graphs. They are a false positive of
right-to-left line metrics. By eye the chips are whole; the fifth chip is cut by the scrolling row's edge, which is the
row's intended scroll cue.

## Device evidence

CI run 47188470037 (`suite=full` on `sprint27-device-proof-closure` at `c7ee13b`) was dispatched for this audit. The
tour's captures per display are kept 14 days as artifacts (`device-full-1408x792`, `device-responsive-1024x768`,
`device-headunit-obd-android13-1024x600`).

When this report was written:
- the 1024×768 job and the 1024×600 head-unit job had passed (every device test class exit 0, `ScreenTourDeviceTest`
  included);
- the 1408×792 job was still running.

The cited device captures are under `renders/device/`. They agree with the host renders:

- **F01 on a real device:** `headunit1024x600_16-activity.png`. The Activity page's "Driver profiles and activity are not
  available in this session." is black on the dark background in the installed app. This is not a host artifact.
- **F06 is worse on the AAOS 1024×768 display:** `aaos1024x768_10-home.png`. Only Copilot, Home, Live, Graphs and
  Diagnostics fit above the car's bottom bar, so 5 of 10 rail pages are hidden with no cue.
- **F20:** `aaos1024x768_18-system.png`. "Language model: demo phrases only (no on-device model in this build)" and
  "Knowledge: not loaded" give no next step.
- **The head unit matches the host's `hu1024_` window:** `headunit1024x600_20-copilot-urdu-chrome.png`. The Urdu
  placeholder fits on one line there, so F08 is specific to the 1408×792 window.

The 1408×792 tour is to be compared when its job finishes. Its job result does not change any finding above.

## Proposed fix rungs

Each rung follows `aaos-feature-rung`: host tests and renders, a guardian audit, an ADR and a commit.

1. **Readable fallbacks and stated failures:** F01, F02, F20. This is the smallest rung and closes both S1s.
2. **Urdu formatting:** F03, F04, F05, F12, F13, and F22 once its rule is chosen. Locale through `LocalConfiguration`,
   bidi isolation of values and dates, the gauge kept LTR.
3. **Small windows:** F06, F07, F08, F14. The rail scroll cue, wrapping tile labels, the input row's widths, one chip
   component.
4. **One answer per question:** F09, F10, F16, F17, F18, F21, F23. Consistency and wording.
5. **Type-scale floor:** F11, after the decision on chart tick labels.

**Owner decisions needed:**
- F04: Latin units in an LTR island, or Urdu unit words.
- F06: a scroll cue only, or grouping into "More".
- F11: whether chart tick labels are exempt from 16 sp.
- F16: what "All signals" leaves out.
- F19: whether the agent-graph card stays on System.
- F22: whether time axes mirror in Urdu.

**Fix rules for every rung:**
- The pinned device-test texts never change: "no command yet", "PARKED", "DRIVING — text input locked, use the mic",
  "Confirm: ".
- `CLOSE_MATCH` keeps the caveat wording.
- What is restricted while driving is the owner's decision (`docs/adr/PORT_SCREEN_RUNG_PLAN.md`).
