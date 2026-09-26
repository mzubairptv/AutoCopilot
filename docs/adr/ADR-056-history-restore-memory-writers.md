# ADR-056: Production-readiness pass P6 — history is restored, the §20 toggles govern something, and the L2 graph's reachability is decided

- **Status:** Accepted (2026-09-26). **Rung P6 of the production-readiness pass** (new rung,
  ADR-055 numbering; absorbs the memory half of the planned ADR-053 scope, split as the plan
  required).
- **Introduced by:** three findings from the pass's audit, all verified in the tree:
  1. **Conversation history was never restored.** The durable, encrypted, consent-gated store
     has existed since ADR-035/037, but the shell read it only for the stored-turn COUNT — a
     relaunch rendered a blank conversation above "Stored turns: N".
  2. **Two §20 toggles governed nothing.** `VehicleMemoryStore` had no production writer at
     all (reads only, via the L2 graph), and `PreferenceMemoryStore`'s sole writer was the JVM
     demo seed (`DemoRunner.kt:316`) — granting either scope in the shell promised persistence
     that could never happen.
  3. **The L2 `agentGraph` was constructed but unreachable from the shell** — a demo-only
     consumer, with no production route.
- **Does NOT need an ACR.** The writers are new `:app` classes behind graph METHODS (the shell
  never names a `:memory` type — the ADR-035 D6 classpath reasoning holds; `:memory` stays an
  `implementation` dependency of `:app`). The writes flow through the existing
  `ConsentGatedMemoryStorage` byte seam, so consent semantics are unchanged. The restore is a
  read (deliberately not consent-gated per ADR-037 D3). No wire shape, module edge, dependency
  set or frozen boundary moves.
- **Amends:** ADR-035 D7 (the "no production writer" finding is now discharged for vehicle and
  preference memory), ADR-037 D7 (the toggles' scope claims become true), ADR-050 D2 (the
  first-run card yields to restored history).

## Decisions

### D1 — History restore walks the BOTH-speakers record and drops unpaired tails

The recorder writes USER and ASSISTANT records adjacently per turn (ADR-037 D4), so the
restorer pairs each USER record with the ASSISTANT record that follows it; an unpaired trailing
record (a crash mid-turn) is skipped rather than rendered. Restore is bounded
(`HISTORY_RESTORE_LIMIT = 40`) for the glanceability rule. The restored replies reconstruct
`TurnResponse` from the stored language — a stored register the closed `Language` enum rejects
falls back to EN rather than failing the launch (fail-closed at the parse, graceful at the
surface). Reads are not consent-gated (ADR-037 D3's recorded reason: gating reads would cause
silent data loss), so restored history appears regardless of the current toggle states.

### D2 — The writers are observation-driven, and idempotence is the durable-bytes rule

`VehicleMemoryWriter.recordCapabilitySnapshot` stores one `CapabilitySetSnapshot` per scope and
returns false — writing nothing — when the observation is unchanged: rewriting identical bytes
on every launch would burn the durable medium for no fact. The snapshot content is the
capability set the registry already consumed (freeze principle 2: one deterministic truth, two
consumers). `PreferenceMemoryWriter.recordResponseRegister` records the chrome-language toggle
as `EXPLICIT_USER_STATEMENT` at confidence 1.0 — the driver's own statement, which is exactly
the provenance the Phase 0.4 §13 enum exists for. Both live behind graph methods so a surface
can never hold a raw store mutator.

### D3 — The L2 graph's reachability is DECIDED, not drifted

`MultiSourceAgentGraph` keeps its construction (the §28 demo's scenario 16 consumes it — it is
not dead code repo-wide), and the shell's turn path stays the frozen §8 chain. Routing
production turns through the L2 multi-source graph — knowledge retrieval, memory-fused context
— is the ADR-053 remainder and needs its own measurement (the graph changes which context
reaches the model, i.e. model behaviour, i.e. a measured claim). "Built but unreachable" was
the dishonest state; "built, demo-consumed, production-unrouted WITH A RECORDED REASON" is the
honest one.

## Results

- JVM gate unchanged plus 2 (`MemoryWritersTest`: snapshot idempotence + provenance); `:app`
  and `:aaos-shell` compile green.
- A restart now restores the conversation; the vehicle-memory toggle governs a real write; the
  preference toggle records the driver's register choice.
- **Not claimed** — no device run (RAM-gated; restore + writers are JVM-proven, the durable
  round-trip was already device-proven at rung 27); no L2 production routing; the restored
  reply's `mode` is reconstructed as CONFIRM_RESULT (the store does not persist the mode —
  recorded as a codec boundary, not fixed here). No frozen boundary, wire shape, module edge or
  dependency set moved — **no ACR**.
