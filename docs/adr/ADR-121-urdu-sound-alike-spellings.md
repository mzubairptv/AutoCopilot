# ADR-121 — Urdu questions spelled the way a recognizer hears them still reach the knowledge bundle

**Status:** accepted 2026-10-31. **Kind:** in-bounds retrieval robustness (ADR-106's closed glossary).
No frozen boundary moves, no module edge is added, and no command path changes.

## Context

CI run 41183407302 gave the first per-clip spoken results on whisper small-q5_1. Clean Urdu questions
came back spelled by sound:
- "آیدل ٹائم کا حصاب کیسے ہوتا ہے؟" for "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟";
- "تمپریچر" for "ٹمپریچر".

Urdu writes some sounds with several letters (س ص ث are one sound, ز ذ ض ظ another), and a recognizer
picks one. Pure-Urdu questions search the Urdu sections word for word, so "حصاب" never met "حساب".
`ur-q-idle` found no section, the explanation question fell through to the model, and the model
answered with a state readout.

## Decision

- **D1 — Fold sound-alike letters for glossary lookup.** `UrduQueryBridge.fold` maps:
  - the homophone groups: س ص ث → س; ز ذ ض ظ → ز; ت ط → ت; ہ ح → ہ;
  - the hamza seat: ئ → ی, with a doubled ی collapsed;
  - the retroflex letters ٹ ڈ ڑ → ت د ر, because English loanwords are heard either way.

  A word the glossary does not know by its exact spelling is looked up by its folded form.
- **D2 — A heard glossary word is searched in the glossary's spelling.** In `contentTerms` (the
  question as written, which drives Urdu-section retrieval and the coverage gate), a word whose
  folded form is a glossary word is replaced by the glossary's standard spelling: "حصاب" → "حساب",
  "آیدل" → "آئیڈل".
  - Words the glossary does not know are kept exactly as written, and still count as uncovered.
  - The manual's index, the tokenizer, the validator and the function-word lists are untouched.
    Folding inside the shared tokenizer was rejected: list lookups such as "ذرا" and "آئے" would
    silently stop matching.
- **D3 — Nothing reaches a command.**
  - The text the model sees is unchanged.
  - Number words (`TextNormalizer`) stay exact: "بائیز", heard for "بائیس" (22), is NOT folded,
    because ز and س are not one sound and a number becomes a command value.
    *Refined by ADR-122 (2026-11-01):* still no folding of number words, but "بائیز" is now read as 22
    by name, from a closed list of spellings a recognizer was measured writing.
  - This changes which sections a question retrieves, and nothing else.

## Tests

| Test | Covers |
|---|---|
| `GlossaryFoldTest` (`:rag`, 4) | homophone, hamza and retroflex spellings reach the same entry; an exact spelling still wins; an unknown word stays unknown; **no two glossary words with different meanings fold to the same key** (a guard on the closed table); Latin and digits untouched |
| `ExplanationRoutingTest` (`:app`, +1) | the recognizer-spelled idle-time question is answered from the bundle and cites `analytics/trip-metrics`, with a model that always answers with a state read; it executes nothing. With D1 alone it still failed, because the Urdu sections are matched as written; D2 fixed it |

No pinned test changed. Full JVM suite green.

## Honesty about the measurement

The spellings that motivated this change come from the spoken corpus itself. The next audio-eval
result for `ur-q-idle` is therefore weaker evidence than a clip the change never saw. The fold is
general (whole sound classes, not the two observed words), and the collision test guards against
over-folding.

## Left open

- `mix-q-score` ("کلکیالٹ" for "calculate") needs a spelling the glossary does not have. It is not
  added, because one heard word is not evidence of a common spelling.
- `ur-cmd-fan` was correctly normalised to "fan speed 3", and the model still chose a state read.
  That is a model-quality finding for the SLM track, not a retrieval one.

## Evidence level

JVM only. The spoken-corpus effect is unmeasured until the next AI-eval run.
