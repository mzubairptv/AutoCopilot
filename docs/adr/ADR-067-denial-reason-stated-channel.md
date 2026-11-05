# ADR-067: Port-ladder rung 3 closed — the denial reason reaches the driver on a stated channel (`CommandResult.Denied` → the badge and its spoken state, three reasons, six resources, two locales)

> **Amended by ADR-131 (2026-11-03):** "the reply text is untouched" no longer holds. `TurnResponder.denialReply`
> also reads the taxonomy member, for a denied write with a known capability.
>
> **Amended by ADR-132 (ACR-G1, 2026-11-04):** the shipped shell can now produce
> `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`, so its wording is reachable there.

- **Status:** Accepted (2026-09-30). **The second and final arm of the `aaos-permission-tiers` port
  (car-api-hello-world).** ADR-066 landed the taxonomy inside `:domain` and produced it on the frozen
  policy path; it stopped there on purpose, recording the driver-facing half as a shell rung of its
  own, because **ACR-C's condition 4** (`docs/adr/PORT_ACR_DRAFTS.md`, user-resolved 2026-09-29)
  requires the diagnosis to be fed through a **stated channel** rather than invented at the surface.
  This rung is that channel. **Port 3 is complete with it**, and its other half — ACR-D's
  per-permission on-device audit schedule — stays parked and is still not owed from this port.
- **Amends two recorded texts, and says so rather than quietly disagreeing with them.** ACR-C's
  condition 4 names the *live-activity-state* precedent as "the shape to copy" (ADR-051 D2's
  `UiTurnPhase`, ADR-064 D1's driving mode), and ADR-066 D3 repeated that expectation. This rung
  carries the reason on the **turn's outcome** instead. That is a deliberate deviation from the
  literal wording of a decided record, so **D1 argues it, and both records now carry the amendment**
  (a note under ACR-C condition 4; an amendment to ADR-066 D3). The requirement condition 4 actually
  states — not invented at the surface — is met; the specific carrier it guessed at is not the one
  that fits this fact.
- **The ACR question: NO ACR, on the five mechanical checks.** No frozen doc touched; **no wire shape
  changed** (`PolicyDecision` is untouched — the taxonomy is *recomputed* rather than carried on it,
  which is the whole point of D2); no module edge moved (`:aaos-shell` already names `:domain` types
  — its `PlatformShellPermissionState` implements `PermissionState`, and the screen already imports
  `Language`, `UxMode`, `VerificationState`); no dependency set moved; no tool catalog entry and no
  policy path changed (the executor's decision logic is byte-identical; only what it *keeps* from a
  denial changed).
- **Why this rung exists.** ADR-066 produced a closed three-member taxonomy and recorded, under *Not
  claimed*, that **nothing in the installed app reads it** — its audit finding F2. A taxonomy with no
  production consumer is a table, not a diagnosis: the driver still saw "DENIED", which is the
  P1-class defect the taxonomy was built to remove. This rung closes F2 with a consumer, and the
  consumer is the driver.

## Decisions

### D1 — The channel is the turn's outcome: which fact, and which shape

The reason rides the outcome of the turn that was denied: `CommandResult.Denied` gains the typed
reason, `UiCommandOutcome.DeniedOutcome` carries it, and the badge and its spoken state description
word it. Three arguments, because condition 4 named a different shape:

1. **The fact is a settled per-turn fact, not live activity state.** A denial is known exactly and
   completely at the point the chain settles, and it is *about that turn*. The two live-activity
   precedents are the opposite: `UiTurnPhase` exists because IDLE/IN_FLIGHT/FAILED changes **mid
   turn from a background thread** and carrying it through the mapper would either re-map state per
   token or show a stale phase (ADR-051's own argument); the driving mode is ambient vehicle state
   that can change with no turn at all, and P4 needed it to gate a control *while* the driver looks
   at it. A denial neither ticks nor changes behind the driver's back — it is resolved once, at the
   end of the turn it belongs to, and it stays true until the next turn settles. Putting it on a
   live channel would have meant a **second producer of the same fact** (the engine's step-4
   classification re-derived into a flow) plus a staleness window, to serve a value that cannot go
   stale in any way a driver could observe.
2. **Group reads make a single live "current denial" ill-defined.** This is the argument the live
   shape cannot answer: `GroupReadExecutor` fans a group read out over every readable capability and
   returns **one entry per member** (`GroupEntry.Denied(capabilityId, reason)`), so a single group
   read can produce *several distinct denials at once* — `PERMISSION_NOT_GRANTED` for one capability
   and `PERMISSION_STATE_UNKNOWN` for another is a normal outcome, not an edge case. A
   live-activity-state field holds one value; it would have to pick a winner, and any rule for
   picking one (first? worst? last?) states something the chain did not decide. The turn's outcome
   is the granularity the chain actually produces denials at.
3. **Condition 4's requirement is "stated, not invented", and that is what this is.** Nothing is
   synthesized at the surface: the reason is the chain's own classification, the surface only
   selects a resource for it, and §21/§22 still hold (structured reason in, resource-rendered text
   out — no member carries prose). What the surface can *never* do is claim a distinction the chain
   did not draw: an unclassified refusal arrives as `null` and renders the generic wording (D4).

**What would change this answer:** a surface that must state a denial's reason with no turn outcome
in scope (e.g. an ambient "why is this control disabled" indicator), or a second consumer needing the
reason in the same shape *outside* a turn. Either is the live carrier's case, and either is worth
doing then — with its own producer and its own staleness window named.

### D2 — The plumbing: recomputed at the outcome seam, because the wire cannot carry it

`CommandResult.Denied(decision, permissionDenial)` — a **required** parameter, not a defaulted one,
so a future deny site must state what it knows rather than silently inheriting a `null` that reads
like "no reason".

**Why it is not on `PolicyDecision`.** `PolicyDecision` is a WIRE type and its `denyReason` is spec
§7's frozen four (`POLICY_ERROR | PERMISSION_ERROR | CAPABILITY_ERROR | VALIDATION_ERROR`); ADR-066
settled that the finer taxonomy does NOT cross the wire. There is no field to read, and adding one
would be exactly the contract change ACR-C option (a) declined.

**Why re-deriving it is sound rather than a guess.** `classifyPermissionDenial` is a **pure function**
of `(VehicleCapability, PermissionState)`, and the executor owns both (it already passes the same
`permissionState` into `policy.evaluate`, and the registry is its own field). So
`permissionDenialFor(decision, toolCall)` reaches the same member the engine classified at step 4,
with no hidden channel between the two. The coupling that makes it exact — *step 4 is the only
emitter of `PERMISSION_ERROR` in `:domain`, and it denies exactly when the classification is
non-null* — is stated here and held by tests: `DenyReasonTest` pins the classifier over the whole
protection-level × permission-state matrix, and `CommandExecutorTest` pins the member reaching this
seam against an explicit expectation per scenario. (Both are *tests*, not construction — ADR-066's
F1 and this rung's own audit F2 are the same lesson twice, so the KDoc says which it is.)

**The direction that matters is the fail-safe one.** The guard is an early return: a decision whose
wire reason is anything but `PERMISSION_ERROR` produces `null` *before* any classification runs, so a
capability or validation denial can never wear a permission taxonomy member. The residual in the
other direction is named in F3.

**The name is `permissionDenial`, not `denyReason`** (audit F1): `denyReason` is the wire field one
property up, and a field called `denyReason` holding a `DenyReason` would make `denied.denyReason`
and `denied.decision.denyReason` read as one fact in two spellings — at precisely the seam this rung
exists to keep the two vocabularies apart.

### D3 — `:ui` carries it as a parameter, not as prose

`UiCommandOutcome.DeniedOutcome` stops being a `data object` and becomes
`data class DeniedOutcome(val reason: DenyReason?)`. `:ui` is L1 presentation and its model is
**not** a wire object (ADR-025 D1: no `schemaVersion`), so naming a `:domain` type here is the same
move `UiScreenState` already makes with `VerificationState`, `Language` and `Value`. The field holds
the structured member and never a display string; the wording lives in `res/` (D4).

`verified` stays `false` for every arm, so the new arm cannot claim success by construction — a
denial is not a result, whatever its reason.

### D4 — The surface: four wordings per channel, six new resources, both locales

Both shell channels resolve per reason — the visible badge (`verificationBadgeLabel`) and the spoken
state description (`verificationStateDescription`, attached as `stateDescription`) — through an
exhaustive `when (outcome.reason)`, so a new taxonomy member is a **compile error in both places**
rather than a denial that silently wears the wrong (or no) explanation:

| Reason | Visible badge | Spoken state description |
|---|---|---|
| `PERMISSION_NOT_GRANTED` | DENIED — permission not granted | denied: the permission is not granted — you can grant it in Settings |
| `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` | DENIED — needs a privileged install | denied: this build is not privileged for this capability |
| `PERMISSION_STATE_UNKNOWN` | DENIED — permission state unknown | denied: the permission state could not be determined |
| `null` (capability / validation) | DENIED *(unchanged)* | denied by policy *(unchanged)* |

Three properties are deliberate:

- **The generic wording is reserved for an unclassified refusal.** A named reason may never fall back
  to it — asserted, not assumed (D5). The two facts are different: "denied, and here is what you can
  do about it" versus "denied, and this taxonomy has nothing to say about why".
- **`PERMISSION_STATE_UNKNOWN` is not worded as a refusal the driver caused**, and not as a grant.
  The member exists precisely because absence is not a denial anyone can act on (ADR-066 D1); it
  would be undone at the surface by reusing the not-granted sentence, which invites a driver to hunt
  for a setting that is not the problem.
- **`PERMISSION_REQUIRES_PRIVILEGED_INSTALL` gets a wording although the shipped shell cannot
  produce it** (ADR-066 F3: `PlatformShellPermissionState` answers the privileged question as unknown,
  so a device shows `PERMISSION_STATE_UNKNOWN`). The classifier must classify a `false` when a source
  reports one, and the wording is pinned by test — the alternative is a member whose surface meaning
  is decided later, by whoever first has a `false` in hand.

The six new strings are covered by the existing ADR-049 guards without extension: `:aaos-shell`'s
no-hardcoded-literal sinks, the en/ur key-parity check, and the no-dead-string scan (`ShellStringResourceGuardTest`).
The Urdu entries carry the file's standing **not native-reviewed** caveat.

### D5 — The proof, and three falsifications

Three seams, because the reason crosses three and each can drop it independently:

- **`:tooling`** — `CommandExecutorTest` gains three cases: the member per (protection level ×
  permission state) scenario — driver refusal, undetermined DANGEROUS, unprivileged
  `SIGNATURE_PRIVILEGED`, undetermined `SIGNATURE_PRIVILEGED` — with the wire reason asserted to stay
  `PERMISSION_ERROR` in **all** of them and the three members asserted to stay **distinguishable** (a
  regression that collapsed them would still satisfy "was it denied?"); the same member on the
  **read** branch (the second production site of a denial); and `null` for a capability denial.
- **`:ui`** — a new `UiStateMapperTest` case drives every `DenyReason` member across the mapper and
  asserts it arrives as itself, plus `null` for the unclassified refusal. This test exists because
  the shell's own tests **cannot** catch a drop here: they build a `DeniedOutcome` by hand, so a
  mapper that discarded the reason would leave three green shell test files above it.
- **`:aaos-shell`** — one new case per channel, each asserting **both** the per-member mapping
  explicitly *and* distinctness, because either alone is passable by a wrong `when`: distinctness
  survives a **swapped pair** of branches, and the explicit mapping is what catches the swap.

**Falsified, not asserted.** Three probes, each reverted and re-run clean, under `--rerun-tasks`:

| Probe | Result |
|---|---|
| neutralize the classification in `permissionDenialFor` (always `null`) | `:tooling` 114 run, **exactly 2 failed** — the two new member cases, and nothing else |
| drop the reason at the mapper (`DeniedOutcome(null)`) | `:ui` 16 run, **exactly 1 failed** — the new seam case |
| swap two reasons in **both** shell channels | `:aaos-shell` 66 run, **exactly 2 failed** — one per channel |

## Results

- `./gradlew test :aaos-shell:testDebugUnitTest --rerun-tasks` — **1192 tests, 0 failures, 0
  errors** against ADR-066's 1186: **+6**, reconciling exactly as `:tooling` 111 → **114** (3 seam
  cases), `:ui` 15 → **16** (the crossing case) and `:aaos-shell` 64 → **66** (2 per-reason wording
  cases), with every other module unchanged. The count reports **1126 JVM + 66 `:aaos-shell`**,
  totalled across both result directories (ADR-037's counting correction).
- `:aaos-shell:compileDebugAndroidTestKotlin` — **green**. The instrumented sources are not part of
  the JVM gate, and one of them pattern-matches this arm (`RealSlmAttemptDeviceTest` maps
  `CommandResult.Denied` into a device-proof string), so the build was checked rather than assumed.
- `sh tools/verify-setup.sh` — **PASS**.
- Boundary guards unaffected and green: no build-script edit, no module edge, no dependency set, no
  catalog entry, no wire object, so neither `ModuleBoundaryTest` (including ADR-065 D8's declared-set
  guard) nor `SlmEngineBoundaryTest` is touched by this diff.
- **No ACR** — the decision was ACR-C's (2026-09-29); this rung implements its condition 4 and
  deviates from the *carrier* it guessed at, amendment recorded in both places (D1).

## Audit pass

The guardian role was run as a separate pass over this diff against the freeze doc, the contract
spec, the smell list and the ADRs. Verdict: **CLEAR TO PROCEED** — no blocker, no boundary violation
— with four findings, dispositioned here rather than absorbed:

- **F1 — a field that would have conflated the two vocabularies.** `CommandResult.Denied`'s new field
  was first named `denyReason`, one property below `decision.denyReason` (the frozen wire
  `ErrorType`). Renamed to `permissionDenial`, and the KDoc records why the name is not free. Fixed
  in the same pass that found it, before commit.
- **F2 — a KDoc overclaim of exactly the ADR-066-F1 kind.** The helper's KDoc first said the test
  "pins the member against the engine's own sentence". It does not: it pins the member against an
  **explicit expectation**, and the classifier's agreement with `computeGrantability` is by *test*,
  not by construction. Rewritten to say what is true. This is recorded rather than quietly fixed
  because it is the **second time in two rungs** the same claim was written by the same author one
  paragraph away from the record that names it — evidence that the rule needs re-stating at the
  point of writing, not recalling from the last review.
- **F3 — the residual, named rather than papered over.** The surface's specificity depends on "step 4
  is the only emitter of `PERMISSION_ERROR` in `:domain`" staying true; if a future step emitted one
  without a classification, `permissionDenialFor` returns `null` and that denial would render the
  **generic** wording. **Bounded, not made structural**: the worst case is a *less* specific
  sentence — never a wrong member, never a success claim — and a `require` on the deny path would
  trade a wording regression for a thrown exception on a fail-closed path, which is the wrong trade.
  The next step that emits `PERMISSION_ERROR` is the point at which this is re-checked, and the
  tooling seam test is where it would show up.
- **F4 — the layout guard, reasoned about rather than re-measured.** The three new badge wordings are
  strictly **longer** than the "DENIED" they replace, so they can wrap where it did not; the only
  layout-measured state that renders a denial is MIC_CARD, and on a stock image that turn refuses
  with `CAPABILITY_ERROR` → `permissionDenial = null` → the **unchanged** generic wording. No floor
  is therefore expected to move. Stated as the reasoning it is (from the states the guard sets), not
  as a measurement — see *Not claimed*.

## Not claimed

**No device run for this rung.** The instrumented sources were compiled, not executed: the layout
floors were not re-measured (F4 gives the reasoning, not a number), and no device was asked to render
the three new wordings, so **whether the longer badge wraps to a second line in a real denied state is
unverified** — that is the first thing the next device pass should answer. **The reply text is
untouched**: `TurnResponder.denialReply` still routes off the frozen wire reason, so the typed and
spoken *reply* still gives the same sentence it did before this rung; what changed is the badge and
the badge's spoken state description. Widening the reply's wording is a different change in a module
with no resource pipeline (the shell cannot localize `:agent`'s prose), and it is deliberately not
started here. **The wider taxonomy is still not implemented**: the three adapter-side reasons
(`PERMISSION_NOT_DECLARED`, `CAPABILITY_ABSENT_ON_IMAGE`, `VALUE_OUT_OF_RANGE`) have no producer
until the `:vehicle-integration` boundary classifies car-API exceptions, so the surface renders only
what the taxonomy can name, and such a refusal renders the generic wording today. **The group-read
path is still unplumbed**: `GroupEntry.Denied` carries the wire `ErrorType` and no taxonomy member
(D1 argues *from* the group read's multi-denial shape that the turn outcome is the right carrier —
wiring the group read's own denial surface is a separate, unstarted rung, and this ADR does not
claim it). **`PERMISSION_REQUIRES_PRIVILEGED_INSTALL` is still unreachable through the shipped
`PlatformShellPermissionState`** (ADR-066 F3) — its wording exists and is pinned by test, but a
device shows UNKNOWN. **The Urdu strings are not native-reviewed** (the standing caveat), and the
`"EN"`/`"en"` split stays declared, not resolved. No frozen boundary, wire shape, module edge,
dependency set or policy path moved — **no ACR**.
