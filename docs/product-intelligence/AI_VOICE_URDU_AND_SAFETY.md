# AI, voice, Urdu and safety

*Reviewed 2026-10-28 by static inspection. "Deterministic" means guaranteed by code; "model-dependent"
means it depends on what the SLM writes, and holds only because a deterministic gate checks it.*

## 1. The model

| Item | Fact | Source |
|---|---|---|
| Bound model | gemma-2-2b-it, Q4_K_M GGUF (~1.6 GB) | ADR-030 |
| Measured, not selected | qwen2.5-1.5b, LFM2.5-1.2B, LFM2.5-350M | ADR-043/074/077 |
| Runtime | llama.cpp: llama-server (b11539 in CI) over loopback HTTP, or in-process JNI | ADR-074 |
| In-process engine | Opt-in build; **not device-proven**, and the native free-text path is not compiled in CI | ADR-104 Not claimed |
| Intent output | Grammar-constrained JSON envelope (an `Intent`), parsed and validated | spec §12, ADR-033 |
| Chat output | Free text through `TextGenerationPort`, temperature 0, ≤ 160 tokens | ACR-C1 in ADR-104 |
| Default build | `SlmBinding.FAKE`: the scripted demo model, no chat generator | `aaos-shell/build.gradle.kts` |
| Memory needs | The ~1.6 GB model plus KV cache (4096 ctx) | Inferred; not measured on a head unit |

## 2. Grounding guarantees

**Deterministic (code):**
- The model sees only retrieved passages that cover the question (≥ 0.5 of its content terms).
- Every shown model answer passed the validator. The validator checks:
  - citations present and in range;
  - no action claim (closed EN, Roman-Urdu and Urdu past-tense tables);
  - no link and no prompt echo;
  - script matches the register;
  - per-sentence word support;
  - phrase support for Urdu;
  - numbers present in the cited passage;
  - each negation licensed by a negated source sentence;
  - on-topic.
- Any failure shows the extractive quote, which is verbatim manual text, or "no local information".
- Live-state questions ("my speed now") are never answered from documents
  (`RagKnowledgeTurnLeg.isLiveStateQuestion`).
- Suspected prompt-injection evidence is dropped inside the context graph.
- The UI marks model-written answers "Written on-device from: …", and `UiReply.generated` requires
  sources.

**Model-dependent (not guaranteed):**
- *Faithful-looking misreadings.* True source words answering a neighbouring question pass. Measured
  cases:
  - EN `en-change-confirmed` ("AuroCopilot cannot confirm a change");
  - UR `ur-hard-brake`, which quoted the driving-score braking formula.
- *The topic check is lexical.* A correct synonym answer can be rejected ("آف لائن" vs "انٹرنیٹ کے
  بغیر"); the result is a correct extractive fallback, not a wrong answer.
- *Citation precision.* Citations point at passages that contain the words. That does not prove the
  passage answers the question.

**Never:** the chat leg holds no tool, command or policy reference. A chat answer cannot act.

## 3. Urdu

- **Source:**
  - `knowledge/okf/` is the English bundle.
  - `knowledge/okf/ur/` holds all 13 concepts, agent-translated with figures verbatim.
  - `index.md` is not translated.
- **Bundle:** 123 sections, 60 of them Urdu.
- **Review status:** neither the Urdu bundle nor the UI strings have had a **human** native-speaker
  review. The 2026-10-01 "native review" was performed by the coding agent, and its own sheet says so.
- **Routing.** `UrduQueryBridge.sectionLanguage(original question)` decides which sections are searched:
  - Urdu script only → Urdu sections.
  - Latin only (English or Roman Urdu) → English sections.
  - Urdu script with English *words* → both (fixed in this pass; before, only Urdu was searched, so
    "idle time کا حساب…" abstained).
  - Codes and numbers are not words.
- **Reply register:** the asked register by default.
  - A mixed or Roman question answered from an Urdu section is answered in Urdu script, in both the
    model and extractive paths (`replyRegisterFor`, added in this pass). Before, an Urdu-script quote
    was wrapped in Roman-Urdu framing.
  - Small talk replies in its own register (`SmallTalk.registerOf`).
- **Glossary:** `UrduQueryBridge` is a closed car glossary (Urdu script and Roman Urdu to English
  terms) plus Urdu function words. Time adverbs are function words: "کل" is both "tomorrow" and
  "total", which once grounded a weather question.
- **Normalisation:** ي/ى→ی, ك→ک, ه→ہ, diacritics stripped, Urdu and Arabic-Indic digits to ASCII.
- **Known language gaps:**
  - The Roman-Urdu "idle time kaise calculate hota hai" misses (it abstains); this is a knowledge-eval
    miss since v2.
  - Urdu-script command replies mix English capability names ("ہو گیا — hvac temperature control set
    to 22.0").
  - The badge shows "true"/"false" inside Urdu chrome.

## 4. Voice pipeline

**Microphone:**
- `AndroidAudioCapture` uses `VOICE_RECOGNITION` at 16 kHz in 100 ms chunks, capped at 30 s.
- It is held only while `pushToTalkPressHeld`.
- It is released in `finally` and on every path.

**Endpointing:**
- `SpeechEndpointer` ends the capture on either:
  - 900 ms of silence after at least 200 ms of speech;
  - 7 s with no speech (only on a silent chunk).
- Noise floor: the first 300 ms are calibration, the speech gate is max(0.01, 2× floor), and the floor
  adapts only on silence.
- Measured on the synthetic corpus: every capture ends after the speech at clean, 20 dB and 10 dB SNR
  (`RealAudioEndpointingTest`).

**VAD:** the first segment of the capture is used. A real mic bridges pauses of up to 800 ms; fixtures
split at the first silent chunk.

**Recognition:**
- PLATFORM_ON_DEVICE (default) is told ur-PK or en-US. It needs API 33+ for PCM input and an on-device
  recognizer on the image; otherwise the result is a stated failure.
- LOCAL_SERVER (whisper.cpp) is told "ur" or "en". Non-speech tags like `[BLANK_AUDIO]` are stripped
  (added in this pass).
- IN_PROCESS_WHISPER (ADR-140, opt-in) runs whisper.cpp inside the app for Android 10 to 12 and units with no recognizer. It is
  told the selected driver's language first, and strips the same tags.
- **None of them reports a calibrated confidence:** a real transcript carries none. Only the test fixture
  (`FakeStreamingAsrProvider.DEFAULT_CONFIDENCE`) carries 1.0.

**Language ID:** `LanguageIdentifier` tags transcripts EN, ROMAN_UR, UR_SCRIPT or MIXED, by script plus
Roman-Urdu markers.

**Turn:** the same spine as text.

**TTS:**
- Platform TTS through the `Speaker` seam.
- If synthesis fails, the reply is shown as text.
- Audio focus is acquired per reply and restored in `finally`.

**Hands-free loop:**
- Each step waits for the reply to finish (`awaitReplySpoken`) before listening again.
- It stops on Stop, silence, a failure, a goodbye, 12 turns, or `onStop`. Each reason is stated.
- The microphone never opens without a tap; there is no wake word.

**Barge-in:** speaking over a reply cancels it (the sink is cut first). The Stop button does **not**
cut a reply in progress; the conversation ends after it.

## 5. Command safety boundaries

| Requirement | Status |
|---|---|
| Closed allowlist; no safety-critical tool can exist | Deterministic: the frozen 8-tool catalog (spec §3.1), ADR-008 |
| Informational questions cannot become commands | Deterministic for small talk and explanation questions (answered before the model; no tool reachable). Other questions reach the SLM, which **can** pick a read-only state tool (measured: Urdu yes/no questions) but cannot write without a write-tool intent, validation and range checks |
| Unrecognised speech does not act | Deterministic: an unparsed or invalid intent gives "not understood" |
| Yes/no accepted only with a pending confirmation | Deterministic: the session holds the token; a spoken answer routes to `processConfirmation` only when `lastPendingConfirmation != null`; consume-once registry; closed yes/no tables; anything else re-drives the chain |
| Stale or expired confirmations | Deterministic per the ADR-027 registry (expiry, consume-once) |
| LLM output cannot bypass checks | Deterministic: an Intent passes through validator, policy, executor and verification |
| "Done" only after verification | Deterministic: TurnResponder wording keys off the VerificationRecord |
| Simulation is never presented as real | Deterministic: SIMULATED DATA on every frame; replies say simulated |
| **ASR-confidence gate for spoken commands and confirmations** | **Ineffective on real recognizers.** Confidence is always 1.0, so the 0.5 gate never fires. A misheard number ("20" for "22") executes within range without confirmation; the reply states the value read back, so the driver hears it. A misheard *answer* must still be exactly a closed-table yes/no word to confirm. See roadmap item S1 |
| Driving-state lock | Deterministic: text input is hidden while driving or in an unknown state |

## 6. Failure chains worth knowing

1. **Misheard value.** Speech "22" is transcribed as "20", with confidence 1.0, so the gate passes. The
   model emits a set-20 intent, which is in range and needs no confirmation for COMFORT. It executes,
   reads back 20, and the reply says "Done — … 20".
   - The place to stop it is at confirmation policy or recognizer confidence (roadmap S1).
   - The CI audio gate's A1 "wrong action" check exists precisely to measure this chain on real
     recognition.
2. **Urdu question misread as a state read.** "کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے؟" is read by the SLM
   as get_vehicle_state. The reply is a state dump; it is read-only, so nothing changes.
   - Explanation questions are pre-routed now; yes/no questions are not. The fix is open (roadmap V2).
3. **Recognizer unavailable on the image.** The result is a stated "speech recognition failed", the
   loop stops with FAILURE, and typing still works. It never falls back to a fixture.
