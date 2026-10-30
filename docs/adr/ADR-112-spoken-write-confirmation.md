# ADR-112 — A spoken write asks before it acts, and the question states the value it heard (S1)

**Status:** accepted 2026-10-28 (Phase 1, step 2; review-pack safety finding S1).
**Kind:** ADR. No frozen boundary moves:
- The rule uses the policy engine's frozen configuration knob (Phase 0.5 §6: COMFORT / INFOTAINMENT /
  CONVENIENCE "user-configurable to true"). `PolicyEngine` and `:domain` are unchanged.
- The confidence plumbing uses internal ports only.
- Carrying "unknown" on the spec §11 wire, and a calibrated waiver, are drafted as **ACR-S1**
  (`docs/review-pack/proposals/ACR-S1-transcription-confidence-unknown.md`) and are not implemented.

## Problem

A recognizer that hears "20" for "22" produced a confident transcript, and the COMFORT write
executed with no question. Two things made the confidence gate useless:
- No ASR binding passed the recognizer's own confidence. `OnDeviceAsrProvider` stamped every
  transcript with `DEFAULT_CONFIDENCE` = 1.0.
- A number from a correct-sounding sentence is exactly what a confidence score does not catch.

## Decisions

- **D1 — Spoken writes confirm.**
  - `CommandExecutor.execute(…, spoken = true)` evaluates the write with a second `PolicyEngine`.
    It uses the same registry and rules, with `confirmationRequiredOverrides` + {COMFORT,
    INFOTAINMENT, CONVENIENCE}.
  - `CommandTurnProcessor` passes `spoken = (channel == TurnChannel.VOICE)` for the turn's write.
    This also applies when the turn arrives while another confirmation is pending.
  - Unchanged:
    - READ_ONLY never confirms and SAFETY_RESTRICTED always does (structural);
    - reads, typed text and button input are unchanged;
    - the confirmed re-drive (`executeAfterConfirmation`) satisfies only the confirmation gate and
      re-runs everything else.
- **D2 — The question states the value.** For the four write tools,
  `TurnResponder.confirmationPrompt` says what will happen and the heard value, in the request's
  register:
  - EN: "Set the temperature to 20? Say yes or no."
  - Roman Urdu: "Temperature 20 kar doon? Haan ya nahi kahiye."
  - Urdu: "درجہ حرارت 20 کر دوں؟ ہاں یا نہیں کہیے۔"
  - The same for fan speed, climate on/off (on/off in words, never true/false) and volume.
  - Whole numbers lose ".0". Any other tool keeps the generic confirmation-pending reply.
- **D3 — The recognizer's confidence is carried when it reports one.**
  - `AndroidSpeechRecognitionEngine.onResults` reads `SpeechRecognizer.CONFIDENCE_SCORES[0]` and
    passes it through `RecognitionCallback.onScoredResult` (default: `onResult`).
  - `PlatformOnDeviceAsrInference.transcribeScored` returns it, and
    `OnDeviceAsrInference.transcribeScored` (default: no confidence) carries it to
    `OnDeviceAsrProvider`, which puts it in `Transcription.confidence`.
  - A missing, 0.0, negative, NaN or > 1 score is no confidence (`usableConfidence`).
- **D4 — What "unknown" is today.** Spec §11 pins `confidence: Float`, so "unknown" cannot be
  carried on the wire without an ACR. When the engine reports no score, the provider still writes
  the named placeholder `DEFAULT_CONFIDENCE`. It is not a measurement, and after D1 no write
  decision trusts it.
  - The requested rule is "a voice write confirms unless a CALIBRATED confidence is above the
    gate". No recognizer is calibrated, so today the exception never applies. ACR-S1 adds both the
    unknown value and the calibrated waiver.

## Pinned tests changed, and why

| Test | Was | Now | Why |
|---|---|---|---|
| `ConfirmationTurnProcessorTest` "confirmable SET ends pending…" | "Please confirm — say yes to proceed." | "Set the temperature to 22? Say yes or no." | D2: the prompt names the action and value |
| `VoiceTurnProcessorDelegationTest` "delegated voice command executes the verified SET chain", "roman urdu voice command…" | spoken SET → Verified at once | spoken SET → ConfirmationRequired with the stated value; "yes" / "haan" → Verified, same success wording | D1 |
| `AudioEvalHarnessTest` "a command heard as another value…" | misheard 24 → a wrong action | asked "…to 24?", the driver says no → failed task, **no** wrong action | D1 is the fix this test now proves |
| `DemoRunner` scenario 10 (TTS interruption) | spoken SET verified, then a Roman-Urdu barge-in | spoken SET asks; "yes" spoken over the question barges in (USER_INTERRUPT → TTS_CANCELLED) and lands the verified SET | D1; the scenario keeps both its claims |

No gate was weakened:
- A1 (wrong actions ≤ 0) and every policy gate are unchanged.
- The audio eval's driver model answers "yes" only when the stated value is the one the clip asked
  for.
- The eval's COMMAND pass rule got stricter. It now requires that the turn asked for (or set) the
  intended value. Before, a car already at the target passed with nothing heard: CI run 40561240221
  passed `en-cmd-temp` and its two siblings on empty transcripts.

## Tests added

- `SpokenWriteConfirmationTest` (6, through the composition root):
  - a misheard "20" asks with the value and changes nothing;
  - "yes" executes 20, verified;
  - "no" changes nothing;
  - the prompt is in Roman Urdu and in Urdu;
  - a typed command executes directly;
  - a spoken read is answered without a question.
- `PlatformOnDeviceAsrInferenceTest`: the recognizer's 0.42 reaches the `Transcription`; null, 0, −1,
  NaN and 1.5 are no confidence; the one-argument callback reports none.
- `AudioEvalHarnessTest`: a correctly heard command asks for 22, is confirmed and passes.

## Results

- JVM: `:tooling` 140, `:agent` 276, `:app` 276, `:voice` 53, `:aaos-shell` 151, 0 failures.
- `compileDebugAndroidTestKotlin` passes.

## Evidence level

JVM only. Not emulator-verified: the CI Play image has no on-device recognizer, so
`PlatformAsrAudioDeviceTest` stated 19/19 clips unavailable in run 40683683022, and
CONFIDENCE_SCORES has never been observed on a device.

## Costs

Every spoken climate, fan or volume change is now two turns. ACR-S1's calibrated waiver is the way to
shorten that, once a recognizer has been measured.

## Guardian audit (2026-10-28): CLEAR TO PROCEED. Recorded follow-ups

- **The knob is applied per channel.** Phase 0.5 §6's "user-configurable to true" knob is applied by
  the platform per input channel (voice), not chosen by the user. The override set is a superset of
  the configured one, so it can only add confirmations. Relaxing it (ACR-S1's calibrated waiver)
  would be a real policy-input change.
- **The §30 ASR-confidence gate is now live.** With CONFIDENCE_SCORES carried, a recognizer score
  below `DEFAULT_MIN_ASR_CONFIDENCE` (0.5, uncalibrated) gets a repeat request, a spoken "yes"
  included. Before, every transcript carried 1.0. This is fail-closed, but the device behaviour is
  AAOS DEPENDENT, and 0.5 needs the calibration ACR-S1 describes.
- **The eval cannot see mishearings as wrong actions any more.** After this ADR a misheard spoken
  write shows up as `pass = false`, not as a wrong action. A separate "asked for the wrong value"
  counter is the next eval change, so ACR-S1's calibration has a baseline.
- **The prompt omits the zone.** It states the value (the first required parameter), not an
  optional `zone`.
