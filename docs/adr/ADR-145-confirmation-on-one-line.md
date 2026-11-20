# ADR-145 — The confirmation on one line, and the layout guard measures a settled turn

**Status:** accepted 2026-11-21, fixing CI run 44364186199 (owner: "diagnose the issue, fix the issues").
**Kind:** ADR. `:aaos-shell` presentation and its device test; no boundary, dependency or string change. The §13.2
authority is unchanged: both buttons still only submit the answer word.

## Problem

`LayoutRegressionDeviceTest.the_conversation_list_is_usable_with_a_pending_confirmation` failed once on the 1024x768
emulator: 20.96 dp against its 99 dp floor. Two reruns at the same commit — the class alone (run 44372772009) and the
full job's class order (run 44805909035) — both measured **101.31 dp**, and the tour's screenshot of the state is healthy.
So: (1) the test measured the moment the prompt appeared, when the in-flight card can still be on screen for a frame —
a race, not the layout; and (2) the settled layout itself cleared its floor by only 2.3 dp.

## Decisions

- **D1 — One line when it fits.** From a 720 dp card width, the question and its Yes / No answers share one row
  (question `weight(1f)`, up to two lines; answers at least 160 dp wide, 76 dp tall). Narrower windows keep ADR-143's
  stacked card. The line the question cost goes to the conversation.
- **D2 — Measure the settled turn.** The test now also waits for the in-flight card (`TURN_PROGRESS_TEST_TAG`, new) to
  leave before measuring. A failure card does not leave, so a real failure state is still measured.
- **D3 — The tree on failure** (from commit 6a30b9a): a failing floor prints the semantics tree to logcat.

## Proofs

- Host render `copilot_confirmation` looked at; `:aaos-shell` unit tests, `compileDebugAndroidTestKotlin`, assemble and
  lint run on this host.
- **The device proof is the next full CI run** on the branch; this ADR states its result only after it is read.
