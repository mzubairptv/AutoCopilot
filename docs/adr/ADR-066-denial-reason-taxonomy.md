# ADR-066: Port-ladder rung 3 — the denial-reason taxonomy: preserving WHY a permission denial happened, inside `:domain`, without widening spec §7

> **F3 amended by ADR-132 (ACR-G1, 2026-11-04):** the shipped shell now answers `systemSignedOrOemAllowlisted` from
> the platform, so `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` has a producer on the installed app.

- **Status:** Accepted (2026-09-30). **Port-ladder rung 3 — the `aaos-permission-tiers` port
  (car-api-hello-world), its internal-mapping arm.** It implements the code half of **ACR-C**, which
  the user resolved on 2026-09-29 (`docs/adr/PORT_ACR_DRAFTS.md` §ACR-C, **option (b)**). The port's
  other half — ACR-D's per-permission on-device audit schedule — stays parked and is **not owed from
  this rung**; this rung is not a partial delivery of it, it is the other, independent half.
- **The ACR question, ruled rather than argued: NO ACR — and this rung is unusual in that the
  decision was already taken.** ACR-C's entire content was the fork "widen spec §7's closed reason
  vocabulary, or keep the taxonomy `:domain`-internal and map it exhaustively onto the frozen set?",
  and the answer was recorded as **option (b)**. This document therefore does not re-open the
  decision; it *implements* it and records what the ACR could not have known when it was written —
  what the taxonomy looks like once written against this tree, which of its members the tree can and
  cannot produce today, and where the reason actually goes. The four mechanical checks still hold:
  **no frozen doc touched, no wire shape changed, no module edge and no dependency set moved, no tool
  catalog entry and no policy path changed.**
- **Why this rung exists at all.** The frozen policy path collapses every permission denial into one
  `ErrorType.PERMISSION_ERROR` with one generic sentence, and that loses the single distinction the
  reference material was ported *for*: car-api-hello-world's two failure signatures (`permission is
  null` vs `requires android.car.permission.X`) are different user problems with different fixes, and
  a denial that cannot tell them apart is, in the words of ACR-C, the P1-class defect — **a refusal
  the driver cannot act on**. The engine already computed the distinction; it discarded it at step 4.
  This rung stops discarding it.

## Decisions

### D1 — What the taxonomy is, and the four things it deliberately is not

`DenyReason` is a closed enum of three members, each of which supplies its own spec §7 mapping through
its constructor parameter `errorType` — so a member cannot arrive without one, and an unclassified
member is a compile error rather than a `when` whose `else` quietly absorbs it:

| Member | The situation | Who can fix it |
|---|---|---|
| `PERMISSION_NOT_GRANTED` | a `DANGEROUS` permission the app declares and the platform reports as **explicitly not granted** | the driver, in Settings — and only the driver |
| `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` | a `SIGNATURE_PRIVILEGED` capability whose grant needs a platform-signed / OEM-allowlisted install (a regular debug install lands here **by design**) | packaging — nothing the driver can do |
| `PERMISSION_STATE_UNKNOWN` | the permission state could not be determined (absent, or the platform answered "unknown") | nobody yet — the state is absent, not negative |

`PERMISSION_STATE_UNKNOWN` is the load-bearing member for a fail-closed core: **absence is not a
denial anyone can act on, and it is emphatically not a grant.** It exists so that "we don't know" has
its own name instead of being reported as either of the other two.

What it deliberately is not:

1. **Not a wire type, and not a contract change.** It carries **no `schemaVersion`** (ADR-015's
   scope: that is for cross-boundary objects). Spec §7's `PolicyDecision.denyReason` stays its frozen
   four, and every member maps onto **one** of them through `errorType`.
2. **Not a second decision path.** `classifyPermissionDenial` returns `null` on exactly the states
   `computeGrantability` returns `true` for, so it cannot allow anything the frozen rule denies or
   deny anything it allows. This is asserted as a matrix over the whole product of protection levels
   and `true`/`false`/`null` permission states.
3. **Not Kotlin-`internal`.** The ACR's word "internal" is about the **wire**, not about visibility,
   and the distinction is load-bearing for the rung that follows: `:aaos-shell` already names
   `:domain` types today (its `PlatformShellPermissionState` implements `PermissionState`), so a
   Kotlin-public enum in `:domain` is exactly what lets ACR-C's stated-channel condition (D3) be
   satisfied later **with no wire change and no new module edge**. Marking it `internal` would
   pre-empt the surface rung's design in the name of a decision the ACR did not make.
4. **Not a parsing surface.** Nothing parses a `DenyReason` from a string, so there is no
   "unknown value coerced to a default" failure mode to guard (spec §0 is not in play). The closed
   set is instead pinned by a test over `DenyReason.entries`.

### D2 — The adapter-side members, named rather than discovered later

Three denial reasons a driver will eventually meet are **absent on purpose**, because nothing in this
rung can produce them and adding a member with no producer is the speculative-surface mistake this
repository has recorded twice (ADR-035 D7, ADR-042 D3):

- **`PERMISSION_NOT_DECLARED`** (the platform's `permission is null`): needs the
  manifest-declaration fact, which `PermissionState` does not carry — its `null` means **unknown**,
  not **not declared**.
- **`CAPABILITY_ABSENT_ON_IMAGE`** and **`VALUE_OUT_OF_RANGE`**: produced by classifying the car
  API's own exception text at the `:vehicle-integration` boundary, where that text exists. That
  boundary is the only place `android.car` lives, so it is the only place that can classify them.

They land with the boundary-classification pass that can actually produce them, and the type's KDoc
names them so the gap is visible rather than discovered.

### D3 — Where the reason goes, and where it does not

The reason rides the engine's existing **structured-logging seam**: step 4 sends
`"... — $denial"` through `internalDetailSink`, and the wire decision still carries
`ErrorType.PERMISSION_ERROR`. Two consequences are stated rather than left to be found:

- **No member carries driver-facing prose.** Phase 0.5 §21/§22 require *structured reason in,
  resource-rendered text out*; the detail string is a diagnostic for a log, and the member names are
  what a later renderer switches on.
- **The stated channel is a shell rung of its own.** ACR-C's condition 4 is explicit that the
  driver-facing diagnosis must ride a **stated channel** — the live-activity-state precedent (ADR-051
  D2 for the turn phase, ADR-064 D1 for the driving mode) — not be invented at the surface. This rung
  produces the structured reason and stops there; it does not render it, and it does not add a
  `UiScreenState` field.
  **Amended 2026-09-30 (ADR-067 D1):** the shell rung has landed, and the carrier it chose is the
  **turn's outcome**, not live activity state — a denial is a settled per-turn fact (it neither ticks
  nor changes behind the driver), and a group read legitimately produces *several distinct denials at
  once*, which no single live value can hold. Condition 4's requirement — stated, not invented at the
  surface — is met; the precedent named here was the shape the ACR guessed at, and the same note is
  carried under condition 4 in `PORT_ACR_DRAFTS.md` §ACR-C.

### D4 — The proof, and the falsification

Two test tracks, because the two claims are different claims:

- `DenyReasonTest` pins the **taxonomy's own** properties: every member maps into §7's frozen set
  (so the vocabulary is narrower than the wire, never wider), every member maps to
  `PERMISSION_ERROR`, the closed set is pinned, the three denial kinds are **distinguishable** (not
  merely present — a regression that collapsed them would still satisfy a "was it denied?"
  assertion), the `null` state is named unknown rather than reported as a driver's fault, and the
  classifier agrees with `computeGrantability` across the full matrix.
- `PolicyEngineTest.permissionDenialsAreDistinguishableAtTheLogSeamWhileTheWireStaysFrozen` proves
  the **producer path** at the engine level: a driver's refusal, a non-privileged install and an
  undetermined state reach the seam as three distinct details, each naming its own member, while
  `decision.denyReason` stays `PERMISSION_ERROR` in all three cases. This is what makes the taxonomy
  more than a table in `:domain` — the frozen policy path actually emits it.

**Falsified, not asserted.** Collapsing the classifier's `null` state onto `PERMISSION_NOT_GRANTED`
— i.e. undoing the whole point of the third member — fails exactly three tests and no others:
`the three permission denial kinds are distinguishable`, `an unknown permission state is denied and
named as unknown`, and the new engine-level seam test. The probe was reverted and the tree re-run
clean. The engine test catching it is the evidence that the seam assertion is a real guard rather
than a tautology over the classifier.

## Results

- `./gradlew test --rerun-tasks` — **1186 tests, 0 failures, 0 errors** against ADR-065's 1176:
  **+10**, reconciling exactly as `:domain` 193 → **203** (`DenyReasonTest` 9, plus 1
  `PolicyEngineTest` case), with every other module unchanged. `:aaos-shell` stays 64, so the JVM
  figure moves 1112 → **1122** and the count reports `1122 JVM + 64 :aaos-shell = 1186`, totalled
  across both result directories (ADR-037's counting correction).
- `sh tools/verify-setup.sh` — **PASS**.
- Boundary guards unaffected and green: no build-script, module-edge, catalog or wire change, so
  `ModuleBoundaryTest` (including the `:memory`/`:rag` purity and dependency-set guards) and
  `SlmEngineBoundaryTest` are untouched by this diff.
- **No ACR.** The decision was ACR-C's, taken 2026-09-29 by the user; this rung implements it.

## Audit pass

The guardian role was run over the Plan B diff against the freeze doc, the contract spec, the smell
list and the ADRs. Verdict: **CLEAR TO PROCEED** — no blocker, no boundary violation — with three
findings, dispositioned here rather than absorbed:

- **F1 — a documentation overclaim.** `classifyPermissionDenial`'s KDoc said it agrees with
  `computeGrantability` "**by construction** and by test". It is not by construction: the two are
  independent `when`s and they agree *because a matrix test says so*. Fixed — the KDoc now says what
  is true, and records *why* they are two implementations rather than one delegating to the other
  (a differential check fails on a wrong edit in either, where delegation would only propagate it).
  The finding matters because "by construction" is the kind of claim that retires the test in a
  reader's head.
- **F2 — the seam has no production consumer, and cannot get one from outside `:domain`.**
  `internalDetailSink` is Kotlin-`internal`, so only `:domain` can install a sink, and nothing in
  `:domain`'s production sources does; the default is a no-op. So the reason is produced on the
  frozen policy path and observable **in tests**, but nothing in the installed app can read it yet.
  **Dispositioned, not hidden**: this is the deliberate staging D3 describes — the production channel
  is the surface rung's carrier, which does **not** go through this sink — recorded under *Not
  claimed* below. The finding is the reason that section is explicit about it.
  **CLOSED 2026-09-30 by ADR-067**: the taxonomy now has a production consumer — the shell's
  visible badge and its spoken state description, fed from `CommandResult.Denied` through `:ui` — and
  it is exactly the channel D3 predicted (the *outcome* carrier; see the D3 amendment above). The
  sink stays a diagnostic seam with a no-op default; the finding is kept, and not rewritten away,
  because the gap it named was real for one whole rung.
- **F3 — one member has no producer on the shipped shell path.** `PlatformShellPermissionState`
  (ADR-052) answers `systemSignedOrOemAllowlisted` with `null` for every capability, because
  allowlisting is a provisioning fact a runtime query cannot answer; so on the installed app the
  privileged arm classifies as `PERMISSION_STATE_UNKNOWN`, and `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`
  is produced today only by a source that can answer "no" — the deny-all demo binding
  (`DenyAllPermissions`), `MockPermissionState`, and any privileged-aware source. **This is the
  fail-closed answer, not a defect**: "we do not know whether the OEM allowlisted us" is true on a
  stock image, and recording "unknown" is correct. The member stays because the classifier must
  classify a `false` when a source reports one, and the condition that makes it reachable is named
  rather than left implicit.

Two smaller changes rode along in the same diff, both closing the ADR-036 loop rather than adding
behaviour: `DenyReason.kt` and `PolicyEngine.kt` now **cite ADR-066**, which exists as of this
document (the prior session deliberately cited no number, because code that cites a nonexistent ADR
is the exact defect ADR-065's blocker B1 recorded).

## Not claimed

**The reason has no production consumer yet** (F2 — **CLOSED 2026-09-30 by ADR-067**, recorded here
as written because the gap was real for one rung): it is produced by the frozen policy path and
observable at the structured-logging seam, but the seam's default is a no-op, `internalDetailSink` is
`:domain`-`internal` so no other module can install one, and the driver-facing channel ACR-C's
condition 4 requires is a **shell rung of its own** — which is where the reason becomes visible to a
human; **nothing on the shell renders or acts on `DenyReason` today**, and no `UiScreenState` field
was added. (ADR-067 answered it without this sink and without a `UiScreenState` field: the reason
rides the turn's outcome to the badge and its spoken state description.) **The three adapter-side reasons are not implemented** (D2) — `PERMISSION_NOT_DECLARED`,
`CAPABILITY_ABSENT_ON_IMAGE` and `VALUE_OUT_OF_RANGE` have no producer until the
`:vehicle-integration` boundary classifies car-API exceptions. **`PERMISSION_REQUIRES_PRIVILEGED_INSTALL`
is unreachable through the shipped `PlatformShellPermissionState`** (F3) — the privileged question
resolves to unknown on a stock image. **No device run**: the change is `:domain`-only and behaviour is
byte-identical on the allowed and denied paths (the same capabilities are granted and denied as
before — only the discarded reason is now kept), so there is nothing a device could add that the
JVM gate does not already cover. **ACR-D's permission audit stays parked** — no runtime permission's
request path was exercised, and no test grants a permission through a test-only helper (the ADR-048
lesson is inherited, not re-proven). And the taxonomy's completeness is bounded by what
`PermissionState` can express: a distinction that needs a fact the port does not carry belongs to the
boundary pass, not here. No frozen boundary, wire shape, module edge, dependency set or policy path
moved — **no ACR**.
