# ADR-164 — Round 3 of Granite: a shorter answer, and answering from the documents

**Status:** accepted 2026-12-29 by the owner ("tm ye kro", to a list whose first item was the round 3 notebook with written answers, polite fan
commands and a shorter answer). **Kind:** ACR (freeze §15). **Amends:** ADR-024 D1 and ADR-047 D3 (the training contract), ADR-093 (the decode
shape), ADR-106 (the title echo), ADR-152 D5 (KVRET). The `Intent` of spec §1 is unchanged. **Not trained yet.**

## Reason

- Round 2 wrote 2 of 28 English and 0 of 11 Urdu answers the app could show (run 52486330538). It never saw that job in training.
- Writing the answer is the largest part of a command's time (ADR-159: 7.6 s of 12.3 s on the emulator). The target is 5 to 6 s in all.
- "Please put the fan on level 5" and "I would like the fan at 2" got a question back.
- KVRET states no licence, so round 2 cannot ship.

## Decisions

- **D1 — A compact envelope, for round 3 only.** Five required fields: `requestedTool`, `arguments`, `ambiguityState`, `confidence`, `language`.
  The app derives the rest: `intent` is the tool's name (or `ambiguous_request` / `unsupported_request`), `responseMode` follows from the state,
  and `target`, which no rule reads, is empty. `confidence` stays in the answer, because the app must not invent one. Preamble iteration 6,
  grammar iteration 5.
- **D2 — The shape belongs to the model file.** `EnvelopeShape.forModel` reads `round3` or `-r3` in the name; every other model keeps the full
  envelope, byte for byte. The engine, the decoder, the drafts and the evals all take it from there.
- **D3 — Chat rows from a made-up manual.** 432 rows, 24 topics, in the app's own chat prompt. The chat eval asks about every document the app
  has, so training on them would measure memory. `GraniteRound3ChatRowsTest` checks that each prompt is the app's, that
  `GroundedAnswerValidator` accepts each answer, and that no question or passage comes from the scored material.
- **D4 — KVRET is left out** (30 of round 2's 1,791 rows). 30 more MASSIVE rows (CC-BY-4.0) take its place.
- **D5 — The validator keeps a title that is the answer's subject.** ADR-106 cut a leading passage title. "Auto stop turns the engine off…" lost
  its subject that way and was then refused as off topic. A title is now cut only where it stands as a label (it has "›", or ":" or "-" follows).
  This applies to every model.
- **D6 — The rule for replacing round 2** is in section 11 of the notebook, written before any result.

## Limits

- The gain in speed is not measured, and cannot be before there is a model.
- The Urdu and Roman Urdu rows are not native-reviewed.
- Two jobs in one 1B model may cost command accuracy. The rule in section 11 would show it.
- A model file renamed without `round3` would be asked for the wrong answer; its answers would then be judged against the full shape.

## Validation

`SlmOutputDecoderContractTest`, `SlmContractArtifactTest`, `GraniteRound3ChatRowsTest`, `UrduChatTest`. The notebook's data cells were run on the
development computer without the two downloads: 1,882 training and 254 validation rows.
