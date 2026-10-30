# ACR-S1 — `Transcription.confidence` can say "unknown", and a calibrated confidence can waive a spoken-write confirmation

**Status:** ACCEPTED by the owner 2026-10-30; implemented in ADR-117 (deviations recorded there: no schemaVersion bump; the calibration report awaits a scored recognizer).
**Raised by:** Phase 1 step 2 (ADR-112).

## Change

1. **Wire.** Spec §11 `Transcription { … confidence: Float … }` becomes
   `confidence: Float?`, where null means the engine reported no confidence, plus
   `confidenceCalibrated: Boolean` (default false). `schemaVersion` is bumped, and old records are
   read with `confidenceCalibrated = false`.
   - `OnDeviceAsrProvider` emits null instead of `DEFAULT_CONFIDENCE` (1.0) when the engine gives no
     score. `FakeStreamingAsrProvider` keeps explicit fixture values.
   - `VoiceTurnProcessor`'s §30 gate treats null as "not measured". It does NOT ask for a repeat
     (the driver was heard); it only forbids any waiver below.
2. **Policy waiver.** A spoken write may skip the ADR-112 confirmation only when
   `confidenceCalibrated && confidence >= SPOKEN_WRITE_GATE`. The gate value comes from a
   calibration measurement, not a guess:
   - per recognizer and language, on the spoken corpus (`eval/audio`) extended with near-miss
     numbers ("20" vs "22", "13" vs "30");
   - the gate is the lowest score at which the measured wrong-value rate is 0 on that corpus.
   - Until a recognizer has a recorded calibration, `confidenceCalibrated` is false and every
     spoken write confirms. This is today's behaviour.

## Reason

ADR-112 makes every spoken write ask, which is safe. But Float cannot express "unknown", so an
engine without scores still carries the placeholder 1.0 on the wire. Any future reader that trusts
the number would treat it as certainty. A calibrated waiver is what keeps confirmations from becoming
noise once a recognizer has been measured.

## Frozen boundaries touched

- **Contract spec §11** (`Transcription`), a wire type: a field type change and a new field, so
  `schemaVersion` must be bumped.
- **The §30 ASR-confidence gate** semantics in `VoiceTurnProcessor`.
- **The policy path:** the waiver is an input to the executor's choice between the default and the
  spoken policy configuration. `PolicyEngine` itself and `:domain` are not changed.

## Tests added or changed

- `VoiceWire` contract tests: a null confidence is accepted; out-of-range values are still rejected;
  a schemaVersion migration fixture.
- `PlatformOnDeviceAsrInferenceTest`: an unscored result gives `confidence == null` on the
  transcription, not 1.0. This changes the assertion ADR-112 pins.
- `SpokenWriteConfirmationTest`:
  - uncalibrated 0.99 still asks;
  - calibrated, at or above the gate, executes directly;
  - calibrated, below the gate, asks.
- Audio eval: a calibration report per recognizer and language, and a gate that the measured
  wrong-value rate at the chosen threshold is 0.

## Risks

- A calibration measured on synthetic TTS clips will overstate real-cabin confidence. The
  calibration must be repeated on recorded human speech before any waiver ships.
- Platform recognizers differ, and some report 0.0 or -1 for every result. Those stay
  "uncalibrated" forever, which is the safe outcome.
- A schema bump touches every serialized voice record, for example the activity log.
