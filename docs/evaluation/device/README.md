# Rung 27 — device-proof suite results (2026-09-19)

**Target:** `Automotive_1408p_landscape_with_Google_Play(AVD) - 15` — API 35 automotive image,
x86_64 (`ranchu`), Android 15, "Car on x86_64 emulator".
**Host:** Windows, 7.4 GB RAM (~0.8 GB free during the run — the low-RAM constraint ADR-036 D2
anticipated, and the suite still completed).
**Command:** `./gradlew :aaos-shell:connectedDebugAndroidTest` — BUILD SUCCESSFUL in 2m 23s,
exit 0.

## Instrumented results: 28 tests, 0 failures, 0 errors, 0 skipped

Source: `TEST-Automotive_1408p_landscape_with_Google_Play(AVD) - 15.xml` (AGP connected-report;
per ADR-036 D3 these are reported separately from, and never folded into, the JVM gate).

| Class | Tests | Result |
|---|---|---|
| ConfirmationPressDeviceTest | 2 | accept re-drives to VERIFIED (MATCHED) + badge `VERIFIED —` on the rendered surface; deny acknowledges and executes nothing |
| DemoTranscriptDeviceTest | 1 | §28 demo **16/16** on-device with Keystore-custodied durable memory (transcript below) |
| FakeVhalDeviceTest | 6 | injected values round-trip; read-only bypass only where the panel has it; no-value fails closed; unexposed property NOT_SUPPORTED; scripted fault fails closed; catalog-configured |
| KeystoreCustodyDeviceTest | 4 | full round-trip through the Keystore-wrapped key; tampered wrapped blob fails closed with working recovery; tampered payload fails closed; erase removes blob with payloads |
| MockRungDeviceTest | 4 | frozen chain round-trip; L1 mapping; revoked scope adds NOTHING to the durable directory (before/after file-set comparison, ADR-046 D6); granted scope persists across a rebuilt graph |
| PlatformAudioDeviceTest | 4 | real capture lifecycle (4 chunks / 6400 samples); fixture PCM through the real speaker; barge-in cut stops mid-flight and speaker stays usable; platform TTS produced 39 chunks / 61524 samples @ 24000 Hz |
| PushToTalkDeviceTest | 2 | bound press → `MIC — no speech detected`; unbound press → `MIC — no microphone bound (capture unavailable)` (the full rendered constant, ADR-046 D6) |
| RealSlmAttemptDeviceTest | 1 | **SKIPPED (stated)** — `realSlmAttempt=1 not set — deterministic suite stays hermetic` (ADR-046 D4); the RAM-gated real-SLM attempt remains a separate opt-in run |
| ShellOnDeviceProofTest | 4 | persistence control renders all-revoked; language indicator no-turn wording; badge no-command state; a typed turn reaches the conversation surface |

## DEVICE_PROOF evidence lines (logcat)

```
DEVICE_PROOF|CAPTURE|chunks=4 totalSamples=6400
DEVICE_PROOF|TTS|chunks=39 samples=61514 rate=24000
DEVICE_PROOF|CONFIRM_PRESS|accept|badge=VERIFIED —
DEVICE_PROOF|CONFIRM_PRESS|deny|badge=no command yet
DEVICE_PROOF|PUSH_TO_TALK|bound|label=MIC — no speech detected
DEVICE_PROOF|PUSH_TO_TALK|unbound|label=MIC — no microphone bound (capture unavailable)
SLM_ATTEMPT|SKIPPED|reason=realSlmAttempt=1 not set — deterministic suite stays hermetic
```

## The §28 emulator transcript — 16/16 (file: rung27-aaos-28-device-transcript.txt)

    DEMO_TURN|1|English command|PASS|PASS: verified (MATCHED) — Done — hvac temperature control set to 24.0
    DEMO_TURN|2|Roman Urdu command|PASS|PASS: verified (MATCHED) — Ho gaya — hvac temperature control set to 22.0
    DEMO_TURN|3|Urdu command|PASS|PASS: verified (MATCHED) — ہو گیا — hvac temperature control set to 22.0
    DEMO_TURN|4|Mixed command|PASS|PASS: verified (MATCHED) — Ho gaya — hvac temperature control set to 22.0
    DEMO_TURN|5|Relative/contextual command|PASS|PASS: both verified; follow-up observed NumberValue(v=24.0)
    DEMO_TURN|6|Capability/property query|PASS|PASS: read hvac temperature NumberValue(v=22.0) — Currently — hvac temperature control 22.0, hvac power control false, hvac fan control 0.0
    DEMO_TURN|7|Unsupported feature|PASS|PASS: That isn't something I can do yet.
    DEMO_TURN|8|Permission denial|PASS|PASS: DENY (DENY); audited=true
    DEMO_TURN|9|Verification failure|PASS|PASS: MISMATCH; no success claim; audited=true
    DEMO_TURN|10|TTS interruption|PASS|PASS: voice-executed verified SET (landed 22.0); barge-in events=[USER_INTERRUPT, TTS_CANCELLED]; next=Ho gaya — hvac temperature control set to 22.0
    DEMO_TURN|11|Ambiguous request|PASS|PASS: Could you please tell me more clearly what you'd like me to do?
    DEMO_TURN|12|Multi-turn interaction|PASS|PASS: languages=[EN, ROMAN_UR, ROMAN_UR]
    DEMO_TURN|13|RAG knowledge query|PASS|PASS: terminal=SUCCESS knowledge=true
    DEMO_TURN|14|Preference query|PASS|PASS: terminal=SUCCESS preference=true
    DEMO_TURN|15|Offline operation|PASS|PASS: verified offline (MATCHED); no network dependency in the chain
    DEMO_TURN|16|LangGraph multi-source context flow|PASS|PASS: terminal=SUCCESS vehicle=true knowledge=true
    DEMO_SUMMARY|passed=16|failed=0

## Honest verdict on the deferrals rung 27 exists to discharge

| Deferral | Source | Status |
|---|---|---|
| Accept/deny PRESS | ADR-038 D4 | **DISCHARGED** — both presses measured on the rendered surface |
| Audio half (capture/playback/TTS) | ADR-041 D4 | **DISCHARGED** — all four PlatformAudio proofs green |
| Barge-in cut on the real speaker | ADR-041 D4 / ADR-042 | **DISCHARGED** — cut measured mid-flight, speaker usable after |
| Keystore custody on device | ADR-040 D6 | **DISCHARGED** — custody round-trip + tamper + erase proven |
| §28 transcript with everything bound | ADR-036 rung 27 | **DISCHARGED** — 16/16 on-device, Keystore-custodied durable memory |
| RAM-gated real-SLM device attempt | ADR-036 rung 27 | **STILL OPEN** — not run with `realSlmAttempt=1`; its default-run row is the stated skip, not evidence |
| RECORD_AUDIO runtime request flow | ADR-046 D5 | **STILL OPEN** — harness grants it; the shell's driver-facing flow is unimplemented |

**Rung 27 verdict: NOT YET CLOSED.** Every deferred device proof except the real-SLM attempt is
now discharged with committed evidence, but the rung's own row requires the RAM-gated
real-SLM device attempt recorded **whether it runs or fails**. Until that opt-in run happens
(llama-server reachable from the emulator at `10.0.2.2:8083`), the rung remains open — stated
here rather than papered over.
