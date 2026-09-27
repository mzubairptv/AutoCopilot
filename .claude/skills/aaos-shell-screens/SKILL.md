---
name: aaos-shell-screens
description: Deep reference for porting the four sibling apps' screens into the AAOS AI platform's `:aaos-shell` — aaos-monitor's Compose dashboard structure and driving-mode lock, AndroidAutomotive's EV/speed/diagnostics screens and their View-era plumbing, car-api-hello-world's property rows, CarToolForge's no-UI service surface, the current shell's surface inventory and test tags, the Views→Compose conversion table, the production checklist (bilingual resources, LabelSpec, a11y, RTL, layout floors), and the JVM + device test recipes. Use when building or reworking any shell surface, when judging a reference app's UI for reuse, or when writing the proofs for a screen rung. Complements the aaos-shell-screens agent (which decides what to build); this skill carries the how.
---

# aaos-shell-screens — the four apps' surfaces, in depth

The screens half of the sibling-app port set. The `aaos-shell-screens` agent decides *what to
build and where it lands*; this skill carries *how the source screens work, how to convert them,
and how to prove the result on this platform*.

Source root for everything below: `../other apps/` (this host's sibling directory — outside the
repo, read-only, not under version control here).

## The source screens, one by one

### aaos-monitor — the Compose dashboard (`../other apps/aaos-monitor`)

The only real Compose UI of the four, and the only complete AAOS app.

```text
src/com/autobox/monitor/ui/MonitorScreen.kt       640 lines, the whole dashboard
src/com/autobox/monitor/ui/MonitorTheme.kt        125 lines, M3 roles from XML + warning role
src/com/autobox/monitor/ui/MonitorViewModel.kt    combine() → StateFlow → recomposition
src/com/autobox/monitor/model/MonitorModels.kt    Gear, UxMode, DoorPosition, MonitorTab
res/values/strings.xml                            English literals, single locale
res/values/dimens.xml                             every size is a dimension resource
```

Structure of `MonitorScreen.kt`, in the order it renders:

| Line | What | Note for the port |
|---|---|---|
| 74 | `MonitorDashboardApp` | The surface root. |
| 78–106 | Driving lock: `displayTab = if (isDriving) MONITOR…CAR else selectedTab`, tab bar rendered only `if (!isDriving)` | The discipline worth taking; the state must come from our driving-state port. |
| 113 | `HeaderBar` | Title + DRIVING/PARKING badge with a warning color. |
| 154 | `BottomTabs` | CAR / INFO, 76dp-scale targets. |
| 199 | `CarTabContent` | Domain cards below. |
| 248 | `ClimateColumn` | Driver/passenger setpoints + fan, +/- `CircleButton` (289). |
| 304 | `DoorsPanel` | Bitmask-driven; `CarSchema` (344) + `DoorSchemaRect` (373) draw open/closed. |
| 386 | `TyresCard` / `TyreCell` (400) | FL/FR/RL/RR, bar units. |
| 420 | `EngineCard` / `TempBar` (429) | Oil + coolant bars. |
| 454 | `DriveStatsCard` / `DriveStatRow` (478) | Speed / gear / RPM / fuel. |
| 492 | `ThemeSwitcher` | A parked-only control (hidden while driving). |
| 534 | `InfoTabContent` | Distance / consumption / performance cards (589 `InfoCard`, 620 `SectionColumn`, 632 `CardSurface`). |

`MonitorTheme.kt`: every M3 role is a `colorResource` (so an RRO can retheme without a rebuild),
the amber **warning** role has no M3 equivalent and rides a `staticCompositionLocalOf`, and
`bodyMedium`/`titleMedium`/`labelMedium` are forced to monospace. Our theme landed in P2 (dark-only
M3, 16sp floor); these are the extension notes, not a pending rewrite.

What to take: the lock, the badge, the one-domain-per-card vocabulary, the resource discipline
(sizes as dimens; roles over literals). What to leave: the three-column density, the permanent tab
bar, the English-only strings, and any inference of driving state from gear/speed.

### AndroidAutomotive — the View/fragment app (`../other apps/AndroidAutomotive`)

App in `mobile/` (the `automotive/` module is an empty shell).

```text
mobile/src/main/java/com/example/polestarinfo/activities/MainActivity.kt        bottom-nav host
mobile/src/main/java/com/example/polestarinfo/fragments/CarInfoTabFragment.kt   build/model/year
mobile/src/main/java/com/example/polestarinfo/fragments/SpeedFragment.kt        speed + gear
mobile/src/main/java/com/example/polestarinfo/fragments/FuelFragment.kt         EV reads, 231 lines
mobile/src/main/java/com/example/polestarinfo/fragments/CarSensorsTabFragment.kt sensors list
mobile/src/main/res/layout/activity_main.xml                                    BottomNavigationView
mobile/src/main/res/layout/fragment_*.xml                                       ConstraintLayout files
```

- `activity_main.xml`: `FragmentContainerView` + `BottomNavigationView` (menu item per tab).
- `CarSensorsTabFragment`: `SensorManager.getSensorList(TYPE_ALL)` → `RecyclerView` + a detail
  dialog. The one genuinely useful *diagnostics* surface in the set.
- `FuelFragment`: registers `CarPropertyManager` callbacks for battery level, capacity, range,
  odometer, charge rate; `calculateBatteryPercentage(value) = (value * 100) / Constant.MAX_WH` —
  a hardcoded capacity; `isCharging(...)` swaps the odometer readout for the charge rate while
  charging (the state-dependent substitution idea).
- `SpeedFragment`: speed + gear reads (its gear decode table is the telemetry port's business).

What to take: the EV field set and the substitution rule (as display rules over telemetry state);
the sensor enumeration as diagnostics. What to leave: every XML layout, the fragment/adapter
plumbing, the hardcoded capacity, the benchmark screens, the Polestar-asset assumptions.

### car-api-hello-world — the property scratchpad (`../other apps/car-api-hello-world`)

`activity_main.xml` is a `ScrollView` of seven `VehiclePropertyView` rows (gear, speed, battery,
fuel door, three vendor counters); `vehicle_property_view.xml` is ID/name/value `TextView`s plus a
"Set Value" button; `VehiclePropertyView.java` opens an `AlertDialog` with a free-text `EditText`
and returns the raw string to a callback.

What to take: nothing driver-facing. The **read-only row shape** (id → name → value) is the only
reusable piece, and only for an engineering/diagnostics panel that reads through our own adapter
and state. The set path must never cross into this repo.

### CarToolForge — no screen (`../other apps/CarToolForge`)

Its manifest declares a service (`CarPropertyFunctionsService`, `BIND_APP_FUNCTION_SERVICE`) and
no activity; `res/` holds only launcher/themes/metadata. There is no UI to port, and its
`app_metadata.xml` surface is the property-bridge pair's business. State that instead of inventing
a screen from it.

## Conversion table (their treatment → ours)

| Source treatment | Convert to | Never |
|---|---|---|
| Compose `Card` per domain (aaos-monitor) | The same shape in our M3 theme, labels through `LabelSpec` | English literals, fixed sizes |
| `ConstraintLayout` fragment screens | Compose `Column`/`Row` panels, `LazyColumn` if truly a list | Copying XML |
| `BottomNavigationView` tabs | A panel on the shell's surface, or a deliberate separate screen | A permanent tab bar the driver scrolls while moving |
| `RecyclerView` + adapter | `LazyColumn` with `items` | Adapter classes |
| `AlertDialog` + free-text setter | NOT PORTED — writes only through the frozen catalog + chain | Any raw-input setter |
| Compose `MonitorTheme` color roles from XML | Extend our theme the same way if OEM theming is wanted (ACR) | Forking a second theme |
| Bitmask → door/window/seat labels | The ONE shared decoder from the feature ports | A local UI-side decoder |
| `SensorManager` list + dialog | A read-only diagnostics panel | A driver-facing scrolling list |
| EV battery/charging reads | Telemetry state (feature port) rendered as a card | Direct CarService reads in the shell |

## Our shell as it is today (the target surface)

```text
aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotScreen.kt   962 lines, the surface
aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotActivity.kt  state + wiring (1016)
aaos-shell/src/main/kotlin/com/aurocopilot/aaos/LabelSpec.kt            (id, args) label shape
aaos-shell/src/main/kotlin/com/aurocopilot/aaos/ui/theme/Type.kt        16sp floor type scale
aaos-shell/src/main/res/values/ + values-ur/                            both locales, key-complete
aaos-shell/src/androidTest/kotlin/com/aurocopilot/aaos/                  the device proofs
```

`AuroCopilotScreen.kt` inventory (line numbers as of the P3 tree):

- 98 `AuroCopilotScreen` — the single surface: verification badge → language indicator → memory
  error surface → turn-progress surface → §13.2 confirmation controls → conversation `LazyColumn`
  → mic permission card → input row (send + push-to-talk + memory-card control).
- Test tags (lines ~66–90): `CONVERSATION_LIST_TEST_TAG`, `TURN_REPLY_TEST_TAG`,
  `TURN_UTTERANCE_TEST_TAG`. A new panel that needs a device assertion gets its own tag.
- 384 `TurnReply`, 421 `MemoryControlSection`, 504 `MemoryErrorSurface`, 552
  `ConfirmationControls`, 779 `TurnProgressSurface`, 903 `VerificationBadge`, 942 `FirstRunCard`.
- Label helpers (605–902): `scopeLabel`, `memoryToggleA11yLabel`, `scopeA11yLabel`,
  `verificationStateDescription`, `languageIndicatorLabel`, `pushToTalkStatusLabel`,
  `confirmationPromptLabel`, `memoryErrorLabel`, `turnPhaseLabel`, `turnPhaseStateDescription`,
  `turnFailureLabel`, `verificationBadgeLabel`. Every one returns a `LabelSpec`.
- `replyTextStyle` (752) is where per-register direction is applied; `submitEnabledFor` (765) gates
  the input while a turn is in flight.

State comes from `:ui` (`UiState`, `UiStateMapper`): conversation, last outcome, memory scopes and
counts, confirmation prompt, memory errors, turn phase/failure. There is **no vehicle window,
speed, EV or driving-mode state in the shell yet** — those arrive with the feature ports and their
contract changes. A screen that needs one is blocked on that rung; the honest move is to record
the gap, not to fake a card.

## The production checklist (every screen rung)

1. **Strings**: every driver-facing string in `values/` AND `values-ur/`; labels `LabelSpec(id,
   args)`; no sink renders a literal (the P2 guard enforces it).
2. **A11y**: `contentDescription` where an icon/badge carries meaning; `stateDescription` for
   state-bearing controls. Keep ADR-017: the `CLOSE_MATCH` resource must be the caveat wording,
   never the `MATCHED` resource.
3. **Layout floors**: `LayoutRegressionDeviceTest` — per-state floors
   (`MIN_LIST_HEIGHT_DP` 200dp launch measured 235.46dp; `MIN_LIST_HEIGHT_HEAVY_DP` 127dp
   measured 127.86dp; `MIN_LIST_HEIGHT_CONFIRMATION_DP` 99dp measured 99.21dp; expanded memory
   card 27.95dp measured, not asserted), asserted with `FLOOR_MARGIN_DP`. New fixed chrome in
   those states = re-measure on device and update the numbers; a `height > 0` assertion is not a
   guard (P3 measured 40dp under it).
4. **Touch/type**: ~76dp targets, nothing below 16sp, dark-only M3.
5. **Direction**: chrome from `ChromeLanguage`, turn text from the reply's register
   (`TextDirectionTest` pins both).
6. **No second control path**: a screen renders prompts; the Yes/No controls submit the same
   words through `processConfirmation`. No screen-local approvals, no direct adapter writes.
7. **Fail-closed on missing state**: an absent signal renders as absent or the panel is not shown
   — never a zero, a stale value, or a permissive default (unknown driving state is the most
   restrictive).
8. **First-run discipline**: the first-run card names only the eight frozen catalog tools, with
   lighting/windows/doors omitted even as "coming soon" (P3). A new screen must not promise what
   the catalog cannot honour.

## Testing strategy

- **JVM** (fast, every change): label identity tests (`ConfirmationAndLanguageLabelTest`,
  `MicPermissionLabelTest`, `TurnPhaseLabelTest`, `VerificationBadgeLabelTest`,
  `VerificationStateDescriptionTest`), direction (`TextDirectionTest`), mapping
  (`UiStateMapperTest`). Assert `(id, args)` and mapping, never prose. New pure label/mapping
  functions get their tests here.
- **Device** (measured, when the host's memory allows): `FakeVhalHarness` drives vehicle state;
  `AccessibilityDeviceTest` for the a11y metadata; `TextDirection`'s device siblings for RTL
  layout direction; `LayoutRegressionDeviceTest` for heights. Drive the entry the control calls
  (P1/P3 discipline: "no test presses a button" — the test calls the same `internal` function).
- **Evidence**: device proofs log a `DEVICE_PROOF|…` line with the measured number (see the layout
  guard), and the ADR states whether the run happened. Instrumented results never enter the JVM
  count.
- A test-only grant/helper that hides an unreachable production path is the P1 lesson: prefer
  asserting the DECISION and the counted action over auto-granting.

## Device-proof recipe (as proven on this machine)

```bash
./gradlew :aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest
# emulator: API-35 automotive image, booted once; `adb emu kill` when finished (RAM is tight)
./gradlew :aaos-shell:connectedDebugAndroidTest
```

The harness grants mic permissions per test; layout proofs run against the 1408×792 mdpi default
and assert measured dp, not "something rendered". If the emulator cannot run on the host, the ADR
records the deferral rather than claiming the proof.

## Escalation / ACR list for screens

- A new **action** on a surface (any write) — frozen catalog / ACR first.
- A needed **state field** — contract spec first; the feature rung owns it.
- **Driving-mode gating** of what may be shown — policy on a frozen boundary; guardian + ACR.
- **RRO theming, platform signing, privileged packaging, manifest permissions** — packaging
  decisions, ACR-level.
- A surface that would **bypass verification wording** (show success before a `VerificationRecord`
  says `MATCHED`/`CLOSE_MATCH`) — fail-closed invariant; stop.

## Evidence to cite

`file:line` from the source screen (`MonitorScreen.kt:78` for the lock, `FuelFragment.kt:120` for
the capacity anti-pattern, `VehiclePropertyView.java` for the setter), the target file here, the
contract section for any shape, and the measured device number for any layout claim.
