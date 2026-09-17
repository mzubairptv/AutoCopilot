---
name: sprint
description: Run an AAOS roadmap sprint end-to-end (implement -> test -> architecture audit). Invoke explicitly with /sprint [N].
disable-model-invocation: true
---

# /sprint [N]

Run the `aaos-sprint` workflow for the AAOS AI platform.

If a sprint number was given, target that sprint — after confirming earlier sprints aren't
incomplete. If none was given, determine the current sprint from the repo state: git log, the
`docs/adr/` registry, and the ladder table in `GETTING_STARTED.md` §1. The roadmap's own list ends
at Sprint 9 (§19–§27); the approved post-roadmap extension ladder continues past it, and each
extension sprint carries its own ADR — read that ADR before kicking the sprint off. Do not assume
Sprint 1, and do not refuse an extension-sprint number just because it is beyond §27.

Follow the full loop from the `aaos-sprint` skill:

1. Confirm the sprint's scope against roadmap §(18 + N).
2. Delegate implementation to the `aaos-implementer` subagent (installed at
   `~/.verdent/subagents/`).
3. Delegate test-writing to the `aaos-tester` subagent.
4. Run the `aaos-architecture-guardian` subagent against the diff and route its verdict —
   `CLEAR TO PROCEED` closes the sprint; `ARCHITECTURE BLOCKER(S) FOUND` goes back to the
   implementer as concrete fixes, then re-audit.

Escalate any frozen-boundary tension to the user instead of deciding it yourself.
