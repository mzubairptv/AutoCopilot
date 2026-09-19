# ADR-036: The Sprints 21–28 extension ladder — the remaining rungs, ordered and gated

- **Status:** Accepted (2026-09-17)
- **Introduced by:** user direction — *"Write the Sprints 21-28 extension ladder plan as an ADR-led
  roadmap so the remaining work is committed and ordered."* Two ordering choices were put to the
  user and answered before this record was written: the **device harness lands early** while the
  full device proof stays late, and the **retrieval rung stays a single rung with its model
  selection left OPEN**.
- **Resolves:** the ladder had no accepted record. Sprints 10–19 each carried an ADR, and Sprint 20
  closed with ADR-035, but the drafted shape of 21–28 lived only in working notes marked *"awaiting
  user sign-off"* — so *"what is next and in what order"* was not answerable from the repository.
  This record fixes the order, the ordering principles, each rung's scope and gate, and the
  protocol for a rung this host cannot prove.
- **Amends:** nothing. **This record plans work; it authorizes no boundary change.** No frozen
  boundary, wire shape, module dependency edge, dependency set or test count changes here. A rung
  that turns out to need one stops and brings an ACR to the human first (freeze §15).
- **Amended 2026-09-21 (ADR-037):** rung 21 is EXPANDED to carry the L4 conversation write path and
  the Phase 0.5 §20 persistence control, and the whole rung is now **LANDED** — its original
  interactive-shell scope (accept/deny through the one §13.2 authority, error surface, language
  indicator) landed in the same sprint. **Nothing is renumbered.** Recorded here rather than by
  silently doing a different rung (D12) — the ladder omitted the write path it should have carried.
  Its device proof remains deferred to rung 27, which is expected and is what D3's protocol is for.
- **Amended 2026-09-19 (ADR-038):** rung 22 is **LANDED** — the harness, the Fake VHAL driver, the
  first on-device proof and the release packaging all landed in one rung. **Nothing is renumbered.**
  The part of rung 21's deferral this discharges is the emulator itself: it runs a full instrumented
  suite on this host despite the AVD being configured for roughly 2.5× the free RAM (Background of
  ADR-038 records the measured host). What it does NOT discharge is the accept/deny press, which is
  now an open item with a named route rather than a deferral (ADR-038 D4).
- **Amended 2026-09-19 (ADR-039):** rung 23 is **LANDED**. **Nothing is renumbered.** Its gate is
  met at full strength rather than in the cheaper form the row allowed: the committed reports exist
  *and* a real embedding candidate was measured, so the scorecard's embedding row moves from
  "unmeasured" to "one candidate measured, not selected". The rung also corrected its own premise —
  the sprint-9 fixture corpus had NO headroom for a dense half (lexical retrieval was already at
  ceiling), so measuring an embedding model on it would have measured nothing; a new versioned
  dataset was the prerequisite, not an extra. And it is the first extension rung to close with
  **no emulator and no device work**, which is D2's evidence-first ordering working as intended.
- **Amended 2026-09-19 (ADR-040):** rung 24 is **LANDED**. **Nothing is renumbered.** The real
  AES-256-GCM cipher landed at the storage medium, the placeholder stopped being a production
  binding, and no module edge moved — the `:memory`↔`:safety` join happens in `:app` behind a
  storage-framing codec port `:memory` declares itself, so D12's likely-ACR flag did not bite
  (ADR-040 D3 records the reasoning and the ACR that would replace the adapter).
- **Amended 2026-09-19 (ADR-041):** rung 25 is **LANDED, both halves**. **Nothing is renumbered.**
  Capture and playback landed first; platform TTS followed the route the rung's own record named —
  `synthesizeToFile` + PCM extraction played through our `Speaker`, so rung 26's barge-in can
  cancel it. No module edge moved (`:app`, behind the build-time-only `mediaStubs` source set),
  so the second of D12's likely-ACR cases also resolved without an ACR. What remains open is
  recorded in ADR-041's closing "Not claimed": the device audio proof (rung 27), audio focus, and
  the model cells (this rung binds platform APIs, not models).
- **Source:** this record

## Background

### Where the ladder stands

The roadmap's own sprint list ends at Sprint 9 (§19–§27). Sprints 10–19 are the approved
post-roadmap extension ladder; Sprint 20 (ADR-035) began the second extension ladder by closing the
largest single gap between the frozen architecture and a shippable application. So rungs **21–28,
eight rungs**, are what remains committed.

### What the 2026-09-17 inventory established

A read-only inventory across all twelve modules established what is genuinely implemented versus
what is still a fixture. **The deterministic core is real** — all of `:domain`, `:tooling`'s whole
chain, `:vehicle-integration`'s `CarPropertyManager`-backed adapter, `:agent`'s
decode/context/turn/responder machinery, `:rag`'s chunker and lexical/RRF retrieval, `:voice`'s
session state machine, and `app`'s real HTTP `LlamaServerInference`. Almost everything *around* it
was not. Seven gaps were recorded, worst first:

| # | Gap | Closed by |
|---|---|---|
| 1 | No durable persistence anywhere — all four `:memory` stores were `InMemory*` | **Sprint 20 (ADR-035)** |
| 2 | No real audio I/O — no `AudioRecord`/`AudioTrack`/`TextToSpeech` in the repo; `AudioCaptureProvider` has no implementation at all | rung 25 |
| 3 | Retrieval runs on a documented stub — `HashingEmbeddingProvider` with a stub-tuned similarity floor; `Reranker` has **no implementation** | rung 23 |
| 4 | Encryption is a fail-open no-op — `PlaintextPlaceholderEncryptionProvider` returns its input | rung 24 |
| 5 | UI is one screen with no interaction affordances — a `CONFIRMATION REQUIRED` badge renders but there is **no accept/deny control**, so the §13.2 confirmation loop the deterministic core supports cannot be completed by a user | rung 21 |
| 6 | No release packaging — no `buildTypes`, signing config or R8; `versionName = "0.1.0-sprint16"` | rung 22 |
| 7 | No streaming decode — `OnDeviceSlmProvider.streamGenerate` throws by design | rung 26 |

Two further verified gaps are not a rung's own deliverable but bound the whole ladder: **no
`androidTest` source set exists anywhere** (the device rung is not merely unrun — there is no
instrumented test code to run), and **refusal behaviour is unmoved** — the bound model executes a
substituted tool on 7 of 8 refusal rows, 5 of them writes, and meets **0/8** declared refusals
(ADR-034 D5).

### Why the order is a planning discipline, not a freeze requirement

Roadmap §18's rule — *never parallelize UI/SLM/RAG/voice/AAOS/LangGraph/memory before the
deterministic core is proven* — is what governs Sprints 0–9. **That gate is passed.** The remaining
order is this document's choice, made for the reasons in D2, and it does **not** carry the freeze's
authority. It is recorded so that work is ordered rather than ad hoc, and it is amendable by
amending this record — not by quietly doing a different rung.

## Decisions

### D1 — The ladder is eight rungs, 21–28, in this order

| Rung | Name | Closes gap | One-line scope | Evidence it must produce |
|---|---|---|---|---|
| **21** | Interactive shell + the memory write path | 5, and the write path ADR-035 D7 named | **LANDED (ADR-037):** the conversation write path (both speakers, every completed turn, once per channel); independent §20 persistence controls that default to REVOKED, so a granted scope is what makes state survive a restart; accept/deny on the `CONFIRMATION REQUIRED` state submitting WORDS through the one §13.2 authority; the error surface (a write that did not happen, and a store that could not be READ — with erase-and-rebind recovery, closing ADR-035 N7); and a language indicator derived from the last reply | `./gradlew test` (868) + `:aaos-shell:compileDebugKotlin`. The §13.2 loop is driven through the same entry point the button calls; **no test presses a button** and the emulator was not run, so the on-device proof is DEFERRED to rung 27 |
| **22** | Ship-and-prove infrastructure | 6 | **LANDED (ADR-038):** the `androidTest` source set with a Fake VHAL harness configured from the production AAOS catalog; the first on-device proof of the shell (the real Activity, assertions on the RENDERED tree, the deterministic script so the footprint is Android + the emulator only); the frozen chain and L4 durability on a real filesystem; AND the packaging track — two build types, a signing config whose debug-key fallback is announced rather than silent, R8 + resource shrinking, `versionCode 22` | harness committed; `connectedDebugAndroidTest` **14/14 on the API-35 automotive image**; `assembleRelease` green AND the APK installed + launched under R8; `./gradlew test` 868/0/0. The real image MEASURES `DENIED` (no priv-app allowlisting), so the turn test asserts arrival, not outcome; the accept/deny **press** is still unproven, with its route named (ADR-038 D4) |
| **23** | Retrieval engine | 3 | **LANDED (ADR-039):** real model-free implementations behind both ports — a corpus-fitted term-vector embedder replacing the content-hash stub, and a coverage/proximity reranker that also gives the `Reranker` port its **first consumer**; a NEW versioned paraphrase dataset, because the sprint-9 fixtures are at ceiling and the first matrix run measured every configuration identical; a shared metrics + dataset artifact so the JVM and model-backed runners measure the same thing; and the **first measured embedding candidate** (`gemma-2-2b-it` via llama.cpp embeddings mode) | `./gradlew test` (888) + THE §28 demo 16/16 + **two committed reports** in `docs/evaluation/` naming every axis. The candidate is the best configuration on the paraphrase set (MRR 0.472–0.556 vs 0.056 lexical) — **a prediction this ladder's own scope-setting made is REFUTED and recorded as such**; the cells stay **OPEN** (D6) |
| **24** | At-rest encryption | 4 | **LANDED (ADR-040):** AES-256-GCM behind the Sprint-8 `AtRestEncryptionProvider` seam, wired into the Sprint-20 durable path through `EncryptingMemoryStorage` at the **medium** — so all four logical stores and any future one are sealed, rather than the stores someone remembered to wrap — and bound with **no flag to disable it**, because a configuration option would make fail-open a configuration mistake instead of a build failure; a pure-JVM `FileKeySource`, with custody split from the cipher so the rung-27 Keystore binding changes nothing about how bytes are protected; and the entry D12 below flagged as a likely ACR (*"key management binding"*) is closed as **NOT an ACR — no module edge moved**, the Part 27 gap being bridged by a `:memory`-owned storage-framing seam plus a two-line `:app` adapter instead of by widening an edge | `./gradlew test` (**923**, +35) incl. round-trip under encryption, fail-closed tamper / wrong-key / truncation / unknown-version / plaintext-refusal tests, the shared store-conformance suite re-run with a codec in the path, and the two test doubles proved absent from production by a guard that was itself verified by BREAKING it; the byte-level proof required before the word "encrypted" may be used is `MemoryEncryptionAtRestWiringTest`; **what is NOT protected is stated in ADR-040 D6** — the key sits beside the data, so this stops a copy of the files alone and casual inspection, not filesystem access, a rooted device or memory inspection; Keystore custody deferred (D3), no device proof anywhere (rung 27) |
| **25** | Real audio I/O | 2 | **LANDED (ADR-041), both halves.** Capture and playback: `AudioRecord` and `AudioTrack` bound in **`:app`** behind a build-time-only `mediaStubs` source set mirroring `:vehicle-integration`'s `carStubs`, so no module edge moved and **no ACR was needed** despite D12 flagging this rung as a likely one (the two rejected alternatives and their costs are in ADR-041 D1). The rung's real work turned out to be the OTHER half: `AudioCaptureProvider` had **no consumer at all**, and `VoiceSession.pushToTalk` is the remedy (the same defect-and-remedy rung 23 applied to `Reranker`). Platform TTS, second half, same day: `AndroidPlatformTts` behind the `TtsProvider` port — `synthesizeToFile` + a defensive WAVE parser + PCM chunks played through OUR `Speaker`, so rung 26's barge-in cancels it; every refusal is fail-closed through the session's existing `ttsFailed` path, and the locale mapping is a recorded default with §15.3's question left open. Still **platform APIs, not a model selection** — the ASR/TTS-engine/VAD model cells stay benchmark-gated | `./gradlew test` (**958**, +16 over the capture half's 942) incl. every capture stop condition, the bound, the error paths, playback resume/reuse, the `stop()` barge-in hook, and 16 TTS tests through the `TtsEngine` seam (chunking at the engine's rate, the odd-chunk/streaming-size parser proofs, init timeout, language refusal, turn-scoped cancellation, scratch cleanup, and the graph-level proof that the engine's PCM reaches the session's speaker) — all proved on the JVM through seam doubles — plus tests proving the DEFAULT rung loads **no Android class at all** and `:app:jar` inspected to contain the bindings and **no `android/` entry**; the instrumented audio test is a **recorded deferral to rung 27**, which this row already sanctions |
| **26** | Streaming decode & barge-in | 7 | **LANDED (ADR-042).** `streamGenerate` implemented through the `OnDeviceStreamingInference` seam (`:agent` declares, `:app` binds the llama-server SSE mirror of `LlamaServerInference`), `PartialToken.decoded` on the final token ONLY, the turn spine's optional `decodeProgress` mirror, and barge-in cutting the speaker sink first (`CancellableSpeaker` over the ADR-041 `stop()` hook) before `cancelAndJoin`. The streaming leg's `runBlocking` bridge checks the thread-interrupt flag per token — an interrupted turn closes its lifecycle and rethrows, licensing no success claim (freeze principle 7). **No production caller yet** (`decodeProgress` unbound; the shell's voice/streaming UI is the next wiring) — stated, not hidden. The draft's inverted composition-root guard (rejecting the legal ADR-028 state) was caught by the suite and recorded in ADR-042 D2 | `./gradlew test` (streaming seam, fail-closed unbound, mid-stream MODEL_FAILURE, final-token-only decode, sink-cut-before-join, interrupt-bridge upstream-stop test); the instrumented barge-in proof rides rung 27's device closure with the other deferrals |
| **27** | Device proof closure | — | Discharges every deferral: full §28 emulator transcript with everything bound, and the RAM-gated real-SLM device attempt recorded honestly whether it runs or fails | the transcript, committed; every deferred device proof either discharged or re-deferred with a reason |
| **28** | Refusal determinism | — | The model lever for refusal (ADR-034 D6), against a **pre-stated** ship rule | a committed eval report at a named `(model, prompt, grammar, set)` configuration — **or a recorded "not converged"** (D11) |

Gap 1 is closed (Sprint 20). Every other recorded gap maps to exactly one rung, which is how this
ladder can be checked for completeness rather than asserted to be complete.

### D2 — Four ordering principles, and the divergence they caused

1. **Dependency order is hard.** A rung a later rung consumes comes first: the shell before
   instrumenting the shell; retrieval before encryption (rung 23 may introduce persisted shapes for
   §19's three `knowledge_*` logical stores, which Sprint 20 deliberately did not persist — encrypting
   a surface that is about to grow would rebuild that work); real audio before real streaming/barge-in;
   Sprint 20's durable path before its encryption.
2. **Evidence-first.** Rungs whose evidence is obtainable on *this* host come before rungs blocked by
   it. `:memory`'s file storage landed late (Sprint 20) although it was the most severe gap, and the
   reason is visible in the tree: this host has 7.4 GB RAM with ~1 GB free, and an AAOS emulator plus
   Android is already at that ceiling. An unverifiable rung cannot be honestly closed, and a blocked
   rung stalls everything queued behind it — so the pure-JVM rungs (23, 24) precede the device-blocked
   ones (25, 26).
3. **One seam per rung**, with one recorded exception: rung 22 pairs the instrumentation harness with
   release packaging because both halves serve a single purpose — *an artifact you can install and
   instrument* — and splitting them would spend a whole rung on a build-script change (D5). The
   alternative split (packaging folded into rung 27 instead) is named so a later amendment can move it.
4. **The research rung goes last.** Rung 28 may legitimately not converge; nothing may be queued
   behind a rung that is allowed to end in "no result".

**Divergence from the drafted order, stated rather than silently applied.** The working-notes draft
was 21 shell · 22 packaging · 23 audio · 24 retrieval · 25 encryption · 26 streaming · 27 device
rung · 28 refusal. This record moves **audio after the two JVM rungs** (principle 2), which also
leaves the two audio-path rungs adjacent (25, 26) since barge-in is a continuation of the voice
pipeline that real capture makes possible. Packaging moves from its own rung into 22 (principle 3).

### D3 — The deferral protocol: a rung may close with its device proof deferred, never assumed

A rung whose evidence requires the emulator closes as: **JVM gate green + the on-device proof
recorded as DEFERRED**, in its own ADR, exactly as ADR-029 recorded `:aaos-shell`'s missing
instrumented proof in Sprint 16. The deferral names the rung that will discharge it — **rung 27**,
always — and no rung may claim device-level success it did not measure. This is what keeps
principle 2 from becoming a deadlock: rungs 22 and 25–26 can each land their code and their harness
work even if the emulator cannot boot on this host, and 27 either discharges the backlog or
re-defers it with a reason.

Two corollaries:

- **Instrumented tests never enter the JVM gate's number.** The repository counts tests precisely
  (833 after Sprint 20). `connectedDebugAndroidTest` results are reported separately and never
  added to that figure.
- **Rung 22 begins partially wired.** `:aaos-shell` already declares
  `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"` and
  `androidTestImplementation` for `androidx.test.junit`/`runner`; what does not exist is the
  `androidTest` source set itself or any means of driving the Fake VHAL from a test. Rung 22
  delivers those, not the dependencies.

### D4 — Rung 21's constraint: the accept/deny control feeds the ONE §13.2 authority

The shell may not invent a second confirmation path. The `CONFIRMATION REQUIRED` state already
carries a `PendingConfirmation` (`correlationId`, `toolName`) on the turn outcome, and
`CommandTurnProcessor`/`VoiceTurnProcessor.processConfirmation` already classify an answer against a
**closed exact-match set** (ADR-027: *one §13.2 authority per graph, both channels*). Rung 21's
accept/deny control must submit through that seam; a UI that synthesized its own "user approved"
signal would be an out-of-band authorization route — the class of thing freeze principle 4 and the
§13.2 correlation registry exist to prevent.

`:ui` gains no new dependency edge doing this (Part 27: `:ui` → `:agent` only, read-only surfaces,
never `:vehicle-integration`), and it continues to **map** state rather than hold it: `UiScreenState`
gains no wire object and no `schemaVersion`.

Scope out of rung 21, named rather than implied: voice input (needs rung 25's capture path),
settings/onboarding, and any history restore.

### D5 — Rung 22 delivers an artifact you can install and instrument

- **Harness:** the `androidTest` source set in `:aaos-shell`, a way to drive the Fake VHAL from a
  test, and a first instrumented proof of the shell on the mock-VHAL rung — deliberately **without**
  the SLM, so the proof's footprint is Android plus the emulator only, not a multi-GB model (that is
  the distinction that makes any device proof plausible on this host at all).
- **Packaging:** `buildTypes`, a signing configuration, R8/keep rules, and a version that stops
  reading `0.1.0-sprint16`. R8 is included here rather than at the end because minification failures
  are cheapest to diagnose while there are fewest reflective/codec surfaces to reason about.

The device proof at rung 22 uses a debug install; the release artifact's requirement is that it
**assembles and runs** under R8, not that it is the artifact under test.

### D6 — Rung 23 is benchmark-first, and its selection cells stay OPEN

Retrieval is where the ladder touches roadmap §30.7 / freeze rule 7 most directly: *never select a
production model without benchmarking*. The embedding model and the reranker are both
`OPEN — MODEL BENCHMARK` in Phase 0.4 §27, and the current `Reranker` port has no implementation at
all, so the rung's shape is:

- deliver **real implementations behind the existing ports** so the pipeline stops being a
  stub-driven shape;
- deliver a **benchmark harness** with the provenance discipline the SLM harness paid for the hard
  way — the axis discipline of ADR-034 (`model`, `dataset`, and then prompt/decode where they apply)
  and the ADR-030/032/033 lesson that **a report must name every axis that can change its numbers**;
- leave the **scorecard cells OPEN**. One measured candidate is evidence; it is not a selection. This
  mirrors exactly what ADR-028 → ADR-030 → ADR-031 did for the SLM, where the model is bound and
  measured but still not *selected*.

The RAG tracks Phase 0.6 §8 already executed on the hashing stub must be **re-run on the real
provider** when it exists, and the earlier fixture-grade numbers (where dense ≈ lexical because the
"embedder" is a content hash) must not be presented as having survived the swap.

### D7 — Rung 24: the fail-open placeholder must stop being a production binding

Phase 0.5 §21 fixes the *requirement* (sensitive local data is protected at rest) and leaves the
*cryptographic details* `OPEN — EXPERIMENT REQUIRED` (cipher choice, key management, Keystore binding
vs. pure-JVM, OEM constraints). Today `PlaintextPlaceholderEncryptionProvider` returns its input unchanged
and its own KDoc is the warning. Rung 24 replaces it behind the existing `AtRestEncryptionProvider`
seam and wires it into the Sprint-20 durable path, with the pure-JVM half (cipher + key source)
landing first and the Android Keystore binding deferrable to rung 27 under D3.

The rung's own ADR must state what is *not* protected, and it must not describe the Sprint-20
snapshots as encrypted until a test proves the bytes on disk changed. A placeholder whose name is a
warning is honest; a placeholder that survives into a shipped release with the name changed is not.

**Amended by ADR-040 (rung 24 landed, 2026-09-19).** D12 named this rung a likely frozen-boundary
case, and the rung's own record answers it: **no ACR was filed and none was needed**, because no
module edge moved — the Part 27 gap between `:safety`'s port and `:memory`'s storage seam is bridged
by a `:memory`-owned framing seam plus a two-line adapter at the composition root, while the
alternative (relocating the port to `:domain`, or letting `:memory` depend on `:safety`) is the ACR
D12 anticipated and that ADR-040 D3 writes out rather than takes. D3's deferral of the Keystore
binding to rung 27 is unchanged, and D2's custody split exists to make it cheap. Both conditions this
section imposed were discharged rather than assumed: what is *not* protected is stated in ADR-040 D6,
and the bytes on disk were **proved** to have changed before the word "encrypted" was used — and
before the Sprint-20 snapshots were described as encrypted anywhere.

### D8 — Rung 25 delivers platform audio I/O, not model selection

Push-to-talk capture, speaker playback and platform TTS are **Android platform APIs**, not
"production models" — so binding them is not a rule-7 decision. The ASR, TTS-engine and VAD *models*
remain MODEL BENCHMARK (Phase 0.6 §13/§15, Phase 0.3 §2.1's `REQUIRES BENCHMARK` thresholds), and
this rung must not select one. The `:voice` ports already say where the boundary is: their KDocs state
that the real AAOS capture/output binding "lands with the app/UI phase", while engine bindings "sit
behind the provider ports and are chosen by benchmark later".

Three constraints bound *where* the Android engines may live and rung 25's ADR must satisfy all of
them, choosing between an Android-capable home for the engine and keeping `:voice` pure:

- `:voice`'s declared dependency set is pinned to `:agent` alone, and its guard forbids engine
  bindings landing in-module;
- `:voice` is the one module with a **raw-audio persistence ban** (Phase 0.5 §19: raw audio is
  transient, persistence OFF by default) — real capture must not create a recordable path;
- the `:aaos-shell` precedent (ADR-029 D1) is that the Android entry module holds the platform
  binding while the port stays below it, with the composition root choosing — freeze principle 10.

**Amended by ADR-041 (rung 25 partially landed, 2026-09-19).** D12 named this rung a likely
frozen-boundary case (*"where an Android audio engine may live"*), and the answer is the same shape
as rung 24's: **no ACR was filed and none was needed**, because no module edge moved — the binding
lives in a module that already depends on `:voice`, behind a build-time-only stub source set that
`:vehicle-integration` established for `android.car`. The three constraints above were each
satisfied by construction: `:voice` stays pure (its guard names the `android.media` regression
explicitly, and it is untouched), the raw-audio persistence ban still holds (the binding is in
`:app`, and `:voice` remains `java.io`/`java.nio`-free), and the composition root chooses the
provider (freeze principle 10) even though the binding sits one module lower than this section
sketched. D3's deferral is unchanged and now covers the device audio proof too, which this rung's
own row sanctions as *"or a recorded deferral"*. The rung's second half — platform TTS — landed
the same day on the route ADR-041 D5 named, and rung 25 is marked **LANDED, both halves**. One
expected consequence to watch, recorded here rather than discovered later: rung 26's barge-in now
cancels playback and TTS through `Speaker`/`TtsProvider` seams that both exist and are proved —
the work left for rung 26 is the streaming decode and the *wiring* of cancellation, not the seams.

### D9 — Rung 26: streaming and barge-in, and no success wording for a cancelled turn

`OnDeviceSlmProvider.streamGenerate` throwing is currently the *documented* state of the streaming
seam, so rung 26 makes a by-design gap real. Barge-in is the harder half: cancelling playback
mid-flight is a user-visible interruption of the assistant's own output, and the ladder's standing
rule applies unchanged — a cancelled turn licenses no success claim (freeze principle 7). Rung 26
depends on 25; it cannot land before real audio exists.

### D10 — Rung 27 discharges the deferrals, and reports the RAM verdict honestly

Rung 27 is where a *complete* application is proven end to end on the device rung: the full §28
transcript with everything bound, every deferred device proof from 21–26 either discharged or
re-deferred with its reason, and the real-SLM device attempt recorded **whether it runs or fails**.
If the host's memory ceiling still blocks it, the record says so — it does not quietly become "the
device rung is unrun" a third time. The distinction rung 22 established is what makes this rung
worth anything: a proof that does not need the model is a proof this host can actually produce.

### D11 — Rung 28 tests the model lever against a pre-stated ship rule, and may end "not converged"

ADR-034 D6 closed the question this rung exists to reopen: **prompt text is a refuted mechanism for
refusal behaviour** — two attempts, two failures — so the remaining lever is the model (ADR-024
§35.1). Two consequences are decided here so the rung cannot drift:

- **Preamble iteration 6 is not in scope.** The mechanism was refuted; trying it a third time is not
  a plan.
- **The ship rule is stated before the measurement.** ADR-034 D4 and ADR-032 D4 both measured a
  change against a criterion fixed in advance, and ADR-034 D4's *refusal to ship* is the standard
  this rung inherits. The rung's ADR must name the criterion first and the result second.
- **Any SFT/data track must be re-aimed at the bound base.** The ADR-024 artifacts targeted
  `gemma-3n-E2B-it` and were deleted in ADR-031 precisely because the runtime now binds
  `gemma-2-2b-it`; re-running the deleted generator against a superseded base is not a shortcut.
- **"Not converged" is a legitimate close**, recorded with what was measured, provided the pre-stated
  rule is reported against.

### D12 — Governance for the rungs

- **Each rung files its own ADR** (037 onward) when it lands, following the ladder's existing shape:
  decisions, impact, migration/risk/validation, and a guardian pass. This record is a *plan*; a rung's
  ADR is its *evidence*.
- **This record is amended, never rewritten** (repository convention). Amending the order is the
  sanctioned way to change priorities.
- **A rung that needs a frozen-boundary change stops** and brings an ACR (freeze §15) to the human
  first. The likely candidates are rung 24 (key management binding) and rung 25 (where an Android
  audio engine may live) — both are flagged above rather than left to be discovered mid-rung.
- **`sh tools/verify-setup.sh` stays a gate** for doc work, alongside `./gradlew test`.
- **Every rung that adds user-visible behaviour extends the §28 demo** on the mock-VHAL rung, and the
  JVM demo stays filesystem-free and model-free by default (the binding discipline ADR-035 D6 set for
  `memoryDirectory`).
- **New gaps found mid-ladder are added by amending this record**, not by silently inserting work.

### D13 — What this ladder does not promise

- It does **not select any model.** Embeddings, reranker, ASR, TTS-engine and VAD stay OPEN cells
  after rungs 23 and 25; the SLM cell stays `OPEN — MODEL BENCHMARK` throughout.
- It does **not claim the real-SLM device rung is achievable on this host.** Rung 27 reports the
  verdict; it does not assume it.
- It does **not close the Phase 0.6 campaigns.** §4–§7 (structured output, tool calling,
  capability-awareness), §12 (LangGraph on-device), §13–§15 (ASR/TTS), §21 (device profiling), §22
  (Urdu/cabin corpora) and §24 remain MODEL BENCHMARK / DATA REQUIRED / HARDWARE DEPENDENT, and this
  ladder is not a substitute for them.
- It does **not deliver release-quality product work** — no localization pass, no UX polish, no OEM
  customization path, no store-grade compliance. It makes the app *complete and provable*, not
  *finished*.

## Impact

- **New:** this record; the planned ladder rows 21–28 in `GETTING_STARTED.md` §1 and the registration
  entry in `docs/adr/ADR_INDEX.md`.
- **Unchanged:** every frozen boundary, wire shape, module dependency edge, dependency set, the §28
  demo, the eval harness, the scorecard, and the test count. No code is touched by this record.
- **Consequence for the record-keeping itself:** *"what is next"* is now answerable from the
  repository — a reader gets the order from `GETTING_STARTED.md` §1 and the reasoning from here,
  which was not true of the drafted proposal it replaces.

## Migration / Risk / Validation

**Migration:** none. Nothing to migrate; the plan binds only future work.

**Risks, and how they are contained:**

| Risk | Containment |
|---|---|
| The host's ~1 GB free RAM blocks the emulator, so rungs 22 and 25–26 cannot be proven | D3's deferral protocol: code and harness land, device proof is *recorded* as deferred to rung 27, and nothing behind a blocked rung stalls |
| A rung silently inherits its predecessor's deferral and nobody tracks it | Every deferral names rung 27 as its discharge point; rung 27's ADR must discharge or re-defer each one explicitly |
| A rung consumes the ladder and reverses the order it was accepted in | D12: reordering happens by amending this record, and each rung's own ADR states which rung it is |
| Rung 23 quietly binds a model to make retrieval "work" | D6: benchmark-first, selection cells stay OPEN, and the fixture-grade §8 numbers must be re-run rather than carried over |
| Rung 24's placeholder survives into a release with a different name | D7: the rung must state what is unprotected and prove the bytes changed before claiming encryption |
| Rung 25 bolts Android audio into `:voice`, breaking its dependency pin or its raw-audio ban | D8: the three constraints are named before the rung starts, and `ModuleBoundaryTest` guards already enforce two of them |
| Rung 28 is presented as a fix when it is an experiment | D11: a pre-stated ship rule, no preamble iteration 6, and "not converged" as a legitimate close |
| The ladder is mistaken for the freeze's build-order rule | Background §"Why the order is a planning discipline" states plainly that the §18 serial gate governs Sprints 0–9 and is passed |

**Validation:** `sh tools/verify-setup.sh` must report PASS after this record lands (the doc gates:
referenced paths resolve, frontmatter parses, hosts stay in parity, every architecture doc stays
reachable from a doc map). No test-count change is expected, and `./gradlew test` is unaffected —
this record plans work and touches no code. Each rung's validation is its own row in D1 and its own
ADR.
