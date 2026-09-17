# ADR-037: The memory write path and the §20 persistence control

- **Status:** Accepted (2026-09-21)
- **Introduced by:** user direction — *"Build the memory write path and its consent model so the
  durable stores the shell constructs actually persist something across a restart"*, following an
  earlier turn in which a GETTING_STARTED claim that *"the app now remembers across restarts"* was
  audited and found **false** (no producer existed). Two scoping choices were put to the user and
  answered before implementation: **every persistence scope defaults to REVOKED**, and the sprint
  delivers **conversation writes plus gated preferences**.
- **Resolves:** the successor's work ADR-035 named and could not do — D7's *"deciding which turns and
  facts get recorded, and under what consent, is a distinct design decision this sprint deliberately
  did not take"* — and the gap this record's own ladder plan omitted (ADR-036's rungs list no write
  path; see D8, which amends it).
- **Amends:** ADR-036 (rung 21 gains the write path + persistence control; see D8). **Corrects no
  earlier decision** — but see D6, which REVERSES one: Sprint 20's choice to implement `clear()` as a
  write no longer holds, because this sprint's consent gate is what made it unsafe.
- **Source:** this record

## Background

### What was missing, precisely

Sprint 20 (ADR-035) delivered the storage rung: a byte-oriented `MemoryStorage` seam, a
`FileMemoryStorage` engine (temp file → `force(true)` → `ATOMIC_MOVE`), a versioned CRC-checked
codec, and four `Durable*` stores that **load from disk and never start empty**. It also recorded,
in D7, that this was *storage and not a feature*: no user-facing or agent-initiated writer existed,
conversation and vehicle memory had no writer at all, and the §28 demo's scenario-14 seed ran
against the in-memory default. So a shell that passed `filesDir` constructed durable stores that
were never written to: **no file was ever created, and nothing survived a restart.**

Two frozen texts govern the missing half:

- **Phase 0.4 §13:** *"The user must control memory persistence."* The store's own KDoc already
  restated this as *"the agent may propose a write but never performs one itself."*
- **Phase 0.5 §20:** *"Provide independent controls for: Conversation Memory / Preference Memory /
  Vehicle Memory / Diagnostics"*, with **view / clear / reset** available to the user.

§20's *view/clear/reset* half already exists — ADR-021 D1 realized the four scopes through the real
stores and a cross-module privacy-audit test proves each is deletable. What did not exist is the
**consent** half: nothing decided *whether* the app may record.

### The concurrent-edit reconciliation (stated because it affects how to read this record)

This sprint's diff was produced across **two editing passes running against the same working tree**
(this session and a parallel one). Both reached the same two conclusions independently — that
`clear()` is unsafe behind a consent gate (D6) and that ADR-035 D6's classpath premise was wrong
(recorded as a correction inside ADR-035 itself, not here) — and the tree was reconciled rather than
merged. At the time of writing, both gates are green on the reconciled tree. The decisions below are
the sprint's decisions, whichever pass typed them; where the reconciliation changed a decision's
shape (D6), that is called out at the decision.

## Decisions

### D1 — Consent is a per-store control that defaults to REVOKED and is never persisted

`MemoryPersistenceControl` (`:memory`) is the whole contract — one question, asked at the moment a
write would happen: *may this logical store be persisted?* `MemoryPersistenceSettings` is the mutable
state a control surface flips.

- **Keyed by the CLOSED `MemoryStoreId` enum**, so a scope that does not name a §19 logical store is
  unrepresentable, and an ungranted or unknown store answers `false` by construction rather than by
  convention. This is the spec §0 discipline (*closed enums reject unknown values, never coerce them*)
  applied to a privacy control.
- **Every scope starts revoked**, and `snapshot()` lists all four explicitly, so *"the user has not
  granted this"* is a stated fact rather than a missing entry a reader has to infer. This is the
  fail-closed invariant *"missing authorization → DENY"* applied to memory: an unwired composition
  root cannot persist by accident.
- **Consent is not persisted.** Re-granting after a restart is the privacy-correct default; a
  remembered "yes" would mean the app resumed writing to disk on the strength of a decision made in a
  previous process. The cost is stated rather than hidden: the driver re-grants after each restart,
  and the shell's control surface is the only way to do it.
- **Diagnostics is not a scope here.** `agent_checkpoint_store` is a §19 logical store but nothing
  consumes a checkpoint (ADR-035 D7), and the §20 *Diagnostics* scope is the `:safety` audit log
  (ADR-021 D1) — a control that governed nothing would be a switch with no effect, so the L1 surface
  offers only the three stores a pipeline actually wires (D7).

### D2 — The gate is enforced at the byte seam, so no store can reach disk without it

`ConsentGatedMemoryStorage` decorates `MemoryStorage`. Every durable store in `:memory` writes
through that seam and nothing else, so the gate is a property of the storage graph rather than a
convention each caller must remember — the same reason `MemoryStorage` owns atomicity instead of its
callers. Four stores, the codec and every call site are unchanged, and a future store inherits the
gate.

**A policy refusal is not a failure, and it is not silent.** `MemoryStorage`'s contract says a write
that cannot complete atomically must THROW and must never report success; a refusal by policy is a
different thing — nothing went wrong, the user simply has not granted the scope. §18's "atomic" is not
weakened (a store whose scope is revoked has no in-flight write to tear). The refusal is **counted**
(`refusedWrites`), so it is observable and a test can prove the gate engaged rather than the write
having vanished into a bug.

This is the **one sanctioned exception** to the durable stores' invariant *"a mutator returned
normally ⇒ disk reflects it"*, and it is named as such in `DurableMemoryStores`' KDoc: a failed write
still throws, and no other path may skip a write.

### D3 — Writes are gated; reads and deletion never are

Deliberately asymmetric, and the asymmetry is load-bearing in both directions:

- **Reads are ungated (§20 "view").** Data already on disk is the user's own, and withholding it
  would be a control that *hides* rather than protects. Gating reads would also cause **silent data
  loss**: a store constructed while revoked would start empty, and its first consented write would
  publish a full snapshot missing everything already on disk. Reads ungated, the working set always
  reflects what is stored, and a mid-session grant cannot lose history. `MemoryPersistenceGateTest`
  pins exactly this — and fails if anyone later "hardens" the gate by gating reads.
- **Deletion is ungated (§20 "clear"/"reset").** Revoking persistence is not an erasure request, and
  a gate that could block deletion would stand between a user and the destruction of their own data
  in precisely the state where they are most likely to want it. See D6, which is where this promise
  was initially false.

So a revoked scope means **"stop recording from now on"** — never *"forget"* and never *"show me
nothing"*. Existing data is removed only by the explicit deletion seams.

### D4 — The producer: both speakers, every completed turn, once per turn, for both channels

`ConversationRecorder` (`:agent`) appends the user utterance and the assistant reply after a turn
completes, carrying §12's fields (speaker, text, language/register, timestamp, session).

- **Every completed turn, including refusals and "not understood".** §12 exists for continuity —
  resolving "it", multi-turn commands, clarification loops — and those needs are not limited to turns
  that executed. "Aur kam" ("and lower") only resolves if the turn before it was recorded.
- **Only completed turns.** The hook wraps `process`/`processConfirmation` at their single public
  entry points, so a pipeline that threw records nothing: there is no reply to pair with the
  utterance, and a half-turn in memory is worse than none. Wrapping the entry points (rather than
  threading a call through the seven internal return sites) is what makes "exactly one record pair
  per turn" a structural property.
- **Voice turns inherit it through their delegate (ADR-026), so a spoken turn is recorded exactly
  once** — asserted, not assumed (`MemoryWritePathWiringTest`).
- **A turn below the ASR-confidence gate records nothing.** That path never opens a turn and answers
  with a repeat request; recording a misheard transcript as something the user said would put a
  fabrication into memory.
- **No intent summary and no entities are invented.** §12 lists both as optional; the one summary the
  outcome genuinely carries is recorded (a pending §13.2 confirmation names its tool:
  `awaiting_confirmation:<tool>`), and everything else stays `null` / empty rather than fabricated.
- **The stored utterance is what the user said, not the normalized form** — normalization is an L3
  pipeline stage and L3's own `ConversationManager` is what context assembly reads. L4 keeps the
  user's words.

### D5 — A persistence failure is disclosed, not propagated, and no §23 audit class is invented

If the store throws (disk full, unreadable payload, filesystem gone), the recorder **catches it and
keeps the turn outcome intact**. The command has already run and its verification is the success
authority; failing the turn would tell the driver a command failed when the vehicle actually moved —
a false negative strictly worse than the thing it reports.

But it must not vanish. Two options existed and the choice is recorded because it is a boundary
judgement:

- **Invent a §23 security event for "memory write failed".** Rejected: ADR-021 D4 states the audit
  vocabulary is CLOSED at §23's seven classes and *"no class beyond §23 is invented"*, and none of the
  seven describes this.
- **Disclose it to the presentation path** (chosen): `ConversationRecorder.lastWriteFailure`
  (session, speaker, and the exception's **class name only** — §22 forbids free text, and a message
  could carry user content), surfaced through `UiScreenState.memoryWriteFailure`. This is the pattern
  `RagKnowledgeSourceAdapter.lastResult` already uses for a non-fatal retrieval failure.

**Flagged rather than settled:** one could argue a memory write failure *is* security-relevant and
that §23 simply did not anticipate it, in which case the correct move is an ADR (or an ACR) to extend
the vocabulary — not silence, and not a private field. This record takes the conservative path
(no new vocabulary, real disclosure) and names the question so a later sprint can answer it
deliberately. `lastWriteFailure` names the MOST RECENT failure, not the first, and the test asserts
that explicitly.

### D6 — `clear()` is ERASURE: Sprint 20's uniform-mutator rule is reversed, with its cost stated

Sprint 20 made *every* mutator persist, including `clear()` — which therefore wrote an **empty
snapshot**. Behind this sprint's gate that became a defect: `clear()` is a WRITE, a revoked scope
refuses writes, so a user who revoked persistence could no longer destroy what was already stored,
and a restart would resurrect the "deleted" history. The privacy control made the privacy *reset*
unusable — found by a test, not by review, and fixed in the same pass.

`clear()` (and `clearAll()`) now **deletes the payload**, which the gate always passes through. The
`clear` contract as tests observe it still holds (*clearing leaves the store holding nothing*), and
§20's view/clear/reset is available in every consent state.

**The cost, stated because it is real:** `stores()` can no longer distinguish *"holds nothing"* from
*"was never written"*. Sprint 20's own note — *"the redundant write is a bounded cost on stores whose
size §20 already bounds"* — was trading that distinction for a uniform rule; the trade is now
reversed, and `DurableMemoryStoreTest` records the reversal where the original choice was tested.

This is the sprint's one reversal of a prior decision. It changes neither a wire shape nor a module
edge, so it is an ADR rather than an ACR — but it is called out prominently because ADR-035 D3 argued
the other way, and the argument it made was sound until consent existed.

### D7 — The L1 surface: independent toggles, a stored count, and a clear action

`UiScreenState` gains `memoryPersistence` (one row per **wired** store: the closed store key, a
display label, and the current state) and `storedTurns`; `:aaos-shell` renders a switch per scope,
the stored-turn count, and a Clear action.

- **Only wired scopes get toggles** (D1). Offering a control for `agent_checkpoint_store` would be a
  switch that governs nothing.
- **The control is visible at launch, before the first turn** — which is also where a restart shows
  its restored turn count, and therefore the only user-visible evidence that persistence works.
- **The count is §20's "view"**, read from the conversation store; **Clear is §20's deletion**, which
  works in every consent state (D3/D6).
- **Toggles take effect on the next write**: the gate is live, not resolved once at wiring time. The
  shell owns the settings object and passes it to the graph, so the control surface and the gate are
  the same state rather than two copies.

### D8 — This is rung 21's first half, recorded by amending ADR-036

ADR-036's ladder omitted the write path entirely; rung 21 was *"interactive shell: accept/deny +
error surface + language indicator"*. Per this record's own governance (*"new gaps found mid-ladder
are added by amending this record, not by silently inserting work"*), ADR-036 is amended: **rung 21
gains the write path and the §20 persistence control as its first half**, and keeps the interactive shell work as its remainder. Nothing is renumbered — rungs 22–28 are untouched.

### D9 — The accept/deny control submits WORDS, not verdicts

The shell's confirm/deny buttons call `processConfirmation` with the literal `"yes"`/`"no"` — the
same inputs a typed or spoken answer produces — so the button cannot be a second approval route.
Everything the §13.2 machine enforces therefore still applies to a press: the closed exact-match
classifier, the consume-once registry, and the re-drive from policy (never straight to execution).
The prompt is `UiConfirmationPrompt(toolName, argumentsSummary)` — **display-only by construction**,
because it has no field for a correlation id. The token stays in the shell, which is the only layer
that can submit it, so the L1 surface is *structurally* unable to synthesize an approval rather than
merely choosing not to. This is ADR-027's *one §13.2 authority per graph, both channels* carried to
the UI: a press is an affordance for a confirmation, not a capability of its own.

### D10 — The error surface states a failure and offers the one action that fixes it

Two failures reach the driver, and neither is swallowed:

- **A write that did not happen.** `ConversationRecorder.lastWriteFailure` → the surface says which
turn was not saved and the exception class. The command still ran and its verification is unchanged
(D5).
- **A store that could not be READ.** ADR-035 D5 makes an undecodable payload fatal at construction,
by design, so a wiped history never presents as a fresh install — but that also made an unreadable
snapshot an app that cannot start, which ADR-035 N7 recorded as a limit (*"the shell has no recovery
path for an unreadable store"*). The shell now catches that failure, falls back to the in-memory
rung, states the failure, and offers **erase-and-rebind** through
`AuroCopilotGraph.clearMemoryDirectory`. **N7 is closed.**

The recovery is deliberately explicit (a driver action, never an automatic repair) and it lives in
`:app`, not the shell: the caller names a directory, never a file name or a store id, so the engine
choice and the store ids stay where they belong. As everywhere else in this sprint, the reported
`cause` is an exception CLASS name — an exception message could carry stored user content, and §22's
never-log list governs what the platform shows, not only what it writes to a log.

### D11 — The language indicator reports the register the pipeline actually chose

Derived from the LAST REPLY's `language` (the §29 register priority of request → conversation →
fallback is the pipeline's to apply, and `TurnResponse` already carries its result), and it says
`auto (no turn yet)` before the first turn rather than naming a register nothing has selected yet.
No new state: it renders from the conversation the surface already has. The wording lives in a pure
function outside Compose, next to `verificationBadgeLabel`, so it is testable without a UI harness —
the precedent Sprint 16 set for exactly this kind of rule.

## Impact

- **New in `:memory`:** `MemoryPersistence.kt` (`MemoryPersistenceControl`, `MemoryPersistenceSettings`),
  `ConsentGatedMemoryStorage.kt`.
- **New in `:agent`:** `ConversationRecorder.kt`; `CommandTurnProcessor` gains an optional `recorder`
  and wraps its two public entry points (a refactor of `process`/`processConfirmation` into
  internal spines, with the fail-closed binding checks left where they were so they still run BEFORE
  anything is recorded).
- **Changed in `:memory`:** `DurableMemoryStores` — the consent exception named in its KDoc, and
  `clear()`/`clearAll()` changed to erase-then-hold-nothing (D6).
- **Changed in `:app`:** `AuroCopilotGraph` gains `memoryPersistence` (defaulting to all-revoked), the
  consent-gated storage binding, and `conversationRecorder`.
- **Changed in `:ui`:** `UiScreenState` gains `confirmation` (a display-only `UiConfirmationPrompt` with
  no token field), `memoryError` and `memoryWriteFailure`; `UiStateMapper.map` takes them as optional
  parameters, so existing call sites are untouched.
- **Changed in `:aaos-shell`:** the §20 control surface (stored count + Clear), the accept/deny
  controls on a pending confirmation, the error surface with its erase-and-rebind action, and the
  language indicator — each label a pure function outside Compose so the wording rules are unit-tested.
- **Unchanged:** every frozen boundary, every wire shape, every module dependency edge, the §28 demo,
  the eval harness and the scorecard. No new module edge was needed: consent enforcement lives in
  `:memory`, the producer in `:agent`, and the wiring in `:app`.

## Migration / Risk / Validation

**Migration:** none. The default is all-revoked, so nothing that existed before this sprint changes
behaviour — the §28 demo and the CI gate stay filesystem-free, and the shell's stores begin
persisting only when a driver grants a scope.

**Risks, and how they are contained:**

| Risk | Containment |
|---|---|
| A revoked scope silently keeps data the user asked to delete | D6 — `clear()` erases; the gate refuses only the recording write. Found by test |
| A mid-session grant loses history already on disk | D3 — reads are ungated, so the first consented write is a superset. Pinned by `MemoryPersistenceGateTest`'s regression test |
| A future store bypasses consent | D2 — enforcement is at the byte seam every durable store writes through, not at call sites |
| A persistence failure breaks a vehicle command | D5 — the failure is caught and disclosed; the verified outcome is untouched |
| A persistence failure disappears | D5 — `lastWriteFailure` + the L1 surface, with the §23-vocabulary question explicitly left open |
| Revoking a scope resurrects stale history into the session | Deliberate and documented: view is not persistence (§20 grants view), and nothing is *written* while revoked |
| An ungranted scope gets persisted by a future caller | D1 — absent/unknown ⇒ `false` by construction; the ladder's default is fail-closed |

**Validation:** `./gradlew test` — **868 tests, 0 failures, 0 errors** (858 across the JVM modules +
10 in `:aaos-shell`), plus `:aaos-shell:compileDebugKotlin`.

**A correction about that number, because the first two figures this sprint published were wrong.**
Counts taken only from `*/build/test-results/test/` **exclude `:aaos-shell`**, whose unit tests land
in `testDebugUnitTest/` because it is an AGP application module. Measured properly, plain
`./gradlew test` DOES run them (verified by deleting the results directory and re-running — it
reappears). So the honest series is: Sprint 20 **833** (JVM only, as ADR-035 published it) → this
sprint's write path **857** = 851 JVM + 6 shell → this sprint's remainder **868** = 858 JVM + 10
shell. The interim figures "851" (in this record's earlier text and in commit `00e13df`'s message)
and the earlier "833" are JVM-only counts, not total gates; the totals above are the numbers to
quote. Per suite, the JVM deltas are `:memory` 80 → 91, `:agent` 192 → 197, `:app` 42 → 54 (the
confirmation-loop suite), `:ui` 7 → 10, and `:aaos-shell` 6 → 10 (the label tests). The storage-rung
suite was also revised where `clear()` changed shape, so the net is not the sum of the new files.
`:aaos-shell:compileDebugKotlin` passes, which is the empirical confirmation that the shell can name
`:memory` types through the `:ui` → `:agent` `api` chain (the correction ADR-035 now carries), and the
`ModuleBoundaryTest` guards — including `:memory`'s pure-Kotlin/dependency pin and the `android.car`
scan — ran inside that gate rather than being assumed.

**Audit pass (read-only, run by the same session because this host has no subagent mechanism; the
roles were kept separate rather than collapsed).** Findings, classified with the Phase 0.7 §21
vocabulary:

- **Blocker, fixed.** `clear()` was refused by the gate, making §20's privacy reset unavailable in
  the revoked state — and silently leaving the data. Fixed as D6; a test now pins it.
- **Blocker, fixed.** The `GETTING_STARTED` claim that *"the app now remembers across restarts"* was
  false when audited (no producer). D4 supplies the producer and D7 makes the persisted count
  visible, so the claim is now true only while a scope is granted and the file is rewritten to say
  exactly that.
- **Non-blocking, flagged for a human.** The §23 audit-vocabulary question in D5; the conservative
  path is taken and the question recorded rather than answered.
- **Non-blocking, flagged.** `:ui` now names `ConversationRecorder.WriteFailure`, a *producer* type
  rather than a turn-API type. Part 27 permits the edge (`:ui` → `:agent`), but it is tighter coupling
  than this surface previously had; a future rung could move the shape to an L1-owned type.
- **Non-blocking, recorded.** The sprint ran across two concurrent editing passes on one tree. Both
  gates are green on the reconciled result; the reconciliation is described in Background so no
  reader has to reconcile the history from the diff.

**Not claimed.** Nothing here is device-proven: there are no instrumented tests anywhere in the
repository and the emulator was not run, so the L1 control surface is compile-verified and its
LABELS are unit-tested, but its on-device behaviour is unproven — **DEFERRED to rung 27** per
ADR-036 D3. In particular, no test presses a button: `ConfirmationLoopWiringTest` drives the same
entry point the button calls, which is the closest this host can get to the press itself. Vehicle memory gets the gate but **no producer** — §14's *"current discovery
wins"* leaves the refresh/ownership question open, and it is a later rung's decision, not this one's.
The preference write path remains the consent surface's to call (Phase 0.4 §13: the agent proposes,
never performs), and no proposal generator was built — that is SLM/intent work and stays
benchmark-gated.
