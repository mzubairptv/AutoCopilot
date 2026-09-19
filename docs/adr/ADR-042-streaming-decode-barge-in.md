# ADR-042: Rung 26 — streaming decode & barge-in (the stream is a transport, never a decision mechanism)

- **Status:** Accepted, **LANDED** (2026-09-19).
- **Introduced by:** ADR-036 ladder rung 26 (*"streaming decode & barge-in (`streamGenerate`
  throws by design)"*).
- **Does NOT need an ACR.** No module edge moves: the streaming seam mirrors the ADR-028
  engine-seam precedent exactly (`OnDeviceLlmInference` in `:agent`, `LlamaServerInference` in
  `:app`), the new `PartialToken.decoded` field is `:agent`-internal with a default (the shape
  was already flagged as unpinned-within-module), and `VoiceSession`'s cancellation work adds a
  method and a no-op-default interface — no wire shape, no dependency set, no frozen boundary.
- **Amends:** ADR-036 (rung 26 marked **LANDED**). Nothing renumbered.
- **Source:** this record.

## Background

Before this rung, `LocalModelProvider.streamGenerate` **threw by design** — the platform had no
streaming decode path, and ADR-036 named two pieces of work: a streamed turn, and a barge-in
that can stop a reply nobody wants to hear anymore. ADR-041 pre-staged the barge-in half's
hardware story (`Speaker.stop()` public and proved; platform TTS bound through **our** `Speaker`
so it stays cancellable), leaving this rung the streaming decode and the *wiring* of cancellation.

## Decisions

### D1 — The streaming seam mirrors the engine seam, in the same two modules

`OnDeviceStreamingInference` is a `fun interface` in `:agent` (`prompt: String → Flow<String>`),
the mirror of `OnDeviceLlmInference` for the same reason that seam exists: the one point where
engine-specific code is allowed to live. The pure provider (`OnDeviceSlmProvider`) never names a
transport; the only binding, `LlamaServerStreamingInference`, lives in `:app` next to
`LlamaServerInference` — same locally-started `llama-server`, same bound model, same preamble,
same greedy sampling and `json_schema`, the one difference being `"stream": true` consumed as SSE.

Why a separate class rather than a mode on the non-streamed binding: the two transports fail
differently. A non-streamed call fails before any output exists; a streamed call can fail AFTER
partial output — exactly the shape a partial-success wording bug feeds on. Each class states its
own failure contract, and the non-streamed path every deterministic gate runs on is untouched.

Cancellation is part of the seam's contract, not an extra: the collector cancels the flow and the
engine stops. On a blocking transport this is met by two mechanisms — `ensureActive()` between
SSE lines (cooperative cancellation stops decode at line granularity) and a bounded
`readTimeout` (a stalled transport throws instead of hanging a barge-in join forever, the same
posture as ADR-041 D5's TTS init wait). No partial token ever carries a decision:
`PartialToken.decoded` is non-null ONLY on the final token, and a stream that terminates without
one is a provider defect (`requireNotNull` at the turn spine).

### D2 — The composition root refuses a half-bound provider — and the first guard was inverted

`AuroCopilotGraph` gains an opt-in `streamingOverride` (default null keeps every deterministic
rung exactly as rungs 12–25 left them: fake provider, `streamGenerate` unbound) and fails at
construction — not at the first barge-in-adjacent turn — when a streaming transport arrives
without the non-streamed engine it mirrors. The inverse state (real SLM, streaming unbound) is
the **legal ADR-028 rung**: `streamGenerate` then fails closed at the turn, exactly as rungs
15–25 did.

Recorded honestly because the audit suite caught it: the in-flight draft wrote the guard as
`slmOverride == null || streamingOverride != null` — the **inverse** of its own message — which
rejected the legal ADR-028 state and failed three `SlmOverrideWiringTest` constructions of the
real-provider rung. The fix is the direction above, plus the message naming the actual problem.
The lesson is ADR-040's guard lesson again: a guard is only trustworthy once something real has
run through it.

### D3 — The turn spine's streaming leg: a mirror, not a decision point

`CommandTurnProcessor` gains an optional trailing `decodeProgress` listener. Null (the default)
keeps the exact pre-existing behaviour. Non-null, the turn runs through `streamGenerate`, every
partial is forwarded with its turnId, and the FINAL token's decoded envelope feeds the identical
chain (validate → policy → execute → verify → respond). The listener is presentation and can
never alter the outcome — a partial cannot masquerade as a reply.

### D4 — The cancellation bridge: runBlocking does not hear interrupts, so the spine checks the flag

`runTurn` is a blocking JVM function on a frozen call chain; the streaming leg blocks on it with
`runBlocking`. Honest, but with a subtlety the draft got wrong and the audit flagged:
`runBlocking` runs its event loop on the CALLING thread, so a caller that interrupts the thread
(barge-in's mechanic for a blocking spine) does not reach the suspend points on its own — the
draft's claim that "the collect is cancellable by the caller's thread" was false, and would have
become a barge-in correctness bug the moment a voice turn wired `decodeProgress`.

The fix, proved by test: the collect lambda checks `Thread.currentThread().isInterrupted` per
token and throws `CancellationException` — bounding the engine's wasted decode to one delta. The
throw unwinds the collect (upstream emission stops; the engine seam's `ensureActive` +
`finally disconnect` run), the turn lifecycle is **closed** (`completeTurn` — no open §10 turn
leaks), and the exception is **rethrown**: the interrupting caller owns the outcome, because
speaking a not-understood reply over a driver who just interrupted is exactly the wrong
behaviour.

### D5 — Barge-in: cut the SINK first, then cancel the coroutine

`VoiceSession.cancelActivePlayback` now cuts the speaker sink —
`(speaker as? CancellableSpeaker)?.cancelActive()` — BEFORE the existing `tts.cancel` →
`cancelAndJoin` sequence. A blocking platform write (`AudioTrack`) does not observe coroutine
cancellation, so `cancelAndJoin` alone can wait out an in-flight chunk: the driver hears the
interrupted reply keep sounding while the state machine believes it stopped. The device cut is
best-effort (the fixture sink has nothing to cut); the coroutine cancel remains the correctness
guarantee, and the engine's own turn-scoped cancel (ADR-041 D5) stops synthesis.

`CancellableSpeaker` is additive with a no-op default, so every existing `Speaker` compiles
unchanged; the wired `FanOutSpeaker` implements it and fans the cut to every sink, so the real
device cut is reachable on the production path. No second turn pipeline, no new mechanism — the
route ADR-041 already named.

Two defects the rung's own barge-in tests exposed, both fixed and recorded:

1. **The interrupted end was unobservable.** The session keeps ONE `lastEnd` slot, so once the
   interrupting turn's own speech started, the interrupted reply's end was overwritten — a
   barge-in caller could never learn whether the interruption was recorded. Fix: the
   interrupted `SpeechEnd` is captured at the cancel-join (where it is provably current) and
   carried on the `InteractionResult.BargeIn` result itself as an additive defaulted field.
2. **Coroutine cancellation is best-effort TIMING, and the interrupted flag had to say so.**
   A drained collect can complete NATURALLY in the window between the device cut and the
   cancellation landing (no suspension left after the cut) — the job's own `interrupted` flag
   then reads false even though the driver interrupted. Fix: once the session has actually cut
   the device, `cancelActivePlayback` forces `interrupted = true` on the captured end — the
   driver-facing truth is the cut, not the race. The test proved this deterministically: the
   interrupted job replayed its remaining chunks after the cut and completed "not interrupted"
   before the flag fix.

## What is NOT claimed

- **The streaming leg has no production caller yet.** `decodeProgress` is unbound at the
  composition root; the shell has no voice/streaming UI. The seam, the provider leg, the
  barge-in cut and the cancellation bridge are all in and proved; the L1 partial-decode surface
  and the shell-facing voice entry point are the next rung's wiring (and the push-to-talk caller
  ADR-041 D4 deferred).
- **No device proof of any kind** — every proof is JVM; the streamed `llama-server` path is
  exercised through scripted engines, and real device behaviour stays rung 27's.
- **No latency claim.** Whether streaming actually improves perceived turn latency on this host
  is a measurement (Phase 0.6), not a consequence of the mechanism.

## Files

**`:agent`** — `OnDeviceStreamingInference` (new seam); `LocalModelProvider` (`PartialToken.decoded`);
`OnDeviceSlmProvider.streamGenerate` (implemented, fail-closed unbound); `FakeSlmProvider`
(streaming shape); `CommandTurnProcessor` (streaming leg + cancellation bridge);
`StreamingGenerateTest` (4, new); `CommandTurnProcessorTest` (+1 interrupt-bridge test).

**`:app`** — `LlamaServerStreamingInference` (new binding); `AuroCopilotGraph` (`streamingOverride`
+ the construction-time guard).

**`:voice`** — `VoiceSession.cancelActivePlayback` (sink-cut-first barge-in);
`VoiceSessionBargeInCutTest` (new).

## Validation

- `./gradlew test` — **966, 0 failures, 0 errors**, delta **+8** over ADR-041's 958
  (`:agent` +4 `StreamingGenerateTest`, +1 interrupt-bridge in `CommandTurnProcessorTest`;
  `:voice` +3 `VoiceSessionBargeInCutTest`).
- THE §28 demo — 16/16, unchanged and filesystem-free (the default rung binds no streaming).
- `tools/verify-setup.sh` — PASS.
