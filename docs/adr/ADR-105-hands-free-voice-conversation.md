# ADR-105 — Hands-free voice conversation: voice is the default mode, text stays on

**Status:** accepted 2026-10-27. The user asked: "integrate chatbot voice functionality so driver
can sit in car and talk to the chatbot… default should be voice mode with text mode also on".
**ACR-V2 below is accepted under the user's standing approval of ACRs (2026-10-26)** and is the
default-ASR call that ADR-088 left to the user.
**Kind:** ACR + ADR.

## ACR-V2 — the platform on-device recognizer becomes the default speech engine

- **Change.** `aaos.asrBinding` defaults to `PLATFORM_ON_DEVICE` instead of `FAKE`.
  `-Paaos.asrBinding=FAKE` keeps the fixture transport.
- **Reason.** Voice is now the default way to use the Copilot. A default build that cannot hear
  the driver would make that default a fiction.
- **Problem with the frozen text.** Roadmap §30.7 and ADR-058 keep fixtures as defaults until a
  candidate passes its gates. ADR-088 wrote: "Changing the default is the user's call." The user
  made that call: voice by default, on the platform recognizer they chose on 2026-10-17.
- **Impact.** One Gradle default, and `ShellTransportConfigTest` now pins it. Device tests build
  their own graphs (fixture ASR), so they are unaffected. No module edge, dependency or permission
  moves (`RECORD_AUDIO` and the recognizer `<queries>` entry already exist, ADR-086).
- **Risk.** The recognizer is unmeasured against the WER / latency gates. An image with no
  on-device recognizer fails closed with the stated "speech recognition failed" line, never a
  fabricated transcript.
- **Migration.** None.

## Decisions

- **D1 — Conversation mode.** `ConversationMode { VOICE, TEXT }` lives in `:ui`, defaults to
  VOICE, and is persisted per device (closed parse; an unknown value reads as the default).
  - In VOICE mode, one tap of the Mic starts a hands-free conversation.
  - In TEXT mode, the Mic takes one request per tap, as before.
  - Typing works in both modes. The switch lives on the System screen: the full input row has
    13 dp to spare at its narrowest FULL width (ADR-101/103), so a fourth control there would have
    reflowed the measured floors.
- **D2 — The loop.** `startHandsFreeConversation` in the shell:
  - Each step is the same push-to-talk turn as a single press: capture, recognition, the one turn
    chain, verification and the spoken reply.
  - `HandsFreeConversation.afterTurn` (pure, in `:ui`) decides whether to listen again or stop.
    Stop reasons are the driver's Stop, silence, a capture or recognition failure, a goodbye (the
    closed small-talk table, all three registers), or 12 turns.
  - The loop waits for the reply to finish playing (`PushToTalkController.awaitReplySpoken`)
    before it reopens the microphone, so the car never transcribes its own voice.
  - Each stop is stated on the surface; a failure keeps its own line.
  - It runs in the retained session scope, and leaving the foreground stops it.
  - The microphone never opens without a tap.
- **D3 — Live end-of-speech.** `SpeechEndpointer` (`:voice`, pure) ends a microphone capture on
  either condition:
  - 900 ms of silence after at least 200 ms of speech;
  - 7 s without speech (checked only on a silent chunk, so speech starting at the edge is kept).

  Before this, a press recorded its full 30 s bound, so every spoken turn took 30 s. The bound
  still applies on top. Only a real microphone gets the endpointer: `AndroidAudioCapture` takes it
  as an optional factory, and fixture paths are unchanged.
- **D4 — Pauses inside an utterance.** The session uses the detector's first speech segment, and
  the energy detector split at the first silent 100 ms chunk. With a real microphone, "set the …
  temperature to 22" therefore reached the recognizer as "set the". `EnergyVoiceActivityDetector`
  now has `maxPauseChunks`:
  - it is 0 by default, so every fixture rung behaves exactly as before;
  - a real microphone gets 8 chunks, the endpointer's trailing silence minus one, so any pause the
    endpointer waited through stays inside the utterance.

  Both components share one speech test (`EnergyVoiceActivityDetector.isSpeech`).
- **D5 — Spoken confirmation.** With a §13.2 confirmation pending, the next spoken utterance is
  its answer. `VoiceSession` calls `VoiceTurnProcessor.processConfirmation`, the ADR-027 D3 spoken
  path, which until now was reachable only from the Yes/No buttons.
  - The ASR-confidence gate runs first, so a misheard "yes" never confirms.
  - Closed-set classification decides yes or no; anything else re-drives the full chain.
  - The token never leaves the session.

  A hands-free conversation can therefore answer "should I set it to 24?" by voice.
- **D6 — Surface.**
  - While a conversation runs, the Mic shows a Stop glyph and the word "Stop", and stays enabled
    during the in-flight turn.
  - The existing single status line shows "Listening… speak now", "Thinking…" or "Speaking…".
    The capture's end is reported through a new `captureEnded` hook on the graph.
  - Typing pauses until the conversation ends.
  - The Mic's spoken name says what a press does: "Start a voice conversation", "Stop the voice
    conversation", or "Start voice input" in Text mode.
  - All new lines exist in English and Urdu.

## Validation

- JVM test totals: `:voice` 51, `:ui` 30, `:app` 253, `:agent` 264, `:aaos-shell` 147,
  `:ui-analytics` 145, `:testing` 35, all green. Lint shows zero errors.
- New tests:
  - `SpeechEndpointerTest`: end of speech; a short pause is not an end; the no-speech window; a
    click is not speech; speech at the window's edge is kept; the default detector is unchanged;
    bridged and unbridged pauses.
  - `HandsFreeVoiceTest`:
    - an endpointed capture ends at speech end, not at the bound, and reports that once;
    - the no-speech window;
    - without an endpointer, the bound-only behaviour remains;
    - a spoken yes confirms through the authority and the vehicle reads 24;
    - a spoken no changes nothing;
    - the controller's wait.
  - `HandsFreeConversationTest`: every branch, the goodbye registers, the turn bound, and the
    closed mode parse.
  - `HandsFreeLabelTest`.
  - `ShellTransportConfigTest`, which pins the new default.
- Device: `PushToTalkDeviceTest` starts a hands-free conversation on the emulator's silent
  microphone. It must end by itself with the stated "did not hear anything" line. The four device
  suites that find the Mic by its spoken name use the VOICE-mode name.

## Not claimed

- No run with real speech on a device. The emulator microphone is silent, and the AAOS image may
  have no on-device recognizer; that is a stated failure.
- The endpointer and detector thresholds are energy gates, untuned in a real cabin (Part 14 OPEN).
  Road noise above the gate keeps a capture open until the 30 s bound.
- Stop during a spoken reply ends the conversation after the reply finishes. Cutting the reply
  short is barge-in, which is not wired to Stop.
- Replies to typed turns are shown, not spoken.
- No wake word: the §23 wake gate stays off, and a tap starts every conversation.
- The new Urdu lines are agent-reviewed, not native-reviewed.

**Amended by ADR-150 (ACR-W1, accepted by the owner 2026-11-22):** in the opt-in `-Paaos.wakeWord=SHERPA_KWS` build, with its switch turned on, the app listens for "Hey Copilot" while it is in front and idle (offline, nothing stored). "The microphone never opens without a tap" and "no wake word" still hold for every other build and whenever the switch is off.
