# ADR-114 — Stop cuts a reply that is playing (V6); the welcome card teaches questions, in Urdu too (U2)

**Status:** accepted 2026-10-28 (Phase 1, step 4; review-pack findings V6 and U2).
**Kind:** ADR. No frozen boundary moves:
- the §22 barge-in machine is reused, with no new state or transition (SPEAKING → INTERRUPTING → IDLE
  was already legal);
- `BargeInType` is unchanged;
- the `PushToTalkController` port gains one defaulted method.

## V6 — Stop during SPEAKING

**Problem.** In a hands-free conversation (ADR-105) the Mic button is Stop. Pressed while the car was
speaking, it only set a flag that the loop read after the reply finished, so the driver heard the
whole answer after pressing Stop.

**Decision.**
- `VoiceSession.stopSpeaking()` cuts the reply through the existing barge-in cut, from SPEAKING only:
  - SPEAKING → INTERRUPTING, then USER_INTERRUPT;
  - `cancelActivePlayback` — the sink cut first, then the scoped TTS cancel + join;
  - TTS_CANCELLED, then → IDLE.
  - Unlike a spoken barge-in, it opens no new turn: a button press is not an utterance.
  - It returns the interrupted `SpeechEnd`, or null when nothing is speaking (a no-op).
- `PushToTalkController.stopReply()` defaults to a no-op; the session-backed controller calls
  `stopSpeaking`.
- `AuroCopilotActivity.stopHandsFreeConversation()` calls it off the main thread. The hands-free
  loop's `awaitReplySpoken` then returns at once and the loop ends with DRIVER_STOPPED, as before.

**Test.** `VoiceSessionBargeInCutTest` "Stop during SPEAKING cuts the reply through the barge-in cut
and opens no turn":
- with the sink parked mid-write, Stop gives events [USER_INTERRUPT, TTS_CANCELLED], the sink "cut"
  and an interrupted end;
- the state is IDLE and the conversation's turn count is unchanged;
- a second Stop is null.

## U2 — the welcome card

**Problem.** The first-run card listed only controls ("Climate — read the setting, set temperature…").
The grounded chat (ADR-104/106) answers questions from the manual, but nothing on the card said so.
The English card's chips were all English, although Urdu is first-class.

**Decision.**
- A fourth line, `shell_first_run_ask`: "Ask about the car — how idle time is calculated, what a
  warning light means, what your trip used". The Urdu line is "گاڑی کے بارے میں پوچھیں — …".
- A fifth chip, `shell_suggest_5`, is the Urdu question "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟" on both
  cards.

**Tests.**
- `ExplanationRoutingTest` "the welcome card's Urdu question chip is answered from the bundle in
  Urdu": the chip's text sent through the shell's typed path (no language given) is grounded, gets an
  Urdu-script reply, and executes nothing.
- Pinned test changed: `AgentGraphExplorerTest` "four suggestions…" becomes "five suggestions, each
  its own resource and tag" (5 distinct resources and 5 distinct tags). The count changed because a
  chip was added on purpose.

## Results

- JVM: `:voice` 54, `:ui` 30, `:app` 277, `:aaos-shell` 152, 0 failures.
- `lintDebug` and `compileDebugAndroidTestKotlin` pass.

## Evidence level

JVM only.
- **V6:** the platform sink cut on a real AudioTrack is the ADR-042 path, already device-proven for
  spoken barge-in. Stop's route to it is JVM-proven only.
- **U2:** `:aaos-shell` has no host render. The extra line and chip grow the card. The card renders
  inside the scrolling conversation slot, not the fixed input row (ADR-050), but the layout floors
  are unverified until the next device run (`LayoutRegressionDeviceTest`, `ScreenTourDeviceTest`).

## Guardian audit (2026-10-28): CLEAR TO PROCEED. One fix applied

- **Fixed.** `stopSpeaking` could race the reply's natural end (SPEAKING → IDLE on the playback
  coroutine), after which `transitionTo(INTERRUPTING)` threw, and `stopReply` had no exception
  boundary. The transition is now guarded: the race is a stated no-op. `stopReply` never throws
  across the seam. Test: "Stop after the reply ended naturally is a no-op".
- **Recorded.** A Stop press emits the barge-in event types (USER_INTERRUPT / TTS_CANCELLED) and
  ends in IDLE, not NEW_ASR_SESSION. Consumers of barge-in events cannot tell a button press from a
  spoken interruption.
