# ADR Index

Accepted architecture decisions for the AAOS AI platform. Numbering follows the
Interface/Schema/Contract Specification §15 ("numbering continues from Phase 0.2's eleven /
Phase 0.7's fourteen").

- **ADR-001 – ADR-011** were introduced in Phase 0.2; their full substance is embedded in
  `docs/architecture/PHASE_0_2_SYSTEM_ARCHITECTURE.md`.
- **ADR-012 – ADR-014** were introduced by the Phase 0.7 audit; see
  `docs/architecture/PHASE_0.7_FINAL_CROSS_PHASE_ARCHITECTURE_AUDIT.md` (§20 Cross-Phase
  Decision Ledger for the registry, plus the referenced sections).
- **ADR-015 – ADR-017** were introduced post-freeze by the contract specification and are kept
  as standalone files in this directory (extracted verbatim from
  `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` §15).

## Registry

| ID | Title (as registered) | Substance |
|---|---|---|
| ADR-001 | AAOS target | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-002 | Vehicle abstraction | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-003 | SLM/deterministic boundary | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-004 | State/RAG/memory separation | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-005 | Fully local runtime | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-006 | Provider abstraction | `PHASE_0_2_SYSTEM_ARCHITECTURE.md`, `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` §12 |
| ADR-007 | OEM adapter strategy | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-008 | Safety-critical exclusion | `PHASE_0_2_SYSTEM_ARCHITECTURE.md`, `INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md` §3 |
| ADR-009 | Roman Urdu normalization | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-010 | Android-free domain | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-011 | Desired/current/reported/verified state | `PHASE_0_2_SYSTEM_ARCHITECTURE.md` |
| ADR-012 | LangGraph orchestration boundary | `PHASE_0.7_...AUDIT.md`, `PHASE_0.8_ARCHITECTURE_FREEZE.md` §4 |
| ADR-013 | Agentic loop limits | `PHASE_0.7_...AUDIT.md` |
| ADR-014 | Structured memory separation | `PHASE_0.7_...AUDIT.md`, `PHASE_0.4_RAG_KNOWLEDGE_MEMORY_DATA.md` |
| [ADR-015](ADR-015-schema-versioning.md) | Every cross-boundary object carries `schemaVersion` | this directory |
| [ADR-016](ADR-016-map-string-value-arguments.md) | `Map<String, Value>` argument shapes | this directory |
| [ADR-017](ADR-017-close-match-state.md) | `CLOSE_MATCH` verification state | this directory |
| [ADR-018](ADR-018-sprint-2-contract-clarifications.md) | Sprint 2 contract clarifications (VehicleZone set; §13.1 DENIED attachment + VERIFYING→EXECUTION_FAILED; VerificationRecord observation seam; :tooling test-only edge; IntentState graph; verify:NONE toleranceClass) | this directory |
| [ADR-019](ADR-019-sprint-3-surfaced-gaps.md) | Sprint 3 surfaced gaps (subscription error stream on the adapter port; whole-snapshot fail-closed getVehicleState; test-classpath edges legal both directions :tooling ↔ :vehicle-integration) | this directory |
| [ADR-020](ADR-020-sprint-6-voice-loop-clarifications.md) | Sprint 6 voice-loop clarifications (L2→L3 turn API gains an additive language channel; deterministic register-adaptive reply leg, Option A; §11 voice shapes realized in :voice until a second consumer) | this directory |
| [ADR-021](ADR-021-sprint-8-safety-module-audit-privacy.md) | Sprint 8 hardening (`:safety` L6 module: §23 security-event audit + §22 content policy, §20 Diagnostics control scope, §21 at-rest seam; emitter interpretation — tooling/agent gates consume `:safety`, domain stays pure; prove-and-seam scope, no relocation) | this directory |
| [ADR-022](ADR-022-sprint-10-executor-system-integration.md) | Sprint 10 system integration (`:tooling` CommandExecutor closes the freeze-§8 chain: policy → authorize → execute → observe → verify; ADR-021 D2's DESIGNED audit rows attach at the executor; verification-gated success wording closes ADR-020 D2's OPEN note; §28 demo on the mock-VHAL rung) | this directory |
| [ADR-023](ADR-023-sprint-11-seam-closing-hardening.md) | Sprint 11 seam-closing hardening (group-read L5 binding via `GroupReadExecutor`; §13.2 confirmation correlation in `:tooling` with the consumed-confirmation-only `confirmationSatisfied` re-drive; single-flight `CommandExecutor`; production executor-outcome→response routing in `TurnResponder.respondToCommand`) | this directory |
| [ADR-024](ADR-024-sft-dataset-track-gemma3n.md) | **Superseded by ADR-031 — its artifacts are removed from the tree; the decisions stand as history.** SFT dataset track (≥1 GB all-register Gemma 3n E2B training corpus: `SlmPromptRenderer`/`SlmOutputDecoder` format pinning, expansion-not-duplication sizing, speaker-disjoint splits + frozen-test manifest, coverage matrix, Colab/T4 + Kaggle-TPU notebook train/eval track, experiment-not-selection posture) | this directory |
| [ADR-025](ADR-025-sprint-12-composition-root-ui-demo.md) | Sprint 12 composition rung (`:app` pure-JVM composition root + `:ui` thin presentation layer with AAOS shell port; §28 16-scenario demo graduates from test transcripts to a runnable `main()` on the mock-VHAL rung; every model-backed port binds the existing deterministic fakes — real SLM/engine binding deferred to a later sprint gated on the ADR-024 scorecard) | this directory |
| [ADR-026](ADR-026-sprint-13-voice-turns-route-through-the-executor-chain.md) | Sprint 13 voice-execution routing (`VoiceTurnProcessor` gains an optional `CommandTurnProcessor` delegate; voice turns run the full freeze-§8 chain with verification-gated wording after the ASR-confidence gate; one composed instance for both channels; §28 scenario 10 executes a verified SET; no new module edge, no spec change) | this directory |
| [ADR-027](ADR-027-sprint-14-confirmation-turns-close-the-132-loop.md) | Sprint 14 confirmation turns close the §13.2 loop at the composed rung (the pending arm registers with `ConfirmationCorrelationRegistry` and carries an additive `pendingConfirmation` turn-outcome field; `processConfirmation` classifies the answer against a CLOSED exact-match set — confirm re-drives the full chain from policy, deny acknowledges, neither runs as an ordinary turn; one §13.2 authority per graph, both channels; no wire-boundary change) | this directory |
| [ADR-028](ADR-028-sprint-15-real-slm-gemma3n-binding.md) | Sprint 15 real-SLM rung (ADR-024 SFT track paused by user decision; base `gemma-3n-E2B-it` bound directly at the `LocalModelProvider` port via the `OnDeviceLlmInference` seam with a chat-template + envelope-preamble adapter; dev/eval rung binds llama.cpp `llama-server` over localhost — no native dependency in the repo; device rung (LiteRT-LM-class) stays a later, emulator-gated swap at the same seam; live decoder-rule-strict eval harness feeds the scorecard; deterministic rungs and the demo stay bound to `FakeSlmProvider` by default) | this directory |
| [ADR-029](ADR-029-sprint-16-aaos-shell-rung.md) | Sprint 16 AAOS shell rung (two-tier composition — `AuroCopilotGraph` stays the portable pure-JVM factory, `:aaos-shell` is a thin Android entry depending on `:app`; AGP 9.4.0 applied only in the new module; the JVM gate keeps its 750-test count but is no longer pure-JVM/hermetic once an AGP module joins the build; the shell holds NO android.car classpath entry — the CarService binding arrives through `:vehicle-integration`'s factory as the `:domain` `VehicleAdapter` port, keeping `:vehicle-integration` the sole android.car importer; thin CarUxRestrictions-aware Compose shell on text input; `CLOSE_MATCH` caveat fixed on the L1 badge; §28 demo + instrumented tests are PLANNED, not yet run — see the ADR's "Known deviations and follow-ups") | this directory |
| [ADR-030](ADR-030-bound-model-gemma-2-2b-it.md) | Bound SLM model swap (`gemma-2-2b-it` Q4_K_M ~1.59 GB replacing `gemma-3n-E2B-it` Q4_K_M ~2.79 GB — roughly half the footprint; pinned repo/size/sha256 in all three eval fetchers; confined to `LlamaServerInference.MODEL_ID` because the chat template still comes from the GGUF, so the engine, preamble, grammar, decoder and wire shapes are untouched; eval report filename and demo rung label made model-derived so a swap cannot leave a stale name; **a BINDING change, not a selection — no benchmark has been run, so roadmap §30.7 and the scorecard's OPEN cell are untouched**; records that the paused ADR-024 SFT track is now aimed at a superseded base without resolving it — **D3's unmeasured posture and D4's deferred question are both closed by ADR-031**) | this directory |
| [ADR-031](ADR-031-remove-gemma3n-track-benchmark-bound-model.md) | Sprint 17 completion — **Gemma 3n track removed + bound model benchmarked** (the ADR-024 artifacts — generator, Colab/Kaggle notebooks, `build_kaggle_nb.py`, `_archive/` patches, `GEMMA3N_NAN_DIAGNOSIS.md` — deleted at user direction, with the decisions retained in ADR-024 and the files recoverable from git history `92255fe`; `tools/notebooks/README.md` replaced by `tools/eval/README.md`, which keeps only the bound model's runbook and all pointers repointed; the bound `gemma-2-2b-it` Q4_K_M measured live on llama.cpp build 10930 — 13/13 PARSED, 10/13 L5, 9/11 tool selection, 0/2 honest refusal, p50 21.4 s — report committed as `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter2.json` (preamble iteration 2; the filename gained the iteration in ADR-032 D2); selection cell stays `OPEN` because one measured candidate is evidence, not a selection; the run's `"null"`-as-string refusal-encoding defect is recorded with its fix **deliberately deferred** to avoid invalidating the published row; no code change, no new module edge) | this directory |
| [ADR-032](ADR-032-versioned-preamble-refusal-encoding.md) | Versioned envelope preamble, and the refusal-encoding fix ships (closes ADR-031 D4: `PREAMBLE_ITERATION` versions the prompt the way `MODEL_ID` versions the model, `RealSlmEvalMain` records it in report provenance **and** in the filename — `slm_eval_<model>_iter<N>.json` — because iteration 3's regression report was overwritten at the old single path; iteration 3 = encoding clarification **+** a behavioural clause, **measured regression** 9/11 → 5/11 tool selection, NOT shipped, report and exact text not retained (stated as a limit, not reconstructed); iteration 4 = the encoding clarification ALONE, shipped and re-measured against iteration 2 on the same harness; `RESPONSE_JSON_SCHEMA` deliberately still admits the string `"null"`, with the decode-shape question recorded as open; deterministic prompt content, so an ADR rather than an ACR — no wire shape, seam, decoder, validator or module edge touched; **amended 2026-09-15 — iteration 3's report SURVIVED and is committed, iteration 4 was run three times (run1 17:30Z 6/11 diverges from the committed run2/run3 pair at 8/11, so "deterministic" narrows to that pair), and run1 shows the model CAN emit the true JSON-null literal (on clear reads) while still emitting the string on correct-refusal rows — D5's decode-shape recommendation unchanged**) | this directory |

## Adding a new ADR / ACR

Post-freeze boundary changes require an Architecture Change Record (freeze doc §15) with:
change / reason / problem / impact / migration / risk / validation. Once accepted by a human,
file it here as the next number and update this index.
