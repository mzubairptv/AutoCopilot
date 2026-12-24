# ADR-155 — A spoken "jee" alone asks again instead of confirming

**Status:** accepted 2026-12-24 by the owner ("yes build the jee re-ask safety"). **Kind:** ADR. It changes one rule
inside the §13.2 confirmation turn (ADR-027). No module edge, dependency, manifest entry, tool-catalog entry or wire
field changes.

## Context

- Spoken writes ask first (ADR-112): "Set the temperature to 22? Say yes or no." The answer is classified by a closed
  table in `CommandTurnProcessor.classifyConfirmation`, where "جی" / "ji" alone means **yes**.
- The owner check of the fine-tuned Whisper models (2026-12-21 and 2026-12-24) found that rounds 1, 3 and 4 heard the
  owner's "جی نہیں" (no) as "جی". Through the app's table, that turns a **no into a yes**: the most dangerous error a
  confirmation can have. The shipped base model and round 2 heard it correctly, but this one recording is not enough to
  trust any model on it.
- It happens only on the spoken path. A typed "جی" is exactly what the driver wrote.

## Decision

- **D1.** On a **spoken** confirmation (`TurnChannel.VOICE`), an answer whose text is only "jee" (`ji` or `جی`, the two
  spellings the confirm table reads as yes, after the existing answer-punctuation removal) gets a new verdict,
  **ASK_AGAIN**. It does not confirm. This **amends ADR-027 D2's "no 'yes?' loop"** for this one spoken case only.
- **D2. ASK_AGAIN executes nothing and consumes nothing.**
  - The reply (`TurnResponder.confirmationAgain`) says only "jee" was heard and nothing has changed, and asks for an
    answer the table accepts ("yes"/"no", "ji haan"/"nahin", "جی ہاں"/"نہیں"): EN, Roman Urdu and Urdu script.
  - The outcome carries the **same** pending confirmation, so the next answer is read as an answer.
  - The entry still expires on the injected clock as before. Asking again does not extend it.
- **D3.** Every other answer is unchanged:
  - "جی ہاں", "haan", "yes" confirm at once;
  - "جی نہیں", "no" cancel;
  - unknown text is an ordinary turn;
  - a typed "جی" still confirms.
- **D4.** The reply is spoken through the existing platform TTS (ADR-041 D5), like every reply: `en-US` for English,
  `ur-PK` for Urdu script and Roman Urdu. If the device has no voice for the language, the text is shown instead (Phase
  0.3 §30).

## Consequences

- A driver who says only "jee" to a spoken question hears one more question. That's the cost of never turning a misheard
  "jee nahin" into a write.
- The rest of the yes/no table is unchanged. "ہاں نہیں" and similar pairs were already not an answer.

## Recorded, not fixed

- The three strings are **not native-reviewed** (appended to `docs/urdu-native-review-2026-10-01.md`).
- "نہ" (no) is still not in the deny list; it is not an answer, so the app asks again through the ordinary turn.
  Adding it is a separate change.
- Whether a device has an offline Urdu voice is a device fact, not decided here.
- **Only one misrecognition is covered:** a dropped "nahin". A recognizer that turns "نہیں" into "ہاں", or "جی نہیں" into
  "جی ہاں", is still covered only by ADR-112's value-stating question and by ASR quality.
- After the pending entry expires, the re-ask still says "nothing has changed yet". The next "yes" is discarded by the
  registry (fail-closed), but the prompt is stale. A read-only expiry check would need a new `:tooling` surface.
- `CONFIRM_AGAIN` is a static map, like `READ_PREFIXES`, not part of `RegisterTexts`.
- "ji nahin" / "jee nahin" are not in the deny list (only "ji nahi"); they become an ordinary turn (fail-closed).

## Gates (2026-12-24)

- Four new tests in `SpokenWriteConfirmationTest`:
  - a spoken "جی" asks again, changes nothing and keeps the same question, then "جی ہاں" executes (verified);
  - the Roman-Urdu and English wording;
  - "جی نہیں" still cancels;
  - a typed "جی" still confirms.

  The file passes 15/15, and `ConfirmationLoopWiringTest` passes 4/4.
- Mutation check: forcing the verdict back to CONFIRM fails 2 of them; the code was restored.
- Full JVM suite (`./gradlew test --rerun-tasks --continue`): **2637 tests, 0 failures, 3 skipped** (2633 + 4).
- Guardian audit: CLEAR TO PROCEED. Its fixes applied before commit: the unused spellings dropped, the Roman-Urdu reply
  asks for "Ji haan" (which the table accepts), the ADR-027 D2 amendment and the items above recorded.
