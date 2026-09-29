# ADR-063: Port-ladder rung 1 (completion) — the driving-state transition stream: an additive `VehicleAdapter.drivingStateUpdates` behind a connection-lifecycle seam

- **Status:** Accepted — **ACR accepted by the user 2026-09-27**; filed here 2026-09-29. Completes
  the owed half of **Port-ladder rung 1** (ADR-062), whose D3 recorded it as owed in its own
  words: *"the persistent listener binding (`registerListener` with read-then-register,
  `ready=false` teardown) and the connection lifecycle that makes a transition observable
  without a new read are the screen rung's prerequisite — named here so the surface work does
  not discover it by surprise."*
- **Introduced by:** `PORT_SCREEN_RUNG_PLAN.md` (drafted 2026-09-27) Prerequisite 1, which
  diagnosed the screen lock's blocker and recommended **Option A** (listener + stream on the
  port) over Option B (event-driven re-read with a stated latency limitation); plus the source
  app's defect class — aaos-monitor wires the UX listener as
  `uxm?.let { registerUxListener(it) }`, so an absent manager leaves `MonitorData.mode` at its
  `PARKING` default (**absence reads as a parked car**). The port skill's rule is that a lost
  listener drops to UNKNOWN, never a stale DRIVING/PARKED.
- **Needs an ACR — and it was accepted (2026-09-27).** An additive contract change:
  `VehicleAdapter` gains one member with a **default body**. No field renamed, removed or
  re-typed; no wire object gains a shape it did not have; no closed enum widened. The frozen
  spec carries the accepted text at §12 (line 517), the way ADR-062's additions are recorded
  there — a port documented apart from its spec is a boundary the docs no longer describe.
  **Ledger note, stated rather than papered over:** before this filing the accepted ACR existed
  only in the plan's draft and in the implementation's KDoc (`ADR-063` was cited by code with no
  ADR file and no ladder entry); this record closes that gap.
- **Amends:** ADR-062 D3 — the owed binding lands, and ADR-062's "no listener binding / no
  transition observation between reads" non-claim is **discharged on the JVM and narrowed, not
  deleted, on-device** (see Results/Not claimed).

## The accepted ACR (freeze §15 fields)

- **Change.** `VehicleAdapter` gains
  `val drivingStateUpdates: StateFlow<UxMode>` with a **default body** answering a constant
  UNKNOWN `StateFlow`. `AaosUxModeBinding` implements it as **read-then-register**; the mock
  publishes `scriptDrivingState` through the same member.
- **Reason.** ADR-062's `drivingState()` is a per-call read. A surface that gates itself on
  driving state and only re-reads on unrelated recompositions is blind between reads — exactly
  when it matters. Without a stream the screen rung either polls or ships a lock that is late.
- **Problem.** `VehicleAdapter` is the frozen L7 port (spec §12); a new member is a boundary
  change and therefore an ACR. The plan refuses to implement before acceptance.
- **Impact.** Additive only. `:agent` keeps the per-call read; the `ContextPack` stays
  per-assemble (the stream never crosses the L3 pack). `StateFlow` is already `:domain`-legal
  (`Flow`/`SharedFlow` are on the port), so no module edge, dependency set or wire shape moves.
- **Migration.** None — an implementation that overrides nothing behaves exactly as before
  (constant UNKNOWN).
- **Risk.** A silently dead listener could present a stale mode; mitigated by the drop→UNKNOWN
  rule (D2). No replay guarantee beyond `StateFlow`'s current value, consistent with spec §0's
  stream model. Teardown stays process-scoped, as the existing property subscriptions are —
  stated in D5, not implied.
- **Validation.** JVM tests for read-then-register order, callback→stream, listener-drop,
  refused registration, attach-throw, no-source tracking and one-time attach; each new guard
  **verified by breaking it** (D-records below); the full `--rerun-tasks` gate; `verify-setup.sh`;
  `:aaos-shell:assembleDebugAndroidTest --rerun-tasks`. The on-device transition proof inherits
  ADR-062's measured constraint (D5).

## Decisions

### D1 — The default is fail-closed AND structurally immutable

The port's default body hands out **one process-wide read-only view** of a constant-UNKNOWN
flow — not a fresh flow per access (two reads of the same object's property would disagree) and
not the raw `MutableStateFlow`. The second half is load-bearing rather than tidiness: the
instance is process-wide, so a caller able to cast it back could make **every** sourceless
adapter stream a mode no observation produced. A read-only view cannot be cast back, which turns
"a sourceless adapter streams UNKNOWN, always" into a structural property instead of a
convention. Pinned by `DrivingStateStreamDefaultTest` (3 tests), including the cast assertion,
which fails if the `asStateFlow()` view is removed.

### D2 — Read-then-register, and a source that cannot observe is a source that cannot answer

`AaosUxModeBinding` attaches **once** (idempotent `start()`, safe from a property-style accessor)
and then, per `ready=true` delivery:

1. **reads first** — `getCurrentCarUxRestrictions()` is applied to the stream BEFORE the
   listener registers, because a car already driving when we connect must not show parked until
   the next transition (the source app's own rule);
2. **registers second** — callbacks update the stream through the same three-valued conversion
   as ADR-062 (`isRequiresDistractionOptimization == false` is still the ONLY path to PARKED).

A registration that **throws overrides the read it followed** with UNKNOWN: a source that can
read but cannot observe transitions is a source that would freeze a stale mode, so it is treated
as one that cannot answer. Every `ready=true` re-does both steps — a CarService restart
invalidates the registration that died with it. `ready=false`, an attach that throws, and a
declined `DO_NOT_WAIT` connection all set UNKNOWN: a dead source is restrictive, never parked and
never silent. The ORDER is asserted, not described: the fake manager records
`["read", "register"]`, and the re-ready case asserts the sequence repeats.

The exposed stream is **one cached read-only view**: the first draft returned the raw
`MutableStateFlow` (and shipped a dead `updates()` accessor) while its own KDoc claimed
"external mutation is not a seam" — a guard test now pins the claim, verified by reverting the
fix and watching exactly that test fail.

### D3 — The lifecycle seam keeps `android.car` in one place and the logic JVM-testable

`UxModeLifecycleSource` (a `fun interface`: `attach(onReady, onLost)`) is declared in
`:vehicle-integration`'s `aaos` package. The read-then-register / drop-to-UNKNOWN state machine
lives in `AaosUxModeBinding` and is driven in tests by a scripted source — no AAOS image, no
emulator. The `android.car` specifics stay in
`AaosCarConnection.openUxRestrictionsManagerWithLifecycle`, which is a **thin adapter**: it calls
`Car.createCar(context, null, CAR_WAIT_TIMEOUT_DO_NOT_WAIT, lifecycleListener)` and maps each
outcome to `onReady(manager)` or `onLost()`. The seam exists because the alternative — injecting
a `CarUxRestrictionsManager` and calling `createCar` inside the binding — would put a
build-time-stubbed platform call on the path every unit test has to cross.

### D4 — The stub grows by the METHOD SET it needs, never by invented behaviour

`Car.java` gains the dexdump-verified overload
`(Landroid/content/Context;Landroid/os/Handler;JLandroid/car/Car$CarServiceLifecycleListener;)`,
the nested `CarServiceLifecycleListener` with the **boolean** form `onLifecycleChanged(Car, Z)`
(the int-state `StateLifecycleListener` this could have been guessed as does not exist on the
image), and `CAR_WAIT_TIMEOUT_DO_NOT_WAIT = 0L` — a `static final long`, therefore **inlined at
our call sites**, so the stub's value IS the value the real method receives (the same
load-bearing rule that caught ADR-062's wrong service constant). A new
`android/os/Handler` stub exists for exactly one reason: the second parameter must be nameable.
It deliberately declares **no members** — only a type position that is always passed `null` — so
it cannot be reached into by accident. Stub hygiene now covers the new entries: both the
lifecycle `createCar` overload and the JVM `onLost` path are asserted (the first draft left the
new entry points unpinned, which would have let the file's own "every stub body throws" contract
rot silently). The stub source set remains build-time only — verified by building, not by
reading the build file: `unzip -l vehicle-integration.jar` shows **no `android/` entries**.

### D5 — What this rung deliberately does not do

- **No consumer.** The shell does not render or gate on `UxMode` yet; the driving-mode surface
  lock is the next rung (`PORT_SCREEN_RUNG_PLAN.md`), and this stream is its prerequisite. The
  graph keeps the per-call read for `ContextPack` assembly.
- **No listener unregistration.** Teardown is process-scoped, as the module's existing property
  subscriptions are; a re-ready re-registers rather than replacing a registration it never held
  a handle to. Named as owed rather than described as done.
- **No on-device transition proof.** ADR-062's measured constraint stands: this host's API-35 AVD
  is `ro.build.type=user`, where every state-changing `cmd car_service` command is
  `SecurityException`-gated, so the gear stimulus cannot move `CarDrivingStateService` here. The
  stationary read proof remains the on-device evidence this binding has.

## Results

- `./gradlew test --rerun-tasks` — **1126 tests, 0 failures, 0 errors, 0 skipped** against
  ADR-062's recorded 1111 baseline: **+15**, reconciling exactly with the `@Test` methods added —
  `DrivingStateStreamDefaultTest` (3), `AaosUxModeBindingTest` (+9), `MockVehicleAdapterTest` (+1),
  `CarStubsHygieneTest` (+2).
- Both new immutability guards **verified by breaking the fix and restoring it**: reverting the
  `asStateFlow()` view in `:domain` fails `the default stream is a read-only view…` and nothing
  else; reverting `AaosUxModeBinding.start()` to return the backing field fails
  `the exposed stream is a read-only view…` and nothing else.
- `:aaos-shell:assembleDebugAndroidTest --rerun-tasks` GREEN (the default port member keeps every
  pre-rung implementer and androidTest double compiling — the compatibility argument is exercised,
  not asserted).
- `sh tools/verify-setup.sh` PASS. The stub source set is not packaged (`jar` inspected: 0
  `android/` entries).
- **Guardian pass:** `:vehicle-integration` remains the only `android.car` **importer** (checked
  as imports, not as prose mentions); `:domain` gained no dependency; no module edge moved; the
  frozen spec now carries the accepted member. Three findings were fixed inside the pass and are
  recorded as D2/D4 above (the mutable-flow leak, the unpinned new stub entry points, the spec
  gap). Verdict: **CLEAR TO PROCEED**.

## Not claimed

The stream's on-device **transition** proof (D5, ADR-062's measured `user`-build constraint); no
listener unregistration; no replay/buffering beyond `StateFlow`'s current value; no shell
consumer and **no UxMode behaviour gating** of any kind (the screen rung decides the restriction
list, and any policy-shaped item on it goes back to the user as a decision rather than being
improvised); the restart-survival and cross-process questions are untouched; no model, latency,
ASR or eval claim. The default flow is process-wide by design (read-only, but shared). No frozen
boundary beyond the accepted additive ACR moved; no module edge, dependency set or wire shape
changed — `:domain` stays dependency-free and `:vehicle-integration` remains the only `android.car`
importer.
