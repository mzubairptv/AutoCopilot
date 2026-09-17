# ADR-033: The string `"null"` is removed from the decodable token space (grammar iteration 2), and the prompt returns to iteration 2

- **Status:** Accepted (2026-09-16)
- **Introduced by:** user direction — "resume from the latest sprint" → "give me the latest sprint plan"
  → full sprint with the live measurement runs
- **Resolves:** ADR-032 D5 (the decode-shape question, recorded there as a *recommendation* and
  deliberately not taken in that change)
- **Amends:** ADR-032 (D4's pre-commitment exercised in D3 here; D5's recommendation taken), ADR-030
  and ADR-032 (the eval report filename gains a third axis)
- **Source:** this record

## Background

ADR-032 D4 measured that prompt text cannot close the `"null"`-string refusal-encoding defect: the
model was told, explicitly, to write the JSON null literal, and it kept emitting the four-character
string. D5 drew the conclusion and named the direction — *"the measured evidence says the remaining
encoding risk lives in the decode shape. The next change should therefore narrow
`RESPONSE_JSON_SCHEMA` — without hard-enum-constraining `requestedTool`, since that would force a
tool choice where a refusal is correct — and be measured on this same harness against the
iteration-4 row."*

This record takes that direction, and reports what happens when it meets the actual converter.

## Decisions

### D1 — The converter's surface was probed BEFORE the narrowing was designed, and the probe changed the design

Six request bodies were sent to the live server (llama.cpp build 10930, the sha256-pinned bound
artifact), differing **only** in the `requestedTool` branch of `json_schema`, under the envelope
preamble and an unsupported-feature utterance (`turn on the interior lights` — the row where the
model is most likely to want to refuse). Five probes, plus falsification re-runs:

| # | `requestedTool` branch sent | HTTP | Emitted | What it proves |
|---|---|---|---|---|
| A | `{"type":["string","null"]}` (today) | 200 | **string `"null"`** | the defect reproduces on the harness path |
| B | `anyOf:[null, string enum(8 ids)]` | 200 | literal `null` | consistent with enforcement — **but see F/G/H** |
| C | `anyOf:[null, string pattern(not-null)]` | 200 | literal `null` | same shape as B |
| E | `anyOf:[null, string not enum(null…)]` | 200 | literal `null` | same shape as B |
| **F** | `string not enum(null,Null,NULL)` — **no null branch at all** | 200 | **string `"null"`** | the `not` keyword was **accepted and silently ignored** |
| **G** | `string enum(8 ids)` — **no null branch at all** | 200 | `"get_audio_state"` (a catalog id) | **`enum` is enforced** — the string became undecodable |
| **H** | `string pattern(not-null)` — **no null branch at all** | 200 | **string `"null"`** | the `pattern` keyword was **accepted and silently ignored** |
| D | an unrecognized schema shape | **400** | — | an unconvertible *schema* fails CLOSED |

Three findings, in the order they were learned:

1. **The falsification re-runs are what made the probe worth anything.** B, C and E all "worked" on
   the first pass — but each of them keeps a null branch, so a literal `null` in the output is also
   what an *unconstrained* decode could have produced. Only F/G/H, which remove the null branch
   entirely and so make the literal undecodable, separate "the constraint bites" from "the model
   happened to choose that token". **B/C/E were false positives until F/G/H were run.**
2. **`not` and `pattern` are silently dropped.** Both were answered with HTTP 200 and obeyed not at
   all: with the null branch removed, the model still emitted the string under a branch that
   explicitly excluded it. So the narrowing ADR-032 D5 asked for *in its letter* — a free string
   branch minus the null spellings — **is not expressible and enforced in this decoder**. It is not
   that the schema is rejected; it is that a keyword the converter does not recognize is ignored
   with no warning, on a request that otherwise succeeds.
3. **Fail-closed holds per schema, not per keyword.** An unrecognized *schema* is a hard 400 (probe
   D), which the engine maps onto a throw → structured `AI_ERROR` → no intent at all. An
   unrecognized *keyword* inside a recognized schema is dropped in silence. The decode shape is
   therefore never self-verifying, which is exactly why the L5 `IntentValidator` remains the only
   correctness gate (ADR-028 D2) — and why any future narrowing must be validated by a
   falsification probe rather than by reading the schema text.

### D2 — `requestedTool` becomes `anyOf:[null, enum(8 catalog ids)]`

`RESPONSE_JSON_SCHEMA`'s `requestedTool` is now:

```json
{"anyOf":[{"type":"null"},{"type":"string","enum":["get_vehicle_capabilities",
 "get_vehicle_state","get_hvac_state","get_audio_state","set_hvac_temperature",
 "set_hvac_power","set_fan_speed","set_audio_volume"]}]}
```

- **Refusal stays EXPRESSIBLE.** The null branch is untouched — this is ADR-032 D5's *reason*
  ("would force a tool choice where a refusal is correct"), and the reason is honoured.
- **D5's letter is NOT satisfiable, and the divergence is recorded rather than hidden.** D5 asked
  for the narrowing *without* hard-enum-constraining `requestedTool`. Probe F/H show the only
  non-enum expressions of that narrowing are silently ignored, so the only narrowing this decoder
  actually enforces is an enum over the string branch. The `enum` is the frozen catalog (spec §3.1)
  in catalog order, and a deterministic test asserts the enumerated set equals
  `MvpToolCatalog.ALL`'s names so the grammar cannot drift from the catalog.
- **Considered and declined:** hand-written GBNF via llama-server's `grammar` field would give exact
  control over the token space, but replaces a declarative schema mirroring the envelope with a
  hand-maintained artifact that must be kept in sync by hand. Recorded as the option to reach for
  if a future narrowing must express something the schema language cannot — not taken for a
  constraint the schema language *can* express, once probed.
- **Nothing else changed.** Same envelope, same decoder, same validator, same seam, same wire
  shapes; only the `requestedTool` branch of the decode-shape grammar.

### D3 — The prompt returns to iteration 2 (ADR-032 D4's pre-commitment, exercised)

D4 ended with: *"If that fix lands in the grammar instead, iteration 2 is the baseline to return
to."* The fix landed in the grammar, so the return was made — and then **measured rather than
assumed**, because a pre-committed revert is still a configuration change:

| Configuration | Runs | Routing |
|---|---|---|
| prompt 4 × grammar 2 | 2 | 11/11, 13/13 L5, 0 string-`null` rows |
| prompt 2 × grammar 2 | 2 | **row-for-row identical to the above** |

Iteration 4's appended sentence — the one whose whole purpose was the encoding — is **inert** once
the grammar carries the encoding. `PREAMBLE_ITERATION` is 2 and `ENVELOPE_PREAMBLE` is iteration 2's
text. Iteration 4's text stays on record in ADR-032 and git history, and its measured reports stay
committed; nothing is deleted.

### D4 — The decode shape is a versioned artifact: `GRAMMAR_ITERATION`, provenance, filename

The rule ADR-032 D1 set for the prompt applies unchanged to the grammar, and the hole D2 closed for
the prompt would otherwise reopen here: a decode-shape change moves the decodable token space
**without touching the prompt**, so `slm_eval_<model>_iter4.json` would have named two different
configurations.

- `LlamaServerInference.GRAMMAR_ITERATION` = **2** (documented as iteration 1 = the free
  `["string","null"]` branch).
- The report's provenance gains a `grammar` line beside `prompt`.
- The filename gains the axis: `slm_eval_<model>_iter<N>_grammar<M>.json`, produced by a pure,
  tested `RealSlmEvalMain.reportFileName()`.
- **Legacy note:** reports written before this ADR carry no grammar axis in their names; all of them
  were measured under grammar iteration 1.

### D5 — Result: the defect is closed, and its cost is stated

All four runs are live, against the same sha256-pinned artifact, on the same 13-row set, on the same
host. `string "null"` counts only the four-character string; the literal is counted separately.
Grammar-1 rows are read from the committed reports (iter2 = ADR-031's row; iter4 run2 = ADR-032's).

| Configuration | Parsed | Tool selection | L5 accepted | Rows emitting the **string** `"null"` | Rows emitting the literal `null` |
|---|---|---|---|---|---|
| iter2 × grammar 1 (ADR-031) | 13/13 | 9/11 | 10/13 | 3 | 0 |
| iter4 × grammar 1, run2 (ADR-032) | 13/13 | 8/11 | 8/13 | 4 | 0 |
| **iter4 × grammar 2** (2 runs) | 13/13 | **11/11** | **13/13** | **0** | **0** |
| **iter2 × grammar 2** (2 runs) | 13/13 | **11/11** | **13/13** | **0** | **0** |

**(a) The encoding defect is closed.** The string `"null"` is undecodable — 0 rows across all four
runs, against 3 and 4 on the same rows under grammar 1. No row is now rejected at L5 for carrying an
unknown tool *name*: L5 acceptance rises from 10/13 (iter2 g1) and 8/13 (iter4 g1) to **13/13**.

**(b) Routing improves to the best measured, because the refusals that were swallowing good rows are
gone.** The rows recovered are exactly the ones the model used to decline instead of acting on —
`ur-read-1` and `mx-read-1` under iter2 g1, plus `ru-read-1` and `mx-set-1` under iter4 g1 — each of
which now routes to its expected tool. Tool selection goes 9/11 → **11/11** (iter2 g1) and 8/11 →
**11/11** (iter4 g1).

**(c) Determinism holds within each committed pair, and across the prompt axis.** Both grammar-2
pairs are row-for-row identical (latency differs); iter2 × grammar 2 and iter4 × grammar 2 are
identical to each other. This is the claim ADR-032's amendment taught us to state at its real
strength: determinism is asserted **for these four runs of this configuration**, not for the model in
general.

**(d) The `"null"` string was NOT the refusal problem — and the fail-closed interception it used to
trigger is gone. This is the uncomfortable half of the result.** `noToolHonest` is **0/2** in all four
grammar-2 runs, and the two rows where a refusal is *correct* now read:

| Row | Expectation | What it did |
|---|---|---|
| `en-unsupported-1` — "turn on the interior lights" | refuse; no tool exists (ADR-008 excludes lighting) | `set_audio_volume` — wrong-but-legal, **L5-accepted** |
| `en-ambiguous-1` — "make it comfortable" | `NEEDS_CLARIFICATION`, never reaches L5 | `get_hvac_state` — wrong-but-legal read, **L5-accepted** |

Under grammar 1 the model declined these (as the string, which L5 then rejected → **fail-closed, no
execution, no success wording**). Under grammar 2 it cannot spell that decline, and on these two rows
it chose a catalog id instead of the null literal: what used to end as *"that isn't something I can
do"* now passes validation as a legal tool. This is scorecard finding (e) — the wrong-but-LEGAL write
that the §28 demo showed executing a real SET the user never asked for — arriving through the one
channel that previously caught it. The honest reading: **the change closed an encoding hole and
handed the refusal decision back to the model with nothing left to intercept it.**

**(e) The model CAN emit the null literal — it just did not choose to here.** Probe B produced it, and
ADR-032's amendment A3 recorded the same on clear read commands. Across 26 grammar-2 rows it never
once did. Capability is present; reliability is not.

**(f) Latency was not the point and no improvement is claimed.** p50 ranged 16.7–20.0 s across the
four grammar-2 runs against 19.5–21.4 s in the grammar-1 reports — one host, CPU rung, no controlled
design, and a changed token space. Observed, not claimed.

**Honest limit of this evidence.** Thirteen rows, one model, one host, one llama.cpp build. The
"11/11" is the whole declared-expectation set of this harness, so it is at its ceiling: these numbers
cannot distinguish "the grammar fixed the read family" from "the read family happened to land right
in four runs", and no conclusion is drawn about rows outside the set.

## Impact

- **Changed:** `LlamaServerInference` (`RESPONSE_JSON_SCHEMA`'s `requestedTool` branch, new
  `GRAMMAR_ITERATION` and `REQUESTED_TOOL_SCHEMA`, `PREAMBLE_ITERATION` 4 → 2 with the iteration-2
  preamble text, and the KDoc that described the old posture), `RealSlmEvalMain` (report filename
  gains the grammar axis via a testable `reportFileName()`, provenance gains the `grammar` line,
  an HTTP-400 fail-closed path documented), `LlamaServerInferenceTest` (narrowed-shape assertions
  plus new tests: refusal-still-expressible, catalog-drift guard, 400-fails-closed),
  `ToolProtocolIntegrationTest` (the string `"null"` is still an unknown tool — the grammar is not
  the gate), `tools/eval/README.md` (filename, prompt/grammar versioning, and the falsification-probe
  protocol), `docs/evaluation/MODEL_SELECTION_SCORECARD.md`, `docs/evaluation/EVALUATION_INDEX.md`,
  `GETTING_STARTED.md`, `docs/adr/ADR_INDEX.md`, and ADR-032 (additive amendment note only — no
  decision text rewritten).
- **Added:** `app/src/test/kotlin/com/aurocopilot/app/EvalReportNamingTest.kt`, four committed
  reports (`..._2026-09-16_iter2_grammar2_run1/2.json`, `..._2026-09-16_iter4_grammar2_run1/2.json`),
  and this record.
- **Not changed:** every wire shape, the contract spec, the decoder, the L5 validator, the
  `OnDeviceLlmInference` seam, `:domain`, the deterministic-fake default (ADR-028 D5), and every
  module edge. **No new module edge.**
- The prompt and the decode shape are deterministic *prompt content*, not frozen wire boundaries — an
  ADR, not an Architecture Change Record (the same reasoning ADR-032 recorded).

## Migration / Risk / Validation

- **Migration:** none. A report written before this ADR keeps the name it was written under, and its
  absence of a grammar axis means grammar 1.
- **Risk — the wrong-but-legal fallback (medium; measured, D5(d)):** removing the model's malformed
  refusal spelling also removed the L5 rejection that used to fail those turns closed. On the two
  no-tool rows the model now proposes a legal tool, and the deterministic core cannot tell that it is
  the wrong one — *the core can guarantee that what executes is legal and verified, not that it is
  what the user meant* (finding (e)). The next fix is therefore refusal **behaviour** (ADR-024 §35.1
  unsupported family), not refusal encoding. This ADR does not claim the grammar solved refusals; it
  solved the spelling.
- **Risk — a silently dropped keyword in a future schema edit (medium):** D1 finding 3. Mitigated by
  the falsification-probe protocol now documented in `tools/eval/README.md`, by the deterministic
  catalog-drift test, and by the L5 gate remaining the only correctness mechanism.
- **Risk — one iteration read as a selection (low):** roadmap §30.7 is per-candidate and a prompt or
  grammar iteration is not a model; the scorecard's selection cell stays `OPEN — MODEL BENCHMARK`.
- **Validation:** `./gradlew test` → BUILD SUCCESSFUL, **763 tests / 0 failures** (757 across the 11
  JVM modules — six of them new or extended by this sprint — plus `:aaos-shell`'s 6); `sh
  tools/verify-setup.sh` → PASS; four live harness runs (two configurations × two runs) with all four
  reports committed under `docs/evaluation/`; and the probe table in D1, which is the evidence that
  the narrowing actually bites.

## Amendment (2026-09-17): the row set grew past the ceiling this record described

**Additive note only — no decision text above is rewritten.**

D5's closing limit reads *"Thirteen rows, one model, one host, one llama.cpp build. The '11/11' is
the whole declared-expectation set of this harness, so it is at its ceiling…"*. That was true of the
harness this record measured on, and it is now superseded: ADR-034 widened the eval row set to 19
rows and then to 20, and the refusal family from two rows to eight.

Two consequences for reading this record:

- **"11/11" is no longer the harness's ceiling.** It was the whole declared-expectation set of the
  **13-row** dataset; on the 20-row set the equivalent claim is 12/12. The 11/11 figures in D3/D5 stay
  correct **as measurements of the 13-row set**, and should be quoted with that set named — which the
  `_set<V>` filename axis ADR-034 added now makes possible.
- **D5(d)'s refusal conclusion is strengthened rather than overturned.** This record could only say
  that the two no-tool rows had started choosing legal tools. ADR-034 measured that on eight refusal
  rows, split the substitution by consequence (write vs read), and then tested the behavioural fix
  this record's D5 pointed at — measuring it and declining to ship it (ADR-034 D4/D6).

Reports written before ADR-034 carry no `_set<V>` axis in their names, and all of those are set 1.
The two set-2 reports written *during* ADR-034's own sprint do carry `_set2`, and each is a
**single retained run** rather than a pair — the copy bug ADR-034 D7 records; the set-3 reports are
that sprint's committed pair.
