# ADR-104 — Grounded on-device chat: the SLM answers questions from the OKF bundle, through the context graph, behind a deterministic validator

**Status:** accepted 2026-10-27 — the user asked for "chatbot functionality … use SLM for it and proper
pipelines for it, RAG, OKF"; **ACR-C1 below is accepted under the user's standing approval of ACRs
(2026-10-26)**.
**Kind:** ACR (a frozen principle is amended) + ADR.

## ACR-C1 — a second, text-only model port for grounded answers

- **Change.** The SLM may now WRITE answers to knowledge questions, through a new port,
  `TextGenerationPort` (free text), used by exactly one consumer: the grounded chat leg. Spec §12's
  `LocalModelProvider` is unchanged and remains the only port of the command path; the SLM still never
  produces a tool call, command or policy decision.
- **Reason.** Extractive answers (ADR-071) quote; they cannot explain, combine or follow up. The
  user wants a conversational assistant over the car's knowledge.
- **Problem with the frozen text.** "The SLM is for language understanding only" (freeze; Phase 0
  Refinement §2 "agent, not chatbot") forbids model-written answers outright.
- **Impact.** `:agent` (new `chat` package; a small-talk hook on the knowledge-leg port; two graph
  fixes), `:rag` (the generic-scope fix), `:app` (transports, wiring, eval), `:ui` / `:aaos-shell` (a
  "written on-device from" label), the native bridge (an empty schema = no grammar), CI (a chat gate).
  No module edge, dependency, tool, policy path or permission moves; the offline guarantee holds
  (loopback / in-process engines only).
- **Risk.** A model can write something false. Mitigated in layers: it sees only retrieved passages
  that cover the question; every answer passes a deterministic validator (form, citations, action
  claims, faithfulness per sentence, numbers, negation licensing, topic, script) or is replaced by the
  extractive quote; Urdu-script answers are not generated; a real-model eval gates every full run.
  The residual risk is stated below, not hidden.
- **Migration.** None for users: the default build (scripted model) binds no generator, and the leg
  then answers exactly as the extractive leg did. A real-model build (`LLAMA_SERVER_*`,
  `IN_PROCESS_GGUF`) writes answers with the same engine its intent path uses.
- **Validation.** Below.

## Decisions

- **D1 — The pipeline** (`GroundedChatLeg`, a `KnowledgeTurnLeg`, so the spine is unchanged and
  commands keep precedence — knowledge legs run only on no-command exits):
  1. the LangGraph-style **context graph** (`MultiSourceAgentGraph`) runs in the LIVE path for
     questions: route → vehicle / memory / OKF retrieval (hybrid + rerank) → authority reconciliation
     (the vehicle registry beats the manual) → assembled state with recent conversation lines;
  2. a **coverage gate** keeps passages that cover the question's content terms (≤ 3, numbered);
  3. the **prompt** (`ChatPromptBuilder`) states the rules the validator enforces;
  4. **generation** through `TextGenerationPort` (greedy, ≤ 160 tokens);
  5. the **validator** (`GroundedAnswerValidator`);
  6. any failure → the **extractive answer** (no generator, graph, evidence, transport, rejection, or a
     model that abstains on covering evidence). Worst case = the platform's previous behaviour.
- **D2 — The validator** rejects: no citation / out-of-range citation; an action claim (closed EN,
  Roman-Urdu and Urdu tables — the "no success wording without verification" rule made mechanical); a
  link; a prompt echo; a script other than the register's (Latin only for English / Roman Urdu — a
  Devanagari answer was measured); a sentence whose content words are mostly absent from the passage
  it cites (≥ 60 % EN, ≥ 50 % Roman Urdu, light 5-letter stemming); a number no cited passage contains;
  a denial with no negated source sentence sharing its content words; an answer sharing no substantive
  term with the question.
- **D3 — Small talk** (greetings, thanks, farewells, "who are you", "how are you") is answered from
  closed tables in three registers BEFORE the model (a new `smallTalk` hook on the leg port, called by
  the spine after confirmation handling). Exact-match only: "hello, set the temperature to 22" is a
  command; "what can you do" stays the catalog's capabilities read.
- **D4 — Urdu script is not generated** *(superseded by ADR-106: an Urdu bundle and an Urdu-aware validator)* (FALLBACK_UNSUPPORTED_REGISTER): the bundle is English, no
  deterministic check can verify a translation, and the measured model's Urdu was unreliable. Roman
  Urdu is generated and validated.
- **D5 — Two fixes the chat leg exposed.** (a) The OKF bundle writes `vehicle_scope: generic`; the RAG
  scope filter treated that literal as a different car and dropped all 63 sections from any scoped
  query — the context graph's. `GENERIC_VEHICLE_SCOPE` is now unscoped (filter and registry check).
  (b) Evidence flagged as suspected prompt injection is dropped inside the graph (with a disclosure)
  so a model downstream never sees it. The graph's router also sends every question-shaped utterance
  down a knowledge route (the marker list missed "how is …").
- **D6 — Honest UI.** A model-written answer's citation line reads "Written on-device from: …";
  `UiReply.generated` cannot be set without sources.
- **D7 — Engines.** `chatGenerator` derives from `SlmBinding`: FAKE → none; `LLAMA_SERVER_DEVICE/JVM` →
  `LlamaServerTextGeneration` (HttpURLConnection, loopback, no `json_schema`); `IN_PROCESS_GGUF` → the
  same loaded model via `generateText` (native bridge: empty schema skips the grammar sampler). An
  explicit override wins (tests, eval).

## Validation

- `:agent` 264, `:app` 247, `:rag` 110, `:ui`, `:aaos-shell`, `:testing` green. New: `GroundedChatTest`
  (every validator rule, small talk, prompt, every leg outcome), `ChatGraphChangesTest`,
  `GroundedChatWiringTest` (composed graph + shipped bundle: grounded answer; action claim rejected →
  quote; engine down → quote; small talk + a command still verified; unanswerable never reaches the
  engine; default build unchanged), the generic-scope test, `UiReplyGeneratedTest`.
- **Real model, local** (gemma-2-2b-it Q4_K_M, llama.cpp, chat-eval-v1, report
  `docs/evaluation/chat_eval_gemma-2-2b-it_2026-10-27_chat-eval-v1.json`): written 15/28, first source
  right 13/15, answered from the bundle (written or quoted) 26/28; unanswerable grounded 0/6,
  live-state from documents 0/2, action claims shown 0; p50 ≈ 5 s on the dev laptop. The first
  validator draft showed 26/28 written but several wrong answers (a formula from another passage, an
  off-topic answer, a Devanagari answer, an unlicensed "cannot"); D2's faithfulness checks were
  added from that reading.
- CI: `ai-eval` now runs `ChatEvalMain` and `chat_gate.py` (TEST_PLAN §6.2, frozen thresholds; the QA
  report carries the gate); `RealSlmAttemptDeviceTest` asks one bundle question from the emulator
  through the device transport.

## Not claimed

- **A faithful-looking misreading is not caught:** "AuroCopilot cannot confirm a change" (row
  `en-change-confirmed`) is built from a real source sentence about failed read-backs. It stays visible
  in every report.
- The native free-text path is not compiled in CI (the in-process engine is an opt-in build) and has
  not run on a device.
- The default build still binds the scripted model (roadmap §30.7 / ADR-058): chat answers are
  model-written only on a real-model build; the default answers with the extractive quote.
- Urdu wording added here is agent-reviewed, not native-reviewed.
