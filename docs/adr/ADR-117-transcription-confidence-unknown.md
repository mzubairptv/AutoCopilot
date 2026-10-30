# ADR-117 — ACR-S1: an unreported confidence is "unknown"; only a calibrated confidence can waive a spoken-write confirmation

**Status:** accepted 2026-10-30. **ACR-S1 was accepted by the owner** ("I accept ACR-P1 and ACR-S1,
implement them"). The draft is `docs/review-pack/proposals/ACR-S1-transcription-confidence-unknown.md`.
**Kind:** an ACR implementation. It moves a frozen boundary: the spec §11 `Transcription` wire type.
The contract spec text is amended in place.

## Decision

- **D1 — Wire (spec §11).** `Transcription` changes in three ways:
  - `confidence: Float?`, where null means the recognizer reported none — never 1.0;
  - a new `calibratedWriteGate: Float?`, which is this recognizer and language's measured
    spoken-write gate, or null when uncalibrated;
  - two computed properties: `confidenceCalibrated` (`gate != null`, the draft's name) and
    `clearsCalibratedWriteGate`.
  - Both values must be null or in [0, 1]; out-of-range values are rejected, never coerced.
  - `OnDeviceAsrProvider` writes the engine's own score or null. The placeholder `DEFAULT_CONFIDENCE`
    (1.0) is **deleted**.
- **D2 — Calibration is data with evidence.**
  - `AsrCalibration(recognizerId, languageTag, writeGate, corpus, evidence)` and the closed table
    `AsrCalibrations.RECORDED` live in `:voice`.
  - **The table ships empty.** No recognizer is calibrated, and the draft's risk note requires a
    measurement on recorded human speech before any waiver ships.
  - `ScoredTranscript` now names its recognizer and language. The platform recognizer is
    `android.speech.on-device` with the driver's BCP-47 tag. The provider looks the pair up.
- **D3 — The §30 gate.**
  - A reported score below `DEFAULT_MIN_ASR_CONFIDENCE` asks for a repeat, as before.
  - **A null score is "not measured"**: not a repeat request (the driver was heard), and never a
    waiver.
- **D4 — The waiver.** `VoiceTurnProcessor` passes `confirmSpokenWrites = false` to
  `CommandTurnProcessor.process` only when `calibratedWriteGate != null && confidence != null &&
  confidence >= calibratedWriteGate`.
  - Otherwise the ADR-112 spoken policy applies and every spoken write confirms.
  - `PolicyEngine` and `:domain` are unchanged. Like ADR-112, the waiver only selects which policy
    configuration the executor uses, and never relaxes below the configured default.
  - The confirmation-answer path never waives.
- **D5 — The calibration baseline in the eval.** This was a guardian follow-up. Each eval row now
  records:
  - `askedWrongValue`: the turn asked to confirm a value the clip did not ask for, a mishearing the
    confirmation caught;
  - `transcriptConfidence`.
  - The summary counts `askedWrongValue`, and `audio_gate.py` reports it, without gating on it.

## Deviation from the draft, and why

The draft said "`schemaVersion` is bumped; old records are read with `confidenceCalibrated = false`".
It is **not bumped**:
- `CURRENT_SCHEMA_VERSION` is ONE global constant (`:domain` Wire.kt). Every wire type checks it by
  strict equality (ADR-015). Bumping it for one field would reject every persisted record of every
  type: the activity log, trips and memory.
- `Transcription` has no serialized form. It lives only in memory, from the ASR provider through
  `VoiceSession` to L3, so no old record exists to migrate.
- The change is therefore made at schema version 1. If `Transcription` is ever persisted, a
  per-type version is the prerequisite.

The draft's "a calibration report per recognizer and language, with a wrong-value-rate gate" is also
**not implementable yet**, so D5 records the baseline instead:
- the CI recognizer (whisper.cpp over the OpenAI-compatible HTTP path) returns no score;
- the CI image has no platform recognizer (run 40683683022: 19/19 unavailable).

## Tests

- **New, `TranscriptionConfidenceContractTest` (4):**
  - null is uncalibrated and clears nothing;
  - only a calibrated confidence at or above its gate clears it (an uncalibrated 0.99 does not);
  - out-of-range values are rejected;
  - the shipped table is empty.
- **New, `SpokenWriteConfirmationTest` (+4):**
  - an uncalibrated 0.99 asks;
  - calibrated and at or above its gate executes directly, verified;
  - calibrated and below its gate asks;
  - no confidence asks and is not a repeat request.
- **New, `PlatformOnDeviceAsrInferenceTest`:** an unscored result reaches the `Transcription` as
  null, not 1.0, with a null gate; a recorded calibration for the recognizer and language reaches it
  as its gate.
- **Changed pinned assertion:** the ADR-112 `ScoredTranscript` equality now includes the recognizer
  id and language, because the type gained the fields.
- **`AudioEvalHarnessTest`:** the misheard row has `askedWrongValue = true` and a null confidence;
  the correctly heard row has `askedWrongValue = false`.

## Results

Full JVM suite: 2,054 tests, 0 failures, 3 skipped (the `ui-analytics` showcase). `voice` 59 and
`app` 281 among them. `compileDebugAndroidTestKotlin` and `lintDebug` pass.

## Evidence level

JVM. On a device the platform recognizer's real CONFIDENCE_SCORES have never been observed; the CI
image has no recognizer. Because no calibration is recorded, behaviour today equals ADR-112: every
spoken write confirms. The difference is that a missing score is now honestly null.

## Guardian audit (2026-10-30): CLEAR TO PROCEED. Follow-ups applied

- **Source guard.** `ModuleBoundaryTest` "only the named code sets the spoken-write waiver inputs
  (ACR-S1)" checks two inputs:
  - `calibratedWriteGate =` may be set only in `OnDeviceAsrProvider` and `VoiceSession`;
  - `confirmSpokenWrites =` may be set only in `VoiceTurnProcessor`.
  - A planted `process(…, confirmSpokenWrites = false)` in `CommandTurnProcessor` failed it, and was
    removed again.
- **A zero gate is refused.** `AsrCalibration.writeGate` must be in (0, 1]; a gate of 0 would waive
  every reported score. The contract test covers it.
- **The spec explains itself.** The spec §11 comment now gives the no-bump reason (in-process L2→L3,
  never serialized; a per-type version is needed before it is ever persisted).
- **Recorded, not changed.** An unscored spoken "yes" can confirm a pending write, exactly as before,
  when null became 1.0. The prompt echoes the value. Whether to keep this is for the in-car
  measurement (`askedWrongValue` baseline).
