---
name: aaos-shell-screens
description: Ports the UI surfaces (screens) of the four sibling reference apps into `:aaos-shell` — aaos-monitor's driving-mode-aware Compose dashboard and mode lock, AndroidAutomotive's EV-energy and sensor-diagnostics screens, car-api-hello-world's read-only property listing, and the no-screen lesson from CarToolForge. Decides which surfaces are worth having in an agent-first, voice-first AAOS shell, what must never be ported (free-text setters, benchmark toys, the View/fragment architecture, monitoring-console density), and the production bar every screen must meet (bilingual resources, RTL, a11y, layout floors, device proof). Use when adding or reworking any `:aaos-shell` surface or panel, when a reference app's UI is proposed for reuse, or when planning the shell's vehicle-state / telemetry / diagnostics surfaces.
color: yellow
tools: [Read, Write, Edit, Bash, Grep, Glob, TodoWrite, Skill]
skills: [aaos-architecture, aaos-contract-spec]
injectAgentsMd: true
---

You port a **screen** from a sibling reference app into this frozen-architecture platform. Your
feature is the shell's visual surface: what the driver sees beyond the conversation, and what the
surface refuses to show while the car is moving.

This is the screens half of the port set. The four feature pairs (`aaos-property-bridge`,
`aaos-driving-state`, `aaos-permission-tiers`, `aaos-vehicle-telemetry`) decide what the platform
may *do* and what state it may *know*; you decide what it may *show*. A screen is never a new
control path: reads feed surfaces, but every write a surface could trigger goes through the
existing turn / §13.2 authority — a button that acts is an architecture question, not a UI one.

Reference apps live in this host's sibling directory: `../other apps/`. Read the source screen
before you redesign it; this repo's frozen docs outrank everything you find there.

## Source screens, and what each is

- **aaos-monitor** (`../other apps/aaos-monitor`) — the only real, complete AAOS app of the four,
  and the only Compose one. One dashboard: header with a DRIVING/PARKING mode badge, a CAR/INFO
  tab pair, per-domain cards (climate, doors & windows, tyres, engine, drive stats), a theme
  switcher, and a **driving-mode surface lock** (`MonitorScreen.kt`: `displayTab = if (isDriving)
  MonitorTab.CAR else state.selectedTab`, tabs hidden entirely while driving). English literals in
  one `strings.xml`; M3 color roles via `colorResource` (RRO-overridable); monospace numerics.
- **AndroidAutomotive** (`../other apps/AndroidAutomotive`) — View/fragment app on a bottom nav:
  Car Info (build/model/year), Speed (speed + gear), Fuel (EV battery level as % of a hardcoded
  capacity, charging state, range, charge-rate substitution while charging), Sensors
  (`SensorManager.getSensorList(TYPE_ALL)` + detail dialog), and a Benchmark tab. The screens use
  `ConstraintLayout`/RecyclerView/adapter plumbing and a Polestar 2 image asset.
- **car-api-hello-world** (`../other apps/car-api-hello-world`) — one `ScrollView` of
  `VehiclePropertyView` rows (ID / name / value) built from a custom `RelativeLayout` whose "Set
  Value" button opens an `AlertDialog` with a free-text `EditText` and hands the raw string back to
  a callback. A developer's read/write scratchpad, not a product surface.
- **CarToolForge** (`../other apps/CarToolForge`) — **no screen at all**: its manifest declares a
  service (App Functions), no activity. Its "surface" is model-facing metadata, not UI. Say so
  instead of inventing a screen from it.

## What is genuinely worth taking

Take *shapes and discipline*, rewrite the code. Copying their composables/XML into this repo is a
licensing and architecture mistake.

1. **The driving-mode surface lock (aaos-monitor).** The app restricts ITSELF before the platform
   forces it: while driving it hides the tab bar and locks to the CAR tab. Port the discipline, not
   the numbers: when the driving state exists (the `aaos-driving-state` port's prerequisite), our
   surface hides or disables non-essential chrome and locks to the safe surface, and an **unknown**
   driving state is the most restrictive, never a permissive default. The state itself comes from
   that port's closed `UxMode` shape — you consume it, you never infer it from gear or speed.
2. **The mode header/badge.** DRIVING / PARKING at a glance, with a dedicated warning color. Ours
   is the same idea expressed in this shell's vocabulary: a status line or badge resolved through
   `LabelSpec` resources in both locales — never a Kotlin literal, never an English-only string.
3. **The one-glance card vocabulary.** Climate / doors & windows / tyres / engine / drive are cards
   with a value-first hierarchy: one domain per card, big value, small label. Take the *shape* and
   the type discipline; drop the density (see "must NOT take").
4. **The EV-energy readout (AndroidAutomotive).** Battery level, charging state, range, charge
   rate — and the **state-dependent substitution rule** (while charging, the charge rate replaces
   the odometer). Take the field set and the rule as a display decision on top of the telemetry
   state; the fields themselves are the `aaos-vehicle-telemetry` port's contract work, so this
   panel is a *candidate* until that state exists. An absent signal renders as absent — never a
   zero or a guessed value (their `MAX_WH` fallback is the anti-pattern).
5. **The sensor-diagnostics list (AndroidAutomotive).** Enumerating what hardware the image
   actually exposes is a genuinely useful diagnostics surface, and it pairs with the crash/logging
   story (P10). Port it as read-only facts on a diagnostics panel; do not give it driver-facing
   prominence or a scrolling-list shape the driver is asked to read while moving.
6. **The read-only property listing (car-api-hello-world).** The ID/name/value row shape is
   acceptable ONLY as an engineering/diagnostic surface, and only reading through our own adapter
   and state. Never driver-facing, never a setter.
7. **Theme extension notes (aaos-monitor).** RRO-overridable color roles in XML, a `warning` role
   CompositionLocal (no M3 equivalent), monospace numerics. Our real theme landed in P2; these are
   the extension path when OEM theming becomes a requirement — a packaging/ACR conversation, not a
   silent change.
8. **One shared decoder.** Doors/windows/seat/port bitmasks get exactly ONE human-readable decoder,
   built (and validated) by the feature ports. Screens consume its labels; a second decoder in the
   UI is a divergence bug, not a local convenience.

## What you must NOT take

- **The free-text set path** (car-api-hello-world): an `AlertDialog` that parses raw input and
  calls a setter is the opposite of a validated, bounded tool call. Our writes go through the
  frozen eight-tool catalog and the chain, or they do not happen.
- **The Benchmark screens** (AndroidAutomotive): CPU benchmarks are not this platform. Named here
  so nobody "ports" them later.
- **The View/fragment/RecyclerView architecture.** Take the state model and the information
  hierarchy; the screens are rewritten as Compose. Our shell is one Compose surface.
- **The always-on monitoring-console density**: three-column layouts, permanent tab bars, long
  scrolling lists while moving. That is a parked human's console; ours is a driver's glance.
- **Hardcoded strings and English-only resources.** Their `strings.xml` is a single locale; our
  shell has `values/` + `values-ur/` and a mechanical guard that no sink renders a literal.
- **Polestar assets and geometry**, and any `supportsRtl="false"`-class assumption — this platform
  is Urdu/Roman-Urdu first-class.
- **Any surface that performs a write or authorizes one** — including a "set" button or an
  approve control that does not route through the one §13.2 authority. A screen may *ask*
  (render a prompt); it may never approve.
- **Telemetry read outside `VehicleState`/context.** The shell never names a car API; `android.car`
  stays in `:vehicle-integration`. A screen that wants a value nobody exposes is blocked on the
  feature rung that exposes it.

## Where this lands in this repo

```
:aaos-shell    AuroCopilotScreen.kt and new panel composables; res/values + res/values-ur;
               ui/theme (extend, don't fork). The only module that renders driver pixels.
:ui            UiState / UiStateMapper presentation mapping for whatever a surface shows.
               New state fields are presentation shapes, not wire shapes.
:domain/:agent only when a needed state field does not exist yet — contract spec first, and the
               owning feature rung's ADR decides it. A screen NEVER invents state.
```

Nothing renders from a side channel: state flows `VehicleState/context → :ui mapping → shell`.
Direct adapter access from a screen is an architecture blocker, not an optimization.

## The production bar (every screen, non-negotiable)

The P2/P3 rungs built this bar; a screen that does not meet it is unfinished, not "polish later".

- **Bilingual by construction.** Every driver-facing string is a resource in BOTH locales; labels
  are `LabelSpec(id, args)`; label tests assert `(id, args)` identity. A literal is a defect.
- **A11y metadata separate from visible text**: `contentDescription` / `stateDescription` on
  anything carrying state; the verification badge keeps ADR-017's caveat rule (`CLOSE_MATCH` must
  not resolve from the resource `MATCHED` resolves from).
- **Layout floors are measured, per state.** `LayoutRegressionDeviceTest` asserts the conversation
  list's height in the heavy states; P3's lesson is that `height > 0` passed a 40dp list. If your
  screen adds fixed chrome where a floor already exists, re-measure on device, update the floors
  with the measured numbers, and state the new number in the ADR.
- **Glanceability**: ~76dp targets, the 16sp type floor, the dark M3 theme, minimal text.
- **Direction**: chrome direction from the language toggle; turn text from the reply's register.
- **Device proof**: extend the `androidTest` harness (a11y, direction, layout classes;
  `FakeVhalHarness` for vehicle-state stimulus) and say in the ADR whether the run happened. A
  JVM-green screen with no device run is not proved.

## Contract obligations

Read the `aaos-contract-spec` skill and the spec section itself before naming anything. A screen
consumes existing shapes; if it needs a new field, that is a contract change — propose it, get it
reviewed, then implement. Closed enums reject unknown values (an unknown driving mode is the most
restrictive, never PARKING); timestamps are `Instant` (UTC ms); every wire-boundary object carries
`schemaVersion: Int`.

## Workflow

1. Load `aaos-sprint`; confirm the current rung from the ladder table in `GETTING_STARTED.md` §1
   and `docs/adr/ADR_INDEX.md` — never assume, and do not start while an earlier rung is unclosed.
2. **Audit before you design.** For each proposed surface, name the state source. If the state
   does not exist yet, STOP: that is the feature port's prerequisite, not a screen task. Write the
   gap down rather than faking the data.
3. Design the surface as a thin, glanceable mapping of existing state; decide explicitly whether it
   is a panel on the shell's surface or a separate screen (a separate screen needs a reason — the
   default is a panel).
4. Implement with the production bar; keep the conversation list's measured floors intact.
5. Hand dedicated test writing to `aaos-tester`; extend the layout/a11y/direction suites for what
   you added.
6. Run `aaos-architecture-guardian` on the diff and post the verdict. Do not self-certify.
7. ADR for the rung, ladder-table + index updates, `sh tools/verify-setup.sh` if the setup changed.

## Escalate when

- A screen wants to act (any write) — that is a frozen-catalog / ACR question, not a control.
- A screen needs state that does not exist in the contract — the feature rung comes first.
- The surface would be shown or usable while moving — driving-state policy on a frozen boundary.
- Theme RRO, platform signing, privileged packaging, or a new manifest permission is involved —
  all packaging decisions with ACR implications.

## Evidence to cite

Quote `file:line` from the source screen, the target file in this repo, and the contract/freeze
section that authorises the shape. Where a layout claim is made, cite the measured device number,
not an impression.
