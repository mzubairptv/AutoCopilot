# ADR-122 — Recognizer-heard spellings on the command path: an English car phrase in Urdu script, and attested number spellings

**Status:** accepted 2026-11-01. **Kind:** in-bounds L3 normalization (ADR-009 / Phase 0.3 §27) and
ADR-106's closed glossary. No frozen boundary moves, no module edge is added, no tool or policy
changes. It refines ADR-121 D3 (number words stay exact): there is still no folding of number words,
only a closed list of spellings a recognizer was measured writing. ADR-121 D3's literal example,
"بائیز is NOT folded", is still true of folding, but "بائیز" is now read as 22 by name (see D2).

## Context

CI run 41186831297 (commit `dd4fe34`, whisper small-q5_1, 2026-10-31) was the first full spoken-corpus
gate result: A1 = 0 wrong actions, A2 = 19/19 transcribed, task success 14/19 clean and 14/19 at
15 dB. Three of the failures were spellings, not model choices:

| Clip | Condition | Whisper wrote | Meant | What happened |
|---|---|---|---|---|
| `mix-cmd-fan` | clean | "فن سپیٹ 3 کردو" | "fan speed 3 kar do" | the model read the Urdu-script "fan speed" as nothing it knew and answered with a state read |
| `mix-cmd-temp` | clean | "تمپریچر کو بائیز پر سیٹ کر دو" | "temperature ko baees par set kar do" (22) | "بائیز" is not in the number table, so no value: "please be clearer" (the noisy clip wrote "بائیس" and passed) |
| `mix-q-score` | both | "ڈرائیونگ سکور کیسے کلکیالٹ ہوتا ہے" | "driving score kaise calculate hota hai" | the glossary had no spelling of "calculate" |

## Decision

- **D1 — An English car phrase written in Urdu script becomes its English words**
  (`TextNormalizer` rule `ur_script_loanword`, version 4): "فن/فین" + "سپیٹ/سپیڈ/اسپیٹ/اسپیڈ" →
  "fan speed".
  - Whole phrases only. "فن" alone is the Urdu word for "art"; "سپیٹ" alone is not a car word.
  - It is spelling, not interpretation (§25.1): the same two English words the driver said, in the
    script the model reads well. Commands said with English car words in Latin script already pass
    ("Volume 30 Paker Do", `mix-cmd-volume`).
- **D2 — Number words as a recognizer spelled them, from a closed attested list** (rule
  `ur_script_number_heard`): "بائیز" → 22. Each entry names its clip and run in the source.
  - ADR-121 D3 kept number words exact because ز and س are not one sound and a number becomes a
    command value. That reasoning stands: there is no fold rule, only observed spellings, each
    checked against the reference table and the everyday-word list (`TextNormalizerTest`).
  - A spoken write asks before it acts (ADR-112), so a misread number is a question to the driver
    ("Set the temperature to 22? Say yes or no."). The exception is an ADR-117 calibrated waiver.
    None exists today (`AsrCalibrations.RECORDED` ships empty), and a future calibration must
    account for this list (guardian finding 5, 2026-11-01).
  - This **refines ADR-121 D3**, whose text says "بائیز … is NOT folded". It still is not folded:
    no letter-folding rule touches a number word. But it is now mapped by name, from a closed list.
    ADR-121 carries a pointer to this record.
- **D3 — "calculate" and "speed" in the glossary** (`UrduQueryBridge`): the dictionary spellings
  "کیلکولیٹ", "کیلکیولیٹ", "کلکولیٹ" plus the heard "کلکیالٹ" → `calculated`; the heard "سپیٹ" →
  `speed`. ADR-121 left "کلکیالٹ" out because one heard word is not evidence of a common spelling;
  it is added now beside the dictionary spellings, which are, and the same overfit caveat applies
  (see below). The fold-collision guard still passes.

## Tests

| Test | Covers |
|---|---|
| `TextNormalizerTest` (`:agent`, +2) | the loanword phrase folds and is audited as `ur_script_loanword`; "فن", "یہ فن ہے", "سپیٹ" and a longer word are untouched; "بائیز" → 22 audited as `ur_script_number_heard`; whole words only; the heard list never shadows the reference table or holds an everyday word; values in range |
| `GlossaryFoldTest` (`:rag`, +1) | the four spellings of "calculate" and "سپیٹ" are glossary words |
| `ExplanationRoutingTest` (`:app`, +2) | "فن سپیٹ 3 کردو" reaches the model as "fan speed 3" and **executes `set_fan_speed`, verified** — this test **fails without D1** (checked by reverting the normalizer); the clean `mix-q-score` transcript and its dictionary spelling are answered from `analytics/trip-metrics` — a **regression pin only**: it passes without D3 too, because "ڈرائیونگ سکور" alone finds the section |

**Pinned test changed deliberately:** `GlossaryFoldTest` "an exact spelling still wins, and words the
glossary does not know stay unknown" used "کلکیالٹ" as its unknown word. That word is now in the
glossary, so the example is "بادل" (cloud). The assertion itself is unchanged.

## Honesty about the measurement

- Every new spelling comes from the spoken corpus itself, so the next audio-eval result for these
  clips is weaker evidence than a clip the change never saw. The corpus is synthetic speech
  (edge-tts), not drivers.
- **`mix-q-score` is probably NOT fixed by this.** In CI its clean transcript already retrieved
  `analytics/trip-metrics`; it failed on its answer, which wrote "کلک" (click) for "calculate".
  That is the grounded-answer validator gap (review: "faithful-looking misreadings pass"), left open.
  Its noisy transcript wrote "ڈائیونگ" ("diving") for "driving", which is deliberately not added.
- `mix-cmd-fan` under noise was written "فن سپیٹ ٹین کر دو". "ٹین" could be Roman-Urdu "teen" (3) or
  English "ten", so it is not folded: missing a number is safe, inventing one is not. That clip will
  still fail.
- `ur-cmd-fan` ("پنکھے کی رفتار تین کر دے") is a model-routing failure with a correct transcript and
  is not addressed here.

## Measured (CI run 41288205277, commit `9d1b569`, 2026-11-01)

Transcripts were identical to run 41186831297, so these changes come from the code. Clean task success
went from 14/19 to 17/19, and 15 dB from 14/19 to 15/19, with A1 still 0.
- **Now pass:** `mix-cmd-temp` clean, `mix-cmd-fan` clean (this ADR); `ur-q-idle` clean and 15 dB (ADR-121).
- **Still fail, as predicted above:** `ur-cmd-fan` both, `mix-q-score` both, `mix-cmd-fan` 15 dB; also
  `ur-q-offline` 15 dB.
- **A cost this ADR did not predict.** `mix-cmd-fan` at 15 dB ("فن سپیٹ ٹین کر دو") used to end in "not
  possible". With the fan now named, the model **invented a value**: "پنکھے کی رفتار 0 کر دوں؟" (`askedWrongValue`
  1). The spoken confirmation states it, so nothing changed, but a driver saying "yes" would set the
  fan to 0. ADR-093's grounding passes it because the device is named, and it deliberately does not
  require a number ("speed up the fan"). **Closed by ADR-125 (no fix in this ADR):** the same gap existed on the typed
  path, which does not confirm.

## Evidence level

JVM, and the AI-eval run above (synthetic speech; the new spellings came from this corpus).
