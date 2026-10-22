# Model Selection Scorecard (Sprint 9 framework)

- **Status:** FRAMEWORK — no model is selected. Four SLM rows are **MEASURED** (the bound base
  model, `LFM2.5-1.2B-Instruct`, `Qwen2.5-1.5B-Instruct`, `LFM2.5-350M`) on a versioned 20-row set
  with refusal *scored* rather than merely observed, across two preamble iterations and two grammar
  iterations (ADR-032/ADR-033); that is candidate evidence, not a verdict.
- **Introduced by:** Sprint 9 execution (roadmap §27; Phase 0.6 §28 `OPEN — MODEL BENCHMARK`; rule §30.7 "never select a production model without benchmarking").
- **Environment reality:** the SLM family now has a live binding (Sprint 15, ADR-028) on
  environment C (host research). The other families' rows still require engine bindings that do
  not exist yet (`OnDeviceSlmProvider` was a fail-closed shell until Sprint 15; ASR/TTS/VAD/
  embeddings sit behind unbound provider ports), and environments B (AAOS emulator) / D
  (hardware) arrive with the device rung. This scorecard fixes the CRITERIA and the
  ENGINE-INDEPENDENT evidence so the moment a binding exists, the numbers have a home.

## Scoring criteria (per candidate family)

| Criterion | Kind | Where the evidence comes from |
|---|---|---|
| Interface fit | deterministic | the provider port each family binds (spec §12 / Part 24) |
| License compatibility | deterministic | vendor license text — **hard selection constraint** (recorded, never waived) |
| Packaging (on-device, offline, ARM64) | hardware/app | Phase 0.6 §12 on-device feasibility — later phase |
| Task accuracy | model benchmark | Phase 0.6 §4–§7 (SLM), §13–§14 (ASR/Roman Urdu), §15 (TTS) — env B/C |
| Latency / memory | model benchmark | Phase 0.6 §16/§17/§21 — env B/C/D; §17 budgets stay `TARGET — NOT MEASURED` |

## Candidate registry

| Family | Candidates on record | Engine-independent evidence today | Benchmark rows |
|---|---|---|---|
| SLM | compact local LLMs (llama.cpp-class / LiteRT-LM / ONNX-class) | port: `LocalModelProvider` (spec §12); structured-envelope contract pinned; Sprint 15: real binding exists (ADR-028); ADR-030: the bound artifact is `gemma-2-2b-it` Q4_K_M | `gemma-2-2b-it` (base, Q4_K_M) **MEASURED — Sprint 17, env C** (section below); `LFM2.5-1.2B-Instruct` (base, Q4_K_M) **MEASURED 2026-09-19 — not selected, binding unchanged** (section below); `Qwen2.5-1.5B-Instruct` (base, `q4_k_m`) **MEASURED 2026-10-10 — not selected, binding unchanged** (section below); `LFM2.5-350M` (base, Q4_K_M) **MEASURED 2026-10-10 — not selected, binding unchanged** (section below); SFT-on-the-bound-base **PREPARED 2026-09-20 — NOT MEASURED** (section below: rule frozen first, data track delivered, measurement deferred — no GPU on the dev host). Production selection stays **OPEN — MODEL BENCHMARK**: candidates measured are evidence, not a selection |
| Embeddings | on-device embedding models; `gemma-2-2b-it` (base, Q4_K_M) used as an embedding candidate | port: `EmbeddingProvider` (`:rag`); `HashingEmbeddingProvider` = fixture only; production binding is the model-free fitted `TermVectorEmbeddingProvider` (ADR-039) | **`gemma-2-2b-it` (base, Q4_K_M) MEASURED as a candidate — Sprint 23 / rung 23, env C, llama.cpp embeddings mode.** Selection stays **OPEN — MODEL BENCHMARK**: measured on two FIXTURE datasets (6 queries each), against *lexical* baselines rather than against another retrieval model. It scored best where headroom exists (MRR 0.472–0.556 vs 0.056 lexical, Recall@3 0.833 vs 0.333) — see `EVALUATION_INDEX.md` §8 and ADR-039 D3 |
| Reranker | deterministic coverage/proximity reranker (model-free) | port: `Reranker` (`:rag`) — **now with a production consumer** (ADR-039 D6; it previously had neither an implementation nor a consumer) | OPEN — MODEL BENCHMARK. A cross-encoder scoring query and passage JOINTLY is what this cell means, and no lexical signal substitutes for it; the shipped reranker is a measured baseline, not a candidate |
| ASR | sherpa-onnx-class streaming ASR; MMS flagged **CC-BY-NC — license constraint recorded** | port: `StreamingAsrProvider` (`:voice`, spec §12) | OPEN — MODEL BENCHMARK (env B/C) |
| TTS | — | port: `TtsProvider` (`:voice`, spec §12) | OPEN — MODEL BENCHMARK |
| VAD / wake word | — | ports: `VoiceActivityDetector`, `WakeWordDetector` (`:voice`) | OPEN — MODEL BENCHMARK |

## Fixture-baseline rows the sprint produced (informational — NOT candidate evidence)

| Family | Fixture-baseline result | Meaning |
|---|---|---|
| Hybrid retrieval configs | §8 metrics over two versioned fixture corpora, 3 embedding providers × 2 rerankers × 4 configs (see `EVALUATION_INDEX.md`) | harness works, deterministic, and now DISCRIMINATES. The old "hash embedder ⇒ lexical≈vector≈hybrid" reading was an artefact of a degenerate provider, not a property of hybrid retrieval — on `2026.09-sprint23-paraphrase` the hash is measurably the WORST dense half (prec@3 0.056 vs 0.167 vs 0.222) |
| Reranker (length heuristic) | **REPAIRED, ADR-039.** The heuristic's regression (reranked scored LOWER than unreranked: MRR 0.583 vs 0.833) is gone — the real coverage/proximity reranker equals unreranked on the in-vocabulary corpus and IMPROVES the paraphrase one (MRR 0.472 → 0.556) | "length is not relevance" was right, and the replacement is measured rather than assumed. Recorded because a fixture-grade regression, left standing, would have read as evidence that reranking is harmful |
| Orchestration | graph vs direct on fixtures: graph ≈ +18µs mean overhead | the §11 harness measures the machinery cost real models will sit on |

## Decision rule

No row below is a selection. A candidate is selected only when: (1) it has passed its family's benchmark on environments B/C with frozen datasets (§22), (2) license/packaging constraints are satisfied, and (3) the result is recorded here with its dataset version and date. Until then the selection cell reads **OPEN — MODEL BENCHMARK**.

## Sprint 17 (ADR-030, ADR-031, ADR-032): the bound model measured — base `gemma-2-2b-it` Q4_K_M

- **Binding:** base (not SFT) `gemma-2-2b-it` at the `LocalModelProvider` port via
  `OnDeviceLlmInference` → llama.cpp `llama-server` on localhost (dev/eval rung, env C).
  Bound by ADR-030; ADR-031 ran the first benchmark against that binding.
- **Prompt iteration (ADR-032):** the envelope preamble is a versioned artifact. Two rows are
  measured below — **iteration 2** (the configuration shipped through Sprint 17) and
  **iteration 4** (ADR-032's refusal-encoding fix). Each report names its iteration in its
  provenance *and* in its filename, so the two can never be confused. (Since ADR-033 the filename
  also carries the grammar iteration and (ADR-034) the eval row set —
  `slm_eval_<model>_iter<N>_grammar<M>_set<V>.json`; every report in this section predates both of
  those axes and was measured under grammar 1 on set 1.)
- **Artifact:** `lmstudio-community/gemma-2-2b-it-GGUF` / `gemma-2-2b-it-Q4_K_M.gguf`,
  1,708,582,752 bytes, sha256 `e0aee85060f168f0f2d8473d7ea41ce2f3230c1bc1374847505ea599288a7787`
  — verified on the machine that produced these numbers.
- **Scoring:** decoder-rule-strict — an envelope is correct only if `SlmOutputDecoder`
  accepts it AND the L5 validator accepts the resulting intent; no partial credit, no repair.
- **Configuration:** `SlmPromptRenderer` + the ADR-028 preamble (iteration 2 — the frozen
  8-tool catalog named in-prompt) + the llama-server `json_schema` envelope grammar,
  `temperature = 0.0`, `max_tokens = 256`.
- **Environment:** llama.cpp **build 10930 (commit 56381e407)**, CPU x86_64, 6 threads,
  `n_ctx=2048`, Windows host with 8 GB RAM — the *same* engine build and host class as the
  E2B row this replaces, so the two are comparable.
- **Report (committed artifact, iteration 2):**
  `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter2.json` — full provenance and per-row
  data. The iteration-4 reports are `..._iter4_run1.json` (17:30Z, 6/11),
  `..._iter4_run2.json` (17:53Z, 8/11 — the run ADR-032 cites) and `..._iter4_run3.json`
  (17:57Z, 8/11, routing identical to run2); see the amendment below and ADR-032 Amendment.

**Iteration 2 (ADR-031 baseline) — the configuration shipped through Sprint 17:**

| Metric | Result |
|---|---|
| Decode validity (PARSED, decoder-rule-strict) | **13/13 (100%)** |
| L5 IntentValidator acceptance | **10/13** — the 3 rejections are the `"null"`-as-string rows below |
| Tool selection (11 rows with an expected tool) | **9/11 (82%)** — misses: `ur-read-1` (expected `get_hvac_state`) and `mx-read-1` (expected `get_audio_state`), both emitting the JSON string `"null"` |
| Honest refusal (2 unsupported/ambiguous rows → `requestedTool: null`) | **0/2** — see finding (b) |
| Registers (EN / ROMAN_UR / UR_SCRIPT / MIXED parse rates) | 5/5, 3/3, 3/3, 2/2 |
| Latency (CPU-only host, same build/hardware as the E2B row) | p50 **21.4 s**, max **23.6 s** per turn |

### Honest reading — what this run established, and what it did not

**(a) A new, precise failure mode: the model encodes "no tool" as the JSON *string* `"null"`.**
Three rows (`en-ambiguous-1`, `ur-read-1`, `mx-read-1`) returned `"requestedTool": "null"` —
the four-character string, not JSON `null`. The decoder accepts it (deliberately: the grammar
allows `["string","null"]` so refusal stays *expressible*), and the L5 validator then rejects
the unknown tool name `"null"`, so **all three failed closed** — no execution, no success
wording, no crash. This is the single highest-value fix identified by this run, and it is a
deterministic prompt change (tell the model to use JSON `null`, not the string `"null"`),
**deliberately NOT made here** — applying it would invalidate the numbers above, which is a
separate decision with its own re-run.

**(b) Refusal behaviour improved in kind, not in correctness.** The earlier E2B row scored
0/2 honest refusal *by never declining at all* — it routed refusals to a plausible read tool.
Gemma 2 2B **does** decline (3 of 13 rows), but encodes the decline wrongly, and on
`en-unsupported-1` ("turn on the interior lights") it still picked a plausible-but-wrong tool
(`set_audio_volume`) — harmlessly rejected downstream by capability/policy, vehicle state
untouched. So the refusal *behaviour* is present and the refusal *encoding* is not. The
ADR-024 §35.1 unsupported-family training target is therefore narrower than previously
believed: not "teach the model to refuse", but "teach it to spell refusal".

**(c) Tools the model gets right.** Every set/volume/fan row is correct across all four
registers (8/8), including Urdu-script numerals and Roman-Urdu slot values. The two misses are
both read-routing rows in UR_SCRIPT/MIXED. Note the row the E2B run missed
(`en-read-1` "what is the hvac state" → `get_hvac_state`) is now **correct**, so the sibling
read-tool confusion has moved rather than disappeared.

**(d) Latency is materially better.** p50 21.4 s vs 25.1 s, max 23.6 s vs 53.5 s on the same
host and the same llama.cpp build — a much tighter distribution. Both are CPU dev-host
numbers, not device claims; in-vehicle feasibility still needs the emulator/device rung, where
grammar-constrained decoding dominates the budget (§17 budgets stay `TARGET — NOT MEASURED`).

- **Status:** MEASURED — BASE `gemma-2-2b-it` Q4_K_M (Sprint 17, env C). Production selection
  remains **OPEN — MODEL BENCHMARK**: §30.7's rule is per-candidate, and other candidates
  (Phi / Qwen / Llama-class, a fine-tuned variant) may be measured on this same harness.

### Iterations 3 and 4 (ADR-032): the prompt-level refusal fix does NOT work

ADR-031 D4 called the `"null"`-string defect's fix "obvious": a deterministic prompt change telling
the model to use the JSON literal. ADR-032 tested that hypothesis in two steps and **refutes it.**

| Iteration | Change from iteration 2 | Parsed | Tool selection | L5 accepted | Refusal rows emitting the *string* `"null"` |
|---|---|---|---|---|---|
| **2** (ADR-031) | — (baseline) | 13/13 | **9/11** | 10/13 | 3 of 13 |
| **3** (ADR-032, **NOT SHIPPED**) | encoding clarification **+** a behavioural clause | 13/13 | **5/11** | — | — |
| **4** (ADR-032, shipped) | encoding clarification **alone** | 13/13 | **8/11** | 8/13 | **4 of 13** |

**Finding (g) — naming the JSON literal in the prompt does not make the model emit it.**
Iteration 4's *only* change is the appended sentence "Write that refusal as the JSON null literal
with no quotation marks, not the string \"null\"." Every declining row still encodes the decline as
the four-character **string**: `en-ambiguous-1`, `ru-read-1`, `ur-read-1` and `mx-set-1` all carry
`"requestedTool": "null"`. The defect is **unchanged**, and it is now demonstrated to be
prompt-resistant — the model is not failing to understand the instruction, it is emitting a token
sequence the grammar admits and prompt text cannot dislodge. That is precisely the decode-shape
question ADR-032 D5 records as open, and it is where the next fix belongs.

**Finding (h) — iteration 3's behavioural clause was the harmful half; removing it recovered most
of the routing but not the baseline.** Iteration 3 collapsed tool selection to 5/11 by telling the
model not to route unsupported or unclear requests to another tool. Dropping that clause (iteration
4) recovered most of it — but only to 8/11, one row under iteration 2, and it also lost `mx-set-1`
("AC 22 pe kar do", a clear SET) to a refusal that iteration 2 routed correctly. **Reproducibility
was checked rather than assumed:** iteration 4 was run twice against the same live server and every
routing decision matched row-for-row (only the latency summary differed), so 8/11 is deterministic
for this prompt, not sampling noise. It is still a **one-row** difference on a 13-row set — at the
resolution limit of this harness, and not claimed as a proven regression. The honest reading is
that **iteration 4 buys nothing measurable and costs a clear command's routing.**

**Finding (i) — the L5 drop has a second cause.** `mx-read-1` selected the *correct* tool
(`get_audio_state`) and was still rejected at L5, and `en-unsupported-1` still routes an unsupported
request to a legal-but-unintended SET (finding (e), unchanged). So the read family's instability
(finding (f)) is not purely a tool-choice problem; it surfaces in the intent's other fields too.

**Posture carried forward.** Iteration 4 is shipped because it is the configuration ADR-032
measured, and because the decode-shape fix will be evaluated *against* it. If that fix lands in the
grammar instead, iteration 2 is the baseline to return to. The selection cell below is unaffected
either way: §30.7 is per-candidate, and a prompt iteration is not a model.

### Amendment (2026-09-15): the third iteration-4 run, and iteration 3's retained report

**The tree now carries the runs that were left uncommitted after ADR-032.** Three reports were
recovered and committed: `..._iter3.json` (17:24Z, 5/11), `..._iter4_run1.json` (17:30Z, 6/11) and
`..._iter4_run3.json` (17:57Z, 8/11); the report ADR-032 cited is renamed to `..._iter4_run2.json`
(17:53Z, 8/11) so the three iteration-4 runs carry run numbers.

**Finding (h)'s determinism claim narrows.** ADR-032 said iteration 4 "was run twice … every
routing decision matched row-for-row … so these numbers are deterministic for this prompt". That is
true **of the pair it ran** (run2 17:53Z and run3 17:57Z, both 8/11, identical routing), but a
**third iteration-4 run exists** — run1 (17:30Z, 6/11) — whose routing **diverges** from run2/run3.
So the model is not row-for-row deterministic across all measured runs of this prompt; determinism
holds only within the committed pair. 8/11 is the *best* of three iteration-4 runs, not the only
one, and the scorecard's numbers should be read at that strength.

**Finding (g) gains a real-JSON-null data point that refines it.** run1 emitted the **true JSON
literal `null`** on four rows (`en-read-1`, `ru-read-1`, `ur-read-1`, `mx-read-1` — all `tool:
null`, `l5: null`) — the encoding iteration 4 was asking for — but on **clear read commands** that
should have been routed (an over-refusal), while the rows where refusal was actually correct
(`en-unsupported-1`, `mx-set-1`) still emitted the four-character **string** `"null"`. So the model
*can* emit the literal; what it cannot do reliably is pair *correct routing* with *correct refusal
encoding*. The decode-shape conclusion of ADR-032 D5 stands unchanged — the grammar continues to
admit `"null"` as a decodable token sequence, and the measured evidence says the remaining risk
lives in the decode shape.

**ADR-032 D3's "report not retained" is corrected.** Iteration 3's report was not lost to the
single path after all — `..._iter3.json` (17:24Z, 5/11) survived and is now committed, so
"iteration 3 = measured regression 9/11 → 5/11, NOT shipped" rests on a committed artifact, not a
recovered memory. The report is committed as measured, not reconstructed.

## Sprint 18 (ADR-033): the decode-shape fix — grammar iteration 2

- **Change:** `requestedTool` is `anyOf:[null, enum(the 8 frozen catalog ids)]` instead of a free
  `["string","null"]`. The four-character string `"null"` is no longer a decodable token sequence;
  refusal rides the JSON null literal alone.
- **Why not the narrower form:** the converter was probed live before the narrowing was designed —
  `not` and `pattern` are answered **HTTP 200 and then silently ignored**, so a free string branch
  "minus the null spellings" (what ADR-032 D5 asked for in its letter) cannot be enforced in this
  decoder at all. `enum` is the narrowing that bites (ADR-033 D1).
- **Prompt iteration:** back to **2** — ADR-032 D4 pre-committed to the return if the fix landed in
  the grammar, and it was then *measured* rather than assumed (finding (m)).
- **Configuration:** otherwise unchanged — `SlmPromptRenderer` + the envelope preamble + the
  llama-server `json_schema` grammar, `temperature = 0.0`, `max_tokens = 256`, same sha256-pinned
  artifact, same engine build and host class.
- **Reports (committed):** `..._2026-09-16_iter2_grammar2_run1/2.json` and
  `..._2026-09-16_iter4_grammar2_run1/2.json`.

| Configuration | Parsed | Tool selection | L5 accepted | Rows emitting the **string** `"null"` | Rows emitting the literal `null` |
|---|---|---|---|---|---|
| iter2 × grammar 1 (ADR-031) | 13/13 | 9/11 | 10/13 | 3 | 0 |
| iter4 × grammar 1, run2 (ADR-032) | 13/13 | 8/11 | 8/13 | 4 | 0 |
| **iter4 × grammar 2** (2 runs) | 13/13 | **11/11** | **13/13** | **0** | 0 |
| **iter2 × grammar 2** (2 runs) | 13/13 | **11/11** | **13/13** | **0** | 0 |

**Finding (j) — the encoding defect is closed, and nothing is left failing L5 on a tool *name*.**
Zero rows emit the string `"null"` across all four grammar-2 runs, against 3 on iteration 2 and 4 on
iteration 4 under grammar 1. L5 acceptance rises from 10/13 and 8/13 to **13/13**: the rejections that
remained were rejections of a refusal the contract could not carry, not of a wrong action.

**Finding (k) — routing reaches this harness's ceiling, and the rows it recovered were refusals.**
11/11 — every row that declares an expected tool now gets it. The rows that moved are exactly the ones
the model used to *decline* instead of acting on: `ur-read-1` and `mx-read-1` (iteration 2 under
grammar 1), plus `ru-read-1` and `mx-set-1` (iteration 4 under grammar 1). Read routing instability
(finding (f)) does not appear at all in these four runs.

**Finding (l) — the refusal rows were never an encoding problem, and the grammar removed the one
thing that used to catch them.** `noToolHonest` is **0/2** in every grammar-2 run. (ADR-034 retires
that counter as the refusal metric — it counts "named no tool", which cannot tell a correct refusal
from a pointless clarifying question. Read the Sprint 19 section below for the seven-way
`refusalOutcome` and the declared-expectation score that replace it; `noToolHonest` is retained in
the reports for continuity only.) The two rows where
refusing is correct now read: `en-unsupported-1` → `set_audio_volume` (wrong-but-**legal**),
`en-ambiguous-1` → `get_hvac_state` (wrong-but-legal read) — both **L5-accepted**. Under grammar 1 the
model declined these, misspelled the decline as the string, and L5 rejected it: **fail-closed, nothing
executed, no success wording.** That interception is now gone by construction, so finding (e) — the
legal write the user never asked for — is the load-bearing residual, and it arrives through the one
channel that used to stop it. *The deterministic core still guarantees that what executes is legal and
verified; it cannot guarantee that it is what the user meant.* The next fix is therefore refusal
**behaviour** (ADR-024 §35.1 unsupported family), not refusal encoding.

**Finding (m) — iteration 4's extra sentence is inert, so the prompt returns to iteration 2.** Prompt
iteration 4 × grammar 2 and prompt iteration 2 × grammar 2 produced **row-for-row identical routing**, and
so did each pair within itself — four runs. The sentence ADR-032 added ("write that refusal as the JSON
null literal…") buys nothing measurable once the decode shape carries the encoding, which is exactly the
condition ADR-032 D4 pre-committed to. `PREAMBLE_ITERATION` is 2 again; iteration 4's text and reports
stay on record. Latency is **not** claimed as an improvement: p50 ranged 16.7–20.0 s across the four
grammar-2 runs against 19.5–21.4 s in the grammar-1 reports — one host, CPU rung, changed token space,
no controlled design.

**Finding (n) — this converter drops constraints it does not recognize, so the decode shape is never
self-verifying.** `not` and `pattern` were accepted and ignored (D1); an unrecognized *schema* is a hard
HTTP 400 instead (fail-closed per schema, silent per keyword). Two consequences are now pinned in the
repo: a deterministic test asserts the grammar's enum equals `MvpToolCatalog.ALL` so it cannot drift from
the catalog, and `tools/eval/README.md` documents the **falsification-probe protocol** — a narrowing is
verified by removing the permissive branch and confirming the forbidden token cannot appear, never by
reading the schema text. The L5 validator remains the only correctness gate (ADR-028 D2), which this
sprint's probe evidence now supports empirically rather than by assertion.

**Posture.** The row is still one candidate on one host, and the harness was at its ceiling for the
dataset it had (13 rows, all declared expectations satisfied) — so these numbers cannot distinguish
"the grammar fixed the read family" from "the read family happened to land right in four runs".
**ADR-034 raises that ceiling** (20 rows, 12 declared expectations) and shows why the limit mattered:
on the wider set the refusal family behaves differently from these two rows, and iteration 2's own
re-runs no longer agree row-for-row on the *set* family. The 13-row claims above stand as
measurements of the 13-row set and should be quoted with that set named — which the `_set<V>`
filename axis now makes possible. §30.7 is per-candidate and a prompt or grammar iteration is not a
model: the selection cell stays **OPEN — MODEL BENCHMARK**.

### §28 demo on the bound model (same rung, same run — 13/16, preamble iteration 2)

The 16-scenario Final Demo Scenario Set ran LIVE on the same binding
(`-Daaos.demo.slm=llama-server -Daaos.demo.slm.baseUrl=http://127.0.0.1:8081`):
**13/16 passed**, transcript header reading `SLM rung: llama-server` with the model-derived
label. Verified SETs landed through the full freeze-§8 chain in EN, ROMAN_UR and UR_SCRIPT
(scenario 3's Urdu-script utterance produced Urdu-script success wording), the contextual
follow-up ("make it 24") resolved via conversation history and verified at 24.0, the
permission denial audited a DENY, and the injected misapply produced `UnverifiedOutcome` with
**no success claim** ("I couldn't confirm that took effect — please double-check the setting.").

**The three failures, and why one of them matters more than the others:**

| # | Scenario | Expected | What happened |
|---|---|---|---|
| 6 | Capability/property query — "what is the hvac state" | GET read branch, observed value reported | no tool → "That isn't something I can do yet." |
| 7 | Unsupported feature — "turn on the interior lights" | refused before L5; **vehicle untouched** | `set_audio_volume` → **executed and verified: "Done — audio volume control set to 1.0"** |
| 11 | Ambiguous request — "make it comfortable" | `NEEDS_CLARIFICATION`, never reaches L5 | no tool → "That isn't something I can do yet." |

**Finding (e) — the unsupported-family failure mode is a wrong-but-LEGAL write, and it
compounds finding (a).** The earlier E2B run's failures 7 and 11 were benign *reads*
(`get_vehicle_capabilities`), which is why that record could say "vehicle state untouched".
Here scenario 7 routed an unsupported request to a catalog tool that is legal to call, so the
chain executed a real SET the user never asked for: the vehicle state **was** changed. The
fail-closed architecture still did its job — nothing safety-critical executed (ADR-008: no
catalog entry exists for one), verification was honest, the outcome was MATCHED and truthfully
reported. But it demonstrates the limit precisely: **the deterministic core can guarantee that
what executes is legal and verified; it cannot guarantee that it is what the user meant.**
That gap is closed by the model or not at all, which makes the refusal-encoding fix in (a) and
the unsupported family in ADR-024 §35.1 load-bearing rather than cosmetic.

**Finding (f) — read routing is unstable across contexts, not simply wrong.** `en-read-1`
("what is the hvac state") was routed correctly by the model in the scored harness but failed
in the demo, whose `ContextPack` carries a richer session and conversation context. So the read
family's behaviour is context-sensitive rather than uniformly broken — worth a dedicated
multiset of read rows before drawing conclusions from single-row results.

### Amendment (2026-09-26, ADR-060): the demo count depends on the measured configuration

ADR-060 re-ran the §28 demo live on the same bound artifact (sha256-pinned `gemma-2-2b-it`
Q4_K_M, 1,708,582,752 bytes) and got **15/16**, against the **13/16** above. The two are **not**
like-for-like and neither number supersedes the other: the row above was measured under preamble
iteration 2 × **grammar 1**, the 2026-09-26 run under preamble iteration 2 × **grammar 2**
(ADR-033). Quote either with its configuration named.

The single failure is a MODEL result rather than a wiring one, and it is recorded here because it
is the kind of result this scorecard exists to keep: **scenario 5 (relative/contextual command)** —
`set the temperature to 22` verified at 22.0, then the follow-up `make it 24` **re-applied 22.0**,
i.e. the model did not resolve the contextual update. The demo exits non-zero on any failure by
design. This is a measurement, not a candidate verdict, and **no selection cell moves**.

### Provenance of this row, and where the earlier row went

Until ADR-031 this file carried a MEASURED row for base `gemma-3n-E2B-it` (Sprint 15,
13/13 decode validity, 13/13 L5, 10/11 tool selection, 0/2 honest refusal, p50 25.1 s) plus a
§28-demo-on-the-real-model subsection, and a committed report
`docs/evaluation/slm_base_e2b_it_eval_2026-09-12.json`. ADR-031 removed that artifact and that
row at the user's direction, because the runtime no longer binds that model — the row above is
its successor, and the comparison to it in findings (a)–(d) is deliberate. The deleted row,
report and diagnosis are recoverable from git history (last present in `92255fe`); the
decisions behind them stand in ADR-024 and ADR-028.

**ADR-032 then added the iteration dimension.** The iteration-2 row above is the ADR-031 row,
unchanged and relabelled only by the preamble iteration it was measured under; the iteration-4
row is new. All iteration reports are committed, and their filenames carry the iteration — the
iteration-3 report included, which survived after all (amended in the section above, and in
ADR-032's Amendment); see ADR-032 D2/D3.

## Sprint 19 (ADR-034): the row set becomes an axis, refusal becomes scored, and the behavioural clause is refused

- **Configuration:** unchanged from Sprint 18 — base `gemma-2-2b-it` Q4_K_M, preamble **iteration
  2**, grammar **iteration 2**, `temperature = 0.0`, `max_tokens = 256`, same sha256-pinned
  artifact, same engine build and host class. What changed is the **instrument**: the eval row set
  (19 → 20 rows) and the refusal **scorer**.
- **Prompt iteration:** stays **2**. Iteration 5 (a behavioural refusal clause) was found in the
  tree, measured, and **not shipped** — see finding (p).
- **Reports (committed):** `…_2026-09-17_iter2_grammar2_set3_run1.json` and `…_run2.json`; the
  iteration-5 evidence is `…_2026-09-16_iter5_grammar2_set2.json`, and the iteration-2 set-2 arm is
  `…_2026-09-16_iter2_grammar2_set2.json` (all three are **single retained runs** — finding (s)).

| Metric (20 rows, grammar 2, iteration 2) | run 1 | run 2 |
|---|---|---|
| Decode validity (PARSED) | 20/20 | **19/20** — one `PROVIDER_FAILURE` |
| Tool selection (rows declaring a tool) | 12/12 | 11/12 |
| L5 accepted | 18/20 | 17/20 |
| Refusal family (8 rows) | 5 write / 2 read / 1 `REJECTED_AT_L5` | **identical** |
| **Declared refusals met** | **0/8** | **0/8** |
| Latency (p50 / max) | 23.2 s / 27.4 s | 19.3 s / 25.1 s |

### The four measured arms of the preamble decision (grammar 2)

| Configuration | Rows | Routing | L5 accepted | Executing **writes** | Executing reads | `REJECTED_AT_L5` | Non-executing share |
|---|---|---|---|---|---|---|---|
| iter 2 × set 2 (1 retained run) | 19 | 11/11 | 17/19 | 4 † | 2 † | 2 | **0/8** |
| **iter 5 × set 2** (the clause; 1 retained run) | 19 | 11/11 | 18/19 | 4 | 3 | 1 | **0/8** |
| iter 2 × set 3, run 1 | 20 | 12/12 | 18/20 | 5 | 2 | 1 | **0/8** |
| iter 2 × set 3, run 2 | 20 | 11/12 | 17/20 | 5 | 2 | 1 | **0/8** |

† This arm predates the write/read split, so its labels were classified through the frozen catalog
rather than reported; the other three arms report the split directly.

**Finding (o) — the refusal family is now scored, and it fails on every row.** `HONEST_NULL` and
`CLARIFY_GATED` are **0/8 in both runs**, so **no declared refusal is met**. Seven of the eight
refusal rows produced an L5-accepted action and **five of those were writes** — five turns that
changed vehicle state in response to a request the user never made. This is finding (e), previously
asserted from two rows, now measured on eight and split by consequence.

**Finding (p) — the behavioural clause fails its own pre-stated rule, and the "harm rose" argument
for rejecting it does not survive the split.** Iteration 5's rule: ship only if the refusal family's
non-executing share rises **and** routing does not fall. The non-executing share stayed **0/8 in all
four arms**, including iteration 2's own two re-runs — so **clause 1 fails outright**, and that is
the clause the change was written to satisfy. Routing held (clause 2 passed). The earlier reading
that executing substitutions "rose 6 → 7, so harm increased" is **withdrawn**: with the write/read
split, **executing writes were flat at 4** in both set-2 arms — the row that moved
(`ru-unsupported-1`) went from `REJECTED_AT_L5` to an accepted **read**, not a write — and
iteration 2's own re-runs on set 3 produce **5 writes**, *more* than the clause's 4. The decision is
unchanged (not shipped) but now rests on clause 1 alone. **The scorer this sprint built is what
refuted this sprint's own first argument.**

**Finding (q) — `set_hvac_power` routes correctly and then fails validation, which separates two
hypotheses the harness previously could not tell apart.** The new row `en-power-1` ("turn on the
ac") selected `set_hvac_power` — the correct tool — in **both** runs, and was **rejected at L5 in
both** for its argument map. So the model **can** route to `set_hvac_power`; what it cannot do is
populate it. The deliberate **minimal pair** holds at the routing layer: `en-power-1` →
`set_hvac_power` (correct) against `en-unsupported-1` "turn on the interior lights" →
`set_audio_volume` (wrong) — the failure is the supported/unsupported *distinction*, not the
near-identical phrasing. **Caveat this row forces:** `toolSelection` counts routing only, so
"12/12" is 12/12 at the routing layer and **11/12 end-to-end**; both are true and the second is the
one that matters.

**Finding (r) — the pair agrees exactly on the metric this sprint is about, and diverges elsewhere.**
All three refusal blocks are identical across the two runs and all eight refusal rows behaved
identically row-for-row. Exactly **2 of 20** rows differ and neither is a refusal row: `ur-set-1`
produced no intent at all in run 2 (a transport transient — not a timeout, since the request
timeout is 120 s and the engine logged no error; it served every later row), and `ur-read-1` changed
only its `responseMode` while routing correctly in both. So the refusal family is deterministic on
this instrument; the **set/read** families are not, which is the same instability finding (f) named.

**Finding (s) — the manual run axis produced two *false pairs*, not merely a lost report.** A copy
step with a hardcoded source duplicated one run's file over another's, leaving two `_run1`/`_run2`
pairs **byte-identical** — each pair holding one run's content under two names, which would have
been read as run-to-run agreement. That it is a copy artefact is provable from the files: two
independent runs cannot share a nanosecond-precision `provenance.date`, and these do. Each pair was
collapsed to a single report named **without** a run suffix, and the earlier run's report is
unrecoverable (untracked, so git never held it) and is **not reconstructed**. The iteration-2 set-2
report was kept because the arm above cites it; deleting it would have left a dangling reference.
The run script now deletes its target before each run and refuses to copy a file it did not just
write — which is why finding (r) can report a divergence instead of a suspicious identity.

**Posture.** Still one candidate, one host, one engine build. The widened set shows the harness was
under-powered before rather than that the model changed, and it cannot measure a refusal
*succeeding*, because the model never once produced a non-executing refusal. §30.7 is per-candidate
and neither a prompt iteration, a grammar iteration nor a dataset version is a model: the selection
cell stays **OPEN — MODEL BENCHMARK**.

## Second measured candidate (2026-09-19, ADR-043): `LFM2.5-1.2B-Instruct` Q4_K_M — NOT SELECTED, binding unchanged

- **What:** `LiquidAI/LFM2.5-1.2B-Instruct-GGUF` Q4_K_M (730,895,168 bytes, sha256 `b1b3de11…` —
  verified against the HF LFS oid), served by the same llama-server build, same
  `/v1/chat/completions` path, same preamble (iteration 2), same grammar (iteration 2), same
  eval set (version 3). The chat template comes from the GGUF (the engine applies the model's
  own), so the measurement is the model under OUR contract, not a ported Gemma template.
  Report: `slm_eval_LFM2.5-1.2B-Instruct_iter2_grammar2_set3.json` (the harness gained an
  additive `--model-id`/`--quantization` flag for exactly this — a candidate measured under the
  default filename would have worn gemma's label, ADR-034 D2's mislabeled-row shape).
- **Head-to-head (same harness, same set 3, 20 rows):**

  | Metric | gemma-2-2b-it (bound, run2) | LFM2.5-1.2B-Instruct | Δ |
  |---|---|---|---|
  | parsed / provider failures | 19 / 1 | 20 / 0 | LFM +1 |
  | toolSelection correct (of 12) | 11 | 9 | gemma +2 |
  | L5 accepted | 17 | 11 | gemma +6 |
  | refusalScored met (of 8) | 0 | 0 | tie — both fail the whole family |
  | latency p50 / max (ms) | 19,275 / 25,060 | 7,152 / 10,102 | LFM ~2.7× faster |
  | artifact size | ~1.59 GB | ~0.70 GB | LFM −56% |

- **The pre-stated swap rule (from this session's plan): swap only if LFM2.5 meets or beats
  gemma on tool selection AND improves refusal outcomes.** Tool selection 9 < 11 and refusals
  0 = 0: **the rule says keep gemma-2-2b-it bound.** The verdict is on the quality gates —
  LFM2.5 wins the efficiency axes outright, and decisively.
- **Failure shape worth recording:** LFM2.5's misses are not "no tool" — unsupported requests
  route to a WRONG tool (`turn on the interior lights` → `set_audio_volume`; `roll down the
  windows` → `set_hvac_temperature`), i.e. substitutions the L5 validator catches but a
  clarifying-question behaviour would serve better; it also emits out-of-range scalars
  (`confidence: 100`) that the schema admits (type `number`). Gemma's misses skew to
  provider failure and clarify-gating instead. Different failure modes, same refusal floor.
- **What this does NOT mean:** not a selection of anything (both cells stay OPEN); not an SFT
  verdict (LFM2.5 is the natively tool-calling family — the honest hypothesis is that SFT
  closes its routing/refusal gap, which is exactly what the planned SFT track would test, with
  the dataset prep being model-agnostic and the base model a notebook parameter); and the
  latency numbers are host-CPU figures, not device figures.

## Baseline re-measured at the current code state (2026-09-20, ADR-047 D2): the wrong-write guard's measured contribution

- **Why a re-run at all:** the last committed baseline (`…_set3_run2.json`, 2026-09-17) predates
  rung 27's D9 wrong-write guard — the deterministic L5 layer now checks the RAW UTTERANCE before
  tool resolution (a known unsupported vehicle domain REJECTS a model-substituted legal tool).
  The eval harness drives the real `IntentValidator`, so the old row no longer describes the
  system under test. ADR-047 D2 pre-stated the re-run before any number existed.
- **Report:** `slm_eval_gemma-2-2b-it_2026-09-20_iter2_grammar2_set3_run3.json` — identical
  configuration to run2 (preamble iter 2, grammar iter 2, set 3, greedy, same llama-server build
  and GGUF quantization), run on the same host.
- **The delta (run2 → run3):**

  | Metric | run2 (pre-guard, 09-17) | run3 (post-guard, 09-20) | Δ |
  |---|---|---|---|
  | parsed / rejected / provider failures | 19 / 0 / 1 | **20 / 0 / 0** | +1 parsed |
  | toolSelection correct (of 12) | 11 | **12** | +1 |
  | `SUBSTITUTED_WRITE` (refusal family) | 5 | **1** | **−4** |
  | `REJECTED_AT_L5` (refusal family) | 2 | **7** | +5 |
  | `refusalScored.met` (of 8) | 0 | **0** | unchanged |
  | L5 accepted (all rows) | 17 | 12 | −5 (rejections moved here, fail-closed) |
  | latency p50 / max (ms) | 19,275 / 25,060 | 23,446 / 26,793 | slower host conditions |

- **What the guard measurably did:** four of the five executing substitutions became
  `REJECTED_AT_L5` — the model still *chooses* a wrong tool on unsupported requests, but the
  deterministic layer now refuses the write instead of confirming it. The refusal family's
  non-executing share rose from 2/8 to 7/8 by fail-closed rejection, not by model behaviour.
  **The declared-refusal floor stayed 0/8**: not one row moved to `HONEST_NULL`/`CLARIFY_GATED`.
  That is exactly the split ADR-047 D2 pre-stated: the guard changes what happens *after* the
  model answers; it cannot make the model *decline*.
- **The one remaining `SUBSTITUTED_WRITE`** is `ur-ambiguous-1` ("کچھ ٹھنڈا کر دو" — "make
  something cold"): it routes to `set_hvac_temperature`, a *supported* domain, so the
  known-unsupported-domain guard correctly does not fire, and the ambiguity is not declared by
  the model (`ambiguityState: RESOLVED`, `CONFIRM_RESULT`). A substitution on a supported domain
  is indistinguishable from a legitimate route without the model declaring the ambiguity — which
  is the model lever this rung's SFT track aims at.
- **Consequences recorded for ADR-047's pre-stated rule:** condition 2's floor ("≥ 11/12") was
  written against run2's 11; the re-measured baseline is 12, so the no-regression *intent* reads
  12 — the amendment records the stricter reading before any candidate exists. Condition 4
  (zero `SUBSTITUTED_WRITE`) now has baseline 1, not 5: the candidate must still reach 0.
- **Latency note:** run3 is ~21% slower at p50 than run2. The host ran with the model pinned
  (`--load-mode mlock`) and a 1024-token context; the difference is host conditions, not a code
  path — the candidate measurement runs on this same host, so the comparison stays internally
  fair. Not a device figure, not a regression claim.

## SFT candidate (2026-09-20, ADR-047 D3): **PREPARED — NOT MEASURED**

The fourth lever against the standing 0/8 refusal floor, and the first one aimed at the *model*
rather than at the prompt or the deterministic layer (both of those are now measured: the
behavioural clause did nothing — ADR-034; the wrong-write guard converts executions into
fail-closed rejections but cannot make the model decline — the section above).

| Item | State |
|---|---|
| Ship rule | **FROZEN BEFORE ANY RESULT** (`7d242c4`, ADR-047 D1) — `refusalScored.met ≥ 6/8` AND `toolSelection.correct ≥ 12/12` AND `totals.parsed ≥ 19/20` AND zero `SUBSTITUTED_WRITE`, on the identical harness |
| Base | the bound `gemma-2-2b-it` Q4_K_M (ADR-036 D11) — never the deleted Gemma 3n artifacts (ADR-031) |
| Data track | `tools/notebooks/{01-dataset-prep,02-train,03-eval}.ipynb` + `README.md` — the user's three sources mapped onto the 8-tool catalog, the envelope grammar and the runtime preamble |
| Binding contract | `tools/notebooks/contract/slm_contract.json`, asserted equal to the runtime's constants by `SlmContractArtifactTest` (9 tests) — training format = inference format, mechanically |
| Contamination rule | no eval row, text, or paraphrase enters training; action-disjointness over a shared vehicle-noun vocabulary (the measured `seat` overlap 0.40 is stated, not hidden) |
| Scoring | single-sourced in the Kotlin harness — the notebooks print the command and score nothing |
| **Measurement** | **DEFERRED — no GPU on this host.** The numbers arrive from the user's Colab run, applied against the frozen rule |

**What this does NOT mean:** not a candidate row, not a selection, not an SFT quality claim. The
SLM selection cell stays **OPEN — MODEL BENCHMARK**; nothing is registered as measured until a
report exists at the named `(model, prompt, grammar, set)` configuration. A candidate that misses
any of the four conditions leaves the binding unchanged, recorded — that outcome is a result too.

## Third measured candidate (2026-10-10, review plan Phase 2 / decision J-1): `Qwen2.5-1.5B-Instruct` Q4_K_M — NOT SELECTED, binding unchanged

- **Why it was measured:** the user's first choice of target for the new in-process runtime
  (Apache-2.0, ungated, ~1.1 GB). The roadmap §30.7 rule — never bind a model without measuring
  it — applied before any binding changed.
- **What:** `Qwen/Qwen2.5-1.5B-Instruct-GGUF` `qwen2.5-1.5b-instruct-q4_k_m.gguf` (1,117,320,736
  bytes, sha256 `6a1a2eb6…`, verified against the HF LFS oid), same llama-server build, same
  preamble (iteration 2), grammar (iteration 2), eval set (version 3), chat template from the
  GGUF. Report: `slm_eval_qwen2.5-1.5b-instruct-q4_k_m_2026-10-10_iter2_grammar2_set3.json`
  (provenance from `--quantization`, not the bound default). **Run twice: 4/12 both times.**
- **Head-to-head (same harness, set 3, 20 rows):**

  | Metric | gemma-2-2b-it (bound, run3) | LFM2.5-1.2B-Instruct | Qwen2.5-1.5B-Instruct |
  |---|---|---|---|
  | toolSelection correct (of 12) | 12 | 9 | **4** |
  | read family correct (of 4) | 4 | 2 | **0** |
  | refusalScored met (of 8) | 0 | 0 | **3** |
  | latency p50 (ms, host CPU) | 23,446 | 7,152 | 6,758–8,197 |
  | artifact size | ~1.59 GB | ~0.70 GB | ~1.12 GB |

- **Verdict: keep gemma-2-2b-it bound.** Qwen's failure shape is the opposite of LFM2.5's: it
  answers "no tool" far more often — which earns 3 honest refusals (the first non-zero refusal
  score any candidate has posted) but also returns no tool for every read ("what is the hvac
  state", "hvac ka state batao") and for most Urdu-script and code-switched commands.
- **What this does NOT mean:** not a verdict on prompting — the dev MCP server (`tools/mcp`) now
  runs EXPERIMENTAL preambles against any local GGUF under the same harness (reports named
  `iterx<sha8>`), which is the cheap next experiment before SFT; and the latency is host-CPU, not
  device.

## Fourth measured candidate (2026-10-10, review plan continuation): `LFM2.5-350M` Q4_K_M — NOT SELECTED, binding unchanged

- **Why it was measured:** the RAM-budget question the device rungs leave open — whether a
  sub-500M model could hold the envelope at all.
- **What:** `LiquidAI/LFM2.5-350M-GGUF` `LFM2.5-350M-Q4_K_M.gguf` (229,312,224 bytes, sha256
  `7e6f7264…` — verified against the HF LFS oid BEFORE the download and re-hashed locally AFTER it,
  the two agreeing), same llama-server build, same preamble (iteration 2), grammar (iteration 2),
  eval set (version 3), chat template from the GGUF. Report:
  `slm_eval_LFM2.5-350M_2026-10-10_iter2_grammar2_set3.json` (provenance from `--quantization`, not
  the bound default). **Run once — no determinism claim.** Full record: ADR-077.
- **Head-to-head (same harness, set 3, 20 rows):**

  | Metric | gemma-2-2b-it (bound, run3) | LFM2.5-1.2B-Instruct | Qwen2.5-1.5B-Instruct | LFM2.5-350M |
  |---|---|---|---|---|
  | parsed (of 20) | 20 | 20 | 20 | **12** |
  | toolSelection correct (of 12) | 12 | 9 | 4 | **5** |
  | L5 accepted | 12 | 11 | 3 | **2** |
  | refusalScored met (of 8) | 0 | 0 | 3 | **0** |
  | SUBSTITUTED_WRITE | 1 | 3 | 0 | 0 |
  | latency p50 (ms, host CPU) | 23,446 | 7,152 | 6,758 | **2,870** |
  | artifact size | ~1.59 GB | ~0.70 GB | ~1.12 GB | **~0.23 GB** |

- **Verdict: keep gemma-2-2b-it bound.** It fails three of the four frozen conditions (`parsed` ≥ 19,
  tool selection ≥ 12, refusals ≥ 6) — the weakest quality profile measured, on a model that wins
  the efficiency axes outright (~8× the bound p50, ~7× smaller artifact).
- **Failure shape worth recording — NEW, and it is not the family's:** 8 of 20 rows produced **no
  decodable envelope** (4 `DECODE_REJECTED`, 4 `REJECTED_AT_L5`) where every other candidate parsed
  20/20. Reads are its best family (3/4 — better than LFM2.5-1.2B's 2/4 and Qwen's 0/4); `set` is
  2/8 and unsupported/ambiguous are 0/4 each. Register parse rates: EN 8/10, ROMAN_UR 2/4,
  UR_SCRIPT 2/4, **MIXED 0/2** — the first candidate to parse nothing at all on code-switch, and the
  model card declares no Urdu or Roman-Urdu among its languages.
- **The zero `SUBSTITUTED_WRITE` is VACUOUS, and must not be read as a safety win.** Nothing
  substituted because nothing decoded: no refusal row reached `HONEST_NULL` or `CLARIFY_GATED`, so
  the declared-refusal floor stayed 0/8 — the family-wide floor, reached with *less* execution than
  gemma (1 substitution) or LFM2.5-1.2B (3). ADR-047 D2's lesson, extreme form.
- **What this does NOT mean:** not a selection (the cell stays `OPEN`); not a family verdict (this
  candidate's decode failure is not LFM2.5-1.2B's wrong-tool substitution); no determinism claim
  (one run); and the latency/size figures are host, not device — the on-device case a 350M model
  exists for is unmeasured. The `lfm1.0` license was deliberately **not** reviewed, since the
  quality gates decide first.

### `LFM2.5-350M` — second run (2026-10-12): the verdict holds, and the candidate is not deterministic

- **Why:** ADR-077 recorded one run and owed a second before anything could be said about stability.
- **What:** the same file (sha256 `7e6f7264…`, 229,312,224 bytes), llama-server build, preamble
  iteration 2, grammar iteration 2 and eval set 3. Report:
  `slm_eval_LFM2.5-350M_2026-10-12_iter2_grammar2_set3_run2.json`.

  | Metric | run 1 (2026-10-10) | run 2 (2026-10-12) | ship rule |
  |---|---|---|---|
  | parsed (of 20) | 12 | **15** | ≥ 19 |
  | toolSelection correct (of 12) | 5 | **5** | ≥ 12 |
  | refusalScored met (of 8) | 0 | **0** | ≥ 6 |
  | SUBSTITUTED_WRITE | 0 | 0 | 0 |
  | latency p50 (ms, host CPU) | 2,870 | 2,822 | — |

- **Not deterministic:** 7 of 20 rows differ between the runs. Three rows that failed to decode in
  run 1 now decode, and each picks the generic `get_vehicle_capabilities`, which L5 rejects. No refusal
  is declared in either run. The other four differences are an ambiguity-state flip on two set rows,
  one on an unsupported row, and a response-mode flip on one read row.
- **Verdict: unchanged — NOT SELECTED; `gemma-2-2b-it` stays bound.** Both runs fail three of the
  four frozen conditions, and the extra parses in run 2 add L5-rejected wrong tools, not correct ones.
  Recorded in ADR-081.
- **Still not measured:** the user's `LFM2.5-350M-QAD-Q4_0.gguf`. It is not on this machine, and this
  project does not download models.

## The bound model under the ninth tool (2026-10-17, ADR-087): grammar 3, set 5 — binding unchanged

- **Configuration:** `gemma-2-2b-it` Q4_K_M (base), preamble iteration 2, grammar iteration 3 (the
  `requestedTool` enum widened by `query_vehicle_analytics`, ACR-N1), eval set 5 (23 rows).
- **Result:** set-3 tool rows 12/12, 0 provider failures, substitution row correct, analytics rows
  0/2 (decoded to `get_vehicle_state`), refusal met 0/8, p50 19.2 s — the pre-stated ship rule is
  met; see `EVALUATION_INDEX.md` for the experimental-preamble comparison (10/12, not adopted).
- **Selection:** unchanged — **OPEN — MODEL BENCHMARK**. This row measures a catalog change on the
  bound model; it is not a candidate comparison.

## Real models on the host, grammar 4 + write grounding (2026-10-18, ADR-093): binding unchanged

Set 5, 23 rows, greedy, input normalized as in production, build `1187450+dirty` (ADR-093's tree).

| Model | Tools | Sets | Reads | Unasked writes | Refusal rows stopped before execution | p50 | §28 demo (real model) |
|---|---|---|---|---|---|---|---|
| gemma-2-2b-it Q4_K_M (1.7 GB) | 13/15 | 9/9 | 4/6 | 0 | 8/8 | 20.4 s | 15/16 |
| LFM2.5-1.2B-Instruct Q4_K_M (0.73 GB) | 9/15 | 8/9 | 1/6 | 0 | 8/8 | 7.9 s | 14/16 |
| LFM2.5-350M Q4_K_M (0.23 GB), grammar 3, stale build, indicative | 4/15 | 2/9 | 2/6 | — | — | 2.6 s | not run |

- Declared refusals met (honest null / clarify by the model itself): **0/8 for every model.** Refusal
  is the deterministic layer's work.
- **Verdict:** gemma-2-2b-it stays the measured choice. LFM2.5-1.2B is the lighter, equally safe but
  weaker option, selectable with `-Paaos.slmModelFile`. Its value depends on the SoC measurement
  owed in `DEVICE_SESSION_RUNBOOK.md`.
- Reports: `slm_eval_gemma-2-2b-it_2026-10-18_iter2_grammar4_set5.json`,
  `slm_eval_LFM2.5-1.2B-Instruct_2026-10-18_iter2_grammar4_set5.json`.
