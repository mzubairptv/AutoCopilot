# AGENTS.md — AAOS AI Platform

Host-neutral instruction file, read by ZCode, Cursor, Codex, Verdent, and Codebuff/Freebuff
(Codebuff/Freebuff reads this file as its project entry point; see `docs/FREEBUFF_SETUP.md`).
Claude Code reads `CLAUDE.md` instead; the two are kept in parity — see
`docs/AGENT_SETUP_PARITY.md`.

A generic, AI-first, fully local Android Automotive (AAOS) platform: an agent (not a chatbot)
that controls vehicle functions through a deterministic, verified, fail-closed core, with an SLM
for language understanding only. Urdu / Roman-Urdu / code-switch first-class. The architecture
went through Phase 0 → 0.8 (Architecture Freeze) plus a post-freeze Interface/Schema/Contract
Specification. **The Kotlin implementation is well underway: the roadmap's own Sprints 1–9 are
done, and the approved post-roadmap extension ladder has continued past them (each extension
sprint carries its own ADR under `docs/adr/`). Confirm the current sprint from the repo state —
the ladder table in `GETTING_STARTED.md` §1 and `docs/adr/ADR_INDEX.md` are the living record —
never assume Sprint 1.**

## Repo layout

```text
.claude/      Claude Code host: agents/, skills/, commands/, settings.json  (CANONICAL)
.cursor/      Cursor host: agents/, skills/, rules/aaos-frozen-architecture.mdc
.zcode/       ZCode host: agents/, skills/, commands/
.verdent/     Verdent host: agents/ (installed to ~/.verdent/subagents/), skills/, commands/
.agents/      Codebuff/Freebuff host: the same 9 knowledge skills under .agents/skills/
              (byte-identical SKILL.md files); no agent/command definitions — the three-role
              workflow below and the aaos-* skills cover that host (docs/FREEBUFF_SETUP.md)
CLAUDE.md     Claude Code's entry point; this file is its host-neutral twin
GETTING_STARTED.md  human onboarding: sprint ladder, UI tools, Android Studio setup, first prompts
docs/
  architecture/   the frozen phase docs (canonical source of truth - see map below)
  adr/            ADR_INDEX.md + post-freeze ADRs 015 onward (ADR-018+ record the
                  sprint-extension decisions)
  AGENT_SETUP_PARITY.md   what maps to what across the four hosts, and what differs
  FREEBUFF_SETUP.md       Codebuff/Freebuff's mapping into this repo (entry point, skills, run)
tools/
  verify-setup.sh         checks doc paths, frontmatter, and cross-host parity
```

All paths in agent prompts and skills are relative to this folder (the project root).

`.claude/` is **canonical**: edit it first, then mirror into `.cursor/`, `.zcode/`, and `.verdent/`,
then run `sh tools/verify-setup.sh`.

The copy of the phase docs under `../../system_design_phases/` is a **stale, incomplete archive**,
not just a read-only one: it has no `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` at all, and its
Phase 0.3 file is named differently (`PHASE 0.3 — AI, AUTOMOTIVE INTEGRATION & VOICE INTELLIGENCE
ARCHITECTURE.md`, spaces and an em-dash). Do not read it as a substitute for `docs/architecture/`
and do not edit it — a reference resolved there can be silently out of date.

## Which doc answers which question

All under `docs/architecture/` unless noted. All 11 files appear here; if a topic isn't in this
table, it isn't in the docs.

| Topic | Doc |
|---|---|
| What is frozen; the 10 Final Frozen Principles (§17); post-freeze change process (ACR, §15); deliverable list (§16) | `PHASE_0.8_ARCHITECTURE_FREEZE.md` |
| Exact wire types, field names, state machines, MVP tool catalog (§3.1), EvalRecord | `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` |
| Build order, sprints 1-9 (§19-§27, Sprint N = §(18+N)), milestones (§17), module layout (§15), dependency direction (§16), 10 rules (§30) | `IMPLEMENTATION_ROADMAP.md` |
| Full system design; test architecture (Part 26); module decoupling (Part 27) | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| Agent-not-chatbot (§2), split domain model (§6), vehicle context engine (§7), mandatory verification (§9), error model (§10), memory ≠ RAG (§17), offline guarantee (§20) | `PHASE_0_REFINEMENT.md` |
| Voice/AI intelligence, Urdu dataset strategy, tolerance experiments (§15.3), partial-success wording (§15.5) | `PHASE_0.3_AI_AUTOMOTIVE_INTEGRATION_VOICE_INTELLIGENCE_ARCHITECTURE.md` |
| RAG, 4 memory stores, context assembly | `PHASE_0.4_RAG_KNOWLEDGE_MEMORY_DATA.md` |
| Safety / security / privacy defenses | `PHASE_0.5_SAFETY_SECURITY_PRIVACY.md` |
| Benchmarks, latency budgets, eval methodology | `PHASE_0.6_EVALUATION_BENCHMARKING_RESEARCH.md` |
| Audit, freeze-blocker smells (§19), finding vocabulary (§21), decision ledger (§20) | `PHASE_0.7_FINAL_CROSS_PHASE_ARCHITECTURE_AUDIT.md` |
| Phase 0 grounding — feasibility answers (§3), AAOS/VHAL architecture (§4-§5), generic vehicle abstraction layer (§6), SLM candidates to benchmark (§9), Urdu strategy (§10), hardware-free dev + emulator (§13-§14), repos to study (§16), licensing (§17) | `AAOS_AI_PLATFORM_FEASIBILITY_REPORT.md` |
| Accepted ADRs | `docs/adr/ADR_INDEX.md` |
| What features exist and where they live (the inventory, for humans and agents) | `docs/FEATURES.md` |

Freeze §16 names 12 consolidated deliverable files (`DOMAIN_MODEL.md`, `TOOL_PROTOCOL.md`, …) —
their content is intentionally **not** duplicated as separate files; the table above maps each
topic to the doc that already contains it, and `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`
consolidates three of them.

## Agent pipeline

Implementation work flows through three core subagents (the `aaos-sprint` skill orchestrates all
three; `/sprint [N]` kicks the loop off):

1. **aaos-implementer** — writes Kotlin inside the frozen boundaries, one sprint at a time,
   against the contract spec. Escalates rather than improvises past a boundary.
2. **aaos-tester** — fills the frozen test architecture; deterministic-correctness tests and
   SLM-quality evaluation are strictly separate tracks.
3. **aaos-architecture-guardian** — read-only audit of the diff against the freeze doc, contract
   spec, smell list, and ADRs; ends with `CLEAR TO PROCEED` or `ARCHITECTURE BLOCKER(S) FOUND`.

Use the guardian proactively: after any sprint's implementation, before considering work done,
and whenever a new module, dependency, or `android.car` import appears. Fixes for blockers go
through the implementer in a separate turn — never patched in the same turn that produced them.

Five **port agents** carry the sibling-reference-app rungs (the apps staged in this host's
`../other apps/` directory): `aaos-property-bridge` (CarToolForge — capability discovery and the
allowlist), `aaos-driving-state` (aaos-monitor — UX-mode driving awareness), `aaos-permission-tiers`
(car-api-hello-world — the denial-reason taxonomy), `aaos-vehicle-telemetry` (AndroidAutomotive —
telemetry breadth), and `aaos-shell-screens` (all four — the shell's vehicle-state and diagnostics
surfaces). Load the matching pair when a rung is a port; each decides what may be taken, what must
never be, and where it lands.

If this host has no subagent mechanism, run the roles yourself in separate, clearly-labelled
passes. The separation is the point, not the tooling. Codebuff/Freebuff is
such a host: load the `aaos-sprint` skill (`.agents/skills/`) to run the implement → test →
audit loop yourself, and the `aaos-architecture` / `aaos-contract-spec` skills for the map
and contract knowledge behind each pass — plus the matching port skill when the rung is one of
the `../other apps` ports.

## Hard rules (the short version — the docs are the binding text)

- The architecture is frozen. Changes to any frozen boundary require an Architecture Change
  Record (freeze §15) accepted by a human; items marked `DECIDED` are not relitigated.
- Never implement sprints out of order or parallelize UI/SLM/RAG/voice/AAOS/LangGraph/memory
  before the deterministic core is proven (roadmap §18). Sprint N is at roadmap §(18 + N); a
  roadmap "Phase" (§3–§14) is a different, coarser numbering — not a sprint.
- The 10 Implementation Rules (roadmap §30), the 10 Final Frozen Principles (freeze §17), and the
  9 fail-closed invariants always apply; `:domain` stays dependency-free and
  `:vehicle-integration` is the only `android.car` importer.
- No tool catalog entry may ever exist for a safety-critical operation (ADR-008).
- Every wire-boundary object carries `schemaVersion: Int` and matches the contract spec exactly.
- Closed enums reject unknown values; they never coerce them to a default (spec §0).
- Code without verification has no success wording; `CLOSE_MATCH` is a caveat, not success.
- Writes to `docs/architecture/**` and `docs/adr/**` are gated in Claude Code
  (`.claude/settings.json`). Other hosts don't enforce that — a post-freeze doc or ADR edit still
  needs a human's ACR decision, so ask first.
