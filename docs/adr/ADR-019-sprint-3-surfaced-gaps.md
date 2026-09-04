# ADR-019: Sprint 3 surfaced gaps (subscription error channel, snapshot shape, test edge)

- **Status:** Accepted (accepted by the project owner via directive to file this record and
  proceed to Sprint 4, 2026-09-04)
- **Introduced by:** Sprint 3 implementation (roadmap §21); gaps surfaced by the implementer,
  confirmed by the tester, and adjudicated informational by the architecture-guardian audit
- **Source:** this record; decisions pin fail-closed behavior the frozen docs leave unnamed

## Decisions

### D1 — Subscription errors ride a dedicated error stream, never the value stream

Spec §0 pins `Flow<T>` as the stream model and the `VehicleAdapter` port (§6) exposes
`subscribeToProperty(id): Flow<Value>`. A `Flow<Value>` cannot carry failure states, which forced
Sprint 3's adapter into a silent retain-last-known-good behavior on `onErrorEvent` — a violation
smell against Part 21's no-silent-failure invariant. Pinned:

- The port gains an additive member `val subscriptionErrors: SharedFlow<VehicleError>` (a
  `SharedFlow` is a `Flow`, so §0's stream-model pin holds). Every adapter implementation —
  `AAOSVehicleAdapter`, `MockVehicleAdapter`, any future adapter — must surface subscription-lifecycle
  and delivery errors on this stream.
- Contract: a subscription error NEVER fabricates or emits a `Value`; the last-known-good value is
  retained and remains queryable via `getProperty`; consumers that care about truth must subscribe
  to both streams. No multi-consumer replay guarantee beyond `SharedFlow` defaults (no buffer/replay
  pinning — that is a runtime concern, not a contract).
- This is an additive `:domain` port change, authorized by this ACR; no existing wire shape,
  field name, or schemaVersion changes. KDoc on the port member cites this record.

### D2 — `getVehicleState()` is whole-snapshot fail-closed

`VehicleStateSnapshot` is a freshness-tagged whole-vehicle snapshot. If any per-property read
fails, the entire `getVehicleState()` call fails (`VehicleAdapterException` carrying the
`VehicleError`) rather than returning a partial snapshot with silent holes. Pinned: this is the
correct reading — a partially-populated snapshot invites downstream code to treat absence as
"off" or "zero", which is precisely the silent-default failure class the architecture bans.
Consumers needing per-property resilience use `getProperty`/`subscribeToProperty` individually.
No code change (Sprint 3 already behaves this way); spec §6 gains a one-sentence pin.

### D3 — Test-classpath-only module edges are legal in both directions between `:tooling` and `:vehicle-integration`

ADR-018 D5 pinned the `:tooling → :vehicle-integration` test edge. Sprint 3 needed the mirror
image (`:vehicle-integration` test classpath needs `:tooling` for full-pipeline parity tests).
Pinned: test-classpath-only edges between these two modules are legal in either direction;
production classpaths remain exactly as Part 27 draws them. Tripwire recorded: if either module
ever promotes a shared test class into `src/main`, a real cycle appears — that promotion is
prohibited without a new ACR (shared fixtures belong in `:testing`).

## ACR fields (freeze §15)

- **change** — add one `:domain` port member (D1); pin whole-snapshot fail-closed semantics in
  spec §6 (D2); pin the test-edge precedent (D3).
- **reason** — Sprint 3's adapter had to choose an unrecorded behavior for subscription errors;
  leaving it undocumented would let Sprint 4+ consumers assume the value stream is always truthful.
- **problem with frozen architecture** — spec §0 pins `Flow<T>` but never names a failure channel
  for streams; §6 defines the snapshot shape but not its partial-failure semantics; Part 27's
  dependency arrows have no test-classpath story.
- **impact** — D1: one additive interface member + implementations in both adapters + tests.
  D2: none (documents shipped behavior). D3: none (documents shipped build files). No schemaVersion
  bumps; `:domain` stays dependency-free (`SharedFlow` is kotlinx.coroutines.flow — already the
  pinned stream model per spec §0).
- **migration** — D1 lands with Sprint 4's implementer pass (port member, both adapters, tests).
  Spec §6/§15 edits land with acceptance of this record.
- **risk** — low. D1 is additive; consumers ignoring the error stream behave exactly as Sprint 3
  shipped (retain-last-known-good), so no existing behavior regresses. D2's whole-snapshot failure
  is stricter than partial snapshots — accepted deliberately for truthfulness.
- **validation** — D1: fail-closed tests (error emits on stream, no value fabricated, last-known-good
  still readable, both adapters). D2: existing Sprint 3 fail-closed tests. D3: existing
  `ModuleBoundaryTest` + build-file assertions.
