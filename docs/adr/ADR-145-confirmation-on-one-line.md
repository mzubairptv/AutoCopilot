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

- **D1 — One line when it fits.** From a 600 dp card width, the question and its Yes / No answers share one row
  (question `weight(1f)`, up to two lines; answers at least 140 dp wide, 76 dp tall). Narrower windows keep ADR-143's
  stacked card. The line the question cost goes to the conversation. The first threshold, 720 dp, was too high: run
  44808779263 still measured 101.31 dp, because the 1024x768 emulator's pane is about 650 dp wide (a host render at
  650 dp now pins the one-line card). A value and its unit are joined by a no-break space ("24 °C" never splits).
- **D2 — Measure the settled turn.** The test now also waits for the in-flight card (`TURN_PROGRESS_TEST_TAG`, new) to
  leave before measuring. A failure card does not leave, so a real failure state is still measured.
- **D3 — The tree on failure** (from commit 6a30b9a): a failing floor prints the semantics tree to logcat.

## Proofs

- Host render `copilot_confirmation` looked at; `:aaos-shell` unit tests, `compileDebugAndroidTestKotlin`, assemble and
  lint run on this host.
- Run 44808779263 (720 dp threshold): the 1024x768 job PASSED with the settled-turn wait, at 101.31 dp — the race is fixed,
  the margin was not yet. Run 44821414393 (600 dp threshold, commit a67fe18): **all 7 jobs passed**, and the 1024x768 pending-confirmation
  list measured **129.96 dp** (floor 99) — up from 101.31 dp; launch 264.10 dp and the mic card 156.51 dp unchanged.
