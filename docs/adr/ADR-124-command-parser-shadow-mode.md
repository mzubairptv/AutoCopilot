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
  - closed fillers ("set", "kar do", "کی", "pe", units).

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

## Shadow result on recorded data (CI run 41186831297's artifact, read locally)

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
  next CI run's transcripts are the first data it has not seen, which is why the CI step exists.

## Tests

| Test | Covers |
|---|---|
| `ParserShadowTest` (`:app`, new, 6) | P1 (no WRONG), P2 (all 8 refusal and ambiguous rows declined) over set 5, the corpus scripts and the near-miss set; `ur-cmd-fan`'s script and all nine claimable near-miss twins claimed correctly; ≥ 40 near-miss rows; every readable set-5 write claimed with its value; named decline reasons |

No pinned test changed. The turn spine is untouched.

## Next (ACR-F1 step 2, its own ADR)

The parser is bound to decide only after a CI shadow run on unseen transcripts meets P1, P2 and P4,
with that run's disagreement table recorded. When it is bound, it decides through
`CommandTurnProcessor` before the model, its `Intent` goes through the unchanged chain, and
`decidedBy` provenance is added.

## Evidence level

JVM, plus a local shadow read of recorded CI transcripts. The CI shadow step runs on the next AI-eval
run.
