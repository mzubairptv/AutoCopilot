#!/bin/sh
# verify-setup.sh — structural checks on the AAOS agent setup.
#
# Four check groups:
#   1. every *.md path referenced by the setup resolves on disk
#   2. every agent/skill/command/rule file has parseable frontmatter with its host's required keys
#   3. all four hosts expose the same 3 agents and 3 skills, by name, and the Freebuff host's
#      .agents/skills stays byte-identical to the canonical .claude/skills
#   4. every file in docs/architecture/ appears in at least one doc-map table
#
# It deliberately does NOT compare prose across hosts — see docs/AGENT_SETUP_PARITY.md for the
# differences that are intentional.
#
# Usage:  sh tools/verify-setup.sh

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd) || exit 1
cd "$ROOT" || exit 1

TMP=${TMPDIR:-/tmp}/aaos-verify-$$
mkdir -p "$TMP" || exit 1
trap 'rm -rf "$TMP"' EXIT INT TERM

fails=0
ok()   { printf '  ok    %s\n' "$1"; }
bad()  { printf '  FAIL  %s\n' "$1"; fails=$((fails + 1)); }
head_() { printf '\n== %s\n' "$1"; }

# Files whose absence is intentional:
#   - the 12 freeze-§16 consolidated deliverables are mapped, not authored (see CLAUDE.md)
#   - ARCHITECTURE.md is a fragment of the stale archive's space-separated Phase 0.3 filename,
#     quoted in the docs to warn against it
#   - knowledge.md: Codebuff/Freebuff reads one project file per directory (its preferred name
#     first, then AGENTS.md); creating one here would shadow AGENTS.md, so it is deliberately
#     absent and AGENTS.md stays the single instruction file (docs/FREEBUFF_SETUP.md)
KNOWN_ABSENT='
ARCHITECTURE_BASELINE.md
DOMAIN_MODEL.md
TOOL_PROTOCOL.md
CAPABILITY_MODEL.md
CONTEXT_MODEL.md
RAG_ARCHITECTURE.md
MEMORY_ARCHITECTURE.md
VOICE_ARCHITECTURE.md
SAFETY_SECURITY_PRIVACY.md
EVALUATION_PLAN.md
LANGGRAPH_ORCHESTRATION.md
ARCHITECTURE.md
knowledge.md
'

SCAN='.claude .cursor .zcode .verdent .agents CLAUDE.md AGENTS.md README.md GETTING_STARTED.md docs/AGENT_SETUP_PARITY.md docs/FREEBUFF_SETUP.md'

# ---------------------------------------------------------------- 1. doc paths resolve
head_ '1. referenced *.md paths resolve'

# The \b keeps '.mdc' (Cursor rule files) from being clipped to a bogus '.md' reference.
# shellcheck disable=SC2086
grep -rhoE '[A-Za-z0-9_.-]+\.md\b' $SCAN 2>/dev/null | sort -u > "$TMP/refs"

refcount=0
while IFS= read -r name; do
	[ -n "$name" ] || continue
	refcount=$((refcount + 1))
	if [ -n "$(find . -name "$name" -print -quit 2>/dev/null)" ]; then
		continue
	fi
	if printf '%s' "$KNOWN_ABSENT" | grep -qx -- "$name"; then
		continue
	fi
	bad "referenced but not found on disk: $name"
	grep -rlF -- "$name" $SCAN 2>/dev/null | sed 's/^/          cited in /'
done < "$TMP/refs"
ok "checked $refcount distinct *.md references"

# ---------------------------------------------------------------- 2. frontmatter
head_ '2. frontmatter parses and carries required keys'

# check_fm <file> <key>...
check_fm() {
	f=$1
	shift
	if [ ! -f "$f" ]; then
		bad "missing file: $f"
		return
	fi
	if [ "$(head -n 1 "$f")" != '---' ]; then
		bad "$f: first line is not ---"
		return
	fi
	awk 'NR==1{next} /^---[ \t]*$/{closed=1; exit} {print} END{if(!closed) exit 3}' \
		"$f" > "$TMP/fm" 2>/dev/null
	if [ $? -eq 3 ]; then
		bad "$f: frontmatter never closed"
		return
	fi
	missing=''
	for k in "$@"; do
		grep -q "^$k:" "$TMP/fm" || missing="$missing $k"
	done
	if [ -n "$missing" ]; then
		bad "$f: missing frontmatter key(s):$missing"
	else
		ok "$f"
	fi
}

for a in .claude/agents/*.md; do
	check_fm "$a" name description tools model
done
for s in .claude/skills/*/SKILL.md; do
	check_fm "$s" name description
done
for c in .claude/commands/*.md; do
	check_fm "$c" description
done

for r in .cursor/rules/*.mdc; do
	check_fm "$r" description alwaysApply
done
for a in .cursor/agents/*.md; do
	check_fm "$a" name description model
done
for s in .cursor/skills/*/SKILL.md; do
	check_fm "$s" name description
done

for a in .zcode/agents/*.md; do
	check_fm "$a" name description tools
done
for s in .zcode/skills/*/SKILL.md; do
	check_fm "$s" name description
done
for c in .zcode/commands/*.md; do
	check_fm "$c" description
done

for a in .verdent/agents/*.md; do
	check_fm "$a" name description
done
for s in .verdent/skills/*/SKILL.md; do
	check_fm "$s" name description
done
for c in .verdent/commands/*.md; do
	check_fm "$c" description
done
for s in .agents/skills/*/SKILL.md; do
	check_fm "$s" name description
done

# frontmatter name: must equal the filename, or the host resolves the wrong agent
for a in .claude/agents/*.md .cursor/agents/*.md .zcode/agents/*.md .verdent/agents/*.md; do
	want=$(basename "$a" .md)
	got=$(sed -n 's/^name:[ ]*//p' "$a" | head -n 1 | tr -d '"'"'"' \r')
	if [ "$want" != "$got" ]; then
		bad "$a: frontmatter name '$got' != filename '$want'"
	fi
done
for s in .claude/skills/*/SKILL.md .cursor/skills/*/SKILL.md .zcode/skills/*/SKILL.md .verdent/skills/*/SKILL.md .agents/skills/*/SKILL.md; do
	want=$(basename "$(dirname "$s")")
	got=$(sed -n 's/^name:[ ]*//p' "$s" | head -n 1 | tr -d '"'"'"' \r')
	if [ "$want" != "$got" ]; then
		bad "$s: frontmatter name '$got' != directory '$want'"
	fi
done
ok 'frontmatter name matches filename/directory everywhere'

# the read-only guardian must be read-only in each host's own idiom
grep -q '^tools:.*Write' .claude/agents/aaos-architecture-guardian.md &&
	bad '.claude guardian has Write in tools'
grep -q '^readonly:[ ]*true' .cursor/agents/aaos-architecture-guardian.md ||
	bad '.cursor guardian is missing readonly: true'
grep -q '^tools:.*Write' .zcode/agents/aaos-architecture-guardian.md &&
	bad '.zcode guardian has Write in tools'
grep -q '^tools:.*Write' .verdent/agents/aaos-architecture-guardian.md &&
	bad '.verdent guardian has Write in tools'
grep -qi 'read.only' .verdent/agents/aaos-architecture-guardian.md ||
	bad '.verdent guardian is missing a read-only declaration'
ok 'guardian is read-only in all four hosts'

# ---------------------------------------------------------------- 3. cross-host parity
head_ '3. all four hosts expose the same agents and skills'

agents_of() { find "$1/agents" -maxdepth 1 -name '*.md' 2>/dev/null | sed 's|.*/||; s|\.md$||' | sort; }
skills_of() { find "$1/skills" -maxdepth 2 -name 'SKILL.md' 2>/dev/null | sed 's|.*/\([^/]*\)/SKILL.md$|\1|' | sort; }

agents_of .claude > "$TMP/a-claude"
agents_of .cursor > "$TMP/a-cursor"
agents_of .zcode  > "$TMP/a-zcode"
agents_of .verdent > "$TMP/a-verdent"

# 'sprint' in .cursor/skills is Cursor's slash-command equivalent, not a knowledge skill
skills_of .claude                       > "$TMP/s-claude"
skills_of .cursor | grep -vx 'sprint'   > "$TMP/s-cursor"
skills_of .zcode                        > "$TMP/s-zcode"
skills_of .verdent | grep -vx 'sprint'  > "$TMP/s-verdent"

for pair in 'a-claude a-cursor agents:claude-vs-cursor' \
            'a-claude a-zcode  agents:claude-vs-zcode' \
            'a-claude a-verdent agents:claude-vs-verdent' \
            's-claude s-cursor skills:claude-vs-cursor' \
            's-claude s-zcode  skills:claude-vs-zcode' \
            's-claude s-verdent skills:claude-vs-verdent'; do
	# shellcheck disable=SC2086
	set -- $pair
	if diff -u "$TMP/$1" "$TMP/$2" > "$TMP/d" 2>&1; then
		ok "$3 match ($(wc -l < "$TMP/$1" | tr -d ' ') entries)"
	else
		bad "$3 differ:"
		sed 's/^/          /' "$TMP/d"
	fi
done

# /sprint must have an entry point in every host
[ -f .claude/commands/sprint.md ]   || bad 'missing .claude/commands/sprint.md'
[ -f .cursor/skills/sprint/SKILL.md ] || bad 'missing .cursor/skills/sprint/SKILL.md'
[ -f .zcode/commands/sprint.md ]    || bad 'missing .zcode/commands/sprint.md'
[ -f .verdent/commands/sprint.md ]  || bad 'missing .verdent/commands/sprint.md'
[ -f .verdent/skills/sprint/SKILL.md ] || bad 'missing .verdent/skills/sprint/SKILL.md'
grep -q '^disable-model-invocation:[ ]*true' .cursor/skills/sprint/SKILL.md ||
	bad '.cursor/skills/sprint needs disable-model-invocation: true to act as a slash command'
grep -q '^disable-model-invocation:[ ]*true' .verdent/skills/sprint/SKILL.md ||
	bad '.verdent/skills/sprint needs disable-model-invocation: true to act as a slash command'
ok '/sprint entry point present in all four hosts'

# Verdent resolves /sprint from the user-level command catalog (~/.verdent/commands/) -
# the repo copy is the source of truth, the installed copy must match it
if [ -d "$HOME/.verdent" ]; then
	[ -f "$HOME/.verdent/commands/sprint.md" ] ||
		bad "missing $HOME/.verdent/commands/sprint.md (Verdent command catalog install)"
	# Compare CONTENT, not bytes. A host install may normalize line endings (the Verdent
	# catalog writer on Windows writes LF where the repo copy is CRLF), and a byte diff then
	# fails on a file whose text is identical — a false alarm that hides a real drift the next
	# time one appears. \r is stripped from both sides before the comparison.
	if diff -q <(tr -d '\r' < .verdent/commands/sprint.md) \
	           <(tr -d '\r' < "$HOME/.verdent/commands/sprint.md") >/dev/null 2>&1; then
		ok 'user-level /sprint command matches the repo copy'
	else
		bad "$HOME/.verdent/commands/sprint.md does not match .verdent/commands/sprint.md (content differs)"
	fi
fi

# each host needs an always-loaded entry point
[ -f CLAUDE.md ] || bad 'missing CLAUDE.md (Claude Code entry point)'
[ -f AGENTS.md ] || bad 'missing AGENTS.md (ZCode/Cursor/Codex/Verdent entry point)'
[ -f .cursor/rules/aaos-frozen-architecture.mdc ] ||
	bad 'missing .cursor/rules/aaos-frozen-architecture.mdc (a .md there would be ignored)'
ok 'entry point present for all four hosts'

# Freebuff host (docs/FREEBUFF_SETUP.md): the runtime loads skills from .agents/skills but has
# no agent/command schema, so .agents holds skills only and must mirror the canonical
# .claude/skills byte-for-byte. The three roles come from AGENTS.md's three-pass workflow, not
# from .agents/agent definitions.
if [ -d .agents/skills ] && diff -r -q .claude/skills .agents/skills >/dev/null 2>&1; then
	ok '.agents/skills byte-identical to .claude/skills (Freebuff host)'
else
	bad '.agents/skills drifted from .claude/skills (re-run: cp -r .claude/skills/* .agents/skills/)'
fi
[ -d .agents/agents ] && bad '.agents/agents present — Freebuff roles are intentionally not ported'

# ---------------------------------------------------------------- 4. doc-map coverage
head_ '4. every architecture doc is reachable from a doc map'

MAPS='CLAUDE.md AGENTS.md .cursor/rules/aaos-frozen-architecture.mdc'
n=0
for d in docs/architecture/*.md; do
	n=$((n + 1))
	base=$(basename "$d")
	# shellcheck disable=SC2086
	if ! grep -qlF -- "$base" $MAPS > /dev/null 2>&1; then
		bad "$base appears in no doc-map table ($MAPS)"
	fi
done
ok "checked $n docs in docs/architecture/ against the doc maps"

# ---------------------------------------------------------------- summary
printf '\n'
if [ "$fails" -eq 0 ]; then
	printf 'PASS — all checks clean\n'
	exit 0
fi
printf 'FAIL — %s problem(s)\n' "$fails"
exit 1
