# ADR-166 — The Copilot screen: the horizon, one action row and one input row

**Status:** accepted 2027-01-01 by the owner (approval of the UI redesign plan, which covers one record per step). **Kind:**
ADR. It **amends** ADR-049 (reply and body sizes), ADR-102 (colour of the last command), ADR-103 (input row), ADR-143 (where
the result is shown) and ADR-165 (how the car is drawn). No module edge, library, permission, manifest entry, tool or wire
field changes.

## Context

- The result of a command was a badge at the top of the screen, away from the conversation and from the microphone.
- After a **spoken** command the badge said "no command yet": the result of the usual way to give a command was never shown.
- Status, microphone, failure and question rows could stack up and push the conversation out of a 433 dp high window.
- On the 1024x768 AAOS emulator, ADR-165's Home ended the emulator's process each time it opened.

## Decision

- **D1. The horizon.** One strip above the input row says what is happening now and how the last command ended, beside a
  small copy of Home's car and over one lit line. Every light has its words; colour is never alone.

  | State | Light | Words |
  |---|---|---|
  | No command | dim | "No command yet", later "No result to show" |
  | Listening, working, speaking | the brand's gradient | the phase |
  | A question is waiting | white | "Needs your answer" |
  | A read | the car's light | the values |
  | Verified | green, and the cabin is green | "Confirmed by the car: 22 °C" |
  | Close, not exact | amber, cabin dark | both values |
  | Failed or denied | red | the reason |

- **D2. The result stays** while the car listens again, and goes when the next request starts: it is about another command.
  Where both do not fit on one line, the result takes its own. Neither is cut short.
  The list keeps its newest turn in view also when a row appears under it and makes it shorter.
- **D3. Spoken commands show their result too.** `UiPushToTalkOutcome` and `UiAnswerOutcome` carry the same
  `CommandResult` a typed turn does. A press that heard nothing leaves the last result; a failed one clears it, so an old
  green result never stands beside a command that did not go through. These are display fields inside `:voice` and `:ui`;
  `:voice` still names no `:tooling` type. The plan had said `:ui` would not change; it had to, for this.
- **D4. One action row.** At most one row asks for something, in this order: the yes/no question, a failure's Dismiss, the
  microphone permission.
- **D5. One input row.** `CopilotInputRow` replaces `AdaptiveInputRow`. Parked: Mic, the text field with Send inside it, and
  "More" (language, memory, analytics). Driving or unknown: Mic, language, analytics, and no typing, as before. In a narrow
  window Mic and Send are icons with the same spoken names.
- **D6. Sizes and units.** Replies are 24 sp, 28 sp while driving. "22 °C" never breaks across lines, and keeps that order
  inside Urdu.
- **D7. The car is drawn by the CPU into a bitmap,** and only the bitmap goes to the graphics driver. On the emulator the
  outlines (stroked paths) ended the process: the same build passed without them, and failed with the gradients, the clips,
  the window pillar or the round joins removed instead. The bitmap is redrawn only when a light changes.

There is no sound-wave animation: the app has no live microphone level to draw.

## Recorded, not fixed

- Reply texts still use a dash ("Done — climate is on"). They belong to the response templates, not to this screen.
- On 1024x768, with the memory settings open, the conversation is about 92 dp high.
- A knowledge source is named in English ("Warning lights") under an Urdu reply.
- The nine new Urdu strings have not been checked by a native reviewer.

## Evidence

- **Emulator, 1024x768** (run 53178627446): 35 of 35 device tests passed, with 20 screenshots. The conversation list is 227 dp
  high at launch (floor 200), 143 dp with the microphone blocked (floor 127) and 143 dp with a question waiting (floor 99).
  The run before it (53177514243) checked the lit line's ends on the same display.
- All modules on GitHub (run 53178585328): 2742 of 2745 tests passed, 0 failed, 3 skipped. That run also held the next rule
  change, which is recorded separately.
- After the last fix (a row that appears under the conversation no longer covers the newest answer), with the next step's
  Car pages in the same tree: screen suite 488 of 491 (run 53180763697), all modules 2745 of 2748 (run 53180769891), each
  with 0 failed and 3 skipped, and 35 of 35 on the 1024x768 emulator with the same three heights (run 53180708872).
- Mutation check (run 53177683087): painting a close match green fails two tests.
- Why the emulator ended (D7): builds with one drawing step removed each, on the 1024x768 emulator. Only the builds without
  the outlines, or without the car, kept running.
- The guardian audit found one blocker, an old green result left beside a failed spoken command, and it is fixed (D3).
- Pictures: `docs/evaluation/host-renders/2027-01-01-ui-step3-copilot/`.
- **Not run on a real head unit, and not on the 1408x792 or 1024x600 emulators.** They follow in the redesign's last step.
