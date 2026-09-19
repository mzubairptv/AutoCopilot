# ADR-045: User-directed extension — the push-to-talk control reaches the shell through a `:ui` seam, and ADR-041 D1's anticipated ACR turns out to be avoidable

- **Status:** Accepted (2026-09-19). **Not a ladder rung** (see ADR-044's status note): landed
  between planned rungs 26 and 27 on the user's explicit request for a push-to-talk mic control
  in the shell. Nothing renumbered; ADR-036's planned rungs 27–28 untouched.
- **Introduced by:** ADR-041 D4's recorded gap — *"`pushToTalk` still has **no caller outside
  tests** (the shell has no voice UI and cannot name `:voice` types)"* — and the user's request
  to close it.
- **Does NOT need an ACR — and this record REVISES ADR-041 D1's assumption.** ADR-041 D1
  reasoned that a shell mic control requires `:voice` in `:aaos-shell`'s dependency set —
  *"a change D12 says to bring as an ACR"*. That held only if the shell had to name `VoiceSession`.
  It does not: the controller interface is declared in **`:ui`** (whose `api` set is `:agent` —
  `TurnResponse` was already exposed there, so a voice turn's reply can flow through the seam
  in the type the conversation surface already renders), implemented in **`:app`** where the
  `VoiceSession` lives, and passed to the shell as plain wiring. **Every module dependency set
  is unchanged** — `:ui` gained a file, not a dependency; `:aaos-shell` gained a callback, not
  a classpath entry. This is the ADR-040 D3 pattern (two same-shaped interfaces, `:app` holds
  the join) applied at the UI boundary. Should a future rung need richer voice types in the
  shell (waveforms, live partial transcripts), THIS record's route no longer suffices and that
  rung brings the dependency-set ACR — stated now so the boundary is explicit either way.
- **Amends:** ADR-041 D1 (the mic-control route), ADR-041 D4 (the "no caller" gap, now closed),
  ADR-042 D1's "not claimed" (the streaming leg and `decodeProgress` remain unbound — unchanged).

## Decisions

### D1 — The seam is `:ui`'s `PushToTalkController`; the shape is primitive by construction

`fun interface PushToTalkController { fun beginPushToTalk(): UiPushToTalkOutcome }` with
`UiPushToTalkOutcome(reply: TurnResponse?, utteranceText: String?, noSpeech: Boolean,
errorLabel: String?)`. The method is deliberately BLOCKING (like `CommandTurnProcessor.process`):
dispatch is the caller's choice — the shell launches it on `Dispatchers.Default` exactly as it
launches text turns. The `Transcription`/`SpeechOutput` `:voice` types never cross the seam;
the utterance travels as a string and the reply as the `:agent` `TurnResponse` the mapper already
consumes.

### D2 — The turn is the rung-25 path, unchanged; the factory only carries the result

`PushToTalkControllerFactory.controller(session)` calls `VoiceSession.pushToTalk()` — capture
through the rung-25 port, then the IDENTICAL `interaction` chain (state machine, §13.2,
verification, wording). No second pipeline. The tested half is the pure mapping
(`mapOutcome: InteractionResult → UiPushToTalkOutcome`): Speaking → reply+transcript;
BargeIn → the NEW turn's outcome (never the interrupted one); NoSpeech → a NORMAL stated
outcome, not an error; WakeWordDisabled → fail-closed with a stated "unreachable outcome"
label (spec §0 posture — the seam always sends PUSH_TO_TALK, so coercion into a plausible
success is forbidden). Failures are STATED, never thrown across the seam:
`VoiceSessionException` (no capture bound) maps to the fixed `NO_MICROPHONE` vocabulary —
a fixed constant, so an upstream message change can never leak into the driver surface — and
any other failure maps to the exception CLASS name only (Phase 0.5 §22).

### D3 — The shell renders it through its existing surfaces; the limitation is stated

A mic button (76dp touch target, AAOS glanceability) beside the text input; the status label
is a pure function (`pushToTalkStatusLabel`) tested like `verificationBadgeLabel` — an error is
stated, "no speech detected" is stated as a normal outcome, and a voiced reply renders NO
status line (the reply itself is the visible outcome; a stale failure must never outlive the
success that followed it). The voiced turn is appended to the visible conversation exactly as a
typed turn is. **Known limitation, stated rather than hidden:** a §13.2 confirmation raised by
a VOICE turn does not yet surface the shell's accept/deny controls — the pending token the
activity holds belongs to text turns; the reply itself plays, and the confirmation loop's
voice-side wiring is future work (it must feed the same one §13.2 authority, ADR-036 D4).

### D4 — What is NOT proved

No device proof of any kind (the mic press runs against the emulator rung's
`pushToTalkHeld` opt-in — without it the control states "no microphone bound", which is the
fail-closed ADR-041 D2 posture rendering correctly, and the JVM tests pin exactly that
outcome). `decodeProgress`/streaming remain unbound (ADR-042's record unchanged). The
`runBlocking` bridge inside the controller is the same honest pattern as the turn spine's
streaming leg (ADR-042 D4) — blocking seam, caller-chosen thread — with one difference: the
controller CATCHES `InterruptedException` and restores the flag rather than rethrowing,
because a UI press owns its outcome and reports it; a barge-in during a push-to-talk capture
is the session's own §22 machinery, not this bridge's concern.

## Files

**`:ui`** — `PushToTalkController.kt` (new; no new dependency).
**`:app`** — `voice/PushToTalkControllerFactory.kt` (new); `AuroCopilotGraph.pushToTalkController()`;
`PushToTalkControllerFactoryTest` (new, 6).
**`:aaos-shell`** — `AuroCopilotScreen` (mic control + status line + `onPushToTalk`);
`AuroCopilotActivity.beginPushToTalk()`; `PushToTalkStatusLabelTest` (new, 4).

## Validation

- `./gradlew test` — **984, 0 failures, 0 errors** (delta +10 over ADR-044's 974: `:app` +6
  mapping, `:aaos-shell` +4 label — the AGP module's `testDebugUnitTest` results included per
  ADR-037 D8's counting rule).
- THE §28 demo — 16/16, unchanged and filesystem-free.
- `tools/verify-setup.sh` — PASS.
- Boundary guards unchanged and passing; `:ui`'s `api` set, `:aaos-shell`'s dependency set and
  every module edge verified untouched by this diff.
