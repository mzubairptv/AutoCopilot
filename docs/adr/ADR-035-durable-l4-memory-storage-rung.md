# ADR-035: L4 memory becomes durable — a versioned, atomic, fail-closed storage rung

- **Status:** Accepted (2026-09-17)
- **Introduced by:** user direction — *"YOU ARE ALLOWED AND ALSO ADD MORE FEATURES IN THE SPRINTS
  EXTEND MORE SPRINTS IF YOU NEED TO, WE ARE DEVELOPING A COMPLETE APPLICATION HERE"*, followed by
  the explicit choice of **Sprint 20 — durable memory** as the starting point of the extension
  ladder (Sprints 20–28)
- **Resolves:** the largest verified gap between the frozen architecture and a shippable
  application — *"no durable persistence anywhere: all four `:memory` stores are `InMemory*` over
  `ArrayList`/`LinkedHashMap`, so state is lost on process restart"*
- **Amends:** nothing. This ADR is purely additive: no frozen boundary, no wire shape, no module
  dependency edge and no existing store contract changes
- **Source:** this record

## Background

A read-only inventory across all twelve modules (2026-09-17) established what is genuinely
implemented versus what is still a fixture. The deterministic core is real. Around it, almost
everything is not: the SLM is a scripted fake by default, ASR/TTS are fixtures, the embedding
provider is a documented stub, the reranker port has no implementation at all, at-rest encryption
is a fail-open no-op, and the UI is one screen with no interaction affordances.

**The single largest gap was persistence.** `:memory` holds the four structured L4 stores Phase 0.4
§19 names — `conversation_store`, `preference_store`, `vehicle_memory_store`,
`agent_checkpoint_store` — and all four were `InMemory*` over plain collections. Nothing in the
repository wrote application state to disk: a repo-wide search for `RoomDatabase`,
`SQLiteOpenHelper`, `SharedPreferences`, `DataStore`, `FileOutputStream` or `writeText` in
`src/main` returned **zero** application-state hits. The only file write anywhere was the JVM demo's
transcript, a test artifact.

The governing architecture is permissive here and was checked before designing:

- **§19 (Local Storage Strategy):** *"The architecture requires separate logical storage even if
  the physical implementation later uses one database engine… The exact database technology remains
  an implementation choice."* The engine was ours to pick.
- **§18 (Data Lifecycle):** *"Updates should be versioned and atomic."* Not permissive — this is a
  requirement, and it is the constraint that shapes D3 below.
- **§20 (Privacy and Retention Baseline):** conversation is *limited/session oriented*, preferences
  *until changed/deleted*, vehicle memory *until removed/vehicle forgotten*. Each store already
  exposes the deletion seams these imply; durability must not weaken them.

`ModuleBoundaryTest` was read before writing a line, because it is what makes the boundaries
enforceable rather than merely documented. It forbids in `:memory`: Android imports, LangGraph/
LangChain imports, and network clients. It does **not** forbid `java.io`/`java.nio` — that
restriction exists only for `:voice` (Phase 0.5 §19, raw audio stays transient). So a file-backed
engine inside `:memory` is permitted, and the guards that matter were re-run to prove it.

## Decisions

### D1 — The storage seam is byte-oriented, and the engine lives in `:memory`

`MemoryStorage` (in `:memory`) is the seam: `read`/`write`/`delete`/`stores`, keyed by a closed
`MemoryStoreId` enum, moving `ByteArray`s and knowing nothing about records. Encoding is the
codec's job (D4); choosing a physical engine is this interface's.

The engine went in `:memory` rather than `:app`, and the reasoning is worth recording because the
opposite is defensible in general. The repository's precedent for *model* engines is to keep core
modules engine-free and put adapters in the composition root (`LlamaServerInference` lives in
`:app`, behind `:agent`'s `OnDeviceLlmInference`). That precedent does not transfer here:

1. **`:memory` already contains its engines.** `InMemoryConversationMemoryStore` and its three
   siblings are engine implementations living in `:memory`. A file engine is the same kind of
   object; putting it in a different module would split one concept across two.
2. **`:app` must stay thin.** Freeze §3: *":app is the composition root — thin entry point, DI
   wiring, nothing else."* A codec plus four durable stores plus a file engine is not wiring.
3. **§19 assigns the choice to the storage layer.** "The exact database technology remains an
   implementation choice" is a statement about L4's local storage strategy, which is `:memory`.

The port/engine split is preserved regardless, so a later Room/SQLite engine can replace
`FileMemoryStorage` without touching a single store, codec or caller.

### D2 — One file per logical store, named after the §19 logical store

`MemoryStoreId` is a closed enum whose constants carry the §19 logical store names verbatim, and
`FileMemoryStorage` uses that name as the file name. A file found on disk therefore names its own
logical store, and a snapshot that arrives for the wrong store is rejected rather than decoded
(D4) — the §19 requirement that the stores stay *logically* separate is enforced at the point where
a single engine could most easily blur them.

§19 lists seven logical stores; the other three (`knowledge_documents`, `knowledge_chunks`,
`knowledge_index_metadata`) belong to RAG and are deliberately not this module's to persist —
memory is not RAG (Phase 0 Refinement §17).

### D3 — The write discipline: persist before commit, and publish by atomic rename

Two rules, both aimed at the same failure: a store whose memory and disk disagree.

**Atomic publication.** `write` never opens the target file. It writes a fresh temp file in the
same directory, flushes it with `FileChannel.force(true)`, and only then moves it onto the target
with `ATOMIC_MOVE`. Opening the target and writing into it cannot satisfy §18's "atomic": a process
death or a full disk mid-write leaves a truncated file that is still readable, and the store would
load a partial history as if it were complete — silently. The `force` before the move is not
decoration: without it the rename can be durable while the temp file's *contents* are still in the
page cache, producing exactly the empty-or-truncated snapshot the design exists to prevent. The
temp file lives in the same directory so the move is a rename on one filesystem, not a copy.

**Persist before commit.** Every durable store computes the next state, writes it, and *then* swaps
it in. If the write throws, the in-memory state is untouched and the caller sees the failure. The
one-line-shorter alternative — mutate, then persist — leaves the live store ahead of disk after a
failed write, tells the caller the operation failed while it took effect in this process, and hides
the divergence until a restart silently rolls it back. `FailAfterNWritesStorage` exists in the test
suite specifically to detect that inversion, and it is a test that fails if anyone "simplifies" the
order.

Every mutator persists, including one that turns out to be a no-op. The rule is uniform on purpose:
*"a mutator returned normally ⇒ disk reflects it"* is checkable in one place, whereas "we skip the
write when nothing changed" has to be re-verified per call site.

### D4 — The codec is hand-written, versioned, and fail-closed

`MemorySnapshotCodec` encodes the four record types plus `:domain`'s `Value` and the sealed
`VehicleMemoryRecord` — nine closed shapes in total — into UTF-8 text: a header line, then one
record per line, TAB-separated fields, LF-separated records.

**Why not a serialization library.** `:memory`'s dependency set is pinned to `:domain` alone, and
kotlinx-serialization is not currently on it. Adding a JSON runtime to a core module to encode nine
closed shapes would be a real widening of that module's surface, and it would move the fail-closed
behaviour into library configuration that a reviewer has to trust. Hand-writing it keeps the
dependency set intact and puts every rejection path on a line a reviewer can read.

**Five escapes, and the asymmetry that is easy to get wrong.** `\\`, `\t`, `\n`, `\r` and `\c` for
the collection separator. TAB, LF and CR are escaped as backslash-plus-letter, so their escaped
forms contain none of themselves and splitting on those characters is safe. The collection
separator has to follow the same rule, which is why it is `\c` and not the natural-looking `\;` —
`\;` contains the very separator it escapes, so a split on `;` would still split escaped content.
This was not a hypothetical: the first implementation used `\;` and the round-trip test for hostile
content failed immediately (see D7).

**Collections stay one field.** Maps and sets flatten into a single field (a count, then
`;`-joined elements) rather than spanning several fields. A collection allowed to span fields would
make a record's field count depend on its contents, and the positional decoding would then read the
wrong column whenever a map was non-empty. The first implementation made exactly this mistake — a
map joined with the *field* separator expanded into extra top-level fields — and it was caught by
the round-trip tests, not by review.

**Two versions travel in the header**, per §18: `STORAGE_FORMAT_VERSION` versions the byte layout
(a codec concern) and `CURRENT_SCHEMA_VERSION` versions the record contracts (ADR-015, a wire
concern). A snapshot from an unimplemented format version is rejected outright rather than
best-effort parsed — a future layout may reuse today's field positions for different meanings, and
guessing would silently reinterpret stored user data.

**A CRC32 of the body, because structure alone is not enough.** Structural checks cannot catch
corruption that leaves the shape intact: truncating four bytes off the end of a snapshot clips the
last digit-group of a timestamp, and the result still parses as a well-formed record with the right
field count and the right record count — a silently *wrong* time. The checksum turns that into a
rejection. It is a corruption detector, not a security control: it is unkeyed, so it defends
against damage, not against an adversary. This was also found by a test, not by review — the
original "truncated payload is rejected" test asserted a rejection that the codec did not actually
produce.

### D5 — Loading is fail-closed: a store refuses to construct rather than starting empty

A durable store whose stored payload cannot be decoded throws from its constructor. Starting empty
would look like success and would present a user's wiped history as a fresh install. Refusing to
construct surfaces the problem while the payload is still on disk and still recoverable. This
mirrors the discipline the wire types already use (`requireSchemaVersion`, `parseClosedEnum`):
unknown input is rejected, never coerced onto a default.

### D6 — Wiring is additive and opt-in, and the graph takes a `Path` rather than the port

`AuroCopilotGraph` gains one parameter, `memoryDirectory: java.nio.file.Path? = null`, modelled on
ADR-028 D5's `slmOverride`:

- **null (the default)** → the `InMemory*` stores, exactly as Sprints 12–19 left them. The §28 demo
  and the CI gate stay model-independent *and* filesystem-free, which also keeps the demo from
  carrying state between runs or between tests.
- **non-null** → the `Durable*` variants at the *same ports* over a `FileMemoryStorage` rooted
  there. Nothing downstream branches on which is bound (freeze principle 10).

The parameter is a **directory, not a `MemoryStorage`**, and the reason is design rather than a
classpath constraint. `:aaos-shell` is a thin L1 surface: it should hand the composition root a
*location* and let `:app` choose the engine (freeze principle 10 / ADR-029 D1), so that swapping
`FileMemoryStorage` for a Room/SQLite engine later needs no shell change at all. A `Path` is the
narrowest thing the shell can say — a JDK type it can always produce
(`filesDir.resolve("l4-memory").toPath()`) — while the storage seam stays an internal `:memory`
detail owned by the composition root.

**Correction, recorded rather than quietly edited (Sprint 21).** The first version of this paragraph
justified the choice with a classpath *fact* that is **false**: it claimed `:memory` is not on the
shell's compile classpath. It is. `:aaos-shell` → `:ui` (`implementation`) → `:agent` (`api`) →
`:memory` (`api`), so `:memory` is transitively visible to the shell — which Sprint 21 demonstrated
empirically by importing `MemoryPersistenceSettings` and `MemoryStoreId` in `AuroCopilotActivity`
with no build-file change at all. The decision (a directory, not the port) stands on the design
reason above; the constraint claimed to *force* it does not exist, and the empirical check this
record originally cited was confirming something weaker than the claim it was attached to. Anyone
tempted to reuse "the shell cannot name a `:memory` type" as a precedent should not.

### D7 — What this sprint does *not* do, stated rather than implied

**There is no user-facing or agent-initiated write path.** This is the most important limit in this
record and the easiest to misread from a green test suite.

The first draft of this section claimed *"no production component writes to these stores yet"*. That
was **wrong**, and this sprint's own guardian pass caught it. There is exactly one production writer
in the repository: `app/src/main/kotlin/com/aurocopilot/app/demo/DemoRunner.kt:316`, scenario 14 of
the §28 demo, which seeds a single `PreferenceEntry` so the multi-source graph has something to read
back. It is a demo *seed*, not a write path — and because `DemoMain` never passes `memoryDirectory`,
it runs against the in-memory default and reaches no disk. But "no production component writes" is
not what the code says, so the claim is restated precisely rather than loosely:

- **One writer exists** — the §28 demo's scenario-14 seed, in production source, targeting the
  in-memory binding.
- **No user-facing writer exists.** Preference writes are reserved for a memory-consent UI by design
  — Phase 0.4 §13: *"the user must control memory persistence… the agent may propose a write but
  never performs one itself"* — and no such UI exists.
- **No agent-initiated writer exists.** Nothing in `:agent` writes a preference, and
  `MultiSourceAgentGraph` only *reads* `conversationStore` (it calls `recentTurns` to build
  context); nothing appends to it.
- **Conversation and vehicle memory have no production writer at all**, in any rung.

The consequence claim stands and is the one that matters: Sprint 20 delivers the **storage rung** —
durable engines, a versioned atomic codec, four durable stores, wiring, and the tests that pin them
— and does **not** make a user's conversation survive a restart, because deciding *which* turns and
facts get recorded, and under what consent, is a distinct design decision this sprint deliberately
did not take. That is the successor's work, named here rather than presented as done.

**The agentic checkpoint store is durable but deliberately NOT wired into the graph.** Its
`DurableAgenticMemoryStore` exists and is conformance-tested in `:memory`, but the composition root
does not construct it: the LangGraph interrupt/resume rung that would consume a checkpoint (Phase 0.4
§15) has not been built and no §28 scenario exercises it. An earlier draft of this sprint did wire it
and expose `AuroCopilotGraph.checkpointStore`; the guardian pass classified that as speculative
public surface on the composition root, and it was removed. Adding a store that no pipeline reads is
not wiring — it is API with no consumer.

**Atomicity is guaranteed for a single writer, not for concurrent ones.** `write` publishes by
rename, so a reader never observes a torn snapshot; but there is no lock, so two `FileMemoryStorage`
instances over one directory can lose an update (last rename wins), and a durable store's in-memory
state is not synchronised. The parent directory is also not fsynced, so after a crash the latest
rename may itself be lost — the previous complete payload remains, which is still atomic, but means
"durable" here means *the last write that reached the platter*. Orphan `.tmp` files can survive a
crash: they are cleaned on a caught exception, not after process death. §18's "atomic" is met for
the single-writer case this composition root actually has; "concurrent-safe" is neither claimed nor
provided.

**The shell has no recovery path for an unreadable store.** A corrupt snapshot makes a durable store
throw from its constructor, which on the device happens during `onCreate` — fail-closed by design
(D5), but with no user-visible recovery (there is no "reset memory" affordance). *(**Closed by ADR-037**:
the shell catches the construction failure, falls back to the in-memory rung, states the failure, and
offers an explicit erase-and-rebind through `AuroCopilotGraph.clearMemoryDirectory`. The store keeps
its fail-closed behaviour — only the shell stops bricking.)* On-device behaviour
is **UNVERIFIED**: the device rung has never been run (see the host constraints in the Sprint 19
record — multi-GB models plus an AAOS emulator do not fit in 7.4 GB of RAM).

**Writes are full-snapshot, not incremental.** Every mutation re-encodes and rewrites the whole
store. This is correct, simple, and atomic; it is also O(n) per write, which is acceptable only
because §20 bounds these stores (conversation is session-oriented; preferences and vehicle facts
are small; checkpoints are one-per-thread). A conversation store holding tens of thousands of turns
would want an append-only journal, and that is a later rung's problem, not a hidden cost of this
one.

**The shell restores no history on launch.** Even once a writer exists, the shell renders only the
turns it saw in the current process, so persisted history is not yet visible to a user. That is a
UI rung, not a storage rung.

## Impact

- **New in `:memory`** (all pure Kotlin/JVM, no new dependency): `MemoryStorage.kt` (the closed
  `MemoryStoreId` enum, the `MemoryStorage` port, the `FileMemoryStorage` engine),
  `MemorySnapshotCodec.kt` (+ `MemorySnapshotFormatException`), `DurableMemoryStores.kt` (the four
  durable stores).
- **New tests** (55): `MemorySnapshotCodecTest`, `DurableMemoryStoreTest`,
  `MemoryStoreConformanceTest`, and `MemoryDurabilityWiringTest` in `:app`.
- **Changed:** `AuroCopilotGraph` (one additive parameter, `memoryDirectory`); `AuroCopilotActivity`
  (passes `memoryDirectory`). **Nothing else.** In particular `memory/build.gradle.kts` is
  **untouched** — the dependency set is unchanged and `:memory` still declares `:domain` alone. (An
  earlier draft of this section claimed the build script had been changed with comments; it had not.)
- **Unchanged:** every frozen boundary, every wire shape, every module dependency edge, the §28
  demo, the eval harness and the scorecard. `InMemory*` is untouched and remains the default.

## Migration / Risk / Validation

**Migration:** none. The default binding is unchanged, so no existing caller, test or demo changes
behaviour. Opting in is one named argument.

**Risks, and how they are contained:**

| Risk | Containment |
|---|---|
| A durable store drifts semantically from its in-memory sibling | `MemoryStoreConformanceTest` runs ONE suite against BOTH implementations of all four ports — a divergence fails the build |
| A durable store persists incompletely while still answering queries correctly | The same suite also REOPENS a fresh store over the same backing and compares observable state, so a store that dropped records on persist fails. The first draft of that suite did not reopen — it only read the live instance — and the guardian pass caught that this table overstated its reach; the reopen dimension is the fix |
| A record rejected by its own constructor escapes the codec's exception type | Record-decode failures are normalised to `MemorySnapshotFormatException`, so catching that one type is a complete test for "this payload is unreadable" |
| A failed write leaves memory ahead of disk | Persist-before-commit, proven by `FailAfterNWritesStorage` injections |
| A torn snapshot becomes observable | Temp-file + `force(true)` + `ATOMIC_MOVE`; the engine refuses to degrade to a non-atomic write |
| Corrupt bytes decode as valid data | Structural checks + CRC32; unknown version, tag, escape, count or field arity all reject |
| A wiped store presents as a fresh install | The store throws from its constructor instead of starting empty |
| The engine choice leaks into `:memory`'s callers | The port is byte-oriented; no caller knows a file exists |

**Validation:** `./gradlew test --rerun-tasks` — 833 tests, 0 failures, 0 errors (778 before this
sprint; +55: `:memory` 25 → 80, `:app` 36 → 42). The `ModuleBoundaryTest` guards were re-run
explicitly, not assumed: `:memory`'s pure-Kotlin guard, the offline guard (no network import, no
network library) and the dependency-direction guard all still pass, which is what makes D1's engine
placement legitimate rather than merely convenient. `:aaos-shell:compileDebugKotlin` also passes,
which confirms that the shell can take a `Path` — but it confirms *only* that, and the first version
of this sentence drew a stronger conclusion from it than the check supports. Sprint 21 showed
`:memory` **is** on the shell's compile classpath (see D6's correction), so this check never
demonstrated what D6 originally claimed it did.

**Guardian pass.** The sprint was audited by a read-only architecture-guardian pass against the
freeze doc, the contract spec, the smell list and the ADRs, and it found **two blockers and seven
non-blocking findings**. Both blockers were real and both were in this record rather than in the
code:

- **B1** — D7's central honesty claim ("no production component writes to these stores yet") was
  **false**; `DemoRunner.kt:316` is a production writer. Corrected above, with the claim narrowed to
  what is actually true. This is the finding worth remembering: a *limit* stated inaccurately is a
  defect of the same kind as an overclaimed result, and it was caught by auditing the record, not
  the code.
- **B2** — this ADR was not registered in `ADR_INDEX.md`. Registered.
- **B3** — found later, during the Sprint 21 pass: D6's classpath justification was **false** as
  well (see D6's correction). Same failure mode as B1 — a decision whose stated *reason* did not
  survive checking — and found the same way, by testing the record's claims against the build files
  instead of trusting them. The decision stands; the constraint never existed.

The non-blocking findings are folded in above: the `memory/build.gradle.kts` claim (N1), the
speculative `checkpointStore` surface (N2, removed), the dead `MemoryStoreId.fromLogicalName` (N3,
removed), the conformance suite's missing reopen dimension (N4, fixed), the atomicity caveats (N5,
documented), the leaky exception taxonomy (N6, normalised), and the shell's absent recovery path
(N7, documented as a limit). Per repository convention the fixes were made in a **separate pass**
from the one that produced the work.

**Follow-ups this ADR deliberately creates** (candidates for the rest of the Sprints 20–28 ladder):
the write paths and their consent model; restoring history in the shell; the retrieval engine
(real embeddings + a reranker implementation); real audio I/O; at-rest encryption replacing the
fail-open no-op; release packaging; and the device rung.
