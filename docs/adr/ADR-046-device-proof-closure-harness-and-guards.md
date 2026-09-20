# ADR-046: Rung 27 — device-proof closure: the harness hardened by its first full run, the deterministic wrong-write guard, and the local-only release shell

- **Status:** Accepted (2026-09-19). **Rung 27 is NOT closed by this record** — the evidence it
  was waiting on landed afterwards; the closing amendment at the end of this header records the
  closure. Rung 27's
  deliverable is the committed §28 emulator transcript with everything bound and the RAM-gated
  real-SLM device attempt recorded whether it runs or fails (ADR-036 D1's rung definition).
  This record captures the rung's harness hardening, its deterministic-core addition, and the
  honest state of the device evidence **at the time of writing** — the transcript did not exist
  yet.
- **Introduced by:** the ladder's own rung 27 (ADR-036 D1) plus the first full run of the
  instrumented suite, which produced findings no JVM run could have (ADR-038 D4's lesson,
  repeated at a larger scale).
- **Does NOT need an ACR.** No frozen boundary, wire shape, module dependency set or module
  edge moves. `:aaos-shell` gains an `androidTestImplementation` (test scope only, no
  production dependency set changes); `:testing` gains one guard test; `:tooling`'s validator
  gains a deterministic pre-tool guard. The validator change touches a frozen-chain CLASS but
  adds no boundary: it makes L5 refuse earlier, never accept more.
- **Source:** this record. The working tree it describes was preserved in commit `1b25b6d`
  ("wip(sprint27) — NOT yet ADR'd, NOT yet verified on device") before this ADR existed; that
  commit message's "NEXT" section is discharged by this record except for the transcript.
- **Amended 2026-09-20 (rung 27 CLOSED):** the rung's own deliverable is now on the record. The
  full instrumented suite ran **28/28** on the API-35 automotive AVD and the §28 transcript
  **16/16** (Keystore-custodied durable memory) was committed to `docs/evaluation/device/`
  (`2d18b25`), discharging every inherited deferral — accept/deny press, platform audio, the
  barge-in cut, Keystore custody, the demo transcript. The RAM-gated real-SLM device attempt was
  then **run and recorded whether it runs or fails**: it failed, structurally —
  `NoClassDefFoundError: java.net.http.HttpClient` at graph construction, a Java 11 API the
  Android runtime does not ship and desugaring cannot provide (`d62e369`; the device README's
  second half records the attempt and its prerequisites). The device-capable transport binding
  that finding names was written and JVM-verified, then **parked in a stash by user direction**
  to land with the device-SLM rung — recorded here rather than left unaccounted in the tree. The
  two remaining open items are re-deferred with reasons: the transport binding (→ the
  device-SLM rung) and the RECORD_AUDIO runtime request flow (D5 — named as the next record
  after rung 28). **No decision in this record is reversed by this amendment**; it records
  evidence, not a change of plan.

## Background — what the first full device run measured

Rung 27 inherited six instrumented proofs (Keystore custody, platform audio, demo transcript,
confirmation press, real-SLM attempt, push-to-talk) from the preserved work, none yet run as a
full suite on the API-35 automotive AVD. The first full run (2026-09-19) measured — i.e. the
device said so, not review:

1. **The conversation list rendered at ZERO height** on the 792dp automotive screen: the fixed
   chrome below it (input row + the stacked memory-persistence card, ~230px alone) consumed
   every pixel `weight(1f)` had to hand out, so the newest turn was never composed. A
   `conversationSize=2` state check passed while nothing was on screen — the exact
   false-confidence shape a device proof exists to catch.
2. **`AbstractMethodError` in the TTS callback**: the `UtteranceProgressListener` stub declared
   all methods concrete, so the binding's subclass compiled without `onStart` and died when the
   platform delivered that callback. The stub was faithful to its own fiction; the device was
   the only thing that could say so.
3. **`NoSuchMethodError` on `Bundle.putString`**: the stub's mutators returned `Bundle`
   (fluent). The real `android.os.BaseBundle` mutators return `void`, so the fluent call site
   compiled against the stub and died on the emulator.
4. **A stalled run with no result artifact**: the first suite run hung ~16 minutes with the app
   alive and the log idle; the invocation had to be killed, leaving no results at all — the
   "no result" state this rung exists to eliminate.
5. **`MIC — no microphone bound` wording drift**: the harness literal carried the ADR-045 D2
   prose instead of the `:app` constant's full value; the device caught what the JVM could not.
6. **Non-void `runBlocking` test methods**: a trailing `Log` expression inferred `Int`; the
   runner refused the class at instantiation.

## Decisions

### D1 — `versionCode` tracks the rung the evidence names (27)

`versionCode = 27`, `versionName = "0.1.0-sprint27"`. Rungs 23–26 changed no shell code, which
is why the number sat at 22; rung 27's evidence is the installed artifact's own behaviour, and
`versionCode` is how the transcript names the rung it was measured on.

### D2 — The conversation surface anchors on the newest turn, and the chrome pays for it

The list's zero-height finding is fixed on the SURFACE, not by weakening the proof:
`MemoryControlSection` compacts (title + Clear share a row; the scope toggles share ONE row —
layout only, the 76dp touch targets stay), and the `LazyColumn` anchors on the NEWEST turn via
`scrollToItem` (deterministic for the proof — no animation left in flight when an assertion
reads the tree; a driver looking for a moment needs the reply that just happened, not the top
of the oldest card). The confirmation-press proof is now the STRONGER pair: the answer turn
must compose AND be displayed (`assertIsDisplayed`), because "held in state" measured as
invisible once already.

### D3 — Per-test wall-clock bounds on the `@Test` methods, not an orchestrator

Every instrumented test declares `timeout = ...`. The `execution = ORCHESTRATOR` alternative
would isolate per-test processes — attractive given finding 4 — but requires the androidx.test
orchestrator dependency rung 27 does not otherwise need. A bound that costs no new dependency
and is visible at the test that needs it is the smaller change. **Limits stated:** a timeout
converts "no result" into "a result"; it never proves a test was hung rather than merely slow,
and it is never a pass.

### D4 — A stated skip is a log line and asserts nothing; an assumption is not a skip here

`RealSlmAttemptDeviceTest`'s opt-in gate and the TTS-engine probe return after a `Log` line
instead of `Assume.assumeTrue(...)`: AGP reports an `AssumptionViolatedException` as a FAILURE,
so a default suite that is permanently red hides real regressions. The skipped rows state WHY
they skipped and assert nothing — a green row means "not requested" / "no usable engine on
this image", never "the model worked". The opt-in run remains the only evidence source, and
the transcript records which of the two happened.

### D5 — The harness grants RECORD_AUDIO explicitly; the runtime request flow is still owed

The audio and push-to-talk proofs drive the REAL bindings, and `RECORD_AUDIO` is a DANGEROUS
permission the shell declares but does not yet request at runtime. `GrantPermissionRule`
(`androidx.test:rules`, TEST-ONLY dependency) grants it in both test classes so a missing
runtime grant cannot masquerade as a broken capture binding. **Named remaining gap:** the
driver-facing request flow is unimplemented — the harness must not be read as closing it.

### D6 — The harness duplicates what RENDERS, and test methods stay void

The corrected `MIC_NO_MICROPHONE` constant carries the full rendered wording (the
`:app` mapping's constant), because the harness must duplicate what renders, not what an ADR
paraphrased. The revoked-scope proof now compares the durable directory's file SET before and
after a turn (ADR-040's custody material is created at BIND time, so "the directory is empty"
stopped being the right question), and the four `runBlocking` methods are explicitly
`runBlocking<Unit>`.

### D7 — Build-time stubs mirror the platform's METHOD SET and abstractness, never its behaviour

The `mediaStubs` corrections (`onStart`/`onDone`/deprecated `onError(String)` abstract; Bundle
mutators void; `KeyProperties` moved to `android.security.keystore` where the platform puts it)
are governed by one rule: a stub that invents a signature is worse than no stub, because it
turns a compile-time question into a runtime crash on the one rung that cannot be re-run
casually. The stubs exist to answer the compiler; the device answers behaviour.

### D8 — The release shell names no model endpoint or engine (the local-only release guard)

Codex's plan step: *"add a production-shell guard for local-only inference wiring — release
shell code must not accidentally depend on localhost or emulator host loopback as the model
runtime."* Implemented in `:testing`'s `SlmEngineBoundaryTest` (the ADR-028 D3 guard's home):
`:aaos-shell` `src/main` may not name `llama`, `localhost`, `127.0.0.1` or `10.0.2.2`. The
dev/eval model runtime (`LlamaServerInference`, ADR-028) and the emulator host loopback
(`RealSlmAttemptDeviceTest`'s opt-in) are dev/eval concerns living in `:app` and `androidTest`;
the shell binds the deterministic fake (ADR-029 D4). A device-local model ENGINE is a later,
scorecard-gated rung — when it lands it arrives through a scored ADR and this guard is
re-argued, never by quietly adding a loopback endpoint. The guard deliberately does NOT ban
the `com.aurocopilot.app.engine` package as a whole: the shell's Keystore-custody binding
(`AndroidKeystoreKeySource`, ADR-040) lives there and is a platform binding, not a model
engine.

### D9 — The deterministic wrong-write guard: unsupported domains and ambiguity refuse BEFORE L5

The live SLM evals (ADR-043's set-3 run) measured the base model routing requests the catalog
cannot serve — "turn on the interior lights", "roll down the windows" — onto a LEGAL catalog
tool (`set_audio_volume`, `set_hvac_temperature`), passing tool-name validation while doing
something the driver did not ask. The frozen catalog has no lighting/windows/doors/sunroof/
wipers/seat-climate entry (spec §3.1, ADR-008), so the substitution is always wrong — but it
was only caught downstream as a SUBSTITUTED_WRITE finding, not refused at the gate.

`IntentValidator` (the last deterministic gate between a model proposal and a `ToolCall`,
Phase 0.2 Part 8) now checks the RAW UTTERANCE against two closed pattern sets before tool
resolution:

- **Unsupported vehicle domain** → REJECTED (`VALIDATION_ERROR`): a known unsupported-domain
  request must not become an executable write just because the model picked a legal tool name.
- **Ambiguous request** → the intent advances to AMBIGUOUS and is refused: underspecified
  phrasing ("make it comfortable", "set it to the usual", "turn it up/down", Roman-Urdu
  "kuch thanda kar do") requires clarification through the conversation loop, not a
  model-guessed parameter.

Properties held, each tested: the guard consults ONLY the raw utterance (model confidence is
still never an input, Part 9); clear supported wording ("turn on the ac" → `set_hvac_power`)
passes untouched; the guard runs BEFORE tool resolution, so even a name-perfect substituted
write is refused on the utterance's domain. **Scope stated:** the pattern sets are a closed
deterministic list, tuned to the measured failure vocabulary — they are a gate on the KNOWN
substitution shapes, not a semantic-understanding claim, and extending them is ordinary
`*:tooling` work with tests, not an architecture change. The full §28 demo still drives the
FAKE rung (scripted envelopes never hit the guard's unsupported patterns except where a
scenario intends a substitution finding).

## Files

**`:tooling`** — `IntentValidator` (semantic-risk guard before tool resolution);
`IntentValidatorTest` (+3).
**`:testing`** — `SlmEngineBoundaryTest` (+1 guard, ADR-046 D8).
**`:app`** — `AndroidPlatformTts` (`onStart` override; statement-form params bag);
`AndroidKeystoreKeySource` (import path); `mediaStubs` — `Bundle` (void mutators),
`UtteranceProgressListener` (abstract set corrected), `android/security/KeyProperties.java`
deleted, `android/security/keystore/KeyProperties.java` added (platform's real location).
**`:aaos-shell`** — `build.gradle.kts` (versionCode 27; per-test timeout note;
`androidx-test-rules` androidTest dep), `AuroCopilotScreen` (compact memory card, newest-turn
anchor), `gradle/libs.versions.toml` (`androidx-test-rules`), and the six instrumented proofs
(timeout bounds, `GrantPermissionRule`, stated-skip form, rendered-wording constants,
before/after revoked assertion, `runBlocking<Unit>`).

## Validation

- `./gradlew test :aaos-shell:compileDebugKotlin` — **992, 0 failures, 0 errors** (991 before
  this ADR's own work: the tree carried codex's step-2 guard verified first at 991, then
  `:testing` +1 for the D8 guard). Counting rule per ADR-037 D8: the AGP module's
  `testDebugUnitTest` results included.
- **DEVICE RUN, 2026-09-19 (post-commit of this record):** the full hardened suite ran green
  on the API-35 automotive AVD — **28 instrumented / 0 failures / 0 errors / 0 skipped**, the
  §28 on-device transcript **16/16**, and every deferral this rung inherited is discharged
  with committed evidence (`docs/evaluation/device/README.md`) — EXCEPT the RAM-gated
  real-SLM device attempt, which was then run per the rung's own "recorded whether it runs or
  fails" rule and **FAILED honestly**: every prerequisite measured green (RAM gate passed —
  the host loaded the 1.6 GB bound model beside the emulator at ~0.95 GB free and served
  ~20 s/turn CPU; emulator → host loopback proven, `10.0.2.2:8083` → 200), and the test then
  failed at graph construction with `NoClassDefFoundError: java.net.http.HttpClient` — the
  ADR-028 engine adapter's JVM-only transport, which Android does not ship and which NO
  desugaring flavor provides (verified against Google's Java 11+ desugaring table). The
  finding, recorded rather than worked around: the device-SLM rung needs a device-capable
  HTTP transport behind the SAME `OnDeviceLlmInference` seam; the adapter's prompt/grammar/
  sampling logic is reusable, only the transport class is JVM-only.

## Not claimed

- No rung-27 closure beyond what the device run delivered: the §28 transcript is committed
  (16/16) and the real-SLM attempt is recorded (failed honestly, cause identified) — but the
  device-SLM rung itself (a device-capable transport binding) is future scored work, and the
  driver-facing RECORD_AUDIO runtime request flow (D5) remains unimplemented.
- No device SLM viability claim: the model never served a turn ON DEVICE; the failure is
  structural (no `java.net.http` on Android), not a latency or quality measurement.
- No semantic understanding: D9's guard is a closed pattern list over the measured failure
  vocabulary, not a domain classifier.
- No model selection, no SFT verdict, no streaming-leg production caller (ADR-042 D5's record
  unchanged).
- No frozen boundary, wire shape, module edge or dependency set moved — **no ACR**.
