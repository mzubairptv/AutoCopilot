---
description: Run an AAOS roadmap sprint end-to-end (implement -> test -> architecture audit)
---

Run the aaos-sprint workflow for the AAOS AI platform.

Sprint: $ARGUMENTS

If a sprint number is given above, target that sprint (after confirming earlier sprints aren't
incomplete). If empty, determine the current sprint from the codebase state — git log, the
docs/adr/ registry, and the ladder table in GETTING_STARTED.md §1 are the living record. The
roadmap's own list ends at Sprint 9 (§19–§27; Sprint N = §(18 + N)); the approved post-roadmap
extension ladder continues past it, and each extension sprint carries its own ADR — read that ADR
before kicking the sprint off. Do not assume Sprint 1, and do not refuse an extension-sprint
number just because it is beyond §27.

Follow the full loop from the aaos-sprint skill: confirm sprint scope, delegate implementation to
the aaos-implementer subagent, delegate test-writing to the aaos-tester subagent, then run the
aaos-architecture-guardian subagent against the diff and route its verdict. Escalate any
frozen-boundary tension to me instead of deciding it.
