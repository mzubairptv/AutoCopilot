# ADR-048: Production-readiness pass P1 — the microphone's runtime permission is requested, and its refusal is a state the driver can get out of

- **Status:** Accepted (2026-09-20). **Rung P1 of the production-readiness pass** (ADR-048 … ADR-054),
  a user-directed extension that runs *after* the rung-28 close. Nothing in the frozen
  architecture, the wire contract, or the deterministic chain moves; every phase of the pass is
  additive and optional-by-construction.
- **Introduced by:** the pass's own audit, verified in the tree rather than assumed. The manifest
  declared `android.permission.RECORD_AUDIO` (`AndroidManifest.xml:22`), the instrumented harness
  granted it with `GrantPermissionRule`, and **production code never asked for it**: there were
  zero `requestPermission`/`checkSelfPermission` call sites in `:aaos-shell` or `:app`. Rung 27's
  own ADR-046 D5 named this as owed — *"`GrantPermissionRule` grants RECORD_AUDIO test-only, and
  the driver-facing runtime request flow is NAMED as still owed"*. This record discharges it.
- **Does NOT need an ACR.** No frozen boundary, wire shape, module edge, or production dependency
  set moves: `:aaos-shell` gains one file and a permission gate; no other module is touched.
- **Amends:** ADR-046 D5 (the owed runtime request flow, now landed), ADR-029 D4 (the shell's
  `ShellPermissionState` KDoc — its scope is narrowed and stated, see D6).

## The defect, stated precisely

On a real device the microphone failed **closed and permanently**, with no route out. `AudioRecord`
initialized in an error state because the permission was never granted, so
`AndroidAudioCapture.capture()` refused, and the shell stated a capture refusal on every press.
The refusal was correct — the platform was right to refuse — but the driver had no way to fix it,
because nothing in the app ever asked. That is the shape this platform bans elsewhere: a state
that looks like it should work, cannot, and cannot be changed from the surface.

The emulator rung hid it. `GrantPermissionRule` granted the permission in the harness, so the
device proofs passed while the production path was unreachable on any device a driver actually
holds. **A test-only grant masking a missing production grant is the specific failure mode this
rung exists to remove**, and it is why the fix is in `src/main`, not in the harness.

## Decisions

### D1 — The permission state is a CLOSED set of four, and the fourth is the point

`MicPermissionState { NOT_YET_ASKED, GRANTED, DENIABLE, PERMANENTLY_DENIED }`. A boolean would
have collapsed two situations the platform reports **identically**:
`shouldShowRequestPermissionRationale == false` is returned BOTH before the first request and
after a "don't ask again" denial. In the second case a `RequestPermission` launch shows **no
dialog at all** — it returns denied immediately, every time, forever. Collapsing that into "not
granted" produces a button that appears to work and does nothing, which is the dead-control
shape the fail-closed invariants exist to prevent. The only input that separates the two is
whether **this install** has already launched a request, and `micPermissionState(granted,
showRationale, hasRequested)` takes it as an explicit parameter rather than reading ambient
platform state, so the distinction is unit-testable on the JVM.

### D2 — The gate is a pure function returning an action, so "no capture when ungranted" is a property, not an observation

`micPressAction(state): MicPressAction { CAPTURE, REQUEST, OPEN_SETTINGS }`, with `CAPTURE`
reachable **only** from `GRANTED`. This is deliberate design, not tidiness: the DoD line is
*"the not-granted path must state a label and must not call the capture"*, and the honest way to
assert that is as a property of the mapping — exhaustively, on the JVM — rather than by observing
that a capture's aftermath failed to appear on a device (where the aftermath is a 30-second
silence bound, and its absence would be inferred from a timeout). `onMicPressed` and
`onMicPermissionAction` both dispatch through this one function, so the control the screen offers
and the action a press takes cannot drift apart.

`micShouldRequest` is kept as the single expression of "can a request here still show a dialog",
and `micPressAction` is defined through it — two sources of truth for that question is how a
surface ends up offering an affordance the press will not take.

### D3 — The state is re-derived on every resume; the "has asked" flag survives recreation

`refreshMicPermission()` runs in `onCreate` **and** `onResume`. The driver can grant or revoke
RECORD_AUDIO from system settings while this activity is backgrounded; a latched state would keep
offering a capture the platform is about to refuse, or hide the affordance for a permission that
has since gone missing. Resume is also the return path from the settings screen, which is the only
action that can move a permanent denial.

`hasRequestedMicPermission` is persisted through **saved instance state**, not a preference.
Without it a process death would relabel a permanently blocked microphone as "never asked", the
next press would launch a request that can never show a dialog, and the driver would be back in
the loop this rung removes. It is a saved key rather than durable storage on purpose: the flag
only has to outlive one task, and persisting it forever would make the state impossible to reset.

### D4 — The two denial kinds offer two DIFFERENT actions

`DENIABLE` → launch the request (the dialog will appear). `PERMANENTLY_DENIED` →
`ACTION_APPLICATION_DETAILS_SETTINGS` for this package, the only route that can change the answer.
These are different actions, not two wordings of one, and a single "Fix microphone" button would
have to guess which — so the mapping returns two distinct labels and the press takes two distinct
paths. A press in the permanently-denied state does **not** re-request: a request there is a
dialog-less no-op that reads as a broken button.

### D5 — The device proof observes the DECISION, not a dialog

The not-granted paths launch platform UI: a `RequestPermission` launch opens a system dialog, and
the settings route pushes the settings app over this one — either turns an assertion into a hang
or a lost surface. So `installMicTestSeam(state, recorder)` forces the derived state and **counts
which action the gate chose** while suppressing the launch. The seam does not weaken the gate: a
seam that faked the *state* would prove nothing, while a seam that records the *decision* proves
exactly the fact under test — that the press routed to the request (or the settings route) and
therefore never reached `beginPushToTalk`. `hasRequestedMicPermission` is set alongside the forced
state so the state under test is one the derivation could actually have produced.

This is the ADR-038 D4 pattern (`graphFactoryOverride`, `rebindGraphWith`) applied to the
permission gate, and it is `internal`, never reachable from production code.

### D6 — `ShellPermissionState`'s scope is narrowed and stated

`ShellPermissionState.granted()` returns `true` unconditionally, and that remains **sound for the
car-capability gate only** — CarService re-enforces every one of those property calls regardless,
so the stand-in is defense-in-depth over a real enforcement point. It was never sound for
RECORD_AUDIO, which **no platform layer re-enforces**: that gate is now real and lives in the
shell. The KDoc says so explicitly, because collapsing "car capabilities" and "runtime
permissions" into one idea is what allowed the microphone to ship with no request at all.

## Files

**`:aaos-shell` `src/main`** — `MicPermission.kt` (new: the closed set, the derivation, the press
gate, the labels); `AuroCopilotActivity.kt` (the launcher, the gate, the settings route, the
resume re-derivation, the saved flag, the test seam); `AuroCopilotScreen.kt` (the permission
surface: label + the one action, rendered only when the state is a problem).

**`:aaos-shell` `src/test`** — `MicPermissionLabelTest.kt` (new, 13 JVM tests: the four states,
the two `false`-rationale cases asserted not to collapse, `micShouldRequest`, `micPressAction`
with `CAPTURE` reachable only from a grant, both label mappings, and a completeness guard).

**`:aaos-shell` `src/androidTest`** — `PushToTalkDeviceTest.kt` extended with the two not-granted
proofs (below).

## Not claimed

- **No device proof of the not-granted path on a real permission dialog.** The proofs assert the
  gate's decision and the rendered surface; the platform dialog itself is not driven. Stated
  rather than implied by a green run.
- **The emulator's virtual microphone delivers silence**, so the granted-path proof's honest
  outcome remains the stated no-speech result (ADR-046 D5, unchanged).
- **No bilingual rendering of these labels.** They return English prose like every other label
  function in this module today. P2 (ADR-049) moves all of them — this one included — to
  resource-backed specs; the refactor is deliberately not half-done here, and the JVM tests assert
  SHAPE (null / non-null / distinct) rather than wording precisely so they survive that move.
- **The device re-proof is RAM-gated exactly as before** — the emulator fits, a multi-GB model
  plus the emulator does not. No instrumented run is claimed by this record.
- **No ACR**: no frozen boundary, wire shape, module edge, or production dependency set moved.
