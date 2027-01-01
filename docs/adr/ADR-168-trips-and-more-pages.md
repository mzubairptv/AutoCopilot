# ADR-168 — Trips, System, Drivers and Activity: one chip, and erasing asks first

**Status:** accepted 2027-01-01 by the owner (approval of the UI redesign plan, which covers one record per step). **Kind:**
ADR. It **amends** ADR-142 (order and headings on Trips), ADR-102 (where the agent graph stands on System) and the delete
buttons of ADR-089, ADR-118 and ADR-128. No module edge, library, permission, manifest entry, wire field or tool-catalog
entry changes.

## Context

- "Delete profile", "Erase trip history", "Erase activity", "Erase driving data" and "Delete these details" each erased at
  one press. So did a shorter retention period: one wrong tap on "7 days" deleted every older trip.
- "Pick one of these" had three looks: square chips, round buttons and the Graphs pills (UI audit F14).
- On System, an engineering view of the agent graph stood above the language and memory settings (F19).
- Several headings repeated the page's own title (F18). Chart labels on Trips were 11 to 13 sp, under the 16 sp floor.

## Decision

- **D1. Erasing asks first.** The five buttons name what goes, with "Keep it" beside the action. Four say that it cannot be
  undone; the car's details say that they can be entered again. A shorter retention period asks too, because it deletes at
  once; a longer one does not. All of it is offered only while parked, and an open question goes when the car starts to move.
- **D2. A confirmed erase is finished.** It starts at once and leaving the page does not cancel it.
- **D3. One chip.** `ChoiceChip` is the only "pick one" control on these pages: a 76 dp pill, filled when chosen and stated
  as selected to a screen reader.
- **D4. Trips.** The four totals come first, then the week beside moving and idle time, then the latest trip, in two columns
  where it fits. The score's number and word are lifted from the band's dark fill so they can be read.
- **D5. System.** Status, then memory, language and voice, motion, data and privacy. The agent graph is last and closed.
- **D6. Drivers and Activity.** No heading that repeats the tab. A driver row has one button, "Switch to this driver";
  deleting is behind "more". The privacy lines follow the list.
- **D7. From the audit of ADR-167.** An unreadable trip file makes the health headline "Some items need a look" on
  Diagnostics and Home, and a dial says "Beyond the gauge scale" to a screen reader.

## Recorded, not fixed

- "Clear stored memory" in the memory settings still clears at one press.
- The limits for single signals only save; they delete at the next cleanup, as ADR-141 decided.
- "Mark done today" on Service is not locked by itself; the page lock covers it.
- Below 760 dp the four totals are still two by two.
- The fifteen new or changed Urdu strings have not been checked by a native reviewer.

## Evidence

- Screen suite on GitHub (run 53184705432): 492 of 495 passed, 0 failed, 3 skipped. All modules (run 53184755399): 2749 of
  2752, 0 failed, 3 skipped. Both trees also held a rule change that is recorded separately.
- Broken on purpose (run 53183858579): an erase button that does not ask failed 7 tests.
- The guardian's audit found no blocker. Its points on the retention periods, the wording, the cancelled erase, the headings
  and the spoken labels are fixed above. The retention question and the erase that outlives its page each have a test.
- Renders: `docs/evaluation/host-renders/2027-01-01-ui-step5-trips-and-more/`. Nothing here has run on a
  real head unit.
- Emulators (run 53187405111, commit a64f465, 2027-01-01), 0 failed: 68 cases at 1408×792, 15 at 1024×768, 8 on the 1024×600
  Android 13 head-unit build, 3 with the real model. The conversation list measured 243.8 dp at launch and 160 dp with a card
  or a question at 1408×792; 227.1 and 143.2 dp at 1024×768 (floors 200, 127 and 99).
- The emulator's Urdu tour showed a unit drawn alone as "C°". Fixed on the dials and graphs in 1ad6e7a, with a test (screen
  suite, run 53189517639: 493 of 496 passed, 0 failed, 3 skipped), and filmed again in run 53190123676. Those pictures are the
  README's.
