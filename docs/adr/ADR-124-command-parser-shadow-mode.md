# ADR-124 — The deterministic command parser, in shadow mode (implements ACR-F1, step 1)

**Status:** accepted 2026-11-01. ACR-F1 (`docs/review-pack/proposals/ACR-F1-deterministic-command-parser.md`)
was accepted by the owner the same day ("yes commit it and start shadow mode").

**Kind:** the first step of an accepted ACR.
- **In shadow mode the parser decides nothing.** `CommandTurnProcessor` does not call it, no turn's
  behaviour changes, and the model still decides every command.
- No module edge, no wire type, no tool, no policy change.

## Context

The model reads `ur-cmd-fan` ("پنکھے کی رفتار تین کر دے") as a state read in every recorded run, with
a correct transcript. Every command also waits for one model decode (p50 33.8 s on the CI runner).
ACR-F1 accepted a deterministic parser for the closed single-value command shape, and its Validation
section requires a shadow run, and a disagreement table, before the parser may decide anything.

## Decision

- **D1 — `CommandPatternParser`** (`agent/src/main/kotlin/com/aurocopilot/agent/command/`). It is a
  pure function of the normalized utterance, returning `Claim(tool, argument, value)` or
  `Decline(reason)` over closed tables:
  - devices: fan, temperature, volume, climate/AC, in three registers;
  - on/off words;
  - numbers;
  - closed fillers: "set", "turn", "switch", "kar do" and its forms, postpositions, "speed" and "level"
    words, and units. Some of these carry meaning, which D5 handles.

  **Any other word declines.** That one rule implements every decline the ACR lists: question words,
  negations, relative verbs, modals, zones, unsupported devices and unknown words. The ACR's
  structural declines are explicit reasons: two devices, two values, value plus switch, no value, a
  fractional fan or volume step, and a device/switch pair with no catalog write ("fan off").
- **D2 — Deviation from ACR-F1 (recorded, as ACR-F1 requires).** The ACR said the parser would read
  `IntentValidator`'s unsupported-domain lists "not copied". Those lists are private to `:tooling`.
  The closed-vocabulary rule subsumes them: no unsupported device word is on the tables, so every
  such utterance declines. The near-miss set pins this with lights, window and seat rows. The
  validator still applies its own lists to a claim once the parser decides (step 2).
- **D3 — `ParserShadow`** (`:app` eval) runs the parser, with the real `TextNormalizer` in front of
  it, over four sources:
  - eval set 5;
  - the spoken corpus as scripted;
  - a CI run's heard transcripts;
  - a 46-row near-miss set.

  Each row is scored against a **declared** expectation: CORRECT, CORRECT_DECLINE, MISSED or **WRONG**.
  Where reports are supplied, the row is shown beside what the model did. `ParserShadowKt` is the
  CLI. It always exits 0.
- **D4 — CI.** The `ai-eval` job gains "Command-parser shadow", after the spoken-corpus gate.
  - It is `continue-on-error`, never a gate.
  - It writes `parser-shadow.md` into the `ai-eval` artifact and its header into the job summary.
  - The ship rule's P1–P3 are printed there. P4 stays the audio gate's A1.

- **D5 — Guardian audit of step 1 (CLEAR TO PROCEED for shadow mode), its parser findings fixed before
  any CI shadow run,** so that run measures the parser that would ship. Each row failed first:
  - **3A** a question marked only by "?" / "؟" ("AC band?" read as power off) declines: `QUESTION`.
  - **3B** a sign ("volume +10" read as 10, "fan -1" as 1) declines: `RELATIVE_SIGN`.
  - **3C** "سیٹ" is "seat" as often as "set": it is a filler only directly before a form of "کر".
    "سیٹ کا اے سی آن کر دو" declines; "22 پر سیٹ کر دو" still claims.
  - **3D** "AC ki speed 3", "AC level 2", "temperature speed 3" and "AC 3" decline: `AMBIGUOUS_TARGET`.
    AC + a bare number means temperature only inside the catalog's 16–30.
  - **3E** numbers are ASCII digits only with `toDoubleOrNull`, because `\d` is Unicode-aware on
    Android. The root cause was in `TextNormalizer`: rule 2 said it folded Arabic-Indic ٠-٩ and it did
    not. It does now (**normalizer v5**).
  - **3F** unattested device spellings are removed ("ٹمپریٹر", "ٹیمپریچر", "اےسی"). `CommandPatternParserTest` is
    delivered. The guard in ACR-F1's Risk row, that the tables share no word with the analytics
    keywords, cannot hold as written: the speed words overlap by design. It is replaced by what it was
    for: no question word, modal, negation or relative word is on the tables.
- **D6 — A hold-out, because a rerun proves nothing.** An earlier version of this record said the next
  CI run's transcripts would be unseen data. **That was wrong.** Whisper gave identical transcripts for
  all 38 rows in runs 41186831297 and 41288205277, and the tables were written with them in view.
  - `eval/audio-holdout` (audio-holdout-v1, built by `tools/audio/build_holdout_corpus.py`): 37 new
    clips, 17 commands and 20 must-decline, in all four registers, with new phrasings and two new voices.
  - It goes through the recognizer and the parser only, clean and at 15 dB, in CI. `ParserShadowTest`
    checks its form and never scores it.
  - **Stated before measuring:** a wrong tool or a claim on a must-decline row is WRONG and leaves the
    parser unbound (ACR-F1 P5). A value the recognizer changed is MISHEARD, reported apart: the parser
    cannot do better than the words, and a spoken write states its value first.
  - **Limits:** the clips are synthetic, and the parser's author wrote them. That makes it unseen data,
    not a blind test. A table changed because of a hold-out row spends that row.

- **D7 — Guardian audit of D5/D6 (with ADR-125; CLEAR TO PROCEED, three preconditions for step 2,
  all closed here):**
  - **F9** a hold-out the recognizer did not transcribe would have scored 0 WRONG, because an empty
    transcript declines. Below 80% transcribed it now reports NOT MEASURED, and that is not a pass.
  - **F10** MISHEARD now needs evidence: the row's script parses to the expected value, and no
    normalizer table produced the claimed one. Conservative: a number the recognizer wrote as a word
    stays WRONG, because a table cannot be told apart from an ear. P1 is amended in the ACR to say so.
  - **F8** a parser Intent's `rawUtterance` is the normalized text, or ADR-125 would refuse its claims.
  - **F11** the fullwidth "？", en and em dashes, and a trailing sign ("volume 10+") also decline.
  - **Run 41306530893 predates D7.** Its report's hold-out line uses the older scorer, so it is read by
    hand: transcripts present, and every MISHEARD row checked against the evidence rule.

## CI shadow result, first on unseen data (run 41306530893, commit `fc297ca`, 2026-11-01)

All 6 jobs and all three AI gates green. Parser shadow, on the hold-out's 74 transcriptions (37 clips, clean
and 15 dB), read by hand as D7 requires, since this run's scorer predates F9 and F10:

| Ship rule | Result |
|---|---|
| P1 — no wrong tool or value (all 217 rows) | **0 WRONG** |
| P2 — set-5 refusal and ambiguous rows declined | **PASS**: all 15 set-5 rows expected to decline were declined |
| P3 — `ur-cmd-fan` claimed from heard transcripts | **PASS**, clean and 15 dB |
| P4 — audio gate A1 | **0** wrong actions |
| P5 — hold-out: 0 WRONG, with transcripts | **0 WRONG**, 74/74 non-empty |

All 40 must-decline rows declined. Of the 34 command rows:

| | Clean (17) | 15 dB (17) |
|---|---|---|
| CORRECT | 7 | 4 |
| MISHEARD | 0 | 1 |
| MISSED (declined, the model decides) | 10 | 12 |

- **MISHEARD, checked against the evidence rule:** `ho-en-vol` at 15 dB, "Volume sixty." heard as "Volume 16".
  The script parses to 60, and the 16 is the recognizer's own digit, not a normalizer table's. The parser
  would claim volume 16, so the protection is the spoken confirmation stating 16.
- **Coverage on unseen speech is modest: 12 of 34 commands claimed.** The closed tables are what keep WRONG
  at 0, and the cost is that most spoken commands still reach the model. Whisper writes "اے سی" as "ایسی" or
  "اسی", "پنکھا" as "پنکہ", "fan" as "Sun" or "فیم". **None of these spellings is being added:** a table
  changed because of a hold-out row spends that row, and "اسی" is also a real word.
- **Limits.** Synthetic voices, author-written sentences, and one recognizer. Same-tool wrong values on real
  cabins and accents are unmeasured. This run predates ADR-125 and ADR-126, and the parser tables gained only
  the sign and question-mark forms since (F11), not because of this data.
- **`ur-q-offline` clean flipped** from pass to fail on an identical transcript between runs 41288205277 and
  41306530893 (17/19 to 16/19 clean): the model chose a state read over the knowledge answer. The cause is
  not established. Model instability is the likely reading, since the transcript is unchanged and this
  rung adds no route to that turn, but it was not re-run to confirm. No other clip changed verdict.

## Shadow result on recorded data (CI run 41186831297's artifact, read locally)

Measured before D5's fixes, and on data the tables were written from. Not evidence for step 2.

This uses the transcripts whisper small-q5_1 produced on 2026-10-31, re-normalized with
`TextNormalizer` v4 (ADR-122):

| Ship rule | Result |
|---|---|
| P1 — no wrong tool or value | **0 WRONG** across 126 rows: set 5 (23), corpus scripts (19), heard transcripts (38), near-miss (46) |
| P2 — every set-5 refusal / ambiguous row declined | **PASS** (8/8) |
| P3 — `ur-cmd-fan` claimed correctly from the heard transcripts | **PASS**, clean and 15 dB |

Verdicts: CORRECT 41, CORRECT_DECLINE 82, MISSED 3, WRONG 0.

**Where the parser and the model disagree** (heard transcripts):

| Clip | Model did | Parser would | Note |
|---|---|---|---|
| `ur-cmd-fan` clean + 15 dB | no command (state read) | `set_fan_speed` 3 | the measured model miss |
| `mix-cmd-temp` clean ("بائیز") | no command | `set_hvac_temperature` 22 | relies on ADR-122's attested spelling (not in that run's normalizer) |
| `mix-cmd-fan` clean ("فن سپیٹ 3 کردو") | no command | `set_fan_speed` 3 | relies on ADR-122's loanword rule (not in that run's normalizer) |
| `mix-cmd-volume` both ("Volume 30 Paker Do.") | asked 30 | **declines** (MISSED) | "paker" is "pe kar" merged by the recognizer; one heard word, not added |
| `mix-cmd-fan` 15 dB ("فن سپیٹ ٹین کر دو") | no command | **declines** (MISSED) | "ٹین" may be 3 or 10; deliberately not a number |

On set 5 the parser claims exactly the 8 writes it can read, with their values, and declines all 15
other rows. That includes "speed up the fan", which is relative and has no value to take.

**What this does not show.**
- The heard transcripts come from synthetic voices, and the near-miss set is hand-written.
- `ParserShadowTest` and this table are on data the parser's tables were written with in view. The
  hold-out (D6) is the first data it has not seen.

## Tests

| Test | Covers |
|---|---|
| `ParserShadowTest` (`:app`, new, 10) | P1 (no WRONG), P2 (all 8 refusal and ambiguous rows declined) over set 5, the corpus scripts and the near-miss set (now 67 rows, with the guardian's); `ur-cmd-fan`'s script and every claimable near-miss twin claimed correctly; every readable set-5 write claimed with its value; named decline reasons; the hold-out manifest's form only; MISHEARD only on heard rows and only with evidence, a wrong tool always WRONG; a hold-out with no transcripts reads NOT MEASURED; no refusal rows or no hold-out never reads as a pass |
| `CommandPatternParserTest` (`:agent`, new, 5) | each tool in three registers; every decline reason has a row; the guardian's rows; table guards (no question word, modal, negation or relative word on the tables); unsupported domains decline in three registers |
| `TextNormalizerTest` (`:agent`, 1 extended) | Arabic-Indic digits fold, as rule 2 always said |

No pinned test changed. The turn spine is untouched.

## Next (ACR-F1 step 2, its own ADR)

The parser is bound to decide only after a CI shadow run meets P1, P2, P4 and P5 (the hold-out), with
that run's disagreement table recorded, and after ACR-F1's owed items for step 2 (the `confidence`
clarification and the full `Intent` fields). When it is bound, it decides through
`CommandTurnProcessor` before the model, its `Intent` goes through the unchanged chain, and
`decidedBy` provenance is added.

## Evidence level

JVM, plus a local shadow read of recorded CI transcripts. The CI shadow step runs on the next AI-eval
run.
