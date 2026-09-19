# ADR-041: Real platform audio I/O — the capture port gains a consumer, the binding gains a home, and platform TTS lands behind the route it named

- **Status:** Accepted, **LANDED** (2026-09-19; second amendment, same day). Capture, playback
  and platform TTS are all in. The rung first closed in two halves (D5's original wording records
  why); the TTS half was completed on the same day under this record — same placement, same seam
  rules, no new ACR.
- **Introduced by:** ADR-036 **D8** — rung 25 delivers platform audio I/O, not model selection.
- **Placement decided by the user**, on the fork D8 and D12 raised: *"In `:app` (recommended — no
  ACR)"*. D1 records the decision, the two rejected alternatives, and their costs.
- **Does NOT need an ACR.** ADR-036 D12 named rung 25 as one of two likely frozen-boundary cases
  (*"where an Android audio engine may live"*). No module edge, dependency set or wire shape moves:
  the binding lives in a module that already depends on `:voice`, behind a build-time-only source
  set that `:vehicle-integration` established for `android.car`. See D1.
- **Amends:** ADR-036 (rung 25 marked **LANDED**; see D5). Nothing renumbered.
- **Source:** this record

## Background

### The rung was not "write an adapter"

`AudioCaptureProvider` was declared in Sprint 6, given a KDoc saying the real AAOS binding *"lands
with the app/UI phase"*, and then called by **nothing**. The production capture path was not
"unimplemented" — it was `VoiceSession.interaction(audio, trigger)`, which takes the audio as a
**parameter**, with the caller supplying it.

So the port was in the state rung 23 found `Reranker` in: a pinned, documented, tested seam with no
consumer, where a *perfect* implementation could never reach a running turn. Binding
`android.media.AudioRecord` behind it first would have produced a real implementation of a port
nothing calls — and the rung could then have been marked landed while push-to-talk still received
its audio from whoever held the microphone. The consumer is the load-bearing half, which is why it
is D2 rather than a footnote.

### Why `:voice` could not hold the binding, and `:aaos-shell` could not either

Three constraints, all pre-existing:

- `:voice`'s production sources are **pure Kotlin**, and its guard specifically names the
  regression: no engine binding *"as a hardcoded dependency or an android.media import ahead of the
  app/UI phase"*. The binding cannot go in the module that declares the port.
- `:voice` declares `java.io`/`java.nio`**-free sources** too (Phase 0.5 §19: raw audio is
  transient, persistence OFF by default) — so the binding cannot smuggle in a file path either.
- `:aaos-shell` — D8's literal candidate, *"the Android entry module holds the platform
  binding"* — has `:app`, `:vehicle-integration` and `:ui` on its compile classpath, and **not
  `:voice`**. It cannot name `AudioCaptureProvider`, `Speaker` or `AudioChunk` at all. Putting the
  binding there means changing the entry module's pinned dependency set, and makes the binding
  provable only on a device.

The third point is what made the fork real: the ladder's stated preference and the build graph
disagreed, which is exactly when D12 says to bring the matter to the human. The human chose `:app`.

## Decisions

### D1 — The binding lives in `:app`, behind a build-time-only `mediaStubs` source set

`:app` is a `kotlin.jvm` module that already depends on `:voice` and already hosts real provider
adapters (`LlamaServerInference`, `LlamaServerEmbeddingProvider`) — the composition root is where
freeze principle 10 puts provider selection. `android.media` is not on a JVM module's classpath, so
the binding compiles against hand-owned stubs in `app/src/mediaStubs`, attached to the module's
**compile classpath only**, exactly as `:vehicle-integration` compiles `android.car` against
`carStubs` (ADR-010). On a device the platform's own classes satisfy the same symbols.

The stubs **throw from every method** rather than returning plausible values. A build-time class
that quietly returned zero samples would let a packaging mistake present as a working binding; a
class that throws names itself immediately. This is the same fail-closed posture the platform takes
toward unknown state everywhere else.

Two alternatives were considered and rejected, and their costs are recorded rather than hidden:

1. **`:aaos-shell`** (D8's literal wording). Rejected: it needs `:voice` added to the entry
   module's dependency set — a change D12 says to bring as an ACR — and it makes every proof
   device-only, which is the expensive half on a host whose RAM rule is already binding. That
   option is still available to a later ACR; the binding is behind a port, so moving it is
   mechanical.
2. **A new `:android-bindings` module.** The cleanest long-term separation, and it would give rung
   27's deferred Keystore custody a home. Rejected as *not required by this rung*: it adds a module
   and its edges to a frozen build graph, which is an ACR, in order to satisfy a rung that does not
   need one. If a second Android binding appears and the pattern repeats, that ACR becomes the
   cheaper option and this is the record that says so.

**The accepted cost, stated:** `:app` now contains platform-touching code, so it is no longer
purely "DI wiring". It is still the composition root — it decides nothing about policy, and the
port and its consumer both live below it — but the phrase in Part 27 is a description that this
rung stretches, and a reader deserves to know that.

### D2 — `AudioCaptureProvider` gains its consumer first, then its implementation

`VoiceSession.pushToTalk(trigger)` captures through the port and then calls the existing
`interaction(audio, trigger)` unchanged. That ordering matters: everything after the capture — the
state machine, the §13.2 confirmation path, verification, the response wording — is the *same* code
whether the driver typed, spoke into a fixture, or spoke into a microphone. A separate
push-to-talk pipeline would be a second implementation of a turn, and the two would drift.

The parameter is **optional and LAST** in the constructor, which is the rung-23 lesson applied: an
insertion ahead of existing parameters silently renumbers every positional caller, and the compiler
only catches the ones it can see.

An unbound provider **throws** rather than dispatching an empty turn. "The driver said nothing" and
"the microphone was unavailable" must not be the same outcome — a system that answers a driver who
was never heard is the voice-side twin of claiming success without verification.

`AndroidAudioCapture` is then the implementation, and the split inside it is the rung's main
testability decision:

- `PcmCapture` / `PcmCaptureFactory` narrow the platform surface to the four calls the loop makes,
  so **the loop is proved on a plain JVM**: when a capture ends on a button release, how a short
  read is handled, that a zero read cannot spin, that the bound is enforced, that a refused device
  fails closed, and that the recorder is released on *every* path including the error path.
- `AudioRecordPcmFactory` is the only class that names `android.media` — deliberately the smallest,
  because everything that can be *wrong* rather than merely platform-specific lives where it is
  testable.

Two details that are decisions rather than mechanics. **The bound is not optional** (`maxChunks`):
§19 makes raw audio transient, and a capture that could grow without limit holds an unbounded amount
of the driver's speech in memory, at which point "transient" has stopped meaning anything.
**A short read ends the interaction** rather than being retried — the device is saying the stream
ended, and asking again would block until the bound is hit.

### D3 — Playback: one reused track, resumed writes, and the barge-in hook named early

`Speaker` is `suspend fun play(chunk)` with **no session begin/end**, so opening an `AudioTrack` per
chunk would put a device open/close between every 100 ms of speech — audible as chopping, and a
continuous reply would sound like a stutter. Instead one streaming track is opened on first use,
reused while the sample rate is unchanged, and re-opened when it changes (reusing it across a rate
change would play 24 kHz audio at 16 kHz, which is unrecoverable).

A platform `write` may accept fewer samples than it was given, so the loop **resumes at the offset
the device stopped at**: dropping the remainder would truncate speech with every component
reporting success. A refused device throws (`AudioPlaybackException`) instead of returning silently,
because a `Speaker` that swallowed a failed write would let the session settle on a delivered reply
that was never audible.

`stop()` is public and is **rung 26's barge-in hook**, named before there is a caller for it. The
alternative is retrofitting cancellation into a class that already holds a live track.

The composition root wires the real sink through `FanOutSpeaker`, **not as a substitution**: the
`RecordingSpeaker` stays in the chain so every existing assertion about what was spoken still holds,
and with no real sink bound `FanOutSpeaker.of` returns the recording sink *itself* rather than an
identity wrapper — the §28 demo gates on that type.

### D4 — What is NOT proved, and what is not claimed

- **No device proof.** Every proof in this record is JVM. The `mediaStubs` classes throw by design,
  so the platform-facing factories cannot run in a unit test at all; real microphone, speaker and
  TTS-engine behaviour on an emulator is rung 27's, unchanged by this rung.
- **No ASR, TTS-engine or VAD model is selected**, which is D8's own boundary: platform APIs are
  not "production models", and the model cells stay `OPEN — MODEL BENCHMARK`.
- **Audio focus is not handled.** `VoiceSession` already takes an `AudioFocusManager`, but nothing
  binds a real one here; a car that ducks or interrupts other audio correctly is a rung of its own
  and is not claimed.
- **`STREAM_MUSIC` is used rather than `USAGE_ASSISTANT`.** Assistant speech in a car should obey
  the volume the driver already reaches for, and `AudioAttributes`-based routing is a device-rung
  decision, not a correctness one here.
- **`pushToTalk` still has no caller outside tests.** The port now has a production consumer method
  and a bound implementation, which is the rung-23 standard, but `:aaos-shell` has no voice UI and
  cannot name `:voice` types. The caller arrives with the shell-facing voice entry point (rung 26's
  barge-in surface or rung 27's closure). Stated here rather than left for a reader to discover.

### D5 — Platform TTS: `synthesizeToFile` plus PCM extraction, played through OUR `Speaker`

ADR-036 D8 names three things: push-to-talk capture, speaker playback, and platform TTS. The first
two landed first; platform TTS followed the route this decision names. The problem it solves:
`TtsProvider.synthesize` returns `Flow<AudioChunk>`, while Android's `TextToSpeech` plays audio
through its own path. Binding it correctly means `synthesizeToFile` plus PCM extraction, played
through *our* `Speaker` — which is what keeps rung 26's barge-in able to cancel it. Letting
`TextToSpeech` play directly would bypass the `Speaker` seam and make cancellation unimplementable
without special-casing the engine.

The landing, on that route:

- **The seam, not the platform, holds the logic.** `AndroidPlatformTts` never names `android.speech`;
  it talks to a six-call `TtsEngine` seam (`awaitInitialization`, `selectLanguage`,
  `synthesizeToFile`, `stop`, `shutdown`, plus the routed progress callbacks), so the RIFF/WAVE
  parser, every refusal, cancellation and scratch-file cleanup are all JVM-testable.
  `TextToSpeechEngineFactory` is the only class in `:app` that names `android.speech`, and it adds
  one thing the platform forces: a **bound** init wait (5 s). A platform engine that never calls
  back would otherwise hang the playback coroutine while the session sits in SPEAKING — a car that
  has silently stopped answering, with no failure surfaced.
- **A hand-written, defensive WAVE parser.** `synthesizeToFile` output comes from an OEM engine,
  and the format permits extra chunks, a streaming `data` size of `0xFFFFFFFF`, and sizes that
  overrun the file. Each is handled explicitly: extra chunks honour word-alignment pads, streaming
  and over-declared sizes clamp to the file, odd trailing bytes are dropped rather than transported
  as half-samples, and **stereo is downmixed** rather than refused (an `AudioChunk` is mono 16-bit,
  and refusing a playable reply over a container detail would be a wrong trade; beyond stereo is
  refused, because mixing unseen formats is guessing).
- **Fail-closed through a path the session already has.** Every refusal throws
  `TtsSynthesisException`, and `VoiceSession` turns any `synthesize` failure into `ttsFailed = true`
  with the reply text intact — Phase 0.3 §30's *"TTS failure → display response"*. A car with no
  Urdu voice shows the driver a Roman-Urdu reply as TEXT instead of reading Urdu words with an
  English voice.
- **Cancellation stops the engine, then the waiter.** Barge-in for rung 26 requires the DEVICE to
  stop rendering an utterance nobody will hear — and the partial file it would otherwise leave is
  exactly what a later read could mistake for a whole reply. `cancel(turnId)` is turn-scoped: a
  stale id (the interrupting turn's id) leaves the in-flight reply alone, which is asserted.
- **The locale mapping is a default, not a decision.** Roman Urdu and `MIXED` map to `ur-PK`
  deliberately — an `en-US` voice reading Urdu words produces confident nonsense in a language the
  driver did not hear a reply in — but which mapping is acceptable is §15.3's tolerance question,
  still open; the constructor takes the mapping as a parameter so a measured policy can replace it
  without touching the binding.
- **Scratch discipline.** One per-utterance temp file in a dedicated work directory — the one place
  synthesized speech touches a disk — deleted in a `finally` on every path including cancellation.
  It is a scratch directory, never a memory store.

**The composition-root opt-in is one nullable parameter** (`PlatformTtsBinding`: engine factory +
scratch directory, deliberately not typed with an Android class so `:aaos-shell` can construct it —
it owns the `Context`). The default rung binds nothing and loads no Android class; the fixture TTS
path is unchanged and the demo is still filesystem-free.

### D6 — The evidence

| Claim | Where it is proven |
|---|---|
| Capture chunks, trims, and converts to little-endian PCM at the requested rate | `AndroidAudioBindingTest` |
| Capture ends on a release, on a short read, on a zero read, and at its bound | same |
| A refused device fails closed; a platform error names its code; release happens on every path | same |
| Playback resumes a partial write; one track is reused and re-opened on a rate change | same |
| A refused playback device fails closed; `stop()` is idempotent | same |
| A fixture (non-PCM) chunk is refused rather than played as noise | same |
| **The default rung loads no Android class and refuses push-to-talk** | same — the test *runs* on a classpath without `android.media`, so a leaked opt-in would surface as `NoClassDefFoundError` |
| The port is consumed: capture → the identical turn a passed-in utterance produces | `VoiceSessionTest.pushToTalk` (3 tests, `:voice`) |
| The stubs are not packaged | **verified by building**: `:app:jar` contains the binding classes and no `android/` entry |
| The stubs stay build-time-only | `AndroidAudioStubBoundaryTest` (2, `:testing`) |
| TTS: chunking, the engine's own rate, the reply text synthesized, shutdown on flow end | `PlatformTtsBindingTest` (16, `:app`) |
| TTS: odd-sized chunk does not shift the decode; streaming and over-declared sizes clamp; truncated header / no `data` / non-16-bit / wrong-channel refusals | same |
| TTS: init timeout fails rather than hangs; language refusal names the reason; a platform error surfaces as `ttsFailed` | same |
| TTS: cancel stops the ENGINE, is turn-scoped, and abandons the flow — a stale id leaves it undisturbed | same |
| TTS: scratch file deleted on completion and on cancellation | same |
| TTS: a graph with the binding opted in speaks the ENGINE's PCM through the session's speaker, at the engine's rate, with no `ttsFailed`; the default rung keeps the fixture TTS and loads no Android TTS class | same |

The TTS rows are all JVM proofs through the `TtsEngine` seam — same shape as the capture rows above
them. The one proof the rung does not carry is unchanged: real OEM engine behaviour on a device
stays rung 27's.

The guard has two halves because there are two ways to lose the property: **no production source
may declare a class in the `android.*` namespace**, and **`mediaStubs` may not be attached to any
runtime-bearing configuration**. The second is a build-script assertion, for the reason
`:aaos-shell`'s android.car guard already documents: the regression introduces neither an import
that a source scan would catch nor an obvious diff, and would ship stubs that shadow the platform.

## Files

**`:app` — 4 new main, 8 new stubs, 2 tests, 1 build script**
- `engine/AndroidAudioCapture.kt` (new) — `PcmCapture`, `PcmCaptureFactory`, `AudioCaptureException`,
  `AndroidAudioCapture`, `AudioRecordPcmFactory`, the PCM conversion
- `engine/AndroidAudioTrackSpeaker.kt` (new) — `PcmPlayback`, `PcmPlaybackFactory`,
  `AudioPlaybackException`, `AndroidAudioTrackSpeaker`, `AudioTrackPcmFactory`, `FanOutSpeaker`
- `engine/AndroidPlatformTts.kt` (new) — `TtsEngine`, `TtsEngineFactory`, `TtsSynthesisException`,
  `AndroidPlatformTts`, the WAVE parser, `defaultLocaleTagFor`, `PlatformTtsBinding`,
  `TextToSpeechEngineFactory`
- `src/mediaStubs/java/android/media/` (new) — `AudioFormat`, `AudioManager`, `MediaRecorder`,
  `AudioRecord`, `AudioTrack`
- `src/mediaStubs/java/android/{content,os,speech/tts}/` (new) — `Context`, `Bundle`,
  `UtteranceProgressListener`, `TextToSpeech`
- `src/test/…/AndroidAudioBindingTest.kt` (new, 14)
- `src/test/…/PlatformTtsBindingTest.kt` (new, 16)
- `build.gradle.kts` (modified) — the `mediaStubs` source set and the compile-classpath attachment
- `AuroCopilotGraph.kt` (modified) — the `pushToTalkHeld` opt-in, the two audio bindings, the
  `platformTts` opt-in, the fan-out

**`:voice` — 1 modified, 1 test**
- `VoiceSession.kt` (modified) — the trailing `captureProvider` parameter and `pushToTalk`
- `VoiceSessionTest.kt` (modified, +3)

**`:testing` — 1 new:** `AndroidAudioStubBoundaryTest.kt` (2)

**Docs:** this record; `ADR_INDEX.md`; `ADR-036` (rung 25); `GETTING_STARTED.md` §1.

## Migration / Risk / Validation

### Migration

- **Nothing existing changes behaviour.** `pushToTalkHeld` defaults to null, so the default rung
  binds no Android audio, loads no Android class, and every deterministic rung is unchanged — the
  demo is still 16/16 and still filesystem-free. `VoiceSession`'s new parameter is optional and
  last, so all four existing construction sites compile untouched.
- **`:app` gains a source set**, so `:app:jar` still packages only `src/main`. Verified, not
  assumed.

### Risk

| Risk | Disposition |
|---|---|
| A stub reaches a packaged artifact and shadows the platform class on a device | `AndroidAudioStubBoundaryTest` (namespace + build-script halves); the jar was inspected and contains no `android/` entry |
| The opt-in leaks into the default rung | The default-rung test runs without `android.media` on the classpath, so a leak is a hard failure rather than a silent one |
| The port loses its consumer again | `VoiceSessionTest` drives capture → turn through `pushToTalk`; the count assertion pins one capture per interaction |
| A real capture keeps growing | `maxChunks` is required and non-positive values are rejected at construction |
| Speech is truncated by a partial write | The write loop resumes at the device's offset, asserted with an accepting-2-samples-at-a-time double |
| Barge-in cannot cancel playback | `stop()` exists, is idempotent and is proved, before rung 26 needs it |
| `:app` drifts further from "thin DI wiring" | D1 records the stretch and the ACR that would relocate the binding |

### Validation

- `./gradlew test` — **958, 0 failures, 0 errors** (948 JVM + 10 `:aaos-shell`), delta **+16**
  over the capture half's 942: `:app` 78 → 94 (`PlatformTtsBindingTest`, 16).
- THE §28 demo — **16/16 scenarios**, unchanged and still filesystem-free.
- `:app:jar` — contains the binding and TTS classes, **no `android/` entry**.
- `sh tools/verify-setup.sh` — PASS.

**Not claimed:** no device proof of capture, playback or TTS — the stubs throw by design, so the
platform-facing factories cannot run in a unit test, and real engine behaviour on an emulator is
rung 27's, unchanged. No audio-focus handling. No ASR, TTS-engine or VAD model selection — the
platform TTS binding is an API binding, not a model choice, so the model cells stay
`OPEN — MODEL BENCHMARK`. No shell-facing voice entry point (`pushToTalk` still has no caller
outside tests). No Urdu-voice availability measurement — the default locale mapping is recorded as
a default, and its acceptability is §15.3's open question.
