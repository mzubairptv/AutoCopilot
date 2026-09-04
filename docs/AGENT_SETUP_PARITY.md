# Agent setup parity across the three hosts

The same three subagents and three knowledge skills are installed for Claude Code, Cursor, and
ZCode. None of the three can read another's configuration in full, so each host gets a complete
standalone copy rather than a pointer.

**`.claude/` is canonical.** Edit it first, mirror second, then run:

```bash
sh tools/verify-setup.sh
```

## File mapping

| Concept | Claude Code | Cursor | ZCode |
|---|---|---|---|
| Always-loaded project instructions | `CLAUDE.md` | `.cursor/rules/aaos-frozen-architecture.mdc` (`alwaysApply: true`) + `AGENTS.md` | `AGENTS.md` |
| `aaos-implementer` | `.claude/agents/aaos-implementer.md` | `.cursor/agents/aaos-implementer.md` | `.zcode/agents/aaos-implementer.md` |
| `aaos-tester` | `.claude/agents/aaos-tester.md` | `.cursor/agents/aaos-tester.md` | `.zcode/agents/aaos-tester.md` |
| `aaos-architecture-guardian` | `.claude/agents/aaos-architecture-guardian.md` | `.cursor/agents/aaos-architecture-guardian.md` | `.zcode/agents/aaos-architecture-guardian.md` |
| `aaos-architecture` skill | `.claude/skills/aaos-architecture/SKILL.md` | `.cursor/skills/aaos-architecture/SKILL.md` | `.zcode/skills/aaos-architecture/SKILL.md` |
| `aaos-contract-spec` skill | `.claude/skills/aaos-contract-spec/SKILL.md` | `.cursor/skills/aaos-contract-spec/SKILL.md` | `.zcode/skills/aaos-contract-spec/SKILL.md` |
| `aaos-sprint` skill | `.claude/skills/aaos-sprint/SKILL.md` | `.cursor/skills/aaos-sprint/SKILL.md` | `.zcode/skills/aaos-sprint/SKILL.md` |
| `/sprint [N]` | `.claude/commands/sprint.md` | `.cursor/skills/sprint/SKILL.md` | `.zcode/commands/sprint.md` |
| Permission guardrail | `.claude/settings.json` | *(none — see below)* | *(none — see below)* |

The three `SKILL.md` knowledge files are **byte-identical** across hosts: all three hosts use the
same `name` + `description` frontmatter for skills, so there is nothing to translate. Diff them; if
they differ, something drifted.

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

Because Cursor has no `tools` field, the guardian's body says "You run `readonly` for a reason"
there and "You have no `Edit`/`Write` tool for a reason" in the other two. That sentence is the
only intentional prose difference between the three copies of that agent.

**Model selection.**

| Host | Setting | Why |
|---|---|---|
| Claude Code | `model: sonnet` (implementer, tester), `model: opus` (guardian) | The audit role benefits from the stronger model; implementation is throughput work. |
| Cursor | `model: inherit` | Cursor's default; the user's session model choice wins. |
| ZCode | *omitted entirely* | This install's provider family is GLM-5.3 / GLM-5.3-Flash / GLM-5-Turbo with model-dependent reasoning variants. A hardcoded `sonnet`/`opus` would be meaningless, and a wrong `thoughtLevel` value is worse than none — so both `model` and `thoughtLevel` are left unset to inherit the session model. |

**To-do tooling.** Claude Code and ZCode both have a `TodoWrite` tool and the agent bodies name it.
Cursor's copies say "your to-do list" instead.

**Extra ZCode frontmatter.** `.zcode/agents/*.md` add `skills: [aaos-architecture,
aaos-contract-spec]` (ZCode can pre-attach skills to a subagent) and `injectAgentsMd: true` so the
subagent inherits `AGENTS.md`. Claude Code and Cursor load skills by description-matching instead,
so there is no equivalent field to mirror.

**Permission guardrail.** `.claude/settings.json` puts `docs/architecture/**` writes behind an
`ask` prompt and denies the `../../system_design_phases/` archive outright. That is the ACR
requirement (freeze §15) expressed as a permission rule. Cursor and ZCode have their own
permission systems with different schemas; rather than guess at them, `AGENTS.md` states the rule
in prose and both hosts' agents are told to ask before editing a frozen doc. **If you work in
Cursor or ZCode, that gate is advisory, not enforced.**

## Drift control

This repo is not under version control, so nothing catches a half-finished mirror for you.
`tools/verify-setup.sh` checks four things:

1. every `*.md` doc path referenced anywhere in the setup resolves on disk;
2. every agent/skill/command/rule file has parseable frontmatter with the keys its host requires;
3. all three hosts expose the same 3 agents and 3 skills, by name;
4. every file in `docs/architecture/` appears in at least one doc-map table.

It does not check prose equality — the differences above are legitimate. If you add a fourth agent
or a fourth skill, add it to all three hosts in the same sitting; the script will fail until you do.
