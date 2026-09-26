# ADR-050: Production-readiness pass P3 — the icon, the first-run surface, accessibility metadata, and a layout guard that measures usability rather than existence

- **Status:** Accepted (2026-09-21). **Rung P3 of the production-readiness pass** (ADR-048 … ADR-054).
- **Introduced by:** four findings from the pass's audit, all verified in the tree:
  1. **No app icon.** The manifest declared neither `android:icon` nor `android:roundIcon`, so the
     launcher showed the platform's default placeholder — the first thing a driver sees of this app.
  2. **A blank first-run screen.** The conversation list rendered empty at launch with an input row
     beneath it, so a driver's first experience was a text box and no indication of what the car
     could do. The tool catalog's boundaries were discoverable only by being refused.
  3. **No accessibility metadata anywhere.** No `contentDescription` on any control, no
     `stateDescription` on the verification badge. A screen reader announced four identical
     unlabelled §20 switches, and the Mic button by its visible word ("Mic") rather than its action.
  4. **The rung-27 zero-height conversation list was unguarded.** ADR-046 D2 *measured* the
     `weight(1f)` list at zero height on this 792dp automotive window and fixed it by making the §20
     memory card compact — but nothing asserted that the fix held, and P1 and P2 each subsequently
     *added* chrome above it.
- **Does NOT need an ACR.** No frozen boundary, wire shape, module edge, or production dependency set
  moves. The rung's own work is all inside `:aaos-shell` (plus one JVM test in
  `:aaos-shell/src/test`); the guardian pass's fix (D8) additionally touched **two `:agent` files**,
  and that is stated here rather than left to the diff, because an earlier form of this bullet
  claimed *every* change was inside `:aaos-shell` and that stopped being true the moment D8 landed.
  No import changed in either file — the arm uses `IntentState` and `Intent.language`, both already
  in hand — so no module edge moved and no new dependency exists. The reason the ACR answer is still
  *no* over the wider diff is D8's: it is a fix **against** frozen text (an unenforced KDoc bound
  plus an unplumbed signal the spec already provides for), not a change to it, with no public
  signature, wire shape or reply family altered. The shell names no `android.car` type and holds no
  `android.car` classpath entry — the layout guard binds the same adapter factory it has bound since
  ADR-038 and imports no new platform surface.
- **Amends:** ADR-049 D1 (the string-resource guard named the a11y sinks *before* this rung needed
  them, so P3 did not have to re-argue the guard — discharged, see D3), ADR-046 D2 (the measured
  zero-height list; D4 below turns its fix into an assertion and shows the fix was not sufficient),
  ADR-029 (the 76dp touch-target rule, honoured by every control this rung adds), ADR-017 / spec §8
  (the caveat rule, now enforced on the *spoken* surface as well as the visible one — D3),
  **ADR-020 D1 / spec §10 (register resolution gains its second arm — see D8)**, ADR-015 (the
  `shell_a11y_state_pending` key added to both locales — D8).

## Decisions

### D1 — The icon is vector-only, and the absent density buckets are a statement rather than an omission

`res/drawable/ic_launcher_background.xml` and `ic_launcher_foreground.xml` plus
`res/mipmap-anydpi-v26/ic_launcher.xml`, wired through `android:icon` / `android:roundIcon`.

**Only `mipmap-anydpi-v26` exists, and that is sufficient rather than lazy.** The shell's `minSdk`
is 35 (ADR-029), so the `-v26` qualifier always matches and there is no density bucket to fall back
to. Committing `mipmap-mdpi` … `mipmap-xxxhdpi` PNGs for API levels this app cannot install on
would be six binary files that can never be loaded — and a bitmap an artist must regenerate at six
densities is exactly the maintenance the audit's "no icon at all" finding does not require.

Two boundaries are stated rather than left to inference:

- **No `monochrome` layer.** Themed icons need a single-colour layer whose contrast the launcher
  controls. Shipping one without checking it against the launcher's own tint risks an icon that
  renders as a solid blob — a worse outcome than a non-themed icon, so it is deferred rather than
  guessed.
- **The background fills the full 108×108 viewport while the foreground stays inside the central
  72×72.** That asymmetry is the adaptive-icon contract, not a drawing error: the background is
  masked by the launcher's shape and must have no transparent margin, while a mark that used the
  full canvas would lose its ends to a circle mask and its corners to a squircle.

The mark is three bars of increasing length — legible at launcher size, where a glyph with interior
detail is not.

### D2 — The first-run card names ONLY what the frozen catalog can do, and omits the rest entirely

`FirstRunCard` renders at launch inside the conversation slot, with one line per wired domain:
climate, audio, vehicle — the eight frozen catalog tools of spec §3.1
(HVAC read / set-temperature / set-power / set-fan, audio read / set-volume, vehicle
read-capabilities / read-state).

**It deliberately does not list lighting, windows, doors, sunroof, wipers or seat climate, not even
as "coming soon".** The eval already measured that the catalog lacks those domains, so naming them
would put a promise on screen the tool catalog cannot honour: the driver would ask, receive a
refusal, and have no way to distinguish a refusal from a failure. A boundary stated by omission is
still a boundary, and it is the honest one — "coming soon" is a claim about a roadmap, and this
surface is a claim about what the car will do *now*.

**It renders inside the conversation slot rather than as new fixed chrome, and that is load-bearing.**
Rung 27 measured this list at zero height under fixed chrome (ADR-046 D2). A launch card added below
the input row would have re-created exactly that defect the moment it was needed — and the list is
where it belongs anyway, because "what the car can do" is the first item of a conversation that has
not started yet.

### D3 — Accessibility metadata is SEPARATE resources from the visible text, and the caveat rule reaches the spoken surface

Every control this rung touches gained a `contentDescription`; the verification badge gained a
`stateDescription`. The labels are **separate resources** from the visible strings, and that is the
decision, not a detail:

- **The Mic control renders "Mic" and is announced "Start voice input."** A screen-reader user needs
  what pressing the control *does*, not what it is called. `AccessibilityDeviceTest` asserts both
  halves — including that the visible word is **not** announced — because asserting only the
  presence of the action phrase would pass even if the visible word were announced beside it.
- **Each §20 switch is findable by the action it performs.** Compose's `Switch` is a bare toggle
  with no label of its own, and the visible name beside it is a *sibling* that nothing associates
  with the control. Before this rung a screen reader announced four identical unlabelled switches
  and the driver had to guess which scope they were about to grant.
- **The memory surface's open/close control speaks the state it is in** ("Show memory settings" /
  "Hide memory settings") while its visible word is the constant noun "Memory". A `contentDescription`
  is the only place the action can be said without the visible label changing under the driver's
  finger.
- **The confirmation buttons name the consequence, never a stronger one.** "Yes"/"No" read in
  isolation say nothing about what is being answered, so they are announced as "Confirm and run the
  command" / "Deny the command" — the same consequence the visible prompt states. They still submit
  the answer word through the one §13.2 authority; nothing about the spoken label widens the gate.

**The `stateDescription` keeps ADR-017's caveat rule, and this is the reason it exists.** A screen
reader announcing "verified" for a `CLOSE_MATCH` would promote a caveat to a success claim in exactly
the way the visible-text rule exists to prevent — and it would do it for the drivers least able to
cross-check the numbers themselves. So `verificationStateDescription` resolves `MATCHED` from
`shell_a11y_state_verified` and `CLOSE_MATCH` from `shell_a11y_state_caveat`, and
`VerificationStateDescriptionTest` asserts they are different resources. It is deliberately a
*second* surface with its own assertions rather than a shared helper: a shared helper would make the
two impossible to diverge, but it would also make it impossible to tell from the tests that either
surface was checked.

The visible badge and the spoken state carry different strings on purpose: the visible label carries
the values a driver reads at a glance ("target 22.0 · observed 21.5"), the spoken one carries only
the verdict. A screen reader reading the whole badge twice is worse than reading it once with a
verdict attached.

### D4 — The layout guard asserts a USABILITY floor in dp, not `height > 0`, and the floors are per state

`LayoutRegressionDeviceTest` measures the conversation list's rendered height, in dp, through a test
tag (`CONVERSATION_LIST_TEST_TAG`) — a tag rather than text because the *empty* list has no text, and
the empty state is one the guard has to be able to measure.

**The first draft asserted `height > 0f`, and its first device run showed why that is the wrong
invariant.** The list measured **40dp** — non-zero, so a `> 0` guard would have gone green — while
chrome had grown again under P1 and P2. A 40dp list is a single clipped line: the driver still cannot
read the reply. So the invariant is a reading claim converted through the device's own density, not a
proxy for "something was laid out".

**The single floor was then refuted by the same run, and so was the two-floor form.** The response
each time was a floor derived from a *measured* card, not a number chosen to pass. Measured on the
API-35 image (1408×792 at mdpi, so px == dp), with the semantics dump giving a conversation card as
`t=193` to `b=304` = **111dp**:

| State | List height | Floor | Verdict |
|---|---|---|---|
| Launch, before the fix | **40 dp** | — | unusable — a clipped line; a `> 0` guard would have PASSED this |
| Launch, collapsed default, after the fix | **235.46 dp** | 200 dp | ✅ 35 dp of headroom |
| Mic permission card + a turn | **127.86 dp** | 127 dp | ✅ one whole turn (111 dp) plus margin |
| §13.2 confirmation pending | **99.21 dp** | 99 dp | ⚠️ **just under one whole card — see "not claimed"** |
| Memory card expanded | **27.95 dp** | — | driver-triggered; measured, not asserted against a floor |

The two heavy states sit ~136dp below launch, and that gap is not drift: the permission card and the
confirmation card each cost about that much, and neither can be shrunk without either dropping text
below legibility or taking the 76dp touch targets ADR-029 requires. So the alternative to separate
numbers is not a better layout — it is a worse affordance.

**Both heavy floors are stated as regression tripwires rather than usability claims.** At 127.86dp
the mic-card state clears one whole 111dp turn; at 99.21dp the confirmation state shows *most* of the
newest turn with its last few dp clipped. That second fact is a real limitation, it is written down
in "not claimed" rather than hidden behind a floor that was lowered until it passed, and the floor
sits just below the measured value **so the guard fails if the layout gets worse** — which is the
only thing a tripwire can honestly promise. A floor set at 111dp (one whole card, above what the code
produces) would fail on every run and guard nothing.

The states are a closed `enum`, so a new state is a compile error rather than one that silently
inherits a default floor. That mattered immediately: the mic-card state was first given the default
200dp floor on the assumption that only the confirmation state was "heavy", the device run measured
127.86dp and failed it — and the enum is what made the omission visible as a *decision to revisit*
rather than a number quietly adjusted.

### D5 — The fix the guard produced: the §20 memory card is collapsed behind a control in the input row

Rung 27's defect was still live: with the §20 memory-control card always rendered, launch measured
40dp of a 620dp window. The card was the single largest piece of fixed chrome — a control surface
that renders permanently for a driver who touches it rarely — so it is now **collapsed by default**
behind a control in the input row, which already pays 76dp for Mic and Send.

**`memoryExpanded` lives in the Activity, not in the composition**, so the device proofs can drive it
through the same entry the control calls — the rung-22 "no test presses a button" discipline, kept by
driving the entry the button calls rather than synthesizing the state.

It is **deliberately not persisted**, and that is a decision: a card that remembered being open would
restore the very layout the driver dismissed.

**Opening the card grants nothing.** It is a display state, not a §20 consent scope — every switch
inside still starts REVOKED, and the consent invariant is untouched.

**Collapsing the card cannot hide a broken store.** The write-failure disclosure lives in
`MemoryErrorSurface`, which is NOT collapsible, so the "last turn was not stored" line still renders
whenever a write failed. That is the one thing ADR-037 requires this surface to guarantee, and it is
explicitly checked here rather than assumed.

### D6 — A comma in a backticked test name compiles and then fails DEXING

`Method name '…' cannot be represented in dex format`. The original layout-guard test name contained
a comma, which compiles to the JVM and is rejected by the dexer — the only comma in the whole
androidTest source set. **No test name in that source set may contain one.** Recorded here because
the failure presents as a build error in a file whose content is otherwise correct, and the next
person to write a descriptive test name will reach for a comma.

### D7 — The guard was verified by breaking it, and the diagnostic tool was deleted rather than committed

The layout guard's first threshold was shown to be wrong by a device run, not by review — which is
the ADR-040 D7 discipline working as intended: a guard nobody has watched fail is a guard nobody has
shown to work. Temporary diagnostics (`P3DiagnosticTest`, `P3ConfirmDiagTest`, `P3UrduDiagTest`)
existed to dump the semantics tree during that work; all were **deleted before the rung closed** so
they cannot appear in the rung's diff as though they were evidence.

### D8 — A typed turn now answers in the register it was typed in, and the a11y verdict mapping is closed

**The guardian pass found a real defect and this decision is its fix.** The audit returned
`ARCHITECTURE BLOCKER(S) FOUND`: one major and four minor. All five are discharged here.

**The major — a text turn was always answered in English.** `AuroCopilotActivity.submitUtterance`
called `textTurns.process(session, text)` with **no language**, so `TurnResponder.registerOf(null)`
returned `EN` and every typed turn was answered in English however it was typed. The Urdu on-device
proof settled it: `درجہ حرارت 22 ڈگری کر دو` rendered exactly one reply node —
`dir=Ltr  text=That isn't something I can do yet.` — the **English** unsupported string.

The signal was never missing. `Intent.language` (`domain/…/Intent.kt:141`) is decoded from every
envelope and validated by `SlmOutputDecoder`; the frozen contract spec names precisely this case at
§10 (`utteranceLanguage` exists "so normalization / intent-language and response-register selection
can **default from** it") and ADR-020 D1 pins the channel. The chain simply dropped it.

The fix is the **second arm of register resolution**, in `CommandTurnProcessor.runTurn` immediately
after decode and before any responder is reached:

```kotlin
val replyLanguage = language ?: intent.language.takeIf {
    intent.state != IntentState.REJECTED &&
        intent.state != IntentState.INVALID &&
        intent.state != IntentState.UNPARSED
}
route(intent, replyLanguage, turn.turnId)
```

Three things about the shape of this fix are deliberate:

- **The caller still wins.** A voice turn's LangID (`language`) is preferred when present; the intent
  is consulted only when the caller supplied nothing. The English default was replaced by *inference*,
  not by precedence.
- **A rejected intent's register is still not trusted.** The gate on `REJECTED`/`INVALID`/`UNPARSED`
  preserves exactly the distinction `registerOf`'s KDoc names — a rejected intent's language is
  filler — while making the code actually enforce the bound the KDoc asserted. `registerOf` itself
  stays a pure default and is **not** changed to reach for an intent of its own, because that would
  put the untrustworthy case back.
- **No ACR.** The guardian's judgement, and this record agrees with it: the frozen rule is that a
  *detected* language is never coerced to EN, and `null` is not a detected language. The defect was a
  **stale claim** — a KDoc asserting a bound the code did not enforce — together with an unplumbed
  signal the spec already provides for. That is a fix *against* frozen text, not a change to it. The
  `:agent` spine's public signatures, wire shapes, module edges and reply families are unchanged.

**The minor — the spoken verdict mapping was not closed.** `verificationStateDescription` ended in
`else -> "verification failed"`, which over a closed 8-value `VerificationState` enum told two
different lies: a `PENDING`/`OBSERVING` record was reported as *failed* (settled, when it is not), and
`UNKNOWN` — the closed-enum parse's escape value, i.e. the absence of a result — wore the same
failure wording. Every value is now named, with a new `shell_a11y_state_pending` string in both
locales, so a future `VerificationState` is a **compile error** here rather than a silent
reclassification.

**The three remaining minors:** the floor comparison now subtracts a named `FLOOR_MARGIN_DP = 1f`
(the confirmation state measures 99.21dp against a 99dp floor, so an exact `>=` can trip on sub-pixel
rounding — a wolf-crying guard is one the next person lowers until it is quiet); a provenance typo
citing "D6" for the memory collapse was corrected to **D5**; and `shell_a11y_state_none` — which
duplicated the visible `shell_verify_none` wording verbatim, adding nothing when spoken — now states
a verdict ("no result to report") like every other entry in that block.

**Test-side honesty, from the same audit.** Two device proofs were asserting on text that could not
identify their subject, and both are fixed by a new `TURN_UTTERANCE_TEST_TAG`:

- `ShellOnDeviceProofTest` waited on `"» $UTTERANCE"`. The `shell_utterance_prefix` resource is `» `
  **with a trailing space**, but Android's resource parser strips trailing whitespace from an unquoted
  XML value, so the rendered node is `»set the temperature to 24` — a marker that re-supplies its own
  space can never match. (The same latent trap is described in D2's neighbourhood and was recorded
  against the layout guard.)
- `ConfirmationPressDeviceTest` waited on `"yes"` as a substring, which is satisfied by the utterance
  card, the confirmation prompt and the reply alike — so it could go green while the card it meant to
  prove was absent. It now resolves the **second** utterance node by tag and asserts it is *displayed*
  through the matcher API, which is the fact the assertion is actually about.

### D9 — The typed-turn proof asserted a badge change this image cannot produce, and matched a text two nodes share

**A third device-proof defect, found by running the full suite rather than the class in isolation.**

`ShellOnDeviceProofTest`'s typed-turn case ended with:

```kotlin
assertTrue("the badge must have left its no-command-yet state after a turn ran", …)
```

**That assertion is false on this image, and the test's own KDoc already said why.** The paragraph
directly above it states that pinning a specific badge here "would encode this host's permission state
as an expectation" and that "the badge is logged instead" — and then the code pinned it anyway. The
mechanism: a turn whose outcome is a `CAPABILITY_ERROR` routes to `responder.unsupported` with
`result = null`, and the shell's badge is driven by `refreshScreen(lastResult)`, so a null result
leaves it at `no command yet`. The device log confirms it — the badge reads `no command yet` after
the turn, at 14:38 and again at 14:39.

**The same test's utterance assertion then failed with "expected exactly 1 node but found 2".** Its
marker was `onNodeWithText("set the temperature to 24", substring = true)` — and the turn's own input
field still holds that text (`performTextInput` put it there), so the matcher found the FIELD and the
conversation CARD. This is the fourth distinct text-marker defect on this rung, and the fourth
different cause: not a stripped space, not an impossible string, not an over-broad substring, but a
text that legitimately appears in two places. **The resolution is the same every time — match the
node, not its text** — which is why both turn nodes now carry tags.

The test now asserts the two facts the image can support — the utterance **card** exists (by tag),
and a **reply node** exists beside it (the chain ran end to end) — and the badge is **logged**
(`badge_at_no_command=…`) so the transcript still records what happened.

The lesson generalises to all four: **a device proof must assert only what the device can produce,
against a handle that identifies one node.** An assertion that depends on the image's grants, or on a
string the pipeline never renders, or on a text that appears twice, will be green on the author's run
and red on someone else's — and the temptation is then to loosen it until it always passes, which is
how a proof becomes decoration.

## Files

**`:aaos-shell/src/main/res`** — `drawable/ic_launcher_background.xml`,
`drawable/ic_launcher_foreground.xml`, `mipmap-anydpi-v26/ic_launcher.xml` (all new);
`values/strings.xml` + `values-ur/strings.xml` (first-run keys, a11y label keys, a11y state keys —
both locales, key-complete).

**`:aaos-shell/src/main/kotlin`** — `AuroCopilotScreen.kt` (`CONVERSATION_LIST_TEST_TAG`,
`FirstRunCard`, `MemoryControlSection` gated behind the toggle, `memoryToggleA11yLabel`,
`scopeA11yLabel`, `verificationStateDescription`, semantics on Mic / Send / toggle / confirm / deny /
switches / badge); `AuroCopilotActivity.kt` (`memoryExpanded` state + `toggleMemoryExpanded()`);
`AndroidManifest.xml` (`android:icon` / `android:roundIcon`).

**`:aaos-shell/src/test`** — `VerificationStateDescriptionTest.kt` (new, 9 tests): the spoken state
mapping, the caveat rule, the §20 scope labels, the toggle's spoken label, and the assertion that the
spoken scope label is not the visible one.

**`:aaos-shell/src/androidTest`** — `LayoutRegressionDeviceTest.kt` (new, 4 tests: launch, mic-card +
turn, pending confirmation, expanded-card cost); `AccessibilityDeviceTest.kt` (new, 2 tests: the Mic
control announced by action; every wired §20 switch announced, and the unwired checkpoint scope
asserted *absent*).

**`:agent/src/main/kotlin`** — `conversation/CommandTurnProcessor.kt` (register resolution's second
arm in `runTurn`, gated on the intent's terminal state — **D8, i.e. the guardian pass's fix, not
this rung's original scope**) and `respond/TurnResponder.kt` (`registerOf`'s KDoc rewritten to say
what its EN fallback is and is not, and where the second arm lives). No import added in either file.

## Results

**JVM gate: `./gradlew test --rerun-tasks` — 1044 tests (993 JVM + 51 `:aaos-shell`), 0 failures, 0
errors, 0 skipped, 70/70 tasks executed, 12 modules.** Baseline was **1001** (987 JVM + 14
`:aaos-shell`); P1 took it to 1014, P2 to 1032 (shell 42, `:testing` +3), and P3 adds **12** to
**1044**: **9** in `VerificationStateDescriptionTest`, and **3** in `CommandTurnProcessorTest`
(`:agent` 202 → 205) pinning the register arm and its gate. The three arrived *after* the
post-verdict audit below, which is why the count moved past the 1041 an earlier form of this record
stated — reconciled the same way the earlier 1040 was.

*The count was reconciled rather than assumed.* An earlier working note recorded 1040, having
attributed one of P3's nine tests to P2's total; the per-class breakdown of
`testDebugUnitTest` — `ConfirmationAndLanguageLabelTest` 6, `MicPermissionLabelTest` 13,
`PushToTalkStatusLabelTest` 4, `TextDirectionTest` 10, `VerificationBadgeLabelTest` 9,
`VerificationStateDescriptionTest` 9 — sums to 51, which is P2's 42 plus P3's 9 exactly. The gate
was run with `--rerun-tasks` because the first invocation reported every task `UP-TO-DATE`: a
cached result is not a green run, and this record does not treat it as one.

**Instrumented: `:aaos-shell:assembleDebugAndroidTest` GREEN** — the device-test APK compiles and
dexes, which is what caught D6.

**Device run on the API-35 automotive image (1408×792, mdpi) — the P3 proofs RAN and are GREEN:**

- `LayoutRegressionDeviceTest` — **4 tests, 0 failures.** Measured: launch **235.46dp** (floor 200),
  mic-card + turn **127.86dp** (floor 127), pending confirmation **99.21dp** (floor 99), memory card
  expanded **27.95dp**. Every floor in the table above is a number this run produced, not an estimate.
- `AccessibilityDeviceTest` — **2 tests, 0 failures.** `memory_scopes|announced=3/3` and
  `mic|description=Start voice input`, read from the device proof log.

**`sh tools/verify-setup.sh` — PASS.**

**Guardian pass: `ARCHITECTURE BLOCKER(S) FOUND`** — one **major** (the dropped reply register, D8)
and four **minor** (the non-closed verdict mapping, the 0.2dp floor headroom, the D6/D5 provenance
typo, the duplicated "none" a11y wording). Read-only audit of the diff against the freeze doc,
contract spec, smell list and ADRs. All five are discharged in D8, in a **separate pass** from the
audit that produced them. The audit also confirmed clean: ACR necessity (none), principle 8 and the
dependency direction (`:domain` Android-free, `:vehicle-integration` the sole `android.car`
importer), the ADR-017/spec §8 caveat rule on the spoken channel, the collapsed-card claim that a
write failure can never be hidden (verified: `MemoryErrorSurface` renders unconditionally, outside
the `if (memoryExpanded)` gate), and ladder/doc number agreement.

*An earlier draft of this record stated `CLEAR TO PROCEED` before the audit had run.* It is
withdrawn: the audit found a real defect, the verdict above is what it returned, and recording the
first verdict as though it had been earned would defeat the point of running the pass.

**Guardian pass on the FIXED diff (the post-verdict re-audit): `CLEAR TO PROCEED`.** Run as its own
read-only pass over the whole rung diff *including* D8's two `:agent` files, so the fix was audited
rather than assumed — the separation D8 exists to honour. What it checked, and what it found:

- **The boundary greps are clean, and no edge moved.** `import android.car` outside
  `:vehicle-integration`: **none** (three hits, all prose — `VehicleAdapter.kt`'s KDoc and two
  `ModuleBoundaryTest` comments). Android/LangGraph inside `:domain`: **none**. `:agent` naming
  `:vehicle-integration`: **none**. And **no import changed in either D8 file** (`git diff` on both
  shows zero added/removed imports), which is what makes "no ACR" survive the wider diff.
- **D8's gate is not merely defensible — it is necessary.** `SlmOutputDecoder.kt:186` hardcodes
  `language = Language.EN` as the "inert filler on a terminal REJECTED intent". An arm that read
  `Intent.language` unconditionally would therefore pick up that filler and answer a rejected
  utterance in English, which is exactly the coercion ADR-020 D1 / spec §10 forbid. The
  `takeIf { state != REJECTED/INVALID/UNPARSED }` is the thing that stops the fallback being one.
  The audit read ADR-020 D1's own words — *"the SLM-declared `Intent.language` remains
  authoritative once produced"* — and the arm implements that with the rejected case excluded, so
  the fix is *against* the frozen text rather than past it.
- **The arm covers every decoded path, and the one path it does not take is deliberate.** `route()`
  has exactly one call site (`runTurn`), and every reply family inside it takes the resolved
  register — `unsupported` / `clarification` / `notUnderstood` / `respondToCommand` / `groupReadOut`
  alike. The §13.2 spine (`processConfirmationInternal`) does **not** take the arm, and that is
  correct rather than a gap: a CONFIRM/DENY answer is classified against a closed word set and is
  never decoded into an `Intent`, so there is no decoded register to adopt; a NOT_A_CONFIRMATION
  answer falls through to `runTurn` and does get the arm.
- **The `stateDescription` mapping is closed.** `verificationStateDescription`
  (`AuroCopilotScreen.kt:612`) names all eight `VerificationState` values with **no `else` branch**,
  each resolving from a distinct resource — including `UNKNOWN`, which is the closed-enum parse's
  escape value and correctly gets the "unverified" wording rather than the failure one.
- **Collapsing the card still cannot hide a broken store.** `MemoryErrorSurface` renders at
  `AuroCopilotScreen.kt:125`, outside the `if (memoryExpanded)` gate at `:322`.
- **The floor margin is real, not cosmetic.** `FLOOR_MARGIN_DP = 1f` with the comparison written
  `floorDp - FLOOR_MARGIN_DP`, so the 99.21dp-against-99dp state cannot trip on sub-pixel rounding.
- **Both locales carry the a11y block key-complete** — all nine `shell_a11y_state_*` keys in
  `values/` and `values-ur/`, with `shell_a11y_state_none` now stating a verdict ("no result to
  report") rather than duplicating the visible `shell_verify_none` wording.
- **The gate was re-run by this pass, not trusted from the record above.** `./gradlew test
  --rerun-tasks` on the fixed tree: **1041 tests at that point (990 JVM + 51 `:aaos-shell` under
  `testDebugUnitTest`), 0 failures, 0 errors, 0 skipped, 70/70 tasks executed** — the figure this
  record claimed, reproduced from scratch. The first invocation came back `UP-TO-DATE`, and a cached
  result is not a green run, so it was re-run with `--rerun-tasks` rather than accepted;
  `sh tools/verify-setup.sh` was re-run too: **PASS** (11 docs reachable, four-host parity intact).
  *(The 1044 in the header of this section is the count AFTER the flag below was discharged; this
  bullet records what the re-audit itself saw.)*

**One flag from this pass — the second arm's GATE had no assertion — discharged in a SEPARATE pass,
and each half verified by breaking it.** The arm is device-proven, but *indirectly*, and by a test
whose subject is direction rather than register: `ChromeLanguageDeviceTest` drives the Urdu-script
utterance the demo script maps to a `UR_SCRIPT` reply and asserts the reply node's
`layoutDirection == Rtl`, and `TurnReply` resolves that direction from `reply.language`
(`AuroCopilotScreen.kt:342`), so the assertion fails on English and passes on Urdu-script. What
nothing asserted was the **gate**: `CommandTurnProcessorTest:191` passes `Language.ROMAN_UR`
explicitly, i.e. it exercises the *first* arm, and no test drove a turn with `language = null`
against a decoded non-EN intent — so deleting the `takeIf` would have re-admitted the
rejected-intent EN filler with every JVM test still green, the arm working for valid decodes while
nothing noticed the coercion had returned. This is a `DESIGN CLARIFICATION`, **not** an
`ARCHITECTURE BLOCKER`: no frozen boundary, wire shape or module edge is involved and the shipped
behaviour is correct. It is deliberately left unfixed by the pass that found it — a fix belongs in
its own pass, so the audit keeps describing the diff it actually read — and then fixed in the one
below.

Three tests now pin it, in `CommandTurnProcessorTest`:

- `a typed turn with no caller language is answered in the register the model decoded` — the
  shell's exact call shape, `process(sessionId, text)`, driven through the real decoder.
- `the caller's register still wins over the decoded one` — the precedence claim, which an
  `intent.language ?: language` implementation would get backwards.
- `a rejected decode's language is NOT adopted - the reply falls back to english` — the gate.

**The third one's honesty matters: the shape it feeds is one the current decoder cannot emit.**
`SlmOutputDecoder.rejectedIntent` hardcodes `language = Language.EN` as the filler, so today the
gate is unobservable through the production path and dropping it changes nothing. But the port's own
contract — `LocalModelProvider.generate`: *"PARSED … or REJECTED"* — says nothing about the
filler's **value**, so the assertion is made at the port, where the gate is written, rather than
resting on a decoder-specific coincidence. That limit is restated under "not claimed".

**Both halves were verified by breaking them, one at a time** (ADR-040 D7's discipline), and each
break failed exactly the test that pins it and nothing else:

| Break | The one failing test | The other two |
|---|---|---|
| `route(intent, language, …)` — the arm removed, i.e. the pre-fix code | `a typed turn with no caller language …` | pass |
| `route(intent, language ?: intent.language, …)` — arm kept, gate removed | `a rejected decode's language is NOT adopted …` | pass |

Two breaks, two distinct failures, no overlap. A guard nobody has watched fail is a guard nobody has
shown to work, and the two halves of D8's arm are now each pinned by a test that fails when that
half — and only that half — is removed. The gate was then re-run at 1044 with `--rerun-tasks`
(0 failures, 70/70 executed) and `verify-setup.sh` re-run clean.

**Full device suite after the D8 fixes — 38 tests, 0 failures** (up from 4 failures before: the
language defect and the two text-marker defects). The four classes this rung had to repair —
`ChromeLanguageDeviceTest`, `ConfirmationPressDeviceTest`, `ShellOnDeviceProofTest` (each failing for
a *different* reason, only one of which was P3's own) — are green, and the rung-27 baseline of 38
device tests is unchanged.

**Re-run 2026-09-23 on the post-D8 tree (all JVM-side changes included) — 38 tests, 12 classes,
one failure on the first pass, then green.** The evidence question NEXT_PLAN §1.4 raised — whether
the recorded 38/0 covered the D8 `:agent` fix — is settled by running it: **11 of 12 classes passed
on their first invocation**; `AccessibilityDeviceTest` failed once with
`IllegalStateException: No compose hierarchies found in the app` at `AccessibilityDeviceTest.kt:94`,
its class running **first on the cold emulator** — the activity's first composition had not landed
when the assertion fired — and **passed unchanged on an immediate re-run**, with
`memory_scopes|announced=3/3` in the proof log both conceptually and on the record. This is the
known cold-first-run race the rung's own `waitUntil`-based siblings do not have (they poll; this
class asserts directly), it reproduced zero failures on re-run, and it is recorded here rather than
silently retried away — with the cold-start hardening named as follow-up work, not folded in
post-verdict. Everything else was first-pass green on the same boot:

- **The layout guard's four measurements reproduced EXACTLY** — launch **235.46dp**, mic-card +
  turn **127.86dp**, pending confirmation **99.21dp**, expanded card **27.95dp** — byte-for-byte the
  numbers in D4's table, on a fresh boot.
- **P1's and P2's deferrals are discharged by this run**: `PushToTalkDeviceTest` green
  (`MIC_PERMISSION|deniable|requestLaunches=1`, `MIC_PERMISSION|blocked|settingsLaunches=1` — both
  decisions observed through the D5 seam), `ChromeLanguageDeviceTest` green
  (`TURN_DIRECTION|ur_script_under_en_chrome|layoutDirection=RTL` — the register arm's device
  evidence, and `CHROME_LANGUAGE|toggle|label=مائيك`). The ADR-048/ADR-049 "NOT RUN" caveats are
  therefore no longer current; discharging them is each record's own amendment to make.
- **The typed-turn proof on the post-D8 chain**: `TYPED_TURN|utterance_on_surface=true|reply_present=true`,
  badge logged `no command yet`-absent — the reply-register arm behaved on device.
- One boot, 12 single-class invocations (the handoff's one-class-per-invocation rule),
  `Automotive_1408p_landscape_with_Google_Play` API 35, `swiftshader_indirect`, no snapshot.

## Not claimed

- **The confirmation state shows most of one turn, not all of it.** Its floor is 99dp and it measures
  99.21dp, while a whole conversation card measures 111dp — so the newest turn's last few dp are
  clipped exactly when the driver is mid-decision and most needs the context. This is an **open
  limitation recorded rather than fixed**: reclaiming those 12dp means either shrinking the
  confirmation prompt below legibility or taking the 76dp touch targets ADR-029 requires of its two
  buttons, and this rung chose to keep the affordance and state the cost. The floor is a tripwire
  against regression, **not a claim that 99dp is comfortable.**
- **The mic-card state was given the default floor in the first draft and failed at 127.86dp.** The
  correction is a third floor, not a lowered default — but the fact that the first attempt got the
  state's cost wrong is recorded rather than tidied away, because it is the reason the states are a
  closed enum.
- **The mic-card test's wait marker was wrong TWICE before it was right.** The first draft waited on
  `"Done — "`; the second on the capability name `"hvac temperature control"`, reasoning from
  `TurnResponder.commandVerified`'s rendering. **The second also timed out, and the semantics dump
  showed the reply is not the verified family at all** — it is `"That isn't something I can do yet."`
  (`TurnResponder.unsupported`, routed from a CAPABILITY_ERROR), so the capability name never reaches
  the surface. The wait is now on the **utterance**, which is the one text the test controls and the
  only one rendered regardless of the reply family. Two wrong markers for one wait is the useful
  lesson: on this image the reply's *text* is a function of an outcome family the image does not
  grant, and only the utterance is unconditional.
- **The reply family this image produces is `unsupported` (CAPABILITY_ERROR), not the policy `DENIED`
  the handoff predicted.** The semantic outcome — that no verified-success wording can appear on this
  AVD — is the same either way, and rung 27's reasoning (assert ARRIVAL, not outcome) still holds.
  But the *specific* claim "ADR-038 measured DENIED here" is not what this run observed for this
  turn, and the ADR says what was actually seen rather than restating the earlier record.
- **The emulator's screen geometry is one data point.** This guard answers the default 1408×792
  automotive window; a different panel size or density is a different question it does not answer.
- **The §20 `AGENTIC_CHECKPOINT` scope has no a11y label wired — deliberately.** Nothing consumes a
  checkpoint (ADR-035 D7), so its switch is not on the surface at all and
  `AccessibilityDeviceTest` asserts it **absent**. A description for a control that does not exist
  would be dead metadata.
- **No screenshot, contrast-ratio or visual-regression measurement,** and no TalkBack utterance was
  observed — the proofs assert the semantics tree, i.e. that the label reaches the node, not how a
  screen reader chooses to speak it.
- **The Urdu translations for P3's new strings are structurally key-complete but not reviewed by a
  native speaker** — the same standing caveat ADR-049 carries, now over more keys.
- **The icon is not reviewed by a designer,** and its legibility at launcher size is reasoned rather
  than measured.
- **The gate's assertion feeds a shape the current decoder cannot produce.** A terminal REJECTED
  decode's language is hardcoded `Language.EN` (`SlmOutputDecoder.kt:186`), so the test that pins
  the gate constructs that shape at the **port** (`LocalModelProvider.generate`) rather than through
  `SlmOutputDecoder`. That is deliberate — the gate is written against the port's contract, which
  says nothing about the filler's value — but it is stated rather than implied: the test pins the
  *decision*, and it does not claim the decoder can emit its input. No device proof of the gate
  exists either; the device proof covers the valid-decode half.
- **The second arm reaches the shell's text path only.** The §13.2 confirmation spine
  (`processConfirmationInternal`) does not take it, and correctly so — a CONFIRM/DENY answer is never
  decoded into an `Intent`, so there is no register to adopt; a NOT_A_CONFIRMATION answer falls
  through to `runTurn` and does. Recorded because "the register is inferred" would otherwise read as
  a whole-pipeline claim.
- **No ACR**: no frozen boundary, wire shape, module edge, or production dependency set moved. The
  rung's own work is additive and optional-by-construction, and the deterministic core — `:domain`,
  the executor chain, policy, verification — is untouched. **D8 is the one change outside that
  description**: it alters `:agent`'s reply-register selection, a behaviour fix rather than an
  addition, and the reason it is still not an ACR is D8's argument (a fix against frozen text, with
  no public signature, wire shape or module edge moved) rather than the "purely additive" argument
  that covers the rest of the rung.
