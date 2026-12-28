# ADR-158 — Friendly and polite words no longer send a plain command to the model

**Status:** accepted 2026-12-28 by the owner ("yes", to the word list and to relaxing the guard test for "please" and
"zara"), built the same day. **Kind:** ACR (freeze §15). **Amends:** ADR-124 / ADR-127 (the absolute parser's closed tables) and
ADR-154 (the relative parser's fillers).

## Reason

On the CI runner the model takes about 10 s a sentence at best, and the emulator took 131 s (ADR-157). The rules answer at
once, but one "yaar" or "please" was enough to send "AC band kar do" to the model.

## Change

**D1 — These words are fillers in both parsers:** yaar, yar, bhai, please, plz, pls, zara, ab, gaari, gari, car, cabin, dena;
یار، بھائی، پلیز، ذرا، اب، گاڑی، دینا.

**D2 — In the absolute parser only:** "start" is an on word (it makes a command only for the climate, as "on" does), and rakh, rakho,
rakhein, رکھ، رکھو، رکھیں are fillers **only when the sentence has a number**. "26 rakh do" sets 26. "AC band rakho" ("keep
it off") may be about later, so it declines.

**D3 — The guard test for the absolute parser changes.** It listed "please", "zara" and "ذرا" with the modals. They ask nothing and
change nothing, so they leave that list. "can", "could", "would", "sakte" and the rest stay forbidden. The test now also
forbids delays and conditions ("baad", "phir", "agar", "jab" and their Urdu-script forms).

Unchanged: every word must be on a table or the parser declines; the validator, policy, spoken confirmation, execution and
verification path; typed commands execute at once, spoken ones ask first (ADR-112).

## Measured (2026-12-28, JVM, the app's composition with a counting fake model, typed)

| Sentences | No model before | No model now |
|---|---|---|
| The owner's 30 commands and questions | 21 | 24 |
| 50 of the student recording sentences (Set A) | 23 | 31 |
| Calibration rows v2 | 57 of 122 | 68 of 122 |
| **Total** | **101 of 202** | **123 of 202** |

All 22 newly decided sentences got the right result. 40 sentences written to trip the list ("yaar AC band mat karo", "gaari band kar
do", "car park temperature 22") all decline. A first draft let one through, "gaari rakh do AC band", which is why D2 needs a number.

The same author wrote the list and the tricky sentences, and most of the other sentences too. They are not driving data, and
no native speaker other than the owner has reviewed the words.

## Risk

A misheard sentence that loses its "mat" was already a command to the rules, and stays one. More sentences now reach
the rules, so more rely on the spoken confirmation to catch it.

## Validation

`CommandPatternParserTest` (12 friendly forms, 33 sentences that must decline, the table guards), `RelativeCommandParserTest`,
`StateQuestionRoutingTest` (calibration rows decided by rules 24 → 34, none wrongly), `ToolRoutingMetricsTest`. Nothing here has run
on a device.
