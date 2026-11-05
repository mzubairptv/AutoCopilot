# ADR-018: Sprint 2 contract clarifications (six sub-decisions)

> **D3 extended by ADR-133 (2026-11-04):** a CLOSE_MATCH now also takes the `VERIFYING -> EXECUTION_FAILED` escape,
> because it is no longer a success.

- **Status:** Accepted (accepted by the project owner, 2026-09-04)
- **Introduced by:** Sprint 2 implementation (roadmap §20), findings flagged by the implementer,
  tester, and architecture-guardian passes
- **Source:** this record; the decisions pin what Sprint 2 shipped or state the fail-closed
  reading the code must converge on

This record groups the contract-spec ambiguities encountered while implementing Sprint 2. None of
them changes a wire shape; all of them pin behavior that the frozen docs leave ambiguous or
unnamed. Per ADR_INDEX convention, the index registry is updated only once this record is
Accepted.

## Decisions

### D1 — `VehicleZone` is pinned as the closed set `{ DRIVER, FRONT_PASSENGER, ALL }`

Spec §3.1 names `zone` as a required-or-optional parameter on several MVP tools but never pins the
enum's member values. Sprint 2 shipped `VehicleZone` (in `:domain`, `Intent.kt`) with exactly these
three members, closed-enum parsed (unknown values rejected, never coerced — spec §0). Pinning them
here makes that set contractual; adding a zone (e.g. `REAR`, `ROW_2`) later is a spec revision with
its own ACR, never a silent enum extension.

### D2 — §13.1 `DENIED` attachment point: legal from `VALIDATED`, `POLICY_CHECKED`, `AUTHORIZED`

The §13.1 ASCII diagram draws `↘ DENIED` once, without pinning which stages may deny. Pinned: a
fail-closed denial can originate at validation, policy, or authorization — i.e. exactly the three
pre-execution gates. `CREATED → DENIED` remains illegal in the lifecycle graph; expiry denial of a
still-`CREATED` command goes through the dedicated `denyForExpiry` operation (which attaches the
expiry reason) rather than a graph edge. Post-execution failures are `EXECUTION_FAILED`, never
`DENIED`. This matches `CommandLifecycleState.LEGAL_TRANSITIONS` as shipped.

### D3 — §13.1 verification failure escape: `VERIFYING → EXECUTION_FAILED`

§13.1 draws no escape from `VERIFYING` on a `MISMATCH` / `TIMEOUT` / `STALE` verification outcome;
the only outgoing edge is `VERIFYING → VERIFIED`, which would strand a failed verification in a
non-terminal state. Pinned: `VERIFYING → EXECUTION_FAILED` becomes a legal edge. A verification
failure is an execution failure whose `VerificationRecord` (MISMATCH/TIMEOUT/STALE) is attached;
`VERIFIED` remains the only success terminal, preserving the no-shortcut structure
(CREATED → EXECUTING stays impossible) and Part 21's no-silent-failure invariant. **This is the one
decision that requires a code change**: one edge added to `LEGAL_TRANSITIONS` plus tests; Sprint 2
currently routes verification failures through `EXECUTING → EXECUTION_FAILED`.

### D4 — `VerificationRecord` observation seam: a sanctioned attachment operation

`pending()` leaves `observedValue = null` and today callers attach an observation via bare
`copy()`, which can also mutate `state` / `resolvedAt` without the transition guard. Pinned: a
dedicated `withObservation(observedValue)`-style operation is the sanctioned way to attach an
observation and perform the guarded terminal transition; resolving a record through bare `copy()`
is not sanctioned code. Additive; no wire-shape change. (Implementation lands with the D3 code
pass; the stale test name `schemaVersion must be positive` is fixed in the same pass.)

### D5 — `:tooling` may hold a test-classpath-only edge to `:vehicle-integration`

Part 27's frozen arrow is `:tooling → :domain only`. Sprint 2's integration proof needs the mock
vehicle, so `tooling/build.gradle.kts` declares `testImplementation(project(":vehicle-integration"))`.
Pinned: this edge is allowed **as test-classpath only** — the production classpath stays
`:tooling → :domain`, `ModuleBoundaryTest` scans `src/main` only, and this is by design rather than
an oversight. Migrating shared mock fixtures to `:testing` later needs no further ACR.

### D6 — `IntentState` transition graph: forward-only through the pinned order

Spec §1 pins the order (`UNPARSED, PARSED, AMBIGUOUS, RESOLVED, VALID, INVALID, REJECTED`) but not
the graph. Pinned, matching the shipped `IntentState.LEGAL_TRANSITIONS`:

```text
UNPARSED → PARSED
PARSED → { AMBIGUOUS | RESOLVED | VALID | INVALID | REJECTED }
AMBIGUOUS → RESOLVED
RESOLVED → { VALID | INVALID | REJECTED }
VALID / INVALID / REJECTED : terminal
```

No backward transitions; a non-`VALID` intent can never reach L5 (spec §1 boundary rule).

### D7 — `verify: NONE` tools carry an inert `toleranceClass`

The pinned `ToolSchema` shape requires `toleranceClass` even for read-only tools whose
`verify` strategy is `NONE`, where no tolerance is ever applied. Pinned convention: such catalog
entries carry `EXACT_MATCH` as a shape-completeness filler; the field is semantically inert when
`verify == NONE`. This keeps the pinned shape total without inventing a nullable variant.

## ACR fields (freeze §15)

- **change** — pin six previously-ambiguous contract behaviors: VehicleZone member set; §13.1
  DENIED attachment; a VERIFYING failure escape; the VerificationRecord observation seam; a
  test-only `:tooling` dependency edge; the IntentState graph; the `verify: NONE` toleranceClass
  convention.
- **reason** — Sprint 2 could not be implemented contract-exactly without choosing these; leaving
  them unpinned invites divergent re-interpretation in Sprint 3+.
- **problem with frozen architecture** — the frozen docs are silent or ambiguous on these specific
  points (unnamed enum values, an ASCII lifecycle diagram with an unlabelled branch, no
  verification-failure escape, an ungraphed state order, a strict arrow with no test-fixture home,
  a required field with no defined semantics in one configuration).
- **impact** — D1, D2, D5, D6, D7 already match shipped Sprint 2 code (no change). D3 adds one
  lifecycle edge; D4 adds one factory-style operation. No wire shape, field name, or schemaVersion
  changes; no frozen principle (freeze §17) is touched; `:domain` stays dependency-free;
  ADR-008 untouched (still no safety-critical tool).
- **migration** — D3/D4: one implementer pass (edge + tests + `withObservation` + the stale test
  name), then spec §13.1 / §8 prose updated to match. D1/D2/D5/D6/D7: spec text additions only.
- **risk** — low. D3's edge could in principle be abused to skip REPORTED; mitigated because the
  edge is terminal-only (EXECUTION_FAILED) and the VERIFIED path still requires the full
  REPORTED → VERIFYING walk. D5 is test-classpath-only and enforced by ModuleBoundaryTest.
  D1's closed set will need extension for multi-row vehicles — by design that requires a new ACR.
- **validation** — D1: closed-enum rejection tests (shipped). D2/D6: exhaustive transition-matrix
  tests (shipped, 100-pair and graph-equality). D3/D4: new tests in the implementer pass (legal
  VERIFYING→EXECUTION_FAILED, observation-attachment guard). D5: ModuleBoundaryTest (shipped).
  D7: catalog shape assertions (shipped).
