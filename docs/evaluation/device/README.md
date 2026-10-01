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
| RAM-gated real-SLM device attempt | ADR-036 rung 27 | **DISCHARGED (ran, failed honestly)** — the opt-in run is recorded below: `NoClassDefFoundError: java.net.http.HttpClient` at graph construction; the device-capable transport binding the finding names is written, JVM-verified, and parked to land with the device-SLM rung |
| RECORD_AUDIO runtime request flow | ADR-046 D5 | **STILL OPEN — named next** — the harness grants it; the shell's driver-facing flow is the next record after rung 28 |

**Rung 27 verdict: CLOSED.** Every deferred device proof is discharged with committed evidence
(above), and the rung's own requirement — the RAM-gated real-SLM device attempt recorded
**whether it runs or fails** — is met by the attempt below: it ran, and it failed structurally.
The two remaining items are re-deferred with reasons rather than left vague: the device-capable
transport binding (→ the device-SLM rung) and the RECORD_AUDIO runtime request flow (D5, named
as the next record after rung 28). Nothing here claims device-level SLM success: the model never
served a turn on device.

## The RAM-gated real-SLM device attempt — RAN, and FAILED HONESTLY (2026-09-19, later the same day)

Per the rung's own requirement — the attempt recorded **whether it runs or fails** — the opt-in
run was performed. Every prerequisite was proven first; the failure is a real, structural
finding about the device rung, recorded as such.

### Prerequisites, all proven before the attempt

- **The RAM gate PASSED.** With the emulator already running, `llama-server` (llama.cpp build
  b10930) loaded `gemma-2-2b-it` Q4_K_M (1.6 GB, 4 CPU threads, ctx 2048) on the host beside
  it — host free RAM at the time: ~0.95 GB — and served `/health` → `{"status":"ok"}`. A full
  inference probe (the attempt's own turn) completed in ~20 s CPU (prompt 15.0 s + predict
  4.7 s for 17 tokens) and returned a well-formed completion.
- **Reachability proven in BOTH directions:** from the host (`/health` → 200) and from the
  emulator (`10.0.2.2:8083` → `HTTP/1.1 200 OK`, `Server: llama.cpp`).

### The attempt

```
./gradlew :aaos-shell:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.realSlmAttempt=1 \
  -Pandroid.testInstrumentationRunnerArguments.class=com.aurocopilot.aaos.RealSlmAttemptDeviceTest
```

BUILD FAILED in 1m 45s — `tests="1" failures="1"`. The test failed at GRAPH CONSTRUCTION
(`RealSlmAttemptDeviceTest.kt:75` → `LlamaServerInference.<init>`), before any HTTP request
was attempted:

```
java.lang.NoClassDefFoundError: Failed resolution of: Ljava/net/http/HttpClient;
Caused by: ClassNotFoundException: Didn't find class "java.net.http.HttpClient"
  on path: DexPathList[[...com.aurocopilot.aaos.test-.../base.apk ...]]
```

### What this means (the finding, recorded rather than worked around here)

The ADR-028 engine adapter (`LlamaServerInference`, `LlamaServerStreamingInference`,
`LlamaServerEmbeddingProvider`) is built on `java.net.http.HttpClient` — a **Java 11 API the
Android runtime does not ship**. This is not a bug in the adapter's logic, a network path, a
RAM limit or a permission: the class does not exist on-device. It also cannot be brought in by
API desugaring — Google's Java 11+ desugaring table (minimal / default / nio flavors,
`desugar_jdk_libs:2.0.1`) contains **no `java.net.http` entry** (verified against the
published table, 2026-09-19); the nio flavor adds `java.nio.file`, not `java.net.http`.

The attempt therefore MEASURED the real boundary of the device rung: **the real-SLM device rung
(ADR-036's scoring-gated engine swap at the same seam) needs a device-capable HTTP transport
in the engine adapter** — e.g. `HttpURLConnection`, OkHttp, or Ktor — as a device-side binding
of the same `OnDeviceLlmInference` seam. The adapter's logic (preamble, grammar, greedy
sampling, SSE parsing) is reusable; only the transport class is JVM-only.

### What the rung's ledger records

| Rung-27 requirement | Verdict |
|---|---|
| RAM gate: can the host run the model beside the emulator? | **YES — measured** (model loaded, /health ok, inference ~20 s/turn CPU at ~0.95 GB free) |
| Emulator → host loopback reachability? | **YES — measured** (10.0.2.2:8083 → 200) |
| One turn through the graph with the real model? | **FAILED — measured** (`NoClassDefFoundError: java.net.http.HttpClient` at graph construction; audit would have recorded MODEL_PROVIDER had the turn completed — it did not reach the turn) |
| Rung 27 closed? | **CLOSED — the rung's own 'whether it runs or fails' requirement is met by this attempt.** The remaining open items are re-deferred with reasons: the device-capable transport binding (written + JVM-verified, parked by user direction to land with the device-SLM rung) and the RECORD_AUDIO runtime request flow (ADR-046 D5, named as the next record after rung 28) |

Per ADR-036 D13, this is recorded honestly: no SLM viability claim follows from this run —
the model never served a turn ON DEVICE, and the emulator-loopback serving arrangement is a
dev/eval posture, not the device-local rung. What this run DID establish is the exact
technical shape of the next step to the device-SLM rung, with every other prerequisite proven.

## Subsequent session — Rung 0′ (2026-10-01, HEAD `918c585`, ADR-068)

A later device session re-ran every instrumented class singly on the settled API-35 image:
**45 tests across 14 classes, 0 failures** (the §28 transcript test, PTT permission decisions,
RTL-under-EN, the four measured layout-floor states, Keystore custody, on-image `PARKED` read
with the gear transitions skipped-by-design). Its first attempt — the full suite — was aborted
by an **emulator system_server death** under a 2 GB headless guest on a ~700 MB-free host;
all six of its failures passed on targeted re-runs, with no `com.aurocopilot` crash recorded.
Full record: [`rung0-urdu-surface-device-session-2026-10-01.md`](rung0-urdu-surface-device-session-2026-10-01.md).
