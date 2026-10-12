# Agent setup parity across the four hosts

The same eight subagents and eight knowledge skills are installed for Claude Code, Cursor, ZCode,
and Verdent. None of the hosts can read another's configuration in full, so each host gets a
complete standalone copy rather than a pointer.

Freebuff (a fifth consumer, documented in its own section below) is not part of the four-host
tables: it reads `AGENTS.md` directly and mirrors only the skills into `.agents/skills/`, because
it has no agent-definition, slash-command, or permission schema to fill.

**`.claude/` is canonical.** Edit it first, mirror second, then run:

```bash
sh tools/verify-setup.sh
```

## File mapping

| Concept | Claude Code | Cursor | ZCode | Verdent |
|---|---|---|---|---|
| Always-loaded project instructions | `CLAUDE.md` | `.cursor/rules/aaos-frozen-architecture.mdc` (`alwaysApply: true`) + `AGENTS.md` | `AGENTS.md` | `AGENTS.md` |
| `aaos-implementer` | `.claude/agents/aaos-implementer.md` | `.cursor/agents/aaos-implementer.md` | `.zcode/agents/aaos-implementer.md` | `.verdent/agents/aaos-implementer.md` (installed to `~/.verdent/subagents/`) |
| `aaos-tester` | `.claude/agents/aaos-tester.md` | `.cursor/agents/aaos-tester.md` | `.zcode/agents/aaos-tester.md` | `.verdent/agents/aaos-tester.md` (installed to `~/.verdent/subagents/`) |
| `aaos-architecture-guardian` | `.claude/agents/aaos-architecture-guardian.md` | `.cursor/agents/aaos-architecture-guardian.md` | `.zcode/agents/aaos-architecture-guardian.md` | `.verdent/agents/aaos-architecture-guardian.md` (installed to `~/.verdent/subagents/`) |
| `aaos-property-bridge` | `.claude/agents/aaos-property-bridge.md` | `.cursor/agents/aaos-property-bridge.md` | `.zcode/agents/aaos-property-bridge.md` | `.verdent/agents/aaos-property-bridge.md` (installed to `~/.verdent/subagents/`) |
| `aaos-driving-state` | `.claude/agents/aaos-driving-state.md` | `.cursor/agents/aaos-driving-state.md` | `.zcode/agents/aaos-driving-state.md` | `.verdent/agents/aaos-driving-state.md` (installed to `~/.verdent/subagents/`) |
| `aaos-permission-tiers` | `.claude/agents/aaos-permission-tiers.md` | `.cursor/agents/aaos-permission-tiers.md` | `.zcode/agents/aaos-permission-tiers.md` | `.verdent/agents/aaos-permission-tiers.md` (installed to `~/.verdent/subagents/`) |
| `aaos-vehicle-telemetry` | `.claude/agents/aaos-vehicle-telemetry.md` | `.cursor/agents/aaos-vehicle-telemetry.md` | `.zcode/agents/aaos-vehicle-telemetry.md` | `.verdent/agents/aaos-vehicle-telemetry.md` (installed to `~/.verdent/subagents/`) |
| `aaos-shell-screens` | `.claude/agents/aaos-shell-screens.md` | `.cursor/agents/aaos-shell-screens.md` | `.zcode/agents/aaos-shell-screens.md` | `.verdent/agents/aaos-shell-screens.md` (installed to `~/.verdent/subagents/`) |
| `aaos-architecture` skill | `.claude/skills/aaos-architecture/SKILL.md` | `.cursor/skills/aaos-architecture/SKILL.md` | `.zcode/skills/aaos-architecture/SKILL.md` | `.verdent/skills/aaos-architecture/SKILL.md` |
| `aaos-contract-spec` skill | `.claude/skills/aaos-contract-spec/SKILL.md` | `.cursor/skills/aaos-contract-spec/SKILL.md` | `.zcode/skills/aaos-contract-spec/SKILL.md` | `.verdent/skills/aaos-contract-spec/SKILL.md` |
| `aaos-sprint` skill | `.claude/skills/aaos-sprint/SKILL.md` | `.cursor/skills/aaos-sprint/SKILL.md` | `.zcode/skills/aaos-sprint/SKILL.md` | `.verdent/skills/aaos-sprint/SKILL.md` |
| `aaos-feature-rung` skill (+ `scripts/`) | `.claude/skills/aaos-feature-rung/SKILL.md` | `.cursor/skills/aaos-feature-rung/SKILL.md` | `.zcode/skills/aaos-feature-rung/SKILL.md` | `.verdent/skills/aaos-feature-rung/SKILL.md` |
| `aaos-property-bridge` skill | `.claude/skills/aaos-property-bridge/SKILL.md` | `.cursor/skills/aaos-property-bridge/SKILL.md` | `.zcode/skills/aaos-property-bridge/SKILL.md` | `.verdent/skills/aaos-property-bridge/SKILL.md` |
| `aaos-driving-state` skill | `.claude/skills/aaos-driving-state/SKILL.md` | `.cursor/skills/aaos-driving-state/SKILL.md` | `.zcode/skills/aaos-driving-state/SKILL.md` | `.verdent/skills/aaos-driving-state/SKILL.md` |
| `aaos-permission-tiers` skill | `.claude/skills/aaos-permission-tiers/SKILL.md` | `.cursor/skills/aaos-permission-tiers/SKILL.md` | `.zcode/skills/aaos-permission-tiers/SKILL.md` | `.verdent/skills/aaos-permission-tiers/SKILL.md` |
| `aaos-vehicle-telemetry` skill | `.claude/skills/aaos-vehicle-telemetry/SKILL.md` | `.cursor/skills/aaos-vehicle-telemetry/SKILL.md` | `.zcode/skills/aaos-vehicle-telemetry/SKILL.md` | `.verdent/skills/aaos-vehicle-telemetry/SKILL.md` |
| `aaos-shell-screens` skill | `.claude/skills/aaos-shell-screens/SKILL.md` | `.cursor/skills/aaos-shell-screens/SKILL.md` | `.zcode/skills/aaos-shell-screens/SKILL.md` | `.verdent/skills/aaos-shell-screens/SKILL.md` |
| `/sprint [N]` | `.claude/commands/sprint.md` | `.cursor/skills/sprint/SKILL.md` | `.zcode/commands/sprint.md` | `.verdent/commands/sprint.md` (installed to `~/.verdent/commands/`) + `skills/sprint/SKILL.md` |
| Permission guardrail | `.claude/settings.json` | *(none — see below)* | *(none — see below)* | *(none — see below)* |

The eight `SKILL.md` knowledge files are **byte-identical** across hosts: all four hosts use the
same `name` + `description` frontmatter for skills, so there is nothing to translate. Diff them; if
they differ, something drifted.

The five port pairs carry the sibling-app rungs: `aaos-property-bridge` (CarToolForge),
`aaos-driving-state` (aaos-monitor), `aaos-permission-tiers` (car-api-hello-world),
`aaos-vehicle-telemetry` (AndroidAutomotive), and `aaos-shell-screens` (all four — the shell's
surfaces). Each pair decides what may be taken, what must never be, and where it lands; the
reference apps are staged outside the repo in this host's `../other apps/` directory.

## What legitimately differs, and why

**Entry point.** Cursor does not read `CLAUDE.md`, and ZCode does not read `.claude/` at all.
`AGENTS.md` is the host-neutral twin of `CLAUDE.md`; the `.mdc` rule is Cursor's always-loaded
equivalent, since Cursor treats `AGENTS.md` as one input among several rather than a pinned rule.
`.mdc` is required — a `.md` file placed in `.cursor/rules/` is ignored.

**The read-only guardian.** The mechanism is different in each host, the intent is identical:

| Host | How "read-only" is expressed |
|---|---|
| Claude Code | `tools:` omits `Write` and `Edit` |
| Cursor | `readonly: true` — Cursor's agent frontmatter has no `tools` field at all |
| ZCode | `tools:` omits `Write`/`Edit`, plus an explicit `disallowedTools: [Write, Edit]` |
| Verdent | role prose only — Verdent's subagent schema has no `tools` field, so the guardian's body says "You are a read-only auditor by role" instead |

Because Cursor has no `tools` field, the guardian's body says "You run `readonly` for a reason"
there and "You have no `Edit`/`Write` tool for a reason" in the other two; Verdent's copy says
"You are a read-only auditor by role" instead. That sentence is the only intentional prose
difference between the copies of that agent.

**Model selection.**

| Host | Setting | Why |
|---|---|---|
| Claude Code | `model: sonnet` (implementer, tester), `model: opus` (guardian) | The audit role benefits from the stronger model; implementation is throughput work. |
| Cursor | `model: inherit` | Cursor's default; the user's session model choice wins. |
| ZCode | *omitted entirely* | This install's provider family is GLM-5.3 / GLM-5.3-Flash / GLM-5-Turbo with model-dependent reasoning variants. A hardcoded `sonnet`/`opus` would be meaningless, and a wrong `thoughtLevel` value is worse than none — so both `model` and `thoughtLevel` are left unset to inherit the session model. |
| Verdent | *omitted entirely* | Same reasoning as ZCode — leaving `model` unset inherits the session model instead of pinning a provider-specific one. |

**To-do tooling.** Claude Code and ZCode both have a `TodoWrite` tool and the agent bodies name it.
Cursor's copies say "your to-do list" instead. Verdent's copies also say "your to-do list" —
tool-agnostic, since the to-do mechanism is session-internal.

**Subagent location.** Verdent loads custom subagents from the **user level** (`~/.verdent/subagents/`,
hot-reloaded; also manageable via Settings → Subagents), not from the project. `.verdent/agents/*.md`
are the repo's source of truth and must be copied there to take effect; `.verdent/skills/` is the
project-level path Verdent scans for skills (the product spelling — a `.verdant/` directory would
not be discovered).

**Slash commands.** Verdent resolves a `/command` typed in the input box from its **command catalog**:
built-ins (`init`, `compact`) + user commands from `~/.verdent/commands/*.md` + project commands
from `<project>/.verdent/commands/*.md`. This is separate from the skills folder — a skill alone
does not make `/sprint` work in the palette, and the command Map is snapshot at session start, so a
newly added command file requires a session reload. The runnable entry is `.verdent/commands/sprint.md`
and it is also installed to `~/.verdent/commands/sprint.md` (same pattern as subagents) so the
command resolves in every session; `skills/sprint/SKILL.md` is the model-invocable wrapper for the
same workflow.

**Extra ZCode frontmatter.** `.zcode/agents/*.md` add `skills: [aaos-architecture,
aaos-contract-spec]` (ZCode can pre-attach skills to a subagent) and `injectAgentsMd: true` so the
subagent inherits `AGENTS.md`. Claude Code, Cursor, and Verdent load skills by
description-matching instead, so there is no equivalent field to mirror.

**Permission guardrail.** `.claude/settings.json` puts `docs/architecture/**` and `docs/adr/**`
writes behind an `ask` prompt and denies the `../../system_design_phases/` archive outright. That
is the ACR requirement (freeze §15) expressed as a permission rule — ADRs are post-freeze
decisions accepted by a human, so they are gated the same way as the phase docs. Cursor, ZCode,
and Verdent have their own permission systems with different schemas; rather than guess at them,
`AGENTS.md` states the rule in prose and all hosts' agents are told to ask before editing a frozen
doc. **If you work in Cursor, ZCode, or Verdent, that gate is advisory, not enforced.**

## Freebuff — a fifth consumer, deliberately outside the four-host tables

Freebuff is the free tier of the Codebuff CLI family and shares its knowledge-file mechanism:
per directory it reads one project instruction file — `knowledge.md` first, then `AGENTS.md`, then
`CLAUDE.md` (see `docs/FREEBUFF_SETUP.md`). This repo has **no `knowledge.md` on purpose**:
creating one would shadow `AGENTS.md` for that host and fork the single source of truth, so
`tools/verify-setup.sh` treats its absence as intentional.

Freebuff has no agent-definition, slash-command, or permission schema, so the four-host mapping
tables above do not apply to it. What it gets instead:

| Concept | Freebuff |
|---|---|
| Entry point | `AGENTS.md` — host-neutral, read every session; the repo deliberately keeps no `knowledge.md` override |
| Skills | `.agents/skills/*/SKILL.md` — byte-identical mirrors of the 8 canonical knowledge skills, kept in parity by `tools/verify-setup.sh` |
| All eight agents | not ported as files — Freebuff runs each role itself as a separate, clearly-labelled pass (`AGENTS.md`) and loads the matching port skill when the rung is a port; `.agents/agents` must stay absent |
| `/sprint [N]` | no slash-command catalog — phrase the request in prose; the `aaos-sprint` skill (`.agents/skills/`) carries the loop |
| Model | unset — the session model applies (currently DeepSeek-V4-Flash through Freebuff) |
| Read-only guardian | self-imposed role discipline, closest in spirit to Verdent's prose-only expression |
| Permission guardrail | none — writes to `docs/architecture/**` are advisory (ask first / draft the ACR), same posture as ZCode and Verdent |

Drift control for Freebuff is part of `tools/verify-setup.sh`: `.agents/skills/*/SKILL.md` gets
frontmatter-checked, `.agents/skills` must stay byte-identical to `.claude/skills`, and
`knowledge.md` is checked as known-absent. `docs/FREEBUFF_SETUP.md` holds the run commands.

## Drift control

This repo is not under version control, so nothing catches a half-finished mirror for you.
`tools/verify-setup.sh` checks four things:

1. every `*.md` doc path referenced anywhere in the setup resolves on disk;
2. every agent/skill/command/rule file has parseable frontmatter with the keys its host requires;
3. all four hosts expose the same 8 agents and 9 skills, by name, and the Freebuff host's
   `.agents/skills` stays byte-identical to `.claude/skills`;
4. every file in `docs/architecture/` appears in at least one doc-map table.

It does not check prose equality — the differences above are legitimate. If you add another agent
or skill, add it to all four host directories in the same sitting (and mirror any knowledge skill
to `.agents/skills/` as well); the script will fail until you do.

## Project MCP servers (`.mcp.json`)

`.mcp.json` registers **`aaos-eval`** (`tools/mcp/aaos_eval_mcp.py`, see `tools/mcp/README.md`) — a
stdlib-only, local-only dev server that runs the project's own model-measurement instruments
(start/stop a 127.0.0.1 llama-server, the scored SLM eval incl. experimental preambles, scorecard
comparison, the knowledge eval). It is host tooling, not part of the app, and not an agent or skill:
there is nothing to mirror into `.cursor/`, `.zcode/`, `.verdent/` or `.agents/`. Hosts that read
MCP configuration from their own location can point at the same command
(`python tools/mcp/aaos_eval_mcp.py`).
