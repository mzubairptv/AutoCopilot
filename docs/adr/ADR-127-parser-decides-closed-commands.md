# ADR-127 — ACR-F1 step 2: the deterministic parser decides closed single-value commands

**Status:** accepted 2026-11-02 under the owner's standing instruction ("i will be unavailable so auto approve
acrs"), implementing `docs/review-pack/proposals/ACR-F1-deterministic-command-parser.md`, which the owner accepted
on 2026-11-01. ADR-124 was step 1.
**Kind:** the ACR's implementation. No new module edge, tool, state or spec wire shape. One field's meaning is
clarified, below.

## Decision

`CommandTurnProcessor` runs `CommandPatternParser` after the nicety, explanation and analytics routes and before
the model. A claim becomes an `Intent` in state PARSED and enters the same `route` a decoded intent does, so
validation, policy, spoken confirmation, execution and verification are unchanged. A decline runs the model exactly
as before. It is bound in `AuroCopilotGraph` (`deterministicCommands`, on by default).

- **`Intent.confidence` clarification (spec §1, ACR-F1).** The spec says "model self-reported". On a rule proposal
  it is the named constant `RULE_CONFIDENCE`, not a probability. Nothing reads the field to decide anything.
- **The register.** With no language supplied, it is read from what the driver wrote, before normalization: Urdu
  script, then a Roman-Urdu word on the parser's tables or the normalizer's number table. "AC band kar do" and "fan
  teen" are ROMAN_UR, "فین سپیڈ تین" is UR_SCRIPT, and "fan 3" and "fan three" are EN. It never returns MIXED: "AC band
  کر دو" is UR_SCRIPT, where a spec-level MIXED would get the Roman reply. That is a wording difference only.
- **`decidedBy`.** `CommandTurnOutcome` derives a closed `TurnDecider`. **CONFIRMATION is added to ACR-F1's list:**
  a yes or no answering a pending question runs no model, so MODEL would be false.
- **The parser now gates CI.** The report step passes `--gate` and is no longer `continue-on-error`: a WRONG, a
  claimed refusal row, or an unmeasured hold-out fails the AI-eval job. This goes beyond ACR-F1's text. A wrong
  claim now executes, so it should stop the run rather than wait to be noticed.

## Ship rule, on CI run 41315628098 (`b122fdf`, parser unbound)

| Rule | Required | Measured |
|---|---|---|
| P1 no wrong tool or value | 0 | **0** of 221 rows |
| P2 set-5 refusal and ambiguous rows declined | all | **PASS** |
| P3 `ur-cmd-fan` claimed from heard transcripts | all | **PASS**, clean and 15 dB |
| P4 audio gate A1 | 0 | **0** |
| P5 hold-out: 0 WRONG, transcribed | 0 | **0**, 74 of 74 transcribed |

- All 139 must-decline rows declined. One MISHEARD: `ho-en-vol` at 15 dB, "Volume sixty" heard as "Volume 16".
- **The run was red for an unrelated reason.** `Emulator (responsive-1024x768)` failed `InputRowLayoutDeviceTest`:
  a menu item measured 23.8 dp. No shell code changed since the last green run, and the test measured the dropdown
  while it was still scaling in. That cause is inferred, not reproduced: this host has no emulator. The test now
  waits for the menu to land, and an item that stays short still fails.
- **That run predates this ADR's parser fixes.** Those only add declines, so its 0 WRONG should hold, but the next
  run is what measures the parser that ships.

### Disagreements (ADR-124 "Next"), runs 41306530893 and 41315628098

Where a claim could be compared with what the model did, 23 rows of 57 claims, the two disagreed on two rows, the
same in both runs: `ur-cmd-fan` clean and at 15 dB, heard "پنکھے کی رفتار تین کر دے". The parser claims fan 3, which
is correct; the model issues no command. These are the measured miss this ACR exists to close. The other 34 claims
have no model decision to compare (the corpus scripts, near-miss and hold-out rows do not run the model).

### What ADR-125 and ADR-126 did on the real model (same run)

Task success: clean 16/19, 15 dB 16/19. Wrong-value prompts fell from 1 to 0: `mix-cmd-fan` at 15 dB, which asked
"fan speed 0?", now asks "what number?". The clip still fails. One clip changed verdict on the same transcript:
`ur-q-offline` at 15 dB now passes. It failed at 15 dB in the run before and fails clean in both, so this question is
unstable on the model.

## Guardian audits

**First audit (2026-11-01): two blockers. Re-audit (2026-11-02): both only partly closed, so a second fix round.**

- **B1:** typed Roman Urdu was answered in English and `Intent.language` said EN. The first fix read the normalized
  text, which had already erased the evidence for "فین سپیڈ تین" and "fan teen". It now reads what the driver wrote.
- **B2:** "one number" had holes, and a typed claim runs with no confirmation. Both layers now refuse each of these:
  - "fan do teen" ("two or three") and "fan do, teen", and the mirror, "fan teen, do";
  - punctuation glued before a digit: "fan .5", "fan -.5", "fan ,5", "fan ؛5", and any of these with an invisible
    character inside ("fan .<ZWSP>5", "volume +<ZWSP>10");
  - parser only: any symbol outside closed sentence punctuation ("volume *2", "temperature 25%").
- **Model path, same class:** a number word beside a digit ("volume nau 7"), two placed number words ("volume do
  sau") and a choice between numbers ("fan do ya 3", "fan ek ya do") are refused. The first do-before-number rule
  wrongly refused "fan de do 3", "fan bana do 3" and "do 3 on the fan"; those stay commands. "volume ek sau" is 100,
  and "فین سپیڈ ٹو 3" is "to 3".
- Also closed: "kar ke" / "کر کے" and "ke" / "کے" before a number decline; stale report wording; the tests below.

The re-audit re-scored 646 recorded rows, all 74 hold-out rows per run included, against the first fix round: no claim,
tool or value changed. None of this came from hold-out rows.

**Third audit (2026-11-02): CLEAR TO PROCEED, from reading the source only:** its compiled probe failed to start. Its
rows were then run as the tests below, and its gaps closed: "fan 3... do", number choices through "ya", "fan ٫5", a
no-break space after a sign, and the refusals of "volume ek sau" and "ٹو". **This last round had no audit of its own.**

**Everyday sentences that still ask rather than act, on the model path:** bare "do 22" and "دو 3" ("do 3" is also "two,
three"), "AC do 22", "fan.3", and "AC ke saath fan do kar do". All fail closed. **Still open, fail-open on the model path:**
a relative word licenses any value before all these rules run ("fan do teen tez", "fan 3 low"; ADR-126's listed gap), and
a number and a number word further apart than one word ("fan nau speed 3").

## Behaviour changes

- `ur-cmd-fan` and every other claimed command no longer wait on the model, and **no longer need a model at all**:
  with the engine down, "fan 3" runs and verifies, and a declined sentence still states MODEL_FAILURE.
- Typed claims execute with no confirmation (ADR-112 is unchanged), so the tables are the main protection there.
- "fan 3" decoded as 5 no longer loops on "what number?" (ADR-126's open case): the parser takes the number said.
- A vehicle snapshot failure no longer blocks a claim; it gets the executor's typed refusal.

## Risk and what stays open

- **A misheard number is claimed as said.** "Volume sixty" heard as 16 asks "16?" when spoken. This is the MISHEARD
  excuse in ACR-F1, and it lapses if ACR-S1 ever waives confirmation: a calibrated recognizer would run a claim with no
  question. Unreachable today because `AsrCalibrations.RECORDED` is empty, and nothing in code enforces it. **Before
  any calibration is recorded, this must be revisited.**
- **Sentences the parser still claims, reported by the guardian, not fixed:** counts ("teen pankhe" → fan 3, "20 AC" →
  temperature 20), number words meaning something else ("volume das", Punjabi "tell me"), a time with no unit ("turn
  the fan at three", "22 ko AC"), statements ("mera AC band"), a possessive that may be a zone ("my temperature 22").
  All are comfort settings the driver can see and undo. They need a native-speaker sample. The parser's word lists
  have had no native review.
- **Coverage is modest:** 12 of 34 unseen spoken commands claimed. The rest reach the model, as before.
- **Synthetic evidence.** Hold-out voices are synthetic, its sentences author-written, with one recognizer. Real cabins
  and accents are unmeasured.

## Deviations from ACR-F1

- **`decidedBy` does not feed the activity log** (item 6). The log is a sealed, persisted schema, and changing it is
  its own decision. Cost: the log cannot say who decided a wrong action. The eval reports carry it.
- **`ParserEvalMain`** remains `ParserShadow` (ADR-124). The disagreement table is computed by hand from the report.

## Measurement after this ADR

- `ai_gate` still measures the model: `RealSlmEvalMain` calls the provider directly, and the real-model demo binds no
  parser.
- **The audio eval now measures the product, not the model.** Task success and latency are not comparable across this
  change; its report's "decided by" line says how many clips the model decided. Any floor set from now on mixes the
  two.
- A1 is weaker than it reads: the eval's driver says "no" to any value but the expected one, so a false claim on a
  non-command clip stays at 0. Only the parser report's P1 sees that. **No eval exercises typed execution, so P4 is not
  typed safety.** The corpus also has no power clip.

## Tests

| Test | Covers |
|---|---|
| `CommandParserRoutingTest` (new) | through the real graph: the measured miss typed and spoken, each tool in three registers, language null, a spoken claim asking first, the number said beating a wrong decode, out of range, a decline making exactly one model call, model down, two numbers on either path, no chat row claimed |
| `CommandPatternParserTest` (+4) | the Intent's fields; everything that could change the value declines, with invisible characters and glued punctuation; their everyday forms still claim; the register |
| `IntentValidatorTest` (+5) | "do" before a number, glued punctuation and the mirror form; a number word beside a digit and two number words; a choice between numbers; the ordinary ways of saying a number; "do" as a verb stays a command |
| `ParserShadowTest` (+1) | the gate fails on a wrong claim, a claimed refusal and an unmeasured hold-out |
| `CommandTurnProcessorTest` (+1) | who decided is derived from the outcome |
| `SpokenWriteConfirmationTest` (+1) | a spoken write the MODEL decoded still asks first |
| `ParserShadow` near-miss (+11 rows) | the guardian's sentences, scored in every CI run |

**Bound without the parser, assertions unchanged, because the model path is what they prove (ACR-F1 Migration):**
`AnalyticsPreRouteTest` (2), `ExplanationRoutingTest` (2), `InProcessGgufInferenceTest` (1), `SlmOverrideWiringTest` (4),
`TransportWiringTest` (2), `RealSlmAttemptDeviceTest` (1), and the real-model demo.

**Now parser-decided, unchanged, because they prove the chain after the proposal:** `ConfirmationLoopWiringTest`,
`SpokenWriteConfirmationTest`, `VoiceConfirmationAnswerTest`, `HandsFreeVoiceTest`, `MemoryWritePathWiringTest`,
`MemoryDurabilityWiringTest`, `ProfilesActivityRetentionWiringTest`, `PlatformAsrWiringTest`, `PlatformTtsBindingTest`,
`HeadUnitClimateRefusalTest`, `GroundedChatWiringTest`, `AudioEvalHarnessTest`, `DemoRunnerTest`, and the device tests
`ConfirmationPressDeviceTest`, `MockRungDeviceTest`, `ShellOnDeviceProofTest`, `LayoutRegressionDeviceTest`,
`ScreenTourDeviceTest`, `ChromeLanguageDeviceTest`, `DemoVideoDeviceTest`, `DemoTranscriptDeviceTest`.

## First run with the parser bound: CI 41447880410 (`0d4b3c6`, 2026-11-02)

All 6 jobs green, including all 4 emulator jobs and `real-slm-on-emulator`. All three AI gates pass, and the new parser
gate passes: 0 wrong of 232 rows, 0 wrong of 74 hold-out transcriptions (all transcribed), all 150 must-decline rows declined.

| Spoken clips (38) | Decided | Passed |
|---|---|---|
| Parser | 15 | 15 |
| Knowledge | 11 | 10 |
| Small talk | 6 | 6 |
| Model | 6 | 2 |

- **Task success:** clean 17/19, 15 dB 16/19. A1 is 0, and no prompt offered a wrong value.
- **`ur-cmd-fan` passes, clean and at 15 dB,** for the first time: the miss this ACR exists to close.
- **`ur-q-offline` fails in both conditions.** It passed at 15 dB in the run before, on the same transcript: it stays unstable on the
  model, and is no regression of this ADR, whose parser declines it.
- **Still failing:** `mix-q-score` in both conditions, and `mix-cmd-fan` at 15 dB, heard "فن سپیٹ ٹین". The parser declines that one, and the
  model's reply now asks for the number rather than offering a wrong one.
- **What these numbers are not:** the eval's driver says yes only to the expected value, and it speaks, so a claim asks first. **Typed execution
  with no confirmation is measured by no eval,** only by the JVM tests. Voices are synthetic. The corpus transcripts are not unseen data: only the
  hold-out rows are.
- **This run predates `04b291a` and ADR-128.** CI 41477331361 was dispatched on `120c5e4` to cover both.
- The layout fix held on this run, which is one pass, not proof of the race's cause.

## Evidence level

CI, on an emulator and on the real model and recognizer, at `0d4b3c6`. Not on a real head unit, with a real voice, or in a real cabin.
