---
name: aaos-architecture
description: Frozen-architecture map for the AAOS AI platform - L1-L9 layer spine, module dependency rules, the 10 freeze-blocker smells, fail-closed invariants, and the ACR change process. Use whenever working on this project - implementing any module, deciding where code belongs, adding a dependency or import, reviewing a diff, or answering any "is X allowed / where does Y go / why can't Z talk to W" question. Triggers on AAOS, Android Automotive, domain module, VehicleAdapter, LangGraph, RAG, memory, voice, SLM, policy, verification, architecture, freeze, or boundary - even when the user doesn't say "architecture".
---

# AAOS Frozen Architecture Map

This project's architecture is FROZEN (Phase 0.8). You implement inside boundaries that were
already decided; you do not redesign them. This file is a map — the docs under
`docs/architecture/` are the territory. When this map and a doc disagree, the doc wins.

## The frozen layer spine (freeze doc §3)

```text
L1 Presentation
L2 Interaction
L3 Agent / Conversation      (LocalModelProvider, Context Assembler, LangGraph Orchestrator)
L4 Knowledge & Memory        (RAG, Conversation/Preference/Vehicle Memory)
L5 Tool / Action
L6 Policy & Safety
L7 Vehicle Domain
L8 Vehicle Integration
L9 AAOS / VHAL / OEM
```

Verification results flow back up into the agent response path (observe → verify → respond).

## Module dependency direction (Phase 0.2 Part 27 — a build-graph violation, not a style nit)

Part 27 is the canonical list; roadmap §16 and freeze §9 restate the rule more briefly.

```text
:app                 thin entry point, DI wiring, nothing else
:aaos-shell          L1 Android entry (AGP applied ONLY here) → :app, :vehicle-integration,
                      :ui, :ui-analytics, :domain-analytics; NO android.car (ADR-029)
:ui                  L1 → :agent (read-only surfaces); NEVER :vehicle-integration
:ui-analytics        L1 dashboard → :domain-analytics, :ui; NEVER :agent or
                      :vehicle-integration (the cards read analytics ports, not the agent)
:voice               L2 → :agent's turn API only
:agent               L3 → :tooling, :memory, :rag; NEVER :vehicle-integration
:agent-analytics     L3 analytics surface → :agent, :tooling, :domain, :domain-analytics;
                      NEVER :vehicle-integration (ADR-070 ACR-A/ACR-E)
:rag                 L4 knowledge half → :domain only
:memory              L4 memory half → :domain only
:tooling             L5 → :domain only
:safety              L6 → :domain only; nothing depends on :safety except :tooling/:domain callers
                      and the vehicle-domain command-creation path
:domain              L7 canonical domain model. Pure Kotlin, ZERO dependencies - no Android, no
                      LangGraph, no SLM, no RAG framework, nothing from any layer above it
:domain-analytics    L7 analytics ports/models → :domain only; pure Kotlin
:vehicle-integration L8 - the ONLY module allowed to import android.car; implements VehicleAdapter
:vehicle-integration-analytics
                      L8 analytics engines → :domain, :domain-analytics; pure Kotlin (the
                      :vehicle-integration edge exists in TEST scope only)
:testing             shared fixtures/utilities → :domain, nothing else production-facing
```

Every arrow points toward `:domain`, never away from it. There are no cycles in this graph, and
keeping it that way is what makes "nothing above L7 branches on vehicle make/model" structurally
true rather than a code-review convention.

**Post-freeze module additions** (each carries its own ADR; `ModuleBoundaryTest` pins both
their imports and their declared project edges): `:aaos-shell` (Sprint 16, ADR-029) and the
four analytics modules of the post-Sprint-27 analytics rung. The analytics split follows the
same direction as everything else — ports/models in `:domain-analytics`, engines in
`:vehicle-integration-analytics`, the agent-facing match → retrieve → narrate leg in
`:agent-analytics`, the Compose dashboard in `:ui-analytics`.

Analytics reaches the agent as a deterministic **turn leg** (`AnalyticsTurnLeg`, implemented
by `AnalyticsNarrator`), NOT as new tool-catalog entries: the catalog stays frozen at eight
tools (ADR-070 ACR-A — "a ninth tool name is a guardian blocker"; ACR-E — telemetry is
additive context, "never tools"). The leg runs before the model, answers only its own closed
question set, and every number in an analytics reply comes from recorded telemetry or the
deterministic engine — the SLM never computes one. A leg fault falls through to the normal
chain after a §23 audit.

`kotlinx.*` (coroutines, serialization) is pure Kotlin and allowed in `:domain`. The forbidden
dependencies are Android, LangGraph, the SLM runtime, and any RAG/vector framework.

If a task seems to require breaking this, route the data through `:domain`, or stop and flag it.
Never add the import "just for now".

Roadmap §15 sketches a `core/`-nested folder layout with a few extra names (`context`, `model`,
`observability`) and says the exact Gradle layout stays an implementation decision. Part 27's
dependency rules are what's binding; folder shape is not.

## The 10 freeze-blocker smells (Phase 0.7 §19 - any one of these stops a merge)

```text
LLM directly calling a vehicle API
RAG used as live-state source
vector memory used for fixed-schema preferences without justification
LangGraph inside :domain
AAOS imports inside :domain
permission logic inside the SLM
success response before verification
unbounded agent loops
network-required core runtime
one generic error for every failure
```

## The 10 Final Frozen Principles (freeze §17 — the freeze doc's own statement of what binds)

```text
1.  The SLM is not the authority.
2.  Vehicle capability is determined by deterministic discovery.
3.  RAG cannot override current vehicle capability/state.
4.  Memory cannot override current vehicle truth.
5.  LangGraph orchestrates; it does not authorize.
6.  No safety-critical tools exist.
7.  No vehicle success claim without verification.
8.  AAOS details stay below the adapter boundary.
9.  Core runtime remains local.
10. Every major provider remains replaceable.
```

These are the *why* behind the rules below. When a rule's letter seems not to cover a new case,
reason from the principle, not from what the rule literally enumerates.

## The 10 Implementation Rules (roadmap §30)

```text
1. Never bypass the architecture to make a demo work.
2. Never add an Android dependency to the domain module.
3. Never allow the SLM to directly execute tools.
4. Never let LangGraph bypass deterministic policy.
5. Never use RAG as a source of current vehicle truth.
6. Never claim vehicle success without verification.
7. Never select a production model without benchmarking.
8. Never add a cloud dependency to the core runtime.
9. Never expand MVP vehicle control into safety-critical domains.
10. Record architectural changes through ADR/ACR rather than silently changing the design.
```

## Fail-closed safety invariants (literal requirements, not aspirations)

```text
Unknown capability          -> DENY
Unknown permission          -> DENY
Invalid argument            -> DENY
Stale required state        -> REFRESH / DENY
Missing authorization       -> DENY
Missing verification        -> NO SUCCESS CLAIM
Safety-critical operation   -> NO TOOL (no catalog entry may ever exist for one - ADR-008)
Expired command             -> DENY
Replay detected             -> DENY
```

## Changing something frozen

Per freeze doc §15, structural changes go through an **Architecture Change Record (ACR)** with:
change / reason / problem / impact / migration / risk / validation. If you believe a boundary
should change, write out the ACR content and surface it to the human - do not wave it through and
do not silently implement around it. Items already marked `DECIDED` in the docs are not
relitigated during implementation.

## Which doc answers which question

| Question | Doc (under `docs/architecture/`) |
|---|---|
| What exactly is frozen? What changed post-freeze? | `PHASE_0.8_ARCHITECTURE_FREEZE.md` |
| Exact field names / types / state machines to code against | `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` |
| What do I build next? Sprint order, milestones, module layout | `IMPLEMENTATION_ROADMAP.md` (sprints §19-27, milestones §17, rules §30) |
| Overall system design, test architecture (Part 26), decoupling (Part 27) | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| Agent-not-chatbot rationale (§2), verification flow (§9), 4 memory stores (§17), offline guarantee (§20) | `PHASE_0_REFINEMENT.md` |
| Voice pipeline, Urdu/Roman-Urdu dataset strategy, tolerance experiments (§15.3), partial-success wording (§15.5) | `PHASE_0.3_AI_AUTOMOTIVE_INTEGRATION_VOICE_INTELLIGENCE_ARCHITECTURE.md` |
| Phase 0 grounding: VHAL (§5), generic vehicle abstraction (§6), SLM candidates to benchmark (§9), Urdu strategy (§10), licensing (§17) | `AAOS_AI_PLATFORM_FEASIBILITY_REPORT.md` |
| RAG pipeline, 4 memory stores, context assembly | `PHASE_0.4_RAG_KNOWLEDGE_MEMORY_DATA.md` |
| Safety/security/privacy defenses | `PHASE_0.5_SAFETY_SECURITY_PRIVACY.md` |
| Benchmarks, latency budgets, eval methodology | `PHASE_0.6_EVALUATION_BENCHMARKING_RESEARCH.md` |
| Audit vocabulary, ADR-001..014 list, smell rationale | `PHASE_0.7_FINAL_CROSS_PHASE_ARCHITECTURE_AUDIT.md` (§19 smells, §21 classification) |
| Accepted ADRs | `docs/adr/` (`ADR_INDEX.md` first) |

Read the actual doc section before relying on a detail - this map tells you where to look, not
what every section says.
