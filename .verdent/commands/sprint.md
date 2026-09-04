---
description: Run an AAOS roadmap sprint end-to-end (implement -> test -> architecture audit)
---

Run the aaos-sprint workflow for the AAOS AI platform.

Sprint: $ARGUMENTS

If a sprint number is given above, target that sprint (after confirming earlier sprints aren't
incomplete). If empty, determine the current sprint from the codebase state and
docs/architecture/IMPLEMENTATION_ROADMAP.md — Sprint N is at roadmap §(18 + N), and if nothing has
been built yet it's Sprint 1.

Follow the full loop from the aaos-sprint skill: confirm sprint scope, delegate implementation to
the aaos-implementer subagent, delegate test-writing to the aaos-tester subagent, then run the
aaos-architecture-guardian subagent against the diff and route its verdict. Escalate any
frozen-boundary tension to me instead of deciding it.
