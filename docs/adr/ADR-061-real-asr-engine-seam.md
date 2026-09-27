# ADR-061: Production-readiness pass P14 — the ASR port gets a real implementation, and a dead engine is a stated failure rather than a script

- **Status:** Accepted (2026-09-26). **Rung P14 of the production-readiness pass** (the ASR half of
  the user's 2026-09-26 scope decision: wire a real engine now, keep the benchmark gates for later).
- **Introduced by:** ADR-058 D3's own record — *"the fixture ASR stays bound ... no candidate has
  run"* — plus a fact that record understates: there was **no real `StreamingAsrProvider`
  implementation anywhere in the tree**. The port has existed since Sprint 6 with exactly one
  implementation, the fixture whose transport decodes one ASCII character per sample's high byte,
  so real cabin speech decodes to garbage and lands in `MODEL_FAILURE`. ADR-058 built the bench;
  this rung builds the thing the bench is for.
- **Does NOT need an ACR.** No default binding changes (`FAKE` stays the default), no wire shape,
  no module edge, no dependency set, no frozen boundary. The engine stays **external** — the repo
  ships no native library and no model — which is the point: a JNI ASR engine would move a
  production dependency set and *would* be an ACR (see D1).
- **Amends:** ADR-058 D3 (the fixture is no longer the *only* binding available; it remains the
  default until a candidate passes that ADR's pre-stated gates).

## Decisions

### D1 — The seam is declared where the port is, the binding where the composition root is

`:voice` declares `OnDeviceAsrInference` (whole captured utterance in, final transcript text out),
exactly as `:agent` declares `OnDeviceLlmInference`; `:voice` provides `OnDeviceAsrProvider` over
it (the `OnDeviceSlmProvider` mirror); `:app` binds `LocalAsrServerInference`, an
`HttpURLConnection` POST of a mono 16-bit PCM WAV to a locally-run engine
(`/v1/audio/transcriptions`, the OpenAI-compatible shape both `whisper-server` and the
llama.cpp-family servers expose).

**Transport, not JNI, and this is a load-bearing choice.** A native ASR dependency would add a
library to a production dependency set — an ACR, and a build that no longer compiles on a host
without the engine. An HTTP transport to a local process keeps the repo engine-free, exactly as
the SLM's `llama-server` binding does, and `HttpURLConnection` rather than `java.net.http` means
the same class runs on the JVM gate and on the API-35 image (ADR-052 D2's finding, reused).

The seam takes the whole utterance rather than a stream because this is a FINAL-transcript
provider: it emits one transcription and **no partials**. The fixture emits partials because its
transport makes them free; a real engine that reports only a final has none to give, and inventing
them would put a fabricated hypothesis on the L1 partial surface. A streaming ASR engine needs a
different seam than this one — named here rather than left for a reader to infer from an absent
method.

### D2 — A dead engine fails closed with a STATED failure, and the session stays usable

`OnDeviceAsrProvider.endSession` raises `AsrProviderException` on any transport failure, carrying
the exception's **class name only** (§22: a speech engine's own error text can quote what it
heard, so nothing it says reaches a surface). `VoiceSession.runAsrTurn` catches exactly that type
and:

- sets `lastAsrFailure` — a new session property, so "the engine was unreachable" and "the driver
  said nothing" are not the same observable;
- returns null, so the turn ends as `InteractionResult.NoSpeech` through the existing
  `finishWith` path and the session returns to **IDLE**.

The IDLE half is not cosmetic. Letting the exception escape would leave the state machine in
LISTENING, and the driver's next press would fail with *"session is LISTENING"* — a dead engine
turning into a wedged session. A test pins both halves with a seam that fails once and then
answers: the failure is stated, and the very next turn completes.

Deliberately **not** added: a new `InteractionResult` variant for the failure. That is a `:voice`
shape crossing the `:ui` presentation seam, and nothing on the shell yet renders it — a boundary
change this rung does not need. The failure is observable on the session; rendering it is the
shell's next rung (D6 records it as owed, not as done).

### D3 — The fixture is never a fallback

The two bindings are mutually exclusive by construction: `AsrBinding.FAKE` composes the fixture,
`LOCAL_SERVER` composes the real provider, and there is no path between them. A selected-but-
unreachable engine therefore cannot decode the audio as text and present a scripted turn as the
driver's words. The wiring test asserts exactly that counterfactual — audio the fixture *would*
have decoded into a valid turn produces `NoSpeech` + `lastAsrFailure` instead.

### D4 — The shell selects the ASR transport the same way it selects the SLM's

`AsrBinding` (a closed enum, `FAKE` | `LOCAL_SERVER`) plus `asrServerBaseUrl`, resolved from
`aaos.asrBinding` / `aaos.asrBaseUrl` through `BuildConfig` — the P13 seam's exact shape, for the
same reason: the shell cannot name a `:voice` provider object (it reaches `:voice` only as a
runtime-transitive of `:app`), so an override expressed as a provider would have had no production
caller. That is the defect rungs 23 and 25 found in `Reranker` and `AudioCaptureProvider`; this
rung declines to repeat it.

### D5 — The benchmark harness survives its first unreachable candidate

`AsrBenchmarkScaffold.transcribe` catches `AsrProviderException` and scores the candidate an empty
hypothesis (WER 1.0 → `NOT_BINDABLE`). Without it the first real candidate run would die on the
first fixture and report nothing at all — the least useful of the possible results, and the one
that looks like a harness bug rather than a measurement.

## Results

- JVM gate (**1095 tests, 0 failures, 0 errors**, `--rerun-tasks`): this rung adds 7 (`:voice`
  `OnDeviceAsrProviderTest`) + 7 (`:app` `LocalAsrServerInferenceTest`) + 5 (`:app`
  `TransportWiringTest`, shared with P13), and the two config-seam classes
  (`TransportBindingParseTest`, `ShellTransportConfigTest`) pin the closed-enum contract on both
  halves.
- `:aaos-shell:assembleDebug` / `assembleDebugAndroidTest` GREEN; `verify-setup.sh` PASS.
- **Live run: NOT MEASURED, with the reason.** This host carries **no ASR engine at all** — a
  search of the model/engine directory for whisper.cpp, Vosk or sherpa-onnx artifacts returns
  nothing, and the repo ships no engine by design (D1). The pass's live-model bar is therefore met
  by P13's llama-server run (ADR-060), and the ASR engine's own first run remains what ADR-058 D3
  says it is: owed to a device/engine pass. Nothing here pretends otherwise.
- **Not claimed** — no candidate has been measured (the ASR cell stays `OPEN — MODEL BENCHMARK`
  under ADR-058's gates); no real-audio corpus exists (the fixtures remain fixture-authored;
  §22 corpora are `DATA REQUIRED`); **the §30 ASR-confidence gate is INEFFECTIVE on the real
  rung**, because this protocol reports no calibrated confidence and a finalized transcription
  carries a documented constant — recorded in `OnDeviceAsrProvider`'s KDoc and here, not hidden by
  a default; `lastAsrFailure` is observable on the session but **not yet rendered** on the shell
  surface; no device run (RAM-gated); no engine ships with the repo, so `LOCAL_SERVER` on a device
  still needs a process the user starts. No frozen boundary, wire shape, module edge or dependency
  set moved — **no ACR**.
