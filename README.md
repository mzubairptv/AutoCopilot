# AAOS AI Platform — Agent Setup

A complete agent setup for the AAOS AI platform: eight subagents (three core + five sibling-app
port agents), eight knowledge skills, a `/sprint` command, and the frozen architecture docs they
all work from. Installed for
**four hosts** — Claude Code (`.claude/`), Cursor (`.cursor/`), ZCode (`.zcode/`), and Verdent
(`.verdent/`) — plus a knowledge-only mirror for Codebuff/Freebuff under `.agents/skills/`
(see `docs/FREEBUFF_SETUP.md`).

## What's installed

| Piece | Location | What it does |
|---|---|---|
| `aaos-implementer` | `.claude/agents/` | Writes Kotlin inside the frozen architecture, sprint by sprint, against the pinned contract spec. Escalates boundary tensions instead of improvising. |
| `aaos-tester` | `.claude/agents/` | Fills the frozen test architecture; keeps deterministic-correctness tests and SLM-quality evaluation strictly separate. |
| `aaos-architecture-guardian` | `.claude/agents/` | Read-only audit of code/diffs against the freeze doc, contract spec, and smell list, with runnable greps. Verdict: `CLEAR TO PROCEED` or `ARCHITECTURE BLOCKER(S) FOUND`. |
| `aaos-property-bridge`, `aaos-driving-state`, `aaos-permission-tiers`, `aaos-vehicle-telemetry`, `aaos-shell-screens` | `.claude/agents/` | The five port agents: each decides what a sibling reference app in `../other apps/` contributes, what must never be ported, and where it lands. Their companion skills (same names) carry the how. |
| `aaos-architecture` | `.claude/skills/` | Condensed frozen-architecture map: L1–L9 spine, all 11 modules' dependency rules, the 10 Final Frozen Principles, blocker smells, fail-closed invariants, ACR process. Auto-triggers on architecture questions. |
| `aaos-contract-spec` | `.claude/skills/` | Pinned wire-contract cheat sheet: §0 conventions, `schemaVersion`, the 8 MVP tools (§3.1), `verify()`/`VerificationRecord` (§8), the command-lifecycle and verification state machines (§13). Auto-triggers on schema/fixture/field-name work. |
| `aaos-sprint` | `.claude/skills/` | The implement → test → audit orchestration loop across the core subagents (and the matching port pair when a rung is a port). |
| `/sprint [N]` | `.claude/commands/` | Kicks off the sprint loop; with no argument it infers the current sprint from roadmap + codebase state. |
| `settings.json` | `.claude/` | Writes to `docs/architecture/**` prompt for approval (that's the ACR requirement in permission form); the stale archive is denied outright. |
| `CLAUDE.md` | repo root | Loaded every session by Claude Code: doc map, agent pipeline, hard rules. |
| `AGENTS.md` | repo root | The same, host-neutral — read by ZCode, Cursor, Codex, and Verdent, none of which read `CLAUDE.md`. |
| `GETTING_STARTED.md` | repo root | Human onboarding playbook: the sprint ladder, UI tools, step-by-step Android Studio setup, and the first prompts to GLM. |
| `docs/architecture/` | `docs/` | The 11 frozen phase docs — the single source of truth. |
| `docs/adr/` | `docs/` | `ADR_INDEX.md` plus the post-freeze ADRs (ADR-015 onward; the index is the living record). |
| `docs/FEATURES.md` | `docs/` | The feature inventory: every feature area, its module, its entry point, and where its tests live — for humans and agents orienting in the codebase. |
| `docs/AGENT_SETUP_PARITY.md` | `docs/` | What maps to what across the four hosts, what differs, and why. |
| `tools/verify-setup.sh` | `tools/` | Checks that doc paths resolve, frontmatter parses, and the hosts stay in parity. |

## Usage

Open your editor in **this folder** (it's the project root — all agent/skill paths are relative
to it). Agents and skills are discovered automatically; there is nothing to install.

**New to the project?** Start with [`GETTING_STARTED.md`](GETTING_STARTED.md) — the human playbook
for going from these frozen docs to running Kotlin with GLM 5.3 Flash in ZCode.

```text
/sprint                # find the current sprint, run implement -> test -> audit
/sprint 2              # run sprint 2 (tool schemas, registry, validator)
Implement Sprint 1     # same as /sprint 1 — the aaos-sprint skill triggers
Audit the current diff # guardian-only run
Where does the capability registry belong?   # aaos-architecture skill answers
```

Typical loop for a sprint: `aaos-implementer` writes the code → `aaos-tester` writes and runs the
tests → `aaos-architecture-guardian` audits the diff → blockers route back to the implementer in
a separate turn. Nothing is "finished" without a `CLEAR TO PROCEED`.

## Four hosts

The same 8 agents and 8 skills exist in all four hosts, in each host's native format, because
none of them can read another's config:

| | Claude Code | Cursor | ZCode | Verdent |
|---|---|---|---|---|
| Entry point | `CLAUDE.md` | `.cursor/rules/aaos-frozen-architecture.mdc` (always-apply) + `AGENTS.md` | `AGENTS.md` | `AGENTS.md` |
| Agents | `.claude/agents/*.md` | `.cursor/agents/*.md` | `.zcode/agents/*.md` | `.verdent/agents/*.md` (installed to `~/.verdent/subagents/`) |
| Skills | `.claude/skills/<n>/SKILL.md` | `.cursor/skills/<n>/SKILL.md` | `.zcode/skills/<n>/SKILL.md` | `.verdent/skills/<n>/SKILL.md` |
| `/sprint` | `.claude/commands/sprint.md` | `.cursor/skills/sprint/` (`disable-model-invocation: true`) | `.zcode/commands/sprint.md` | `.verdent/skills/sprint/` (`disable-model-invocation: true`) |
| Read-only guardian | tool list omits `Write`/`Edit` | `readonly: true` (Cursor has no `tools` field) | `tools` list omits `Write`/`Edit` | role prose (no `tools` field) |

Codebuff/Freebuff is a **knowledge-skill-only host**: its runtime loads the same 8 skills from
`.agents/skills/` (byte-identical to `.claude/skills/`, enforced by `verify-setup.sh`) and reads
`AGENTS.md` as its entry point, but it has no agent/command schema — the three-role workflow runs
as three clearly-labelled passes instead (`docs/FREEBUFF_SETUP.md`).

`.claude/` is canonical. Edit it first, mirror second, then run:

```bash
sh tools/verify-setup.sh
```

`docs/AGENT_SETUP_PARITY.md` has the full mapping and the reasoning behind each difference.

## Notes

- The phase docs under `..\..\system_design_phases\` are a **stale, incomplete archive** — no
  `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`, and a differently-named Phase 0.3 file. They are
  not a substitute for `docs/architecture/`, which is canonical. Don't read them and don't edit
  them; `.claude/settings.json` denies writes there.
- Freeze §16's 12 consolidated deliverable files are intentionally not duplicated; `CLAUDE.md`
  maps each topic to the doc that already contains it.
- Post-freeze boundary changes go through an Architecture Change Record (freeze doc §15); once
  accepted, file the ADR in `docs/adr/` and update `ADR_INDEX.md`.
- The agents read the docs fresh every run — they don't trust memory of them, so edits to
  `docs/architecture/` take effect immediately.
