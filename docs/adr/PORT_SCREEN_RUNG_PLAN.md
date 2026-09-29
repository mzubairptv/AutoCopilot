# First screen rung — plan (drafted 2026-09-27)

**Status:** Plan, not an ADR — **CONSUMED**. Both prerequisites landed and the rung is filed as
**ADR-064** (Port-ladder rung 2, 2026-09-29): Prerequisite 1 as **ADR-063** (the transition stream)
and Prerequisite 2 as the surface itself. The restriction list below was implemented **exactly as
proposed** (badge · text input locked · mic kept · §20 control hidden · §13.2 controls kept), with
one correction the device measured rather than reasoned: the badge shares the language-indicator row
because its own row cost +31dp and failed P3's layout guard (ADR-064 D4). The plan's remaining
screen work (EV/telemetry/diagnostics cards) is blocked on ACR-A/B/E, not on ordering. Prepared
through the `aaos-shell-screens` pair: **audit before design** — what the shell has, what the
reference apps have, what state exists, and which dependencies are real.

## The candidate: driving-mode surface lock

The screens audit's answer to "what is the first screen worth porting" is the one surface a
user-directed feature rung has already supplied state for: **the driving-mode surface lock**
from aaos-monitor's dashboard.

Source, with the discipline worth taking (`../other apps/aaos-monitor`):

- `MonitorScreen.kt` ~78–106: `val displayTab = if (isDriving) MONITOR…CAR else selectedTab`,
  and the tab bar renders only `if (!isDriving)` — the mode drives **compositional**
  restrictions: what is rendered and what is interactive changes with `UxMode`, and the same
  state object carries data and mode so UI and logic cannot disagree.
- `HeaderBar` ~113: the DRIVING/PARKING badge with the warning colour.

Our state now exists: **ADR-062** landed `UxMode { DRIVING, PARKED, UNKNOWN }` on the
`VehicleAdapter` port and the graph. The shell holds that port
(`AuroCopilotActivity.kt:508` builds it through the factory — no android.car classpath), so
`adapter.drivingState()` is callable from the shell today. What does **not** exist is a
rebuild trigger, and that is the rung's real prerequisite.

## Prerequisite 1 — a shell-observable driving state (ADR-062 D3's owed listener)

`drivingState()` is a per-call read. A lock that only re-reads on unrelated recompositions is
blind between reads — and ADR-062's own record names the listener binding (read-then-register,
`ready=false` teardown) as this rung's prerequisite. Two honest options:

- **Option A (listener + stream; recommended).** Bind the UX listener in
  `:vehicle-integration` the way the source app does — read `currentCarUxRestrictions` FIRST,
  then register (a car already driving when we connect must not show parked until the next
  transition) — drop to UNKNOWN on listener failure, and expose the state as a
  `StateFlow<UxMode>` to the shell. Because `VehicleAdapter` is a frozen boundary, a stream on
  the port is an **additive member = a fresh ACR**, drafted *with* this rung and decided before
  implementation. It is the only option that observes transitions without polling.
- **Option B (event-driven re-read; fallback).** The shell re-reads `drivingState()` on the
  events it already has (resume, turn complete) and holds the result in a `StateFlow`.
  No new port member, no ACR — and a stated limitation: a transition between events shows
  late. Acceptable for a first display-only badge; weak for anything that gates interaction.

The plan recommends **A**, because the lock's whole point is that the driver-facing surface is
correct *while moving*, and "two seconds late" is exactly when it matters. If A is refused or
deferred, B ships with its limitation written in the ADR.

## Prerequisite 2 — the restriction list is a product decision, not an agent's

What changes with DRIVING is **not** improvised (the driving-state skill's rule). The audit's
minimal candidate set over the shell's current surfaces:

| Surface (current) | While DRIVING (proposed) | While PARKED / UNKNOWN |
|---|---|---|
| Mode badge (new) | DRIVING (warning colour role) | PARKED / UNKNOWN shown honestly — UNKNOWN never renders as parked |
| Text input row (`AuroCopilotScreen` input row) | hidden or disabled — typing while moving is the distraction the lock exists to remove | available |
| §20 memory card control | hidden (a settings surface) | available |
| Push-to-talk (mic button) | **kept** — voice is the driving-appropriate input | available |
| Conversation view | kept, read-only (already is) | available |
| §13.2 confirmation controls | kept — stalling a pending confirmation is worse than the press | available |

**Decision needed:** confirm or amend this list. Per the screens skill's escalation list,
driving-mode gating of what may be shown is policy-adjacent — if the guardian classifies the
list as policy on a frozen boundary rather than display self-restriction (aaos-monitor's own
posture is self-restriction: no vehicle command changes), **it needs its own ACR** before
implementation. The plan treats display/self-restriction as the expected classification and
asks the guardian to rule on it explicitly.

## Production bar (P2/P3, unchanged and non-negotiable)

- **Strings:** every new driver-facing string in `values/` AND `values-ur/`; `LabelSpec(id,
  args)`; the mechanical no-literals guard stays green. Badge + any a11y text are new key pairs.
- **A11y:** the badge carries `stateDescription` (a state-bearing surface); DRIVING/PARKED/
  UNKNOWN are three distinct descriptions, and UNKNOWN must not resolve from the PARKED
  resource.
- **Direction:** chrome labels follow `ChromeLanguage`; nothing here is turn text.
- **Layout floors:** new fixed chrome in the launch/mic/turn/confirmation states = **re-measure
  on device** and update `LayoutRegressionDeviceTest`'s per-state numbers (P3: the floor is a
  measured dp value with a margin, never `height > 0`).
- **No second control path:** the lock hides or disables affordances; it never adds one. No
  screen-local write, no direct adapter write.

## Proofs this rung owes

1. **JVM:** badge label identity tests (three states), lock mapping tests (which surfaces are
   offered per state — a pure function, asserted exhaustively as the P1 pattern requires),
   direction/label guards.
2. **Device (when the host's RAM allows):** the **VHAL gear-only stimulus** —
   `inject-vhal-event GEAR_SELECTION 8` (Drive) alone triggers DRIVING on the emulator because
   `PERF_VEHICLE_SPEED` is unavailable by default — asserted against the rendered tree (badge
   + locked affordances), then `GEAR_SELECTION 4` (Park) and the lock clears. This run is also
   the **first verification of `CAR_UX_RESTRICTION_SERVICE`'s value on the API-35 image**
   (ADR-062's flagged "not claimed"), so a failure here is information about the port, not just
   the screen.
3. **Device:** layout-floor re-measurement for every state the new chrome touches,
   `DEVICE_PROOF|…` lines recorded.
4. **Guardian** pass over the diff; `CLEAR TO PROCEED` before the ADR is written.

## Explicitly NOT in this rung

- **EV / telemetry / diagnostics cards** — blocked on ACR-E (telemetry as context) and, for
  anything additional to read, ACR-A/B. The screens skill's rule holds: a surface whose state
  does not exist is recorded as a gap, never filled with a card.
- **Any new action or tool** — the catalog stays frozen at eight (spec §3.1, ADR-008).
- **Driving-state-gated *behaviour*** beyond the surface (e.g. reply-length policy per mode) —
  that is SLM/agent-quality work, a separate track (Phase 0.2 Part 26), never this rung.
- **RRO theming, packaging, manifest permissions** — packaging decisions, ACR-level, not now.

## Additive-port ACR draft (required by Option A — for sign-off, freeze §15)

- **Change:** `VehicleAdapter` gains one additive member —
  `val drivingStateUpdates: StateFlow<UxMode>` — with a **default body** returning a constant
  UNKNOWN `StateFlow` (every pre-rung implementer and test double keeps compiling and answers
  fail-closed). `AaosUxModeBinding` implements it as **read-then-register**: the current
  restrictions answer is read FIRST, the listener registered second (a car already driving at
  connect must not show parked until the next transition), callbacks update the flow, and a
  listener/connection failure sets **UNKNOWN** — a dead listener freezes NOTHING: the skill's
  rule is listener-drop → UNKNOWN, never a stale DRIVING/PARKED. The mock overrides it so
  `scriptDrivingState` emits into the same flow.
- **Reason:** ADR-062 D3 states this binding is owed; without it the shell cannot observe a
  transition between reads, and a lock that only re-reads on unrelated recompositions is blind
  exactly when it matters.
- **Problem:** `VehicleAdapter` is the frozen L7 port (spec §12); a new member is a boundary
  change and therefore an ACR, which the plan refuses to implement before acceptance.
- **Impact:** additive only; `:agent` keeps the per-call `drivingState()` (the `ContextPack`
  stays per-assemble — the flow never crosses the L3 pack); no wire shape changes; no module
  edge moves (`StateFlow` is already `:domain`-legal — `Flow`/`SharedFlow` are on the port).
- **Migration:** none required — implementations that never override it behave exactly as
  today (constant UNKNOWN).
- **Risk:** a stale-looking value if a listener dies silently — mitigated by the drop→UNKNOWN
  rule above; and no replay guarantee beyond `StateFlow`'s current value (consistent with
  spec §0's stream model). Teardown stays process-scoped for now (same posture as the existing
  property subscriptions), stated rather than implied.
- **Validation:** JVM tests (read-then-register order against a fake manager, callback → flow
  update, listener-drop → UNKNOWN, mock scriptability), the full `--rerun-tasks` gate, then a
  guardian pass; the on-device transition proof stays gated by the measured image build type
  (user-build AVD cannot stimulate gear — see ADR-062's Results).
- **Decision needed:** *accept this additive port member, or fall back to Option B?*

## Order if the plan is accepted

1. Decide: Option A vs B (stream ACR vs event-driven re-read), and the restriction list.
2. Draft the rung's ADR skeleton: scope, the option chosen, the list, the escalation ruling.
   If A is chosen, draft its additive-port ACR first and get it accepted.
3. Implement (listener binding / state stream, then the surface) → tester pass (JVM + device)
   → guardian pass → ADR — the normal loop.

**Open questions for the user:** (1) confirm the restriction list above (does the text input
lock while DRIVING match what you want)? (2) Option A (listener + stream, with its additive
ACR) or Option B (event-driven read, no ACR, stated latency limitation)?
