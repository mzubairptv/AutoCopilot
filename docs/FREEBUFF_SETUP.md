# Freebuff setup for the AAOS AI platform

How **Codebuff/Freebuff** (the free tier of the Codebuff CLI family) is configured in this repo.
The other hosts — Claude Code, Cursor, ZCode, Verdent — are documented in
`docs/AGENT_SETUP_PARITY.md`; this file covers Freebuff only, and nothing here touches those
hosts' directories (`.claude/`, `.cursor/`, `.zcode/`, `.verdent/` stay untouched).

## How Freebuff loads project instructions

Freebuff shares Codebuff's knowledge-file mechanism. Per Codebuff's documentation, for each
directory it reads **one** of these, in priority order:

```text
knowledge.md  ->  AGENTS.md  ->  CLAUDE.md
```

File-name matching is case-insensitive. User-level knowledge files (in the home directory) apply
across all projects. This repo **deliberately has no `knowledge.md`** at the root, so Freebuff reads
`AGENTS.md` — the host-neutral instruction file kept in parity with `CLAUDE.md`. Do not add a
`knowledge.md` here: it would shadow `AGENTS.md` and fork a second source of truth that nothing in
`tools/verify-setup.sh` would keep in sync.

`AGENTS.md` is Freebuff's project entry point, loaded every session. It carries the doc map (which
`docs/architecture/` file answers which question), the agent pipeline, and the hard rules. The
architecture docs themselves stay the living source of truth — agents read them fresh per task,
never from memory.

## Skills — `.agents/skills/`

Freebuff loads skills from `.agents/skills` (Freebuff product spec §10). This repo mirrors the
three knowledge skills there, byte-identical to the canonical `.claude/skills/` copies:

| Skill | When Freebuff should load it |
|---|---|
| `.agents/skills/aaos-architecture/SKILL.md` | Any architecture question or decision — layer spine L1–L9, module dependency direction, the 10 freeze-blocker smells, fail-closed invariants, the ACR process. |
| `.agents/skills/aaos-contract-spec/SKILL.md` | Creating or changing any cross-boundary type (`Intent`, `ToolCall`, `VehicleCommand`, `VerificationRecord`, …), test fixtures, field names, schemas. |
| `.agents/skills/aaos-sprint/SKILL.md` | Running a roadmap sprint end-to-end (implement → test → audit → report). |

Maintain them in parity after any `.claude/skills/` change (`.claude/` is canonical):

```bash
cp -r .claude/skills/aaos-architecture .claude/skills/aaos-contract-spec .claude/skills/aaos-sprint .agents/skills/
diff -r .claude/skills .agents/skills   # empty output = byte-identical
```

`tools/verify-setup.sh` scans only the four original host directories, so it will not catch drift
here — the `diff -r` above is the check.

## What Freebuff does *not* have, and the repo's answer for it

| Mechanism other hosts have | Freebuff's reality | What to do |
|---|---|---|
| Subagents (`aaos-implementer`, `aaos-tester`, `aaos-architecture-guardian`) | Single-agent runtime; Codebuff agent definitions (`.agents/`) are intentionally **not** ported | Run the three roles yourself in three separate, clearly-labelled passes (`AGENTS.md` says exactly this for hosts without a subagent mechanism). The `aaos-sprint` skill lays out the loop; never audit in the same pass that produced the code. |
| `/sprint [N]` slash command | No slash-command catalog | Ask in prose: *"Run Sprint N end-to-end (implement → test → audit)"* — that triggers the `aaos-sprint` skill. |
| Permission guardrail on `docs/architecture/**` (`.claude/settings.json`) | No permission engine | Advisory only: edits to `docs/architecture/**` are post-freeze changes; ask the human / draft the ACR (freeze §15) before writing. |
| `model:` pins per agent | Session model applies (currently DeepSeek-V4-Flash through Freebuff) | Keep changes small and verified; never invent an API, dependency, or component that isn't already in the repo or its docs. |

## Rules Freebuff follows (binding, restated from AGENTS.md — the docs are the binding text)

- This is an **Android Automotive (AAOS)** platform: a generic, AI-first, fully local agent (not a
  chatbot) with an Urdu / Roman-Urdu / code-switch first-class language layer. The architecture is
  **frozen** (Phase 0.8); changes to a frozen boundary require an Architecture Change Record
  accepted by a human. Items marked `DECIDED` are not relitigated.
- Work one roadmap sprint at a time (§19–§27; Sprint N lives at roadmap §(18+N)) — never
  parallelize UI/SLM/RAG/voice/AAOS/LangGraph/memory before the deterministic core is proven.
- Module dependency direction is a build-graph rule: `:domain` stays pure Kotlin with zero
  dependencies; `:vehicle-integration` is the only module that may import `android.car`; every
  arrow points toward `:domain`. `kotlinx.*` is allowed in `:domain`; Android, LangGraph, SLM, and
  RAG/vector frameworks are not.
- Implement against the pinned contract spec field-for-field — `schemaVersion: Int` on every
  wire-boundary object, closed enums reject unknown values (never coerce), no tool catalog entry
  for a safety-critical operation (ADR-008), no success wording without verification (`MATCHED` /
  `CLOSE_MATCH` only, and `CLOSE_MATCH` is a caveat).
- Read the relevant `docs/architecture/` file and existing implementation before changing code;
  reuse existing abstractions; prefer the repo's Kotlin, lifecycle-aware, coroutine-based,
  UI/domain/data-separated conventions where the design documents specify them.
- Run the appropriate Gradle checks (`./gradlew <module>:test`, lint, or a build) after significant
  changes whenever the environment allows; if a command cannot run here (e.g. AAOS emulator, real
  vehicle, or a missing local SDK piece), say so plainly instead of claiming success.
- Ask before writing to `docs/architecture/**`; treat the stale `../../system_design_phases/`
  archive as read-only and never as a substitute for `docs/architecture/`.

## Running Freebuff for this repository

Open **this folder** (the repo root — the folder containing `AGENTS.md`, `.agents/`, and
`docs/architecture/`) as the workspace. All agent/skill paths are relative to it; do not launch
from a parent directory.

CLI:

```bash
npm install -g freebuff
cd /path/to/AuroCopilot        # the repo root, wherever this project lives on your machine
freebuff
```

Good first prompts (Freebuff has no slash commands; phrase them as prose):

```text
Implement Sprint 1 end-to-end (implement -> test -> audit) and report the guardian verdict.
Audit the current diff against the frozen architecture.
Where does the capability registry belong?
```

Freebuff Desktop / Cloud / Web are the same agent with the same file resolution — the important
part is that the workspace root is this folder, so `AGENTS.md` and `.agents/skills/` are picked up.
