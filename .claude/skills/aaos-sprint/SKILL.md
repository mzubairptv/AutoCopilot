---
name: aaos-sprint
description: Run a roadmap sprint end-to-end for the AAOS AI platform by orchestrating the three project subagents - aaos-implementer implements, aaos-tester covers it, aaos-architecture-guardian audits the diff. Use when the user asks to run/continue/execute/start a sprint, "continue the roadmap", "implement sprint N", "build the next milestone", or asks what to build next and wants it built. Also use after a sprint's implementation when the user asks for "the full loop" or "implement then test then audit". Not for one-off questions, tiny fixes, or doc-only work.
---

# AAOS Sprint Workflow

One sprint at a time, in roadmap order, and no sprint is finished unreviewed. The loop is:
**implement → test → audit → report**. You (the main agent) orchestrate; the three subagents do
the specialized work — delegate with whatever subagent-invocation mechanism this host provides
(Claude Code: the `Agent` tool; ZCode: `Task`; Cursor: its subagent runner). If the host has no
subagent mechanism at all, run the three roles yourself in three separate, clearly-labelled
passes rather than collapsing them into one — the separation is the point, not the tooling.

## The sprint sequence (roadmap §19–§27, do not reorder or merge)

**The roadmap's own sprint list ends at Sprint 9.** The project runs an approved post-roadmap
**extension ladder** past it (Sprints 10+, one ADR per sprint under `docs/adr/` — the ladder table
in `GETTING_STARTED.md` §1 is the authoritative list). "Sprint N is at roadmap §(18 + N)" applies
only to N = 1–9; for an extension sprint, the sprint's scope is its ADR, and the current sprint is
determined from the repo state (git log, `docs/adr/ADR_INDEX.md`, the ladder table), never assumed.
When the user names a sprint beyond §27, do not refuse it as out-of-range — read its ADR and run
the same loop.

```text
Sprint 1  (§19) pure domain models, VehicleAdapter interface, MockVehicleAdapter, capability
                registry, VehicleState, VehicleCommand, VehicleError, verification engine,
                policy engine, unit tests
Sprint 2  (§20) tool schemas, tool registry, intent validator, mock SLM output fixture, command
                lifecycle, integration tests
Sprint 3  (§21) AAOSVehicleAdapter, AAOS Emulator, Fake VHAL, CarPropertyManager
Sprint 4  (§22) local SLM provider, structured generation, context assembly, conversation manager
Sprint 5  (§23) RAG, structured memory, LangGraph agentic orchestration (independently testable)
Sprint 6  (§24) ASR, TTS, VAD, push-to-talk, then language handling
Sprint 7  (§25) barge-in, wake word, advanced audio focus
Sprint 8  (§26) security hardening, privacy controls, offline audit, performance profiling,
                failure injection
Sprint 9  (§27) execute the full Phase 0.6 evaluation plan — benchmark reports, research tables,
                latency charts, failure analysis, model selection scorecard
```

**Sprint N lives at roadmap §(18 + N).** The sections are titled "First … Ninth Implementation
Sprint", not "Sprint N". Do not confuse them with the roadmap's *other* numbering: §2 and §3–§14
lay out "Phase 1 – Phase 10", a coarser sequence. A roadmap "Phase" is not a sprint — when this
skill or the user says "sprint", it means §19–§27.

The roadmap is explicit (§18): do NOT parallelize UI/SLM/RAG/voice/AAOS/LangGraph/memory before
the deterministic core is proven - failures must stay localizable.

## The loop

1. **Determine the current sprint.** Check the codebase for what already exists; if nothing has
   been built, it's Sprint 1. If the user named a sprint that is ahead of incomplete earlier
   work, say so and ask whether to proceed anyway (occasionally legitimate - e.g. standing up a
   fixture early) instead of silently reordering.
2. **Implement** - delegate to the `aaos-implementer` subagent with the sprint's scope and the
   confirmed sprint number. It reads the freeze doc, contract spec, and roadmap itself.
3. **Test** - delegate to the `aaos-tester` subagent for the sprint's test-bearing scope
   (Sprints 1 and 2 are explicitly test-bearing). Deterministic-correctness tests and SLM-quality
   evaluation stay in separate tracks - never one suite.
4. **Audit** - delegate to the `aaos-architecture-guardian` subagent against the sprint's diff.
   It returns findings classified with the Phase 0.7 §21 vocabulary and a verdict.
5. **Route the verdict:**
   - `CLEAR TO PROCEED` - summarize what shipped, what was tested, what the audit checked, and
     name the next sprint.
   - `ARCHITECTURE BLOCKER(S) FOUND` - send the specific blockers back to `aaos-implementer` as
     concrete fixes, then re-run the guardian on the new diff. Repeat until clear. Do not soften,
     reclassify, or drop blockers yourself.
6. **Escalate, don't decide.** Any frozen-boundary tension (dependency direction, layer spine,
   SLM/deterministic split, contract-spec gap, safety-critical tool request) stops the loop:
   present the tension and the draft ACR content to the user. The ACR process (freeze §15) is
   the human's to trigger.

## Gates

- Never declare a sprint finished without a guardian audit (`CLEAR TO PROCEED`).
- Never let the implementer write the audit's resolution in the same turn that produced the
  violation - fixes go through a separate reviewed turn.
- Never mix the eval-dataset track into the correctness CI gate.
