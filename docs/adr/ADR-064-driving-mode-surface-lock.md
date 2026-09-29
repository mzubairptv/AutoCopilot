# ADR-064: Port-ladder rung 2 — the driving-mode surface lock: display self-restriction over the driving-state stream, at zero added chrome

- **Status:** Accepted (2026-09-29). **Rung 2 of the sibling-app port ladder** — the first SCREEN
  rung, and the consumer ADR-063's stream was built for.
- **Introduced by:** `PORT_SCREEN_RUNG_PLAN.md` (drafted 2026-09-27), whose screens audit picked the
  one surface a previous rung had already supplied state for: **aaos-monitor's driving-mode lock**
  (`../other apps/aaos-monitor/.../MonitorScreen.kt:78-106` — `val displayTab = if (isDriving)
  MONITOR…CAR else selectedTab`, with the tab bar rendered only `if (!isDriving)`, i.e. the mode
  drives what is RENDERED and INTERACTIVE). Its Prerequisite 1 (a shell-observable driving state)
  landed as **ADR-063**; this rung is Prerequisite 2 and the surface.
- **The escalation the plan asked for, ruled on explicitly:** the screens skill lists "driving-mode
  gating of what may be shown — policy on a frozen boundary; guardian + ACR", and the plan asked
  the guardian to classify the restriction list rather than assume. **Ruling: display
  self-restriction, NOT policy, so NO ACR.** Four reasons, each checkable against the diff: (1) no
  authorization path is touched — no `PolicyDecision`, no `:safety` content policy, no permission
  derivation; (2) no tool catalog entry changes (spec §3.1 stays at eight; ADR-008 untouched); (3) no
  wire shape, contract section or module edge moves; and (4) **the direction of every failure is
  safe by construction** — this code REMOVES affordances and cannot grant one, so a bug in it makes
  the surface more restrictive, never more permissive. The boundary is drawn here rather than left
  implicit: if a later rung makes the mode change what the AGENT may do (reply length, allowed
  tools, a refusal), that IS policy and belongs to a contract rung with its own record — the plan
  says so, and this rung implements only display.
- **The restriction list is the plan's proposal, implemented as recorded** (badge · text input
  locked · §20 memory control hidden · **mic kept** · conversation read-only · §13.2 controls kept).
  It is stated as the plan's list rather than presented as this rung's own invention, and amending
  it is one arm of a pure `when` plus its tests — the cost of a change is the reason the list is
  worth confirming rather than fighting about.

## Decisions

### D1 — The mode is live activity state, observed from the port; the proof seam's scope is stated

`AuroCopilotActivity` observes `graph.adapter.drivingStateUpdates` (ADR-063) and holds the answer as
`mutableStateOf(UxMode.UNKNOWN)`. It is deliberately **not** a `UiScreenState` field: the mapper runs
at settle points (a turn completing) while the mode can change at any moment, which is ADR-051 D2's
reasoning applied unchanged — a mode carried through the mapper is a snapshot that goes stale exactly
when the driver is moving. The default is UNKNOWN, so the pre-observation window is the restrictive
one rather than an open one.

The instrumented proofs force the mode through `installDrivingModeTestSeam` rather than stimulating
the platform, and the split is stated rather than glossed: the mode → surface mapping is proved
**exhaustively on the JVM** (`DrivingSurfaceLockTest`), and what a device adds is the RENDERED tree —
whether the locked controls are actually absent, whether the mic survives, whether the badge's spoken
description is attached to its node. Forcing the mode therefore does **not** prove the platform
transition; nothing here should be read as that (see Results).

### D2 — The mapping is pure, lives in `:ui`, and treats UNKNOWN as restrictive

`drivingSurfaceLockFor(mode): DrivingSurfaceLock` (`ui/.../DrivingSurfaceLock.kt`) is a pure function
in the presentation layer — not in `:domain` (it is not policy) and not inside the composable (so the
whole table is JVM-asserted). `UNKNOWN` locks exactly like `DRIVING`: the port's own KDoc says a
gating consumer treats UNKNOWN like DRIVING (spec §12), and the alternative is the aaos-monitor
defect one layer up — absence read as "not driving" instead of absence read as "parked". The `when`
has **no `else`**, so a new `UxMode` member is a compile error here.

Two flags are `true` in all three modes and that is a decision, not a default: **voice** is the
driving-appropriate input (a lock that removed it would remove the only way to use the car while
moving) and the **§13.2 confirmation controls** stay answerable (a pending confirmation is a command
the chain already gated; stalling it strands it, and the answer travels the one authority either
way). The memory CONTROL hides while its error surface (`MemoryErrorSurface`) stays non-collapsible —
ADR-037's "a broken store is always stated" is not tradeable for a tidier locked layout.

### D3 — The badge is the explanation, so it is never hidden; three modes are three resources

The badge renders in every mode, including PARKED, because it is what EXPLAINS an absent control: a
driver who presses a missing Send button with no stated reason cannot tell "parked-only" from
"broken", which is the dead-control shape P1 and P4 both removed from this surface.

Its visible wording and its spoken description are three **distinct resources per mode**
(`shell_driving_mode_{driving,parked,unknown}`,
`shell_a11y_driving_mode_{driving,parked,unknown}`), which is the ADR-017 / ADR-050 D3 rule applied
to this badge: if UNKNOWN could resolve from PARKED's resource, a translation or a careless edit
would put "parked" on a moving car. Resource identity makes that unexpressible rather than unlikely,
and `DrivingModeLabelTest` asserts the distinctness (translation-proof, unlike a substring check on
English). The color roles follow the verification badge's convention — the restrictive state is
prominent (DRIVING = `error`), UNKNOWN is `tertiary` so "we don't know" never wears the same colour
as "we know the car is moving", and PARKED is quiet (`outline`) — while the LOCK UNKNOWN implies is
identical to DRIVING's.

### D4 — Zero added chrome, and the rung's own device runs are what forced it

This is the rung's most instructive decision, because **two drafts were refuted by measurement**:

1. **The badge on a row of its own** — the naive form. `LayoutRegressionDeviceTest` (P3's guard)
   failed on the first device run: +31dp of fixed chrome took launch 235.46dp → **204.02dp**, the
   mic-card state 127.86 → **96.42dp** and the confirmation state 99.21 → **48.91dp** — under two of
   their floors — and the EXPANDED memory card collapsed the conversation list to zero, which is
   ADR-046 D2's defect reintroduced. The floors exist for exactly this, and none of them was lowered
   to accommodate the badge.
2. **A separate "input is unavailable while driving" notice line** — the second draft, defended as
   "stated, not silent". Its run measured the confirmation state at **75.46dp** (still under its 99dp
   floor) because the mock-backed states are genuinely locked (UNKNOWN), so the line was live. The
   badge already says "text input locked"; the line was the driver paying for the same fact twice.

The shipped form is the third: the badge **shares the row the response-language indicator already
occupies**, at that row's own type size, so it costs no line at all. Measured after the fix:
launch **235.45853dp** (P3 measured 235.46), mic-card **127.86027dp** (127.86), confirmation
**103.40611dp** (P3's 99.21 — *better* by ~4.2dp, because the locked path renders a shorter input
row), expanded memory card **27.9476dp** (27.95). **Every existing floor is unchanged and passing.**
The pattern is P2's and P3's, third time: a control that costs the driver the reply is not worth its
line, so it shares a line the surface already pays for — and the honest record is that two plausible
layouts were refuted by the guard rather than reasoned away.

### D5 — What this rung does not do

- **No behaviour gating.** The mode does not change the agent, the model, the reply, the policy, or
  any tool — that is a contract rung (D0's boundary).
- **No new control path.** The lock removes affordances; it never adds one. The §13.2 controls still
  submit `yes`/`no` through the single authority (`processConfirmation`), and this rung adds no
  second approval route.
- **No persistence of the mode.** It is ambient state re-observed from the port on every launch.

## Results

- `./gradlew test --rerun-tasks` — **1134 tests, 0 failures, 0 errors** against ADR-063's 1126
  baseline: **+8**, reconciling exactly with the methods added — `DrivingSurfaceLockTest` (5, `:ui`
  10 → 15) and `DrivingModeLabelTest` (3, `:aaos-shell` 61 → 64). `sh tools/verify-setup.sh` PASS.
- **On-device, API-35 automotive AVD (`Automotive_1408p_landscape_with_Google_Play`, this host,
  2026-09-29).** Instrumented results are reported separately and never folded into the JVM count
  (ADR-036 D3):
  - **`DrivingModeSurfaceDeviceTest` 4/4 PASS** — DRIVING hides both halves of the text input and
    the §20 control while the mic stays; PARKED restores the whole surface; **UNKNOWN is locked
    exactly like DRIVING** (the fail-closed case, and the one worth the device time); and the badge's
    `stateDescription` is attached to the node that renders it. `DEVICE_PROOF|DRIVING_MODE|…` lines
    emitted for each, e.g. `mode=UNKNOWN|input=absent|treated_as=DRIVING`.
  - **`LayoutRegressionDeviceTest` 4/4 PASS** with the numbers in D4 — every floor unchanged.
  - **`DrivingStateDeviceTest`** — the stationary read **PASSES** (`DEVICE_PROOF|driving-state
    on-image read: PARKED` through the `:domain` port); the two gear-transition tests
    **assumption-skip with the measured reason** (`ro.build.type=user`, probe blank): the AVD is a
    Play image where AOSP's `CarShellCommand` gates every state-changing command. The transition
    proof therefore stays **deferred to a non-`user` build**, and the discharge route is named rather
    than hand-waved: only the `android-automotive-playstore` variant of API-35 is installed on this
    host, so a userdebug/AOSP automotive image is the prerequisite, and these two tests then run in
    full without modification.
- **Boundary check:** `:vehicle-integration` remains the only `android.car` importer; `:domain`
  gained no dependency (`:ui` names `UxMode` through its existing `:agent` → `:domain` api edge);
  no module edge, dependency set or wire shape moved. The new strings are key-complete in both
  locales, which `ShellStringResourceGuardTest` asserts mechanically (including that no declared
  string is dead — which is why the refuted notice line's resource was DELETED rather than left
  unused).

## Not claimed

The platform **transition** on-device (D4/Results — measured again, still gated by the image build,
with the route named); no native-Urdu review of the new strings (the standing P2 caveat); the
restriction list is the plan's proposal implemented as recorded, and the text-input half of it is
still a **product decision** the plan flagged for confirmation (amending it costs one `when` arm and
its tests); no screenshot/contrast measurement; one screen geometry (1408×792 mdpi); no gating of
agent behaviour, reply length or model output (D5); and the `versionCode` convention is **left at
27** — ADR-046 D1's "the transcript names its rung" rationale applies to this rung's device
evidence, but the port ladder has no assigned versionCode space yet, and inventing one is a decision
rather than a detail, so it is recorded here as open. No frozen boundary, wire shape, module edge or
dependency set moved — **no ACR**.
