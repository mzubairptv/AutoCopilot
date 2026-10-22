# Getting started — building the AAOS AI Platform with GLM 5.3 Flash

This is the human onboarding guide: how to go from *frozen design docs* (what's in this repo today)
to *running Kotlin*, using **GLM 5.3 Flash inside ZCode** as your coding agent. It assumes you are
new to Android and Kotlin. The design docs are the binding source of truth; this file just tells you
how to drive.

If you read nothing else, read **§0 Three things to get straight** — they prevent the most likely
early mistakes.

---

## 0. Three things to get straight

**1. GLM 5.3 Flash is your *coding assistant*, not the in-car model.**
There are two different "AI models" in this project and it's easy to conflate them:

| | What it is | When it's chosen |
|---|---|---|
| **GLM 5.3 Flash** (in ZCode) | The assistant that *writes the Kotlin* for you | Now — it's your dev tool |
| **The in-car SLM** | The small language model that runs *inside the car* for language understanding | Sprint 4, after benchmarking (feasibility report §9: llama.cpp / LiteRT-LM, small multilingual base like Qwen2.5/3) |

Don't try to pick the in-car model now. That's a later, measured decision.

**2. "Phase" and "Sprint" are two different numbering schemes.**
`IMPLEMENTATION_ROADMAP.md` has a coarse narrative "Phase 1–10" *and* nine concrete
"Implementation Sprints" (§19–§27). **You execute sprints.** The rule is **Sprint N = roadmap
§(18 + N)** — so Sprint 1 is §19, Sprint 2 is §20, and so on (Sprints 1–9; an approved extension
ladder continues past them — see the ladder table in §1). When in doubt, work the sprint list.

**3. The architecture is frozen; your job is orchestration, not coding.**
You don't need to write Kotlin — GLM does. Your real job is: set up the tools, prompt GLM one
sprint at a time, **read the guardian's audit verdict**, run the emulator when a sprint needs it,
and *escalate anything that would change a frozen boundary to yourself* instead of letting GLM
decide it. The freeze rules live in `AGENTS.md` and the phase docs; GLM reads them every run.

---

## 1. How to proceed, phase by phase (the sprint ladder)

Work **one sprint at a time**, in order. In ZCode you kick each one off with `/sprint N`, which runs
the built-in loop:

```
implementer  →  tester  →  guardian  →  CLEAR TO PROCEED
(writes Kotlin) (writes/runs tests) (read-only audit)   (you review, then next sprint)
```

You never skip ahead, and nothing is "done" without a `CLEAR TO PROCEED` from the guardian.

| Sprint | Roadmap § | What GLM builds | Emulator? | In-car SLM? | How it's verified |
|---|---|---|---|---|---|
| **0 — bootstrap** | §15–16 | Gradle (Kotlin DSL) skeleton: `:domain` (pure Kotlin) + `:testing`, wrapper, version catalog | no | no | `./gradlew build` compiles |
| **1** | §19 | Domain models, `VehicleAdapter`, `MockVehicleAdapter`, capability registry, verification + policy engines, unit tests | **no** | no | `./gradlew test` (pure JVM) |
| **2** | §20 | Tool schemas + registry, intent validator, mock SLM-output fixture, command lifecycle, integration tests | no | no (fixture) | `./gradlew test` |
| **3** | §21 | `AAOSVehicleAdapter`, `android.car`, Fake VHAL, `CarPropertyManager` | **yes — AVD** | no | emulator + Vhal panel |
| **4** | §22 | Local SLM provider, structured generation, context assembly, conversation manager | yes | **yes — first real model** | benchmark *before* optimizing |
| **5** | §23 | RAG, structured memory, LangGraph orchestration (each independently testable) | yes | yes | offline RAG + memory tests |
| **6** | §24 | ASR, TTS, VAD, push-to-talk, then language handling | yes | yes | voice → ASR → agent → TTS |
| **7** | §25 | Barge-in, wake word, advanced audio focus | yes | yes | stable voice loop |
| **8** | §26 | Security/privacy hardening, offline audit, perf profiling, **failure injection** | yes | yes | adversarial tests |
| **9** | §27 | Full evaluation: benchmark reports, research tables, latency charts, failure analysis, model scorecard | yes | yes | reproducible metrics |
| **10** | — (extension, ADR-022) | `CommandExecutor` in `:tooling` closes the freeze-§8 chain (policy → authorize → execute → observe → verify); §28 demo suite on the mock-VHAL rung; verification-gated success wording | no | no | `./gradlew test` + demo transcript |
| **11** | — (extension, ADR-023) | Seam-closing hardening: group-label reads bind through a `GroupReadExecutor`, §13.2 confirmation correlation, single-flight execution, production outcome→reply routing | no | no | `./gradlew test` |
| **12** | — (extension, ADR-025) | Composition rung: `:app` composition root + `:ui` presentation layer; the §28 demo becomes a runnable `main()` (16 scenarios) with every model port on deterministic fakes | no | no (fakes) | `./gradlew test` + `:app:run` demo 16/16 |
| **13** | — (extension, ADR-026) | Voice turns route through the executor chain: spoken commands run the full verified chain after the ASR-confidence gate; demo scenario 10 executes a verified SET | no | no (fakes) | `./gradlew test` + demo 16/16 |
| **14** | — (extension, ADR-027) | Confirmation turns close the §13.2 loop at the composed rung: the pending arm registers with `ConfirmationCorrelationRegistry`, and `processConfirmation` classifies a yes/no against a CLOSED exact-match set | no | no (fakes) | `./gradlew test` + demo 16/16 |
| **15** | — (extension, ADR-028) | **Real SLM rung:** base `gemma-3n-E2B-it` bound at the `LocalModelProvider` port via `OnDeviceLlmInference` → llama-server on localhost (SFT track paused by user decision); additive `slmOverride` in the composition root (default stays `FakeSlmProvider`); live decoder-rule-strict eval harness feeding the scorecard | no | **yes — opt-in** | `./gradlew test` (750) + demo 16/16 on the fake rung; eval harness for real numbers |
| **16** | — (extension, ADR-029) | **AAOS shell rung:** new `:aaos-shell` AGP application module — a thin Compose-for-Automotive L1 surface over the portable `AuroCopilotGraph` factory, binding the real CarService rung. The shell holds NO android.car classpath entry: the binding arrives through `:vehicle-integration`'s factory as the `:domain` `VehicleAdapter` port | no | yes (emulator) | `./gradlew test` (751) + `:aaos-shell:assembleDebug`; on-device instrumented tests NOT yet run |
| **17** | — (extension, ADR-030, ADR-031, ADR-032) | **Bound-model swap + SLM-run completion:** the reference SLM becomes `gemma-2-2b-it` Q4_K_M (~1.59 GB — roughly half the footprint of E2B), confined to `LlamaServerInference.MODEL_ID`; the superseded Gemma 3n fine-tuning track (notebooks, corpus generator, NaN-loss diagnosis) is removed from the repo; the bound model is then **measured live** on the eval harness and the §28 demo; finally the envelope preamble becomes a **versioned artifact** and its refusal-encoding fix is tested — and refuted | no | **yes — opt-in** | `./gradlew test`; live eval 13/13 parsed, 9/11 tool selection, p50 21.4 s + §28 demo 13/16, transcript header honest per rung; ADR-032's preamble iteration 4 re-measured at 8/11 with the `"null"`-string defect **unchanged**; numbers in `MODEL_SELECTION_SCORECARD.md` |
| **18** | — (extension, ADR-033) | **Decode shape narrowed:** the string `"null"` is removed from the decodable token space — `requestedTool` becomes `anyOf:[null, enum(the 8 catalog ids)]` — and the converter was probed *before* the change was designed (`not` and `pattern` are silently ignored; `enum` bites). `GRAMMAR_ITERATION` versions the shape, the report filename and provenance carry it, and the prompt returns to iteration 2 because iteration 4's sentence measured inert on top of the fix | no | **yes — opt-in** | `./gradlew test` (763); four live runs — 11/11 tool selection, 13/13 L5, 0 string-`"null"` rows, routing identical within both pairs; numbers in `MODEL_SELECTION_SCORECARD.md` |
| **19** | — (extension, ADR-034) | **The eval instrument becomes a versioned, scored artifact — and the behavioural prompt fix is refused.** The refusal family widens 2 → 8 rows (three per mode, one of each outside EN) because two rows cannot tell an effect from a coin flip; the row set becomes a fourth measurement axis (`EVAL_SET_VERSION`, filename `…_grammar<M>_set<V>.json`); the single `noToolHonest` count is replaced by a seven-way `refusalOutcome` with the substitution **split by consequence** (write vs read, via the frozen catalog's `ExecutionSemantics`) and a **declared** `HONEST_NULL`/`CLARIFY_GATED` expectation per row, so refusal is scored rather than observed; a `set_hvac_power` row closes the sharpest catalog gap as a deliberate minimal pair with `en-unsupported-1`. The preamble clause found in the tree (iteration 5) was measured against its own pre-stated ship rule and **not shipped** — the non-executing share stayed 0/8 in every arm | no | **yes — opt-in** | `./gradlew test` (778); two live runs on the 20-row set — 12/12 and 11/12 routing, refusal family **identical across the pair**, **0/8 declared refusals met**; numbers in `MODEL_SELECTION_SCORECARD.md` |
| **20** | — (extension, ADR-035) | **L4 memory becomes durable.** The four `:memory` stores stop being `InMemory*`-only: a byte-oriented `MemoryStorage` seam plus a `FileMemoryStorage` engine (temp file → `force(true)` → atomic rename), a hand-written versioned codec (five escapes; collections flattened into a single field; a **CRC32 of the body**, because structural checks cannot catch a clipped timestamp that still parses), and four `Durable*` stores that **persist before committing** so a failed write can never leave memory ahead of disk. Loading is fail-closed — an undecodable payload makes the store throw from its constructor rather than start empty, so a wiped history cannot present as a fresh install. Wiring is additive and opt-in (`memoryDirectory`), mirroring the `slmOverride` precedent; `:aaos-shell` passes `filesDir`, so the app **constructs** the durable stores — but **nothing writes to them, so nothing survives a restart**. There is no user-facing or agent-initiated writer, conversation and vehicle memory have none at all, and preference writes are reserved for a memory-consent UI by design; the tree's one production writer is the §28 demo's scenario-14 seed, which runs against the in-memory default and never reaches disk. Only **three** of the four stores are wired either (the agentic checkpoint store has no consumer yet) | no | no | `./gradlew test` (833); boundary guards re-run explicitly rather than assumed; `:aaos-shell:compileDebugKotlin` passes. **The guardian pass found 2 blockers + 7 findings, all in the ADR rather than the code** — including a false honesty claim the audit disproved (`DemoRunner.kt:316` *is* a production writer); see `ADR-035` |
| **21** | — (extension, ADR-036, ADR-037) | **Memory write path + §20 persistence control + interactive shell (LANDED).** Conversation turns are recorded by the L3 turn path — both speakers, §12's fields, once per turn, for both channels. Every logical store gets an **independent** Phase 0.5 §20 persistence control that **defaults to REVOKED**, so a granted scope is exactly what makes state survive a restart. The `CONFIRMATION REQUIRED` state is now **answerable**: Yes/No submit the words `yes`/`no` through the ONE §13.2 authority (`processConfirmation`), so a press cannot be a second approval path; the prompt is display-only and carries no correlation id. Plus an error surface (a turn that was not saved, a store that could not be **read** — with erase-and-rebind recovery) and a response-language indicator | no | no (fakes) | `./gradlew test` (868) + `:aaos-shell:compileDebugKotlin`. The loop is driven through the same entry point the button calls, but **no test presses a button** and the emulator was not run, so the on-device proof is **DEFERRED to 27** |
| **22** | — (extension, ADR-038) | **Ship-and-prove infrastructure (LANDED).** The `androidTest` harness exists: a **Fake VHAL** driver that configures itself from the production AAOS catalog — so a property it drives is, by construction, one the real adapter binds — and the **first on-device proof** of the shell: the real Activity on the API-35 automotive image, asserted against the **rendered tree**, deliberately **without** the SLM so the footprint is Android plus the emulator only. Plus the frozen chain and L4 durability on a real filesystem, and release packaging: two build types, a signing config whose debug-key fallback is **announced, never silent** (no key is ever committed), R8 + resource shrinking, `versionCode 22` off `0.1.0-sprint16` | **yes — AVD** | no (deterministic script) | `connectedDebugAndroidTest` **14/14 on the automotive image**; `assembleRelease` green AND the APK **installed + launched** under R8; `./gradlew test` (868). The real image MEASURES `DENIED` — no priv-app allowlisting — so the turn test asserts arrival, not outcome; the accept/deny **press** is still unproven, with its route named (ADR-038 D4). Instrumented results never enter the JVM count |
| **23** | — (extension, ADR-039) | **Retrieval engine (LANDED).** The production pipeline stops running on a content hash: a corpus-**fitted** term-vector embedder and a coverage/proximity reranker replace the stub and the length heuristic, and the `Reranker` port gets its **first consumer**. A **new versioned paraphrase dataset** was the prerequisite, not an extra — the sprint-9 fixtures share vocabulary with their queries, so lexical retrieval was already at ceiling and the first matrix run measured every configuration *identical*. Then the rung's real payload: the **first measured embedding candidate** (`gemma-2-2b-it` via llama.cpp embeddings mode), which turned out to be the **best configuration on the paraphrase set** (MRR 0.472–0.556 vs 0.056 lexical) — refuting the poor score this rung's own scope-setting predicted | no | no (fakes) | `./gradlew test` (**888**) + the §28 demo **16/16** + **two committed reports** in `docs/evaluation/` naming every axis; a re-run is `diff`-identical. The scorecard's embedding and reranker cells stay **OPEN** — one measured candidate is evidence, not a selection |
| **24** | — (extension, ADR-040) | **At-rest encryption (LANDED).** A real AES-256-GCM cipher now sits behind the Sprint-8 `AtRestEncryptionProvider` seam, sealed onto Sprint 20's durable path at the **medium** — so every logical store is covered rather than the ones someone remembered to wrap — with a pure-JVM key source and **no flag to switch it off**. The fail-open `PlaintextPlaceholderEncryptionProvider` has stopped being a production binding and a build-time guard keeps it that way. Two things it deliberately does *not* claim: Keystore custody is still deferred, and the key sits beside the data — so what this protects is written down in ADR-040 D6 rather than implied. | no (Keystore binding deferrable) | no (fakes) | `./gradlew test` **923** (+35) incl. a round-trip **under encryption**, fail-closed tamper / wrong-key / truncation tests, the store-conformance suite re-run with a codec in the path, and a byte-level proof that the app's on-disk payloads are ciphertext rather than the driver's words |
| **25** | — (extension, ADR-041) | **Real audio I/O (LANDED, both halves).** Push-to-talk capture and speaker playback are real: `AudioRecord` and `AudioTrack`, bound in `:app` behind a build-time-only stub source set — and the `:voice` `AudioCaptureProvider` finally has **the consumer it never had**, which turned out to be this rung's real work. Platform TTS is now bound too, through the route the rung's record named: `synthesizeToFile` + a defensive WAVE parser + PCM chunks played through **our own `Speaker`** — chosen so rung 26's barge-in can cancel it — with every refusal fail-closed through the session's existing `ttsFailed` path. Still **platform APIs, not a model selection**, so the ASR/TTS-engine/VAD models stay benchmark-gated. | **yes — AVD** (deferred) | no | `./gradlew test` **958** (+16 for TTS on top of the capture half's 942), incl. every capture stop condition, the bound, the error paths, playback resume/reuse, the `stop()` barge-in hook, and 16 TTS tests through the `TtsEngine` seam — all on the JVM through seam doubles — plus tests proving the default rung loads **no Android class at all**, and `:app:jar` inspected for **no `android/` entry**; the instrumented audio test is a **recorded deferral to rung 27**, which this rung's own row already sanctions |
| **26** | — (extension, **ADR-042**) | **Streaming decode & barge-in (LANDED).** `streamGenerate` no longer throws: the `OnDeviceStreamingInference` seam mirrors the ADR-028 engine seam (`:agent` declares, `:app` binds `LlamaServerStreamingInference` against the same llama-server, same preamble/grammar, `"stream": true` as SSE), `PartialToken.decoded` rides ONLY on the final token (the stream is a transport, never a decision mechanism), the turn spine's optional `decodeProgress` mirrors partials to the L1 surface, and the composition root refuses a streaming transport bound without the engine it mirrors (the draft's inverted guard broke three ADR-028 wiring tests — caught, fixed, recorded). Barge-in cuts the speaker SINK first (`CancellableSpeaker` over the ADR-041 `stop()` hook) before `cancelAndJoin`, because a blocking platform write cannot observe coroutine cancellation, and the streaming leg's `runBlocking` bridge checks the thread-interrupt flag per token — an interrupted turn closes its lifecycle and rethrows instead of speaking a reply over the driver. The streaming leg has **no production caller yet** (`decodeProgress` unbound; the shell's voice/streaming UI is the next wiring) — stated, not hidden | no (next wiring rung) | yes (opt-in via `streamingOverride`) | `./gradlew test` (streaming seam, fail-closed unbound, mid-stream MODEL_FAILURE, final-token-only decode, sink-cut-before-join, and the interrupt-bridge test proving upstream stops + lifecycle closes + rethrow); a cancelled turn licenses no success claim |
| **27** | — (extension, **ADR-046**) | **Device proof closure (LANDED).** Every deferred device proof is discharged or re-deferred with a reason: the full §28 emulator transcript with everything bound is committed, and the RAM-gated real-SLM device attempt is recorded **whether it runs or fails** — it ran, and it failed structurally: `NoClassDefFoundError: java.net.http.HttpClient` at graph construction, a Java 11 API the Android runtime does not ship and desugaring cannot provide, so the ADR-028 adapter needs a **device-capable transport binding** (written, JVM-verified, parked by user direction to land with the device-SLM rung). The harness was hardened by its first full run (per-test timeouts, permission grants, stub-signature corrections, newest-turn UI anchor) and the rung added the deterministic wrong-write guard (`IntentValidator` checks the RAW UTTERANCE before tool resolution) plus the local-only release-shell guard | **yes — AVD** | yes (opt-in) | `connectedDebugAndroidTest` **28/28** + the committed §28 transcript **16/16** with Keystore-custodied durable memory (`docs/evaluation/device/`); the attempt's verdict and the host's memory boundary stated honestly; the RECORD_AUDIO runtime request flow named as owed |
| **28** | — (extension, **ADR-047**) | **Refusal determinism (LANDED).** The model lever for the standing 0/8 refusal result, measured against a ship rule **pre-stated and committed before any result existed** (`7d242c4` precedes the measurement commit — the ordering is the audit). The baseline was **re-measured at the current code state** because rung 27's wrong-write guard landed after the last report: the guard's contribution is now a number (`SUBSTITUTED_WRITE` 5 → **1**, `REJECTED_AT_L5` 2 → **7**, parsed **20/20**, toolSelection **12/12**) while the declared-refusal floor stayed **0/8** — the guard governs what happens *after* the model answers; only the model can make it *decline*. The SFT/data track is re-aimed at the bound `gemma-2-2b-it` and **delivered** (`tools/notebooks/` — three Colab notebooks + a contract artifact + a 9-test drift pin + a 10-assertion guard check), with its own measurement **deferred with a stated reason** (no GPU on this host) | no | yes (opt-in) | the rule committed before the measurement; a committed report at the named `(model, prompt, grammar, set)`; an honest **"not converged at the measured levers"** verdict rather than a swap claim; scorecard cells stay `OPEN` |

| **P1** | — (extension, **ADR-048**) | **Microphone runtime permission (LANDED).** The audit found the manifest declared `RECORD_AUDIO`, the instrumented harness granted it with `GrantPermissionRule`, and **production code never asked for it** — zero `requestPermission`/`checkSelfPermission` call sites — so on a real device `AudioRecord` initialized in an error state and every mic press stated a refusal **the driver had no way to fix**. The test-only grant is exactly what kept the suite green over an unreachable production path. The gate is now real: a CLOSED four-member state where `PERMANENTLY_DENIED` is separated from "never asked" by whether this install has already requested (the platform answers `false` to `shouldShowRequestPermissionRationale` in BOTH cases, and in the second a request shows **no dialog at all** — the unescapable loop this rung removes); a pure `micPressAction` with `CAPTURE` reachable **only** from a grant, so "must not call the capture when ungranted" is an exhaustively-asserted property rather than an absence inferred from a timeout; re-derivation on every resume (the driver can revoke from settings while the app is backgrounded); and two DIFFERENT actions for the two denial kinds — a re-request where the dialog will appear, `ACTION_APPLICATION_DETAILS_SETTINGS` where it never will | no | no | `./gradlew test` (shell **27**, 14 → 27); 13 new JVM tests incl. the two `false`-rationale cases asserted **not to collapse** and the capture-routing property; `PushToTalkDeviceTest` extended with the deniable/blocked proofs, which assert the gate's DECISION (a forced state + a counted action) because a real dialog cannot be asserted through a Compose rule. **Not claimed:** the platform dialog itself is not driven, and the instrumented run is RAM-gated as before |

| **P2** | — (extension, **ADR-049**) | **Bilingual chrome, real theme, RTL (LANDED).** `:aaos-shell` had **no `res/` directory at all** — every driver-facing string was a Kotlin literal (English-only by construction), `AuroCopilotTheme` was an empty `MaterialTheme(content = content)` wrapper, and `Language.UR_SCRIPT` rendered left-to-right because no `LayoutDirection` existed anywhere in the repo. Now: 43 keys in `values/` + `values-ur/` (the ADR's first draft said 45 — corrected 2026-09-23), a mechanical guard that no sink renders a literal and the two locales are key-complete (verified by breaking it, then deleting the probes), labels as `LabelSpec(id, args)` with the tests migrated from prose to **identity** — a stronger assertion, since the ADR-017 caveat rule is now structural and translation-proof — a real dark-only Material3 theme with a 16sp type floor, and **two independent reading directions**: chrome from the toggle, turn text from the reply's register, so an Urdu-script reply renders RTL under English chrome (`ROMAN_UR → LTR` is the plausible bug) | no | no | `./gradlew test` (**1032**; shell 27 → 42, +3 guard tests); 14 label tests migrated to `(id, args)`; the guard's three rules each made to fail on a probe before the probes were deleted. **Not claimed:** the two instrumented proofs were **not run** (no emulator started), and the Urdu translations are not reviewed by a native speaker |

| **P3** | — (extension, **ADR-050**) | **Icon, first-run surface, accessibility metadata, a layout guard, and a reply-register fix its own audit found (LANDED).** No icon, a blank launch screen, and no `contentDescription`/`stateDescription` anywhere — a screen reader announced four identical unlabelled §20 switches and the Mic button by its visible word. Now: a **vector-only adaptive icon** (`mipmap-anydpi-v26` alone — `minSdk` 35 means the qualifier always matches, so PNG density buckets this app cannot install on would be files that can never be loaded); a **first-run card naming ONLY the eight frozen catalog tools**, with lighting/windows/doors omitted **even as "coming soon"** so the surface never promises what the catalog cannot honour; a11y metadata as **separate resources from the visible text**, with the badge's `stateDescription` keeping ADR-017's caveat rule on the spoken surface (`CLOSE_MATCH` must not resolve from the resource `MATCHED` resolves from). **The layout guard is the load-bearing part:** it asserts a **usability floor in dp, not `height > 0`** — its first device run measured the list at **40dp**, which a `> 0` guard would have passed — and when the single 200dp floor was refuted by the same run it became **per state, derived from a measured 111dp card** — launch 235.46dp (floor 200), mic-card+turn 127.86dp (floor 127), pending-confirmation 99.21dp (floor 99), the two heavy floors sitting just under the measured value as regression tripwires rather than usability claims. The fix it produced: **the §20 memory card is collapsed behind a control in the input row**, taking launch from 40dp to **235.46dp**; opening it grants nothing and collapsing it cannot hide a broken store. The rung's guardian audit then found a defect that was not in the UI at all — **a typed turn was always answered in English**, because `Intent.language` was decoded and then dropped — so the diff reaches **`:agent`** too: `runTurn` gains the **second arm of register resolution** (D8), gated on the intent's terminal state because a REJECTED intent's language is hardcoded EN filler (`SlmOutputDecoder:186`); the post-verdict re-audit of the fixed diff returned **`CLEAR TO PROCEED`**, and the gap it flagged — the arm's gate had no assertion — was closed in its own pass by three `CommandTurnProcessorTest` cases (no caller language → the decoded register; the caller still wins; a REJECTED decode's language is NOT adopted), **each verified by breaking the half it pins and watching exactly that test fail**; the device suite was re-run on the post-D8 tree (12 classes, one boot): 11/12 first-pass green — one cold-boot composition race in `AccessibilityDeviceTest`, green on re-run, recorded rather than retried away — with the layout floors reproduced exactly (235.46/127.86/99.21/27.95dp) and the P1/P2 device deferrals discharged | no | no | `./gradlew test` (**1044**; baseline 1001 → P1 1014 → P2 1032 → P3 1044); `:aaos-shell:assembleDebugAndroidTest` GREEN; device suite 38 tests (one cold-boot flake, green on re-run); `verify-setup.sh` PASS. **Not claimed:** the mic-card wait marker was wrong twice before it was right "— neither a success prefix nor the capability name reaches the surface here, because the real adapter answers `unsupported`/CAPABILITY_ERROR, so the wait is now on the **utterance**" — and the **pending-confirmation state measures 99.21dp against its own 99dp floor and shows MOST of one turn with its last few dp clipped**, recorded as an OPEN limitation rather than fixed |

| **P4** | — (extension, **ADR-051**) | Decode-progress caller for `decodeProgress`, an honest three-state turn-phase machine, and a stated failure notice instead of a dead turn | no | no | JVM gate (1050 at the time) + androidTest compile |
| **P5** | — (extension, **ADR-055**) | MIXED direction resolves from its content; Enter submits through the same path as Send; in-flight input disabled | no | no | JVM +2 (`SubmitAndDirectionTest`) |
| **P6** | — (extension, **ADR-056**) | History restored on launch (paired, bounded, not consent-gated on read); production memory writers behind graph methods; L2 graph reachability decided | no | no | JVM +2 (`MemoryWritersTest`) |
| **P7** | — (extension, **ADR-052**) | `SlmBinding` transport enum, the device-capable transport, factory-only platform TTS, and a real car-permission derivation | no | opt-in | JVM +5 (`SlmBindingWiringTest`) |
| **P8** | — (extension, **ADR-057**) | A spoken §13.2 confirmation becomes answerable: display facts cross the `:ui` seam, the token never does; the session answers against its OWN pending | no | no | JVM +4 in `:app` |
| **P9** | — (extension, **ADR-058**) | The ASR benchmark: gates pre-stated before any candidate exists, a real bench over the production port, no candidate run | no | no | JVM +4 (`AsrBenchmarkScaffoldTest`) |
| **P10** | — (extension, **ADR-054**) | A crash logs class + stack while the platform handler still terminates; the driving-context production source binds an adapter speed read (gear stays null) | no | no | JVM +2 (`DrivingContextWiringTest`) |
| **P11** | — (working record) | Not a code rung: `docs/adr/MERGE_DAY_ACR_BLOCKERS.md` records what merge-day orders 2–4 are blocked on and on which user ACR | no | no | n/a — a record, by design |
| **P12** | — (extension, **ADR-059**) | Hardening/hygiene: `countAll()` replaces a full decrypt-per-render for the §20 stored-turn count; the remaining OPEN items stated | no | no | JVM gate + androidTest compile |
| **P13** | — (extension, **ADR-060**) | The model transport becomes a **build fact** (Gradle property → `BuildConfig`, build-time validated, runtime closed-enum parse, `FAKE` default); `slmBaseUrl` additive on the composition root; `RealSlmAttemptDeviceTest` binds the **device-capable** transport through the seam a configured build uses — and the long-red release-shell guard is fixed | no | opt-in | `./gradlew test --rerun-tasks` **1095/0/0** + `assembleDebug` + `assembleDebugAndroidTest` + `verify-setup.sh` |
| **P14** | — (extension, **ADR-061**) | The ASR port gets its **first real implementation**: `OnDeviceAsrInference` in `:voice` → `OnDeviceAsrProvider` → `LocalAsrServerInference` in `:app` (loopback HTTP, no native dependency); a dead engine is a **stated failure** on the session and ends the turn back at IDLE, never a fixture fallback | no | opt-in | the same **1095/0/0** gate + the wiring test proving an unreachable engine cannot read the script |
| **Port 1** | — (port ladder, **ADR-062**) | **Driving-state awareness (LANDED) — the first sibling-app port rung (merge-day order 1).** A closed three-valued `UxMode { DRIVING, PARKED, UNKNOWN }` through the **accepted additive ACR** (spec §9/§12): the AAOS binding reads `CarUxRestrictionsManager` — never inferred from gear/speed, because the platform's own driving-state service owns that derivation — and every absence/failure (no manager, a throwing read, a null answer) yields UNKNOWN, because **absence is not a parked car** (the source app's `uxm?.let {}` defect is the port's reason); PARKED requires an explicit `isRequiresDistractionOptimization == false`, and a guard test asserts every failure path ≠ PARKED. `VehicleAdapter.drivingState()` carries a **default body** (UNKNOWN) so every pre-rung implementer and test double keeps compiling; the graph sources the mode **independently of the speed capability**, and the renderer shows it without upgrading `unknown` to parked | no | no | `./gradlew test --rerun-tasks` **1111/0/0** (+16); **on-device read proven** — the stationary AVD answers PARKED through the port, and the proof's first run **caught a wrong service constant** (`car_ux_restriction_service` → `uxrestriction`, verified against the image's own `android.car.jar`); **owed and named**: the gear-transition stimulus needs a non-user-build image (this AVD is `ro.build.type=user` — `inject-vhal-event` is SecurityException-gated, measured), the persistent listener binding (read-then-register/teardown — the screen rung's prerequisite), and any UxMode gating (the shell neither renders nor restricts by it yet) |
| **Port 1 (b)** | — (port ladder, **ADR-063**) | **Driving-state transition stream (LANDED) — the owed half of Port 1.** `VehicleAdapter.drivingStateUpdates : StateFlow<UxMode>` is additive with a default body: ONE process-wide, **read-only** constant-UNKNOWN view (not castable back, so a sourceless adapter can never stream a parked car). `AaosUxModeBinding` implements it as **read-then-register** through a new `UxModeLifecycleSource` connection seam — the read is applied BEFORE the listener registers (a car already driving at connect must not show parked until the next transition), a throwing registration **overrides that read with UNKNOWN**, every CarService re-ready re-does both steps, and loss / attach-throw / a declined `DO_NOT_WAIT` connection are all UNKNOWN: a dead source is restrictive, never a frozen stale mode. Stub parity is by dexdump-verified method set (4-arg `createCar`, the boolean-form lifecycle listener, inlined `CAR_WAIT_TIMEOUT_DO_NOT_WAIT = 0L`, and an `android/os/Handler` stub that exists only as a type position) | no | no | `./gradlew test --rerun-tasks` **1126/0/0** (+15); `:aaos-shell:assembleDebugAndroidTest --rerun-tasks` GREEN; both new immutability guards **verified by breaking the fix and restoring it**; the accepted ACR's text is recorded in spec §12. **Not claimed:** no on-device transition proof (this AVD is `ro.build.type=user`), no listener unregistration, no shell consumer, no UxMode behaviour gating |
| **Port 2** | — (port ladder, **ADR-064**) | **The driving-mode surface lock (LANDED) — the first screen rung.** aaos-monitor's mode-driven *compositional* restriction: a DRIVING/PARKED/UNKNOWN badge, the text input not rendered while restricting, the §20 settings control hidden, **the mic kept** (voice is the driving-appropriate input) and the §13.2 controls kept. The mode is live activity state from ADR-063's stream; the mapping is a pure `:ui` function asserted exhaustively on the JVM, with **UNKNOWN locked exactly like DRIVING**. Ruled **display self-restriction, not policy → no ACR** (no authorization path, no catalog change, no wire shape, and every failure direction safe because it removes affordances). The badge shares a row the surface already pays for, because **two drafts were refuted by P3's layout guard**: a badge on its own row cost +31dp (launch 235.46→204.02, mic-card 96.42, confirmation 48.91, expanded card collapsing the list to zero) and a redundant notice line measured 75.46 | **yes — device** | no | `./gradlew test --rerun-tasks` **1134/0/0** (+8); on-device **`DrivingModeSurfaceDeviceTest` 4/4** (UNKNOWN locked like DRIVING included) + **`LayoutRegressionDeviceTest` 4/4** with every floor unchanged (launch 235.45853, mic-card 127.86027, confirmation 103.40611 — *better* than P3 because the locked path renders a shorter input row). **Not claimed:** the platform **transition** stays deferred — the gear stimulus is still `SecurityException`-gated on this host's `user`-build AVD, re-measured, with the discharge route named (a userdebug/AOSP image); the restriction list's text-input half is still a product decision for you |
| **29** | — (extension, **ADR-065**) | **The Open Knowledge Format intake rung (LANDED).** The L4 corpus gains a portable, versioned JSON bundle format (`formatVersion` + `documents[]`) with a real consumer: the app's corpus now **ships as a read-only asset** (`aaos-shell/src/main/assets/okf/knowledge.okf.json`) and crosses the seam as its **content** — `AuroCopilotGraph.okfBundleJson` (additive, default null → every existing rung byte-identical), because a path would force the shell to write a copy the corpus does not need and could serve a stale corpus after an upgrade. The rung began by **finishing an uncommitted, non-compiling artifact found in the tree with no plan record and no ADR**, and its audit produced the two load-bearing decisions: **refusals are data** — a bundle with any invalid document, or an empty one, changes NOTHING (all-or-nothing replace, `IngestionOutcome` closed enum, nullable `corpusReport` so a refusal cannot read as an empty success, no version bump), with partial ingestion reachable only by the caller filtering the bundle in its own code — and **document identity is real** (additive `RawDocument.documentId`, UUID passthrough, RFC 4122 v3 derivation for opaque ids, so append is an **upsert** and re-ingesting is idempotent). Append rebuilds from the ingestor's ORIGINAL source text because joining chunks re-introduces the chunker's 100-char overlap. Also: the format's `trustLevel` convention is pinned to the closed-enum **wire** value after the artifact's own example (`OEM_DOCS`) turned out to be ingestible by nothing; an unconsumed `extraMetadata` field was **removed**; the report's halves now **join** (`bundleId` vs resolved `documentId`); and one bundle naming an identity twice is refused | no | no (fakes) | `./gradlew test --rerun-tasks` **1176/0/0** (+42: `:rag` 61→96, `:app` 150→156, `:testing` 27→28); the L4 dependency sets are now **guarded, not assumed** (the `:rag` import scan never read the build script; the declared-set guard closes that, verified under `--rerun-tasks` because a build-script edit leaves that test UP-TO-DATE); the shipped asset is **guarded at build time** (`ShippedKnowledgeBundleTest` ingests the file `:aaos-shell` actually packages, so a broken corpus fails the gate, not a launch) and **packaging verified** (asset present in the APK); boundary guards re-run explicitly (`ModuleBoundaryTest` 14/14, the release-shell guard green); **three guards falsified** (the refusal path; the graph's `require`; and the shipped asset's `trustLevel` respelled as the enum name, failing exactly 2 of the 3 bundle cases); `verify-setup.sh` PASS. **Not claimed:** the shipped bundle is **fixture-grade content** and §22 corpora stay **DATA REQUIRED** (the path works; the knowledge is not there yet), **no on-device shell run** was performed for the delivery change (proven at the packaging level), the asset read is on the main thread and must move off it before a real corpus ships, the ingestor's single-writer limit is documented *and test-pinned* rather than enforced, and the `language` `"EN"`/`"en"` split is declared, not resolved |
| **Port 3** | — (port ladder, **ADR-066**) | **The denial-reason taxonomy (LANDED) — the internal-mapping arm of the parked ACR-C.** The frozen policy path used to collapse every permission denial into one `PERMISSION_ERROR` sentence, which is the P1-class defect: a refusal the driver cannot act on. Now `:domain` carries a closed `DenyReason` — `PERMISSION_NOT_GRANTED` (only the driver can fix it, in Settings), `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` (packaging — a debug install lands here *by design*; nothing the driver can do), and `PERMISSION_STATE_UNKNOWN` (the load-bearing one: **absence is not a denial anyone can act on, and is not a grant**) — each member supplying its own spec §7 mapping through its constructor, so a new member cannot arrive unclassified. The classifier returns `null` on exactly the states `computeGrantability` returns `true` for, asserted as a matrix over every protection level and every permission state, so **no decision changes**: the wire reason stays the frozen `PERMISSION_ERROR` and every member maps onto it. The ACR was already decided (**option (b)**, user-resolved 2026-09-29), so this rung implements it — and the ADR records what the ACR could not know: where the reason goes (the engine's existing log seam; the driver-facing channel is a shell rung of its own, per ACR-C's condition 4), which three adapter-side members are deliberately absent until the `:vehicle-integration` boundary can produce them, and the honest gap that **nothing in the installed app reads the reason yet** | no | no | `./gradlew test --rerun-tasks` **1186/0/0** (+10: `:domain` 193→203 — `DenyReasonTest` 9 + 1 `PolicyEngineTest` case); the taxonomy's **distinctness is falsified, not asserted** — collapsing the `null` state onto `PERMISSION_NOT_GRANTED` fails exactly 3 tests and no others, including the new engine-level seam test that proves the **producer path** (three distinct details reaching the seam, `denyReason` still `PERMISSION_ERROR` in all three); `verify-setup.sh` PASS. **Not claimed:** no production consumer (the seam is `:domain`-`internal` and nothing installs one) and nothing on the shell renders or acts on it, the three adapter-side members are unimplemented, `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` is unreachable through the shipped `PlatformShellPermissionState` (allowlisting is a provisioning fact a runtime query cannot answer, so it resolves to UNKNOWN — the fail-closed answer), ACR-D's per-permission device audit stays parked, and no device run (the change is `:domain`-only and byte-identical on the allowed and denied paths) |
| **Port 3 (b)** | — (port ladder, **ADR-067**) | **The stated channel (LANDED) — the driver finally reads WHY, which closes ADR-066's F2.** ADR-066's taxonomy had **no production consumer**: the reason was produced on the frozen policy path and readable only in tests, so the driver still saw "DENIED". Now the reason rides the **turn's outcome** — `CommandResult.Denied(decision, permissionDenial)`, a **required** parameter, re-derived in `:tooling` through the same pure classifier the engine's step 4 uses (the wire `PolicyDecision` stays untouched: it is frozen spec §7, and *adding* a field to it is exactly the contract change ACR-C option (a) declined) — through `:ui`'s `DeniedOutcome` to the shell, which words it per reason in **both** channels: the visible badge and the spoken `stateDescription`, four resources each, en + ur, through an exhaustive `when` (a new member is a compile error in both). The generic "DENIED" stays for a refusal that was never a grantability question (capability / validation), and the three named wordings may never fall back to it. **ACR-C's condition 4 is satisfied with its carrier changed** — it named the live-activity-state precedent, and this rung argues the turn's outcome instead: a denial is a **settled per-turn fact**, and a **group read produces several distinct denials at once**, which no single live value can hold; the amendment is recorded in both ACR-C's condition 4 and ADR-066 D3 | no | no | `./gradlew test :aaos-shell:testDebugUnitTest --rerun-tasks` **1192/0/0** (+6: `:tooling` 111→114, `:ui` 15→16, `:aaos-shell` 64→66); `:aaos-shell:compileDebugAndroidTestKotlin` GREEN; **three seams falsified** under `--rerun-tasks` — neutralizing the classification fails **exactly 2** tests, dropping the reason at the mapper **exactly 1**, and swapping two reasons in both shell channels **exactly 2**; `verify-setup.sh` PASS. **Not claimed:** **no device run** and the layout floors were not re-measured, so whether the longer badge wraps in a real denied state is unverified; the typed/spoken *reply* text is untouched (`TurnResponder` still routes off the wire reason — the badge and its spoken description are what changed), the three adapter-side reasons still have no producer, `GroupEntry.Denied` still carries only the wire `ErrorType`, and `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` remains unreachable through the shipped `PlatformShellPermissionState` |
| **Rung 0′** | — (gap-closure, **ADR-068**) | **The Urdu surface and bind-hardening rung (LANDED) — a found-in-tree pass finished under user direction.** Twelve modified files + one untracked test were found in the working tree with no ADR and no recorded run (`BUILD_PLAN_2026-09-30.md` F2); the user confirmed the tree is ours to finish, and the ADR became the first deliverable. Three halves: **A3** — a cold-boot CarService-bind crash now DEGRADES instead of killing the process (bounded retry off the main thread, a stated failure surface offering RECONNECT, every turn entry stating rather than dying on a null graph); **B3** — the Nastaliq line-height fix (the Latin-tuned scale forced Urdu into ~60% of its natural line height, so multi-word Urdu clipped): one constant (`URDU_LINE_HEIGHT_SCALE = 1.6`), two application sites that cannot compound (whole scale under UR chrome; the reply's RTL path so an Urdu reply renders unclipped under ENGLISH chrome), EN byte-identical by test; **wording** — the found register rewrites reviewed, five corrections added, the Urdu chrome copy further corrected, and the demo scripts rebuilt to cover ALL EIGHT catalog tools × three registers (one envelope builder, bounded numeric coverage) — with the §28 demo re-run at the post-pass tree: **16/16** | **yes — device** | no (fakes) | `./gradlew test --rerun-tasks` **1196/0/0** (+4 = `UrduTypographyTest`); demo 16/16 exit 0; **device session RAN (same day)** — **45/45 across 14 instrumented classes** on the API-35 automotive image (`docs/evaluation/device/rung0-urdu-surface-device-session-2026-10-01.md`), discharging P1/P2/P3's deferred proofs and the ADR-067 floor re-measure; run 1's full-suite attempt was aborted by an emulator system_server death (2 GB headless guest on a ~700 MB-free host) and all six of its failures passed on re-run. **Not claimed:** the DENIED-badge wrap still has no test (ADR-067's gap is discharged only for the four states `LayoutRegressionDeviceTest` covers); UR-chrome layout floors unmeasured; gear transitions skipped-by-design on the user-build image; the Urdu surface is still not native-reviewed (the standing ADR-049 caveat — the review pass is next) |
| **Rung 2** | — (gap-closure, **ADR-069**) | **The final Urdu rung (LANDED) — the review deltas applied, the ADR-049 caveat closed at the review-sheet mechanism.** The native-review sheet (86 chrome keys + both reply registers) was reviewed in full at the user's delegation; three genuine errors found and fixed (the feminine-agreement slip "poora" → "poori" — caught first by a pinned test asserting the erroneous form; the screen-reader instrumental آواز سے; the transliteration "andaaz"), the Part-3 questions ruled (مطلوب right, the loans kept, the UNKNOWN posture wording kept), and the caveat closes as **agent-reviewed at user direction** — the sheet stays as the instrument any future human review supersedes row-by-row | no | no (fakes) | full gate **1196/0/0 unchanged** (one pinned assertion corrected with the string); §28 demo re-run **16/16**; resource guards green. **Not claimed:** no human native-speaker pass has occurred; EN "target" vs مطلوب still filed not decided; UR-chrome floors and the DENIED-badge wrap still unmeasured |
| **Plan 3+4** | — (review plan, **ADR-071**) | **Knowledge bundle + cited knowledge answers (LANDED).** 13 OKF v0.1 Markdown concepts compiled to 51 cited sections (provenance and no-vehicle-specific-claims rules; golden-checked asset); an extractive knowledge leg answers questions the tool chain cannot, cites its sections, abstains when nothing covers the question, declines live-state questions, never quotes suspected injection | no | no (fakes) | `./gradlew test --rerun-tasks` 1422/0/0 at the rung; demo 16/16; eval v2 floors pinned |
| **Plan 5** | — (review plan, **ADR-072**) | **Drive simulator (LANDED).** `-Paaos.vehicleSource=SIMULATED` (debug only) binds a deterministic 10-minute drive — no OBD-II, no VHAL injection; the origin is declared at the binding, shown as a SIMULATED DATA chip and an analytics suffix, and simulated trips never load as real history | no | no (fakes) | `./gradlew test --rerun-tasks` 1444/0/0; demo 16/16; SIMULATED/default/release BuildConfig verified |
| **Plan 1** | — (review plan, **ADR-073**) | **Lifecycle & startup (LANDED, JVM only).** One closeable CarService connection per adapter (no `createCar` per operation), adapter + graph teardown, the bind off the main thread with supersede-and-close, and a retained `ShellSession` so recreation keeps the graph, turns and pending confirmations | **not run** (host RAM) | no (fakes) | `./gradlew test --rerun-tasks` 1458/0/0; demo 16/16; androidTest + release compile; device proofs deferred |
| **Plan 2** | — (review plan, **ADR-074**) | **In-process model engine (LANDED, opt-in, not device-run).** llama.cpp (submodule, MIT) built into the APK only for `-Paaos.slmBinding=IN_PROCESS_GGUF`; side-loaded model, fail-closed availability; Qwen2.5-1.5B measured 4/12 and not selected; a dev MCP server runs the project's own eval instruments | **not run** | **yes (host eval)** | `./gradlew test --rerun-tasks` 1471/0/0; demo 16/16; IN_PROCESS_GGUF APK builds; Qwen set-3 report committed |
| **Plan 6** | — (review plan, **ADR-075**) | **Cockpit frame + citations + System status (LANDED, JVM only).** Rail (Copilot / Vehicle / System) around the unchanged conversation surface, lock-gated; knowledge answers show their sources; status states origin, model, knowledge honestly; four audit bugs fixed | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1488/0/0; demo 16/16; floors owed |
| **OBD-UI** | — (OBD-UI plan, **ADR-076**) | **Five-destination cockpit + gauges + data-status labels + read-only diagnostics (LANDED, JVM only).** Live / Diagnostics / Trips split the former Vehicle surface under the same lock; every value states Live / Simulated / Current / Stale / Waiting / Unavailable / not available to this app; platform diagnostics state that codes are unavailable, the simulator shows labelled demo codes; Maestro flows written | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1518/0/0; demo 16/16; knowledge eval v4 26/35; floors + Maestro run owed |
| **Warnings** | — (**ADR-078**) | **Spoken citations + vehicle warnings + simulator LOW_FUEL scenario (LANDED, JVM only).** Voice answers show their sources; Diagnostics lists only warnings the car raises; every vehicle signal has a reply name | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1527/0/0; demo 16/16; device proofs + Maestro 08 owed |
| **Dashboard** | — (**ADR-079**) | **Sensor detail + health report + trip computer + service schedule (LANDED, JVM + host renders only).** Every figure comes from existing car signals, recorded trips or the driver's own entries; no OBD-II | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1569/0/0; demo 16/16; Robolectric renders; six-item rail floor owed |
| **Favourites** | — (**ADR-080**) | **Pinned signals + trip detail + trip trends (LANDED, JVM + host renders only).** Store I/O moved off the main thread; store problems and trend units localised | **not run** | no (fakes) | `./gradlew test --rerun-tasks` (commit record); demo 16/16; Pinned-section and trip-row floors owed |
| **Closure** | — (**ADR-081**) | **Trips self-gate + localised trip-history problems with backup + LFM2.5-350M run 2 (LANDED).** Model verdict unchanged (not selected, not deterministic) | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1596/0/0; demo 16/16 |
| **Fuel/range/oil** | — (**ADR-082**) | **Efficiency formula fix + vehicle range and oil level (read-only) + per-signal code tables (LANDED).** Range and oil exposure on the image is unmeasured | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1609/0/0; demo 16/16 |
| **Discovery** | — (**ADR-083**) | **Capability-discovery rung: the vendor context-binding table behind `getCapabilities()` (LANDED).** Live exposure re-verify owed to the device batch | **not run** | no (fakes) | repo JVM gate PASS (`:vehicle-integration` 171) |
| **Telemetry** | — (**ADR-084**) | **EV energy context bindings + `DrivingContext.gear`'s first real source + one shared bitmask decoder (LANDED).** EV-image re-verify owed to the device batch | **not run** | no (fakes) | repo JVM gate PASS; demo 16/16 |
| **EV shell cards** | — (**ADR-085**) | **EV battery/charge/capacity/rate reach the cockpit surfaces + R4 closures (OKF read, adapter-side DenyReason members, listener unregistration) (LANDED).** EV-image re-verify and the new section's UR-chrome floor owed to the device batch | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1636/0/0; demo 16/16 |
| **Ninth tool** | — (**ADR-086**, **ADR-087**) | **ACR-N1/O1/V1 acceptance filed; `query_vehicle_analytics` implemented, fixed (denied-on-every-call; live-read prefix), measured (set 5: set-3 tool rows 12/12, analytics routed by the matcher on a decoded read) and shipped selectable (LANDED).** | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1662/0/0; demo 16/16 |
| **Voice** | — (**ADR-088**) | **On-device speech recognition as an opt-in ASR binding (`-Paaos.asrBinding=PLATFORM_ON_DEVICE`) + recognizer failures stated, never "no speech" (LANDED).** Default stays FAKE until an ASR candidate passes ADR-058's gates; image recognizer availability owed to the device batch | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1681/0/0; demo 16/16 |
| **Profiles** | — (**ADR-089**) | **Driver profiles + activity log + automatic on-device retention (LANDED).** Rail + floors owed to the device batch | **not run** | no (fakes) | `./gradlew test --rerun-tasks`; demo 16/16 |
| **UI** | — (**ADR-090**) | **Home overview + icon rail + meaningful colour (accent ≠ verified; no alarm-red categories) (LANDED).** Rail and Home floors owed to the device batch | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1747/0/0; demo 16/16 |
| **OBD-II** | — (**ADR-091**) | **Read-only stored trouble codes through a paired ELM327 adapter (LANDED).** Image Bluetooth exposure and a real adapter owed to the device batch | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1782/0/0; demo 16/16 |
| **Pre-session** | — (**ADR-092**) | **Activity log sealed at rest; analytics answers scoped to their exact sensors on both paths; BLUETOOTH_CONNECT device audit written; lint 0 errors across all modules (LANDED).** | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1805/0/0; demo 16/16 |
| **Real models (host)** | — (**ADR-093**) | **Write grounding in the validator + decode grammar 4 + eval on normalized input (LANDED).** gemma-2-2b-it and LFM2.5-1.2B measured end to end on the host; no unasked writes; defaults unchanged | **not run** | no (llama-server on the host) | `./gradlew test --rerun-tasks` 1812/0/0; demo 16/16 (scripted), 15/16 gemma, 14/16 LFM-1.2B |
| **Host closures** | — (**ADR-094**) | **Platform property ids, tiers and units corrected; Urdu number words; the non-device recorded items closed (LANDED).** Presence of the corrected ids on the image is unmeasured | **not run** | no (fakes) | `./gradlew test --rerun-tasks` 1836/0/0; demo 16/16 |
| **Permission ACR** | — (**ADR-095**) | **NORMAL grantability, two permissions declared, platform-derived grants (LANDED).** Full post-fix gate skipped at the user's request (host memory) | **not run** | no (fakes) | targeted suites pass; last full run 1837/0/0 before the guardian fixes |
| **Urdu numbers** | — (**ADR-096**) | **Number words reference-verified; variants and diacritics (LANDED).** Not a native review | **not run** | no | `:agent:test` 243/0 |
| **Gear codes** | — (**ADR-097**) | **Gear labels use the platform's VehicleGear values (LANDED)** | **not run** | no | agent-analytics 95/0, ui-analytics 120/0, app 237/0 |
| **OBD live data** | — (**ADR-098**) | **Read-only OBD-II live-data adapter for Android head units (LANDED; not wired into the shell yet)** | **not run** | no | vehicle-integration 196/0, vehicle-integration-analytics 129/0 |
| **ACR-H1 head unit** | — (**ADR-099**) | **Driving state from speed (head unit only), OBD_ADAPTER graph origin, codes over the live link (LANDED; shell target is ADR-100)** | **not run** | no | vehicle-integration 204/0, app 238/0 |
| **Head-unit build** | — (**ADR-100**) | **`-Paaos.vehicleSource=OBD_ADAPTER`: Android 12+ head units over OBD-II (LANDED; device proof owed)** | **not run** | no | vehicle-integration 212/0, app 238/0, aaos-shell 118/0; both variants lint 0 errors |

**Why this order helps a newcomer:** Sprints 1–2 are **pure Kotlin with no Android at all** — they
build and self-verify with `./gradlew test` and never touch the emulator. You get a working,
tested, deterministic core before you ever have to think about AAOS internals. The emulator only
enters at Sprint 3; the first real in-car model only at Sprint 4.

**Sprints 10–28 are the landed post-roadmap extension ladder** (28 closed; the
**production-readiness pass** P1–P14, ADR-048 … ADR-061, has since closed too — see the paragraph
after this one — and the **sibling-app port ladder** has opened: its first rung, driving-state
awareness, landed as **ADR-062**, and the transition stream ADR-062 left owed landed as
**ADR-063** (Port 1b), which was the prerequisite for **Port 2 — the driving-mode surface lock**
(**ADR-064**, the first screen rung, landed 2026-09-29). The ladder has continued past them:
**rung 29 (ADR-065)** landed the **Open Knowledge Format intake path** into the L4 corpus — a
versioned JSON bundle format with a real consumer in the composition root, refusals that change
nothing, and document identity that makes append an upsert. It is the first rung whose subject is the
corpus's INTAKE rather than a port, a surface or a model seam, and it is the first whose origin is an
unrecorded artifact found in the working tree rather than a plan — that provenance is recorded in the
ADR rather than tidied away. **Port 3 (ADR-066)** has since landed its internal-mapping arm — the
closed `DenyReason` taxonomy in `:domain`, mapped exhaustively onto §7 with no wire change — which
implements ACR-C's option (b) as the user resolved it on 2026-09-29; **Port 3 (b) — the stated
channel (ADR-067)** then closed that rung's own honest gap (nothing in the installed app could read
the reason) by carrying it out of the chain to the shell's badge and its spoken state description;
the port's other half (ACR-D, the per-permission on-device audit) stays parked. **Update 2026-10-01: merge-day orders 2–4 are UNBLOCKED** — the user accepted all four parked ACRs (ACR-A; ACR-B with the platform-literal id scheme; ACR-D; ACR-E), filed as **ADR-070**. Nothing is implemented by the acceptance itself: discovery, the permission audit schedule and the EV/telemetry rung each land as their own rung through the normal loop, in dependency order (discovery → telemetry). What remains

parked is nothing at the ACR level: the plan's own remaining screen work (EV/telemetry cards,
diagnostics) is unblocked and now waits on its feature rungs (telemetry breadth first) per the
recorded ordering — the four ACR rulings are recorded in `docs/adr/ADR-070-port-acrs-accepted.md`. Two user-directed extension records — ADR-044 (corrective
retrieval, measured and held OFF) and ADR-045 (the shell push-to-talk seam) — landed between
planned rungs 26 and 27 without claiming their numbers. The roadmap's own sprint list
ends at Sprint 9 (§19–§27); each extension sprint exists because it closed a seam the previous
rung recorded, and each carries its own ADR under `docs/adr/` (ADR-022 … ADR-046) — read that ADR
before kicking off the sprint. The **real-SLM gate is open**: the bound model is
`gemma-2-2b-it` Q4_K_M, integrated behind the `-Daaos.demo.slm=llama-server` opt-in, with the
deterministic rungs still bound to the fake by default. Sprint 17 also **removed the Gemma 3n
fine-tuning track** (ADR-031) — it trained a base the runtime no longer binds — and
**measured the bound model live**: 13/13 envelopes parsed, 9/11 tool selection, 0/2 honest
refusal, p50 21.4 s, plus §28 demo 13/16. ADR-032 then made the envelope preamble a **versioned
artifact** and tested the obvious fix for the run's one real defect (the model encodes a refusal
as the JSON *string* `"null"`): the fix **does not work** — the defect is prompt-resistant and the
evidence points at the decode shape instead. ADR-033 then made the **decode shape** a versioned
artifact too and shipped the narrowing that actually bites (`enum` over the 8 catalog ids), giving
11/11 tool selection and 13/13 L5 on the 13-row set.

**ADR-034 is the honest coda, and the most useful sprint to read if you want to see how this repo
reasons.** It widens the refusal family from 2 rows to 8 (two rows cannot distinguish an effect
from a coin flip), makes the **eval row set a versioned axis of its own**, and replaces the single
"did it name a tool" counter with a seven-way outcome **split by consequence** — a substituted
**write** (the vehicle moved) is not a substituted **read** — plus a **declared** expectation on
every refusal row, so refusal is *scored* rather than merely observed. Then it measures the
behavioural preamble clause that was sitting unrecorded in the tree, and **refuses to ship it**:
the non-executing share stayed 0/8 in every arm, so the clause did nothing it was written to do —
and the write/read split the sprint had just built is what showed the *original* argument against
the clause ("harm rose 6 → 7") was itself an artefact. Two lessons generalise: **a metric you
haven't split can make you argue your own case wrong**, and **prompt text is now a refuted
mechanism** for refusal behaviour — the remaining lever is the model (ADR-024 §35.1). The
scorecard's SLM cell still reads `OPEN — MODEL BENCHMARK` on purpose: the selection rule is
per-candidate, and one measured candidate is evidence, not a selection — so is a *binding* still
not a *selection*, and so is a *dataset version*.

**Sprints 21–28 are the extension ladder's remaining rungs, and their order is recorded**
(ADR-036) — **21 through 27 have landed** (ADR-037, ADR-038, ADR-039, ADR-040, ADR-041,
ADR-042, ADR-046). The ladder had been drafted in
working notes marked *"awaiting user sign-off"*, so "what is next" was not answerable from the
repository; it is now. Eight rungs: an **interactive shell** — the accept/deny control that makes the
§13.2 confirmation loop finishable (21; **LANDED**, together with the memory write path and the §20
persistence control it turned out to need) — **ship-and-prove infrastructure** (the `androidTest`
harness, the first on-device proof and release packaging, 22; **LANDED** in ADR-038), the
**retrieval engine** (23; **LANDED** in ADR-039, together with the first measured embedding
candidate), **at-rest encryption** (24; **LANDED** in ADR-040 — the real cipher and the durable
wiring, with the key beside the data and that limit written down rather than left to be inferred),
**real audio I/O** (25; **LANDED** in ADR-041 — capture, playback and platform TTS are real and
JVM-proved through seam doubles, with the device audio proof deferred to rung 27 and the model
cells still benchmark-gated),
**streaming decode
& barge-in** (26; **LANDED** in ADR-042), **device proof closure** (27; **LANDED** in ADR-046 —
the §28 device transcript is committed and the real-SLM attempt is recorded whether it runs or
fails) and **refusal determinism** (28; the current push). Two ordering rules decide the
sequence. **Dependency order** is hard: retrieval precedes encryption, because encrypting a surface
that is about to grow would rebuild the work, and real audio precedes real barge-in. **Evidence
first** is the other: the pure-JVM rungs come before the rungs this host's ~1 GB of free RAM may
block, because an unverifiable rung cannot be honestly closed and a blocked rung stalls everything
queued behind it. That is also why a device proof is **deferred rather than assumed** — a rung that
cannot reach the emulator closes with its JVM gate green and its on-device proof *recorded as
deferred to rung 27*, exactly as Sprint 16 recorded `:aaos-shell`'s missing instrumented proof, and
no rung ever claims device-level success it did not measure. Rung 22 turned out **not** to need that
protocol: the emulator does run on this host (ADR-038 Background records the measured host), so its
proof is measured rather than recorded as deferred. Not every rung is a feature: 23 and 25
deliberately **select no model** (the embedding, reranker, ASR and TTS-engine cells stay `OPEN —
MODEL BENCHMARK`), and 28 is allowed to end *"not converged"* if its pre-stated ship rule is not
met. This ladder makes the app **complete and provable**, not finished.

**The production-readiness pass (P1–P14, ADR-048 … ADR-061) is the current work, and it is the
other half of that sentence.** Rung 28 closed the ladder's *scope*; the pass closes the distance
between "the rungs are done" and "this is a shippable AAOS app", with the code as the deliverable.
It is **many rungs, not one push**, because each carries its own ADR, its own tester and guardian
pass, and its own gate — and skipping that to go faster is the wrong trade for this repository.
Every phase is additive and optional-by-construction, the deterministic core and the frozen
boundaries do not move, and **nothing in the pass is a model selection** — the scorecard's cells
stay `OPEN`.

The rung→ADR mapping, corrected: **P1** ADR-048 (the mic's runtime permission — LANDED), **P2**
ADR-049 (bilingual chrome, real theme, RTL — LANDED), **P3** ADR-050 (icon, first-run surface, a11y
metadata, layout guard — LANDED; the guard proved rung 27's fix insufficient: the list measured
40dp before the §20 card was collapsed and 235.46dp after), **P4** ADR-051 (decode-progress caller,
honest turn-phase machine, stated failure), **P5** ADR-055 (MIXED resolves from content, IME send,
in-flight disable), **P6** ADR-056 (history restore, production memory writers, L2 reachability
decided), **P7** ADR-052 (model config seam, device-capable transport, platform TTS, real permission
derivation), **P8** ADR-057 (voice-confirmation closure), **P9** ADR-058 (the ASR benchmark with
pre-stated gates — no candidate yet), **P10** ADR-054 (crash surface + the driving-context
production source), **P11** a working record rather than a code rung (`MERGE_DAY_ACR_BLOCKERS.md` —
orders 2–4 parked on ACRs — four open, one resolved), **P12** ADR-059 (hardening sweep), **P13** ADR-060 (the model
transport config seam + the device-capable binding's first caller), **P14** ADR-061 (the real ASR
engine seam). The pass then yielded to the **sibling-app port ladder**: **Port 1** ADR-062
(driving-state awareness — merge-day order 1, the first port rung).

**Staged next: the sibling-app port ladder.** Five port agents + five companion skills are now
installed for the four reference apps in this host's `../other apps/` directory —
`aaos-property-bridge` (CarToolForge: capability discovery / allowlist), `aaos-driving-state`
(aaos-monitor: UX-mode driving awareness — the P10 driving-context source is its prerequisite,
already landed), `aaos-permission-tiers` (car-api-hello-world: denial-reason taxonomy),
`aaos-vehicle-telemetry` (AndroidAutomotive: EV / telemetry breadth), and `aaos-shell-screens`
(all four: the shell's vehicle-state / diagnostics surfaces, held to the P2/P3 production bar).
The agents are here; **merge-day order 1 (driving-state awareness) has since landed as
ADR-062** — each rung lands as its own ADR through the normal loop, and the screen surfaces
come after the feature rungs that supply their state. Orders 2–4 stay parked on the four ACR
decisions still open, drafted for sign-off in `docs/adr/PORT_ACR_DRAFTS.md` — the fifth, **ACR-C**,
is resolved and implemented as **Port 3 (ADR-066)**, with its stated-channel condition (condition 4)
closed by **ADR-067** on the turn's outcome rather than a live-activity carrier (the amendment is
recorded under that condition); the first screen rung's
plan (a driving-mode surface lock on ADR-062's state, gated on the listener binding its D3
names owed) is in `docs/adr/PORT_SCREEN_RUNG_PLAN.md`.

**An earlier version of this paragraph listed the wrong ADR numbers for P5–P7** (it named
ADR-052/053/054 for P5/P6/P7, which is not what the registry says) and said "seven rungs" while the
pass had already reached twelve. That is corrected above. **ADR-053 is a deliberate numeric gap** —
no such ADR was ever written, and `ADR_INDEX.md` states why it stays a gap rather than being
renumbered.

**P13 also found, and fixed, a gate that had been RED under a cached green.** The
`SlmEngineBoundaryTest` release-shell guard (ADR-046 D8) was failing on a `llama-server` mention a
P7 comment had left in `:aaos-shell`'s production sources; Gradle's up-to-date check then served a
cached pass, so P7–P12 each recorded a clean gate over a tree that was not clean. The pre-change
count was real (**1069**) but carried **one failure**. It is now fixed and the gate is
**1095 / 0 failures / 0 errors** from a `--rerun-tasks` run. **Run the full gate with
`--rerun-tasks` at a rung close** — a cached green is not a gate.

The **AAOS shell rung landed in Sprint 16** (`:aaos-shell` builds and the JVM gate is green), its
first **on-device proof landed in rung 22** (ADR-038), and rung 27 then ran the full instrumented
suite — **28 tests on the API-35 automotive image, 0 failures** — plus the **§28 transcript
16/16 on-device** with Keystore-custodied durable memory. What remains unrun is the
*device-local* SLM rung: the real-SLM device attempt **ran and failed honestly** (the Android
runtime ships no `java.net.http`, so the ADR-028 adapter needs a device-capable transport
binding — written, JVM-verified, parked to land with the device-SLM rung), and the
*device-local* SLM binding itself remains on hold: this dev host has **7.5 GB of RAM (~1.2 GB
free)**, and a multi-gigabyte model plus an AAOS emulator plus Android does not fit — but the
emulator **alone** does fit (it ran the full suite here), which is exactly why the mock rung is
provable on this host and the model rung is not. Device-rung work needs either a smaller model
or more memory.

One former architecture debt is already settled: the ADR-025 D5 ACR was accepted and the
group-read L3 read-out shape (`GroupReadOutcome`) is pinned in
`INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` §10.

**Model tip:** GLM 5.3 **Flash** is fast and cheap — great for the *implementer's* throughput. The
*guardian* is an audit role that benefits from more reasoning, so if you can, run the guardian turn
in a higher-reasoning session (GLM-5.3 non-Flash, or a higher thinking level). The ZCode guardian
inherits your session model on purpose, so you just switch models for that turn.

---

## 2. Designing the UI (with an AI mockup generator)

**When to do this:** UI is deliberately *not* an early sprint — the roadmap (§18) says never lead
with UI. You can *design mockups* anytime (it's cheap and doesn't touch the deterministic core), but
don't *build* the Compose UI until roughly **Sprint 4**, when there's an actual agent to show, and
polish it at integration. So: sketch freely now, build later.

*Status after Sprints 12–13:* a thin `:ui` module already exists — the presentation state model
(`UiState`/`UiStateMapper`) and the AAOS shell *port*, not Compose rendering. The real
Compose-for-Automotive shell is its own later rung (ADR-025 D4), gated on the Android Studio/AVD
setup in §3 — that's where this section's mockup workflow pays off.

**Tools (AI mockup generators):**

| Tool | Notes |
|---|---|
| **Google Stitch** — `stitch.withgoogle.com` | *Primary pick.* Google-made, text/image → UI, exports to Figma; the most Android-aware of the generators. |
| **Uizard** — `uizard.io` | Text/screenshot → editable mockups. |
| **Galileo AI** | Text → UI, good for quick ideation. |
| **v0** — `v0.app` | Excellent quality, but outputs React/Tailwind (web). Use it for *layout ideation only* — not as code you can import. |

**How a mockup becomes Compose:** none of these output Jetpack Compose. Treat a mockup as a
*visual spec*. Take the screenshot + a short written description, hand it to GLM in ZCode, and ask:
*"Implement this screen in Jetpack Compose for Android Automotive, following Car UI guidelines."*
GLM writes the Compose. Nothing is auto-imported.

**AAOS constraints to state in every UI prompt** (to the generator *and* to GLM):

- **Glanceable** — a driver looks for a fraction of a second, not to read.
- **Large touch targets** — aim ~**76 dp** (much bigger than the 48 dp phone minimum).
- **High contrast, minimal text**, no long scrolling lists while moving (respect
  `CarUxRestrictions`, which AAOS enforces when the car is in motion).
- Remember this is a **voice-first agent**, not a chatbot — the UI is a *thin surface*: current
  conversation state, current vehicle state, and the verification result of the last command. Keep
  it small on purpose.

---

## 3. Setting up Android Studio (step by step)

You do this part yourself once. GLM can't install software or click through the emulator wizard.

1. **Install Android Studio** (latest stable) with default options. It bundles its own JDK (JBR) and
   the SDK command-line tools — you do **not** need a separate Java install.
2. **Install the SDK pieces.** On the welcome screen: **More Actions → SDK Manager**.
   - **SDK Platforms** tab → tick a recent API (e.g. **Android 14 / API 34**). Then tick **Show
     Package Details** and, under that API, install an **Automotive** system image — **x86_64**
     (you're on Windows), e.g. *Automotive with Google Play* or *AOSP Automotive*.
   - **SDK Tools** tab → make sure **Android SDK Build-Tools**, **Android SDK Platform-Tools**, and
     **Android Emulator** are installed.
3. **Create the emulator (AVD).** **Device Manager → Add a virtual device → Automotive** category →
   pick the Automotive image you installed → Finish. **Boot it once** to confirm the AAOS launcher
   appears. Open **Extended controls (the `⋯` button) → Car data / Vhal properties** — that panel is
   how you'll set HVAC temperature, speed, gear, etc. from **Sprint 3 onward**. (Install it now;
   you won't actually use it until Sprint 3.)
4. **Point ZCode at this repo.** Open the `aaos_claude_code_setup/` folder (the one with `docs/`,
   `.zcode/`, and `AGENTS.md`) in ZCode. Confirm `/sprint` appears in the `/` menu and the eight
   agents / eight skills show up in ZCode's settings. *This folder is the project root* — all agent
   and skill paths are relative to it, so the Kotlin code must live here too (see next step).
5. **Let GLM scaffold the Gradle project here** (Prompt A in §4) — don't use Android Studio's "New
   Project" wizard for the real project. The wizard insists on making its *own* new folder, and the
   multi-module layout is exactly the architecture-specific part GLM should own. (Optional: run the
   wizard once into a throwaway folder just to *see* a known-good Automotive `AndroidManifest.xml`
   and `build.gradle.kts` for reference.)
6. **Open the same folder in Android Studio → Sync Gradle** once GLM has scaffolded it. Now you have
   the full IDE, can run tests, and (from Sprint 3) launch the app on the AVD. Android Studio and
   ZCode point at the *same folder* the whole way through — edit with GLM in ZCode, run/debug in
   Android Studio.

> One Sprint-3 detail to expect: to use the car APIs, GLM will add `useLibrary("android.car")` to
> the app module's `build.gradle.kts` and the automotive feature/permission entries to the manifest.
> You don't need to do this by hand — just recognize it when it appears in the diff.

### Building on a low-RAM host (build only what changed)

This repo's `gradle.properties` is already tuned for a ~7.4 GB machine (modest `-Xmx`, no
parallel modules, in-process Kotlin daemon, local build cache). The other half of the discipline
is *which tasks you invoke*:

- **While iterating, test the module you touched**, not the world: `gradlew :agent:test`,
  `gradlew :rag:test`, `gradlew :app:test`. Gradle's up-to-date checks + the build cache make
  the targeted run cheap, and it keeps one JVM busy instead of five.
- **Run the FULL gate (`gradlew test`) only at a rung's close** — the count goes in the ADR, and
  that is the number the ledger reconciles against.
- Avoid `gradlew build` for routine checks; it assembles everything (including the Android
  module's lint pipelines) when a `test` or a `classes` task would answer the question.

---

## 4. Your first prompt to GLM 5.3 Flash

There are two opening moves: bootstrap the build once, then run Sprint 1.

### Prompt A — bootstrap the build (paste once)

> Read `AGENTS.md` and `docs/architecture/IMPLEMENTATION_ROADMAP.md` §15–§16. Scaffold a Gradle
> (Kotlin DSL) multi-module project at the repo root: a pure-Kotlin `:domain` module and a
> `:testing` module, with dependency direction per §16 — `:domain` has zero Android, LangGraph, SLM,
> or RAG dependencies. Add the Gradle wrapper and a `libs.versions.toml` version catalog. Do **not**
> implement any domain types yet — just a buildable, empty skeleton. Run `./gradlew build` to prove
> it compiles, then stop and report exactly what you created.

Check GLM's report: a `settings.gradle.kts`, a `:domain` and `:testing` module, a Gradle wrapper,
and a green `./gradlew build`. Then open the folder in Android Studio and let it sync.

### Prompt B — Sprint 1 (the real first coding step)

Simplest: just type

```text
/sprint 1
```

That triggers the `aaos-sprint` loop (implementer → tester → guardian). If you'd rather be explicit,
paste this instead:

> Implement the First Implementation Sprint (roadmap §19), all in `:domain`, pure Kotlin. Build the
> domain models (`Vehicle`, `VehicleCapability`, `VehicleProperty`, `VehicleState`, `VehicleZone`,
> `VehicleCommand`, `VehicleCommandResult`, `VehicleEvent`, `VehicleError`, `VehiclePermission`,
> `SafetyClassification`), the `VehicleAdapter` interface, `MockVehicleAdapter`, the capability
> registry, the verification engine, and the policy engine — matching
> `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` field-for-field (`schemaVersion: Int` on every wire
> type, `UUID` ids, `Instant` timestamps, closed enums that reject unknown values). Write one unit
> test per fail-closed invariant. No LLM, no Android, no RAG, no LangGraph. Run the tests, then hand
> off to the tester and guardian.

### After GLM reports

- Read the **guardian's verdict**.
  - `CLEAR TO PROCEED` → review the code (see §5), then `/sprint 2`.
  - `ARCHITECTURE BLOCKER(S) FOUND` → let the loop route the fixes back to the implementer in a
    *separate* turn, then re-audit. Don't let fixes land in the same turn that produced them.
- If GLM ever asks to change a frozen boundary (a new `android.car` import outside
  `:vehicle-integration`, a dependency in `:domain`, a safety-critical tool, a change to a wire
  type), **stop and decide it yourself** — that's an Architecture Change Record, not a coding call.

---

## 5. Your reviewer checklist (after each sprint)

You don't have to read every line of Kotlin, but check these — they're the things the freeze cares
about most, and they're quick:

- **Tests are green.** `./gradlew test` passes. If GLM says tests pass, glance at the run output.
- **`:domain` stays pure.** No `import android.` anywhere in `:domain` (that only belongs in
  `:vehicle-integration`, and not until Sprint 3).
- **Wire types match the spec.** Every wire-boundary object has `schemaVersion: Int`; enums reject
  unknown values instead of defaulting; the field names match
  `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`.
- **No success wording without verification.** A command that wasn't verified isn't reported as
  success; `CLOSE_MATCH` is a caveat, not success.
- **The guardian actually ran** and you read its verdict — it's read-only, so it can't have quietly
  fixed anything.

---

## Quick reference

```text
/sprint            # infer the current sprint and run implement → test → audit
/sprint 1          # run a specific sprint
./gradlew build    # does it compile? (Sprint 0)
./gradlew test     # do the tests pass? (Sprints 1–2 need nothing more)
```

Key docs (all under `docs/architecture/`): `IMPLEMENTATION_ROADMAP.md` (sprint scopes, §15 module
layout, §16 dependency direction, §18 build-order rules), `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`
(exact wire types/fields), `AAOS_AI_PLATFORM_FEASIBILITY_REPORT.md` (§9 in-car SLM candidates,
§13–§14 hardware-free dev + emulator). Host/agent details are in `AGENTS.md` and
`docs/AGENT_SETUP_PARITY.md`.
