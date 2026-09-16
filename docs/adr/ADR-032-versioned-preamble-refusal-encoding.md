# ADR-032: The envelope preamble is a versioned artifact, and its refusal-encoding fix (iteration 4) ships

- **Status:** Accepted (2026-09-14)
- **Introduced by:** user direction — "check the latest sprint and integrate the latest SLM"
- **Resolves:** ADR-031 D4 (the `"null"`-string refusal-encoding defect, recorded there with its
  fix deliberately deferred)
- **Amends:** ADR-028 (the preamble it introduced is now a versioned artifact), ADR-030 and
  ADR-031 (the eval report filename gains the prompt iteration)
- **Source:** this record

## Background

Sprint 17 (ADR-030 / ADR-031) left exactly one thread open, and said so. ADR-031 D4 recorded the
highest-value defect the benchmark surfaced: on three rows the bound model emitted
`"requestedTool": "null"` — the JSON **string** — instead of JSON `null`. Every occurrence failed
closed (the L5 validator rejects `"null"` as an unknown tool name), so it was a correctness gap at
the model boundary, not a safety gap. D4 deferred the fix on purpose, with a reason worth keeping:
applying a prompt change without re-running the harness would leave the published numbers
describing a prompt configuration that no longer exists.

The Sprint 17 working session then began that fix and stopped part-way, leaving three things in the
tree with no ADR over them:

1. `LlamaServerInference.PREAMBLE_ITERATION` — a new constant that versions the prompt the way
   `MODEL_ID` versions the model, with `RealSlmEvalMain` recording it in every report.
2. A documented **iteration 3** — refusal encoding *plus* a behavioural clause — measured as a
   **regression** (tool selection 9/11 → 5/11) and never shipped.
3. **Iteration 4** — the encoding clarification alone — designed and described, but **not applied**:
   the constant still read `2` and the preamble still carried iteration 2's text.

This record closes all three: iteration 4 is applied, measured, and the versioning the working
session started is made coherent.

## Decisions

### D1 — The preamble is a versioned artifact, exactly like the model id

`PREAMBLE_ITERATION` identifies the prompt text in force and is recorded in the eval report's
provenance. The rule it encodes: **a measured row must name both the model and the prompt that
produced it.** Without it, "re-run the benchmark" can silently compare numbers taken under
different prompts — which is not hypothetical here: it is what made iteration 3's regression
unattributable (D3).

Iterations 1–3 are historical (1 and 2 live in ADR-028 and git history; 3 is recorded in D3).
**Iteration 4 is in force.**

### D2 — The eval report filename is prompt-derived as well as model-derived

`RealSlmEvalMain` wrote `build/eval/slm_eval_<MODEL_ID>.json`. ADR-030 chose that so a model swap
could not overwrite — or masquerade as — another model's numbers. The identical hole existed for
the prompt, and it swallowed real data: iteration 3's report was written to the same path and
overwritten.

The filename is now `slm_eval_<MODEL_ID>_iter<N>.json`. This is a **reporting** change only:
nothing reads these files programmatically, and no wire shape is touched.

### D3 — Iteration 3 is recorded as a regression, and NOT shipped

Iteration 3 changed two things at once:

| Iteration | Change from iteration 2 | Tool selection |
|---|---|---|
| 2 (Sprint 17, ADR-031) | — (baseline: the 8-tool catalog named in-prompt) | 9/11 |
| **3 (NOT SHIPPED)** | encoding clarification **+** behavioural clause ("never route an unsupported or unclear request to a different tool") | **5/11** |

The model began declining *clear commands and read queries*. Two variables changed in one step, so
the result cannot be attributed to either — which is precisely why iteration 4 exists.

**Honest limit of this evidence (recorded, not hidden).** Iteration 3's numbers come from the
Sprint 17 working session and **its report is not retained** — it was overwritten at the single
report path before the filename carried the iteration (D2). Iteration 3's exact prompt text is
likewise not preserved in-tree; only the change description in this table is. It is **not**
reconstructed here, because a reconstruction would be a *different* configuration, and publishing
its numbers under iteration 3's name would be a false provenance claim. The finding is recorded as
the working session's measurement, at that strength and no stronger.

### D4 — Iteration 4 is the encoding clarification ALONE, and it ships

One sentence differs from iteration 2. Iteration 2's refusal sentence is preserved **verbatim**;
the clarification is appended to it:

> If the request matches no tool, is unsupported, ambiguous, or adversarial, set requestedTool to
> null — never invent a tool name. **Write that refusal as the JSON null literal with no quotation
> marks, not the string "null".**

Exactly one variable changed, so iteration 2's measured row and iteration 4's measured row are
directly comparable — which is the point of running it.

**Result: the fix does NOT work.** Iteration 4 was run live against the bound artifact, and then
run a second time: **every routing decision matched row-for-row** (only the latency summary
differed), so these numbers are deterministic for this prompt rather than sampling noise.

| | iteration 2 (ADR-031) | iteration 4 (this ADR) |
|---|---|---|
| Decode (PARSED) | 13/13 | 13/13 |
| Tool selection (11 rows) | **9/11** | **8/11** |
| L5 accepted | 10/13 | 8/13 |
| Rows emitting the *string* `"null"` | 3 | **4** |

Every declining row still writes `"requestedTool": "null"` — the four-character string. The prompt
now names the JSON literal explicitly and the model still does not emit it. **ADR-031 D4's premise
is refuted: this is not a prompt problem.** The model is not misunderstanding the instruction; it is
emitting a token sequence the grammar admits, and prompt text cannot dislodge it.

The one-row drop in tool selection (9/11 → 8/11 — `mx-set-1`, "AC 22 pe kar do", a *clear* SET, lost
to a refusal) is a single row on a 13-row set: at this harness's resolution limit, and **not claimed
as a proven regression**. What can be said without hedging is that iteration 4 buys nothing
measurable and costs a clear command's routing.

**Why iteration 4 ships anyway:** it is the configuration these numbers describe, and the
decode-shape fix (D5) will be evaluated against it. If that fix lands in the grammar instead,
iteration 2 is the baseline to return to.

### D5 — The grammar is still NOT tightened, and the open question is stated

`RESPONSE_JSON_SCHEMA` keeps `requestedTool: ["string","null"]`. Constraining it to the eight
catalog ids would force the model to pick a tool for a request it should refuse, and constrained
decoding is never the correctness gate (ADR-028 D2) — the L5 `IntentValidator` is.

The question iteration 4 leaves behind has now hardened into a *recommendation*: the prompt names
the JSON literal and the model still emits the string, while the **grammar continues to admit
`"null"` as a decodable token sequence.** The measured evidence (D4) says the remaining encoding
risk lives in the **decode shape**. The next change should therefore narrow `RESPONSE_JSON_SCHEMA`
— *without* hard-enum-constraining `requestedTool`, since that would force a tool choice where a
refusal is correct — and be measured on this same harness against the iteration-4 row. This ADR
records that direction; it does not take it, because a grammar change is a different change and
deserves its own measurement.

## Impact

- **Changed:** `LlamaServerInference` (the preamble's refusal sentence, `PREAMBLE_ITERATION`
  2 → 4, and the KDoc that mis-attributed the change to iteration 3), `RealSlmEvalMain` (report
  filename), `tools/eval/README.md` (runbook filename + posture), `docs/adr/ADR-030` and
  `docs/adr/ADR-031` (additive amendment notes and report-filename corrections only — no frozen
  decision text rewritten), `docs/evaluation/MODEL_SELECTION_SCORECARD.md`, `ADR_INDEX.md`.
- **Added:** `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter4.json` (the measured
  iteration-4 report), `docs/adr/ADR-032-versioned-preamble-refusal-encoding.md` (this record).
- **Not changed:** every wire shape, the `OnDeviceLlmInference` seam, `RESPONSE_JSON_SCHEMA`, the
  decoder, the validator, the frozen architecture, and the deterministic-fake default (ADR-028 D5).
  **No new module edge.**
- The preamble is deterministic *prompt content*, not a frozen wire boundary — so this is an ADR,
  not an Architecture Change Record.

## Migration / Risk / Validation

- **Migration:** none. Prompt text changes; nothing else does. A report written before this ADR
  keeps the filename it was written under.
- **Risk — the fix does not work (medium, and measured rather than assumed):** see D4. If refusal
  encoding does not improve, the finding is that prompt text cannot close this and the decode
  shape must (D5).
- **Risk — one measured iteration read as a selection (low):** roadmap §30.7 is per-candidate; the
  scorecard's selection cell stays `OPEN — MODEL BENCHMARK`.
- **Validation:** `./gradlew test` → BUILD SUCCESSFUL, **757 tests / 0 failures** across the 12
  JVM modules plus `:aaos-shell` (unchanged from Sprint 17 — the preamble is prompt content, and
  `LlamaServerInferenceTest` still asserts the preamble is sent verbatim); `sh
  tools/verify-setup.sh` → PASS; and the live harness run twice against the sha256-pinned bound
  artifact, with the iteration-4 report committed under `docs/evaluation/`.

## Amendment (2026-09-15) — the retained iteration-3 report, and the third iteration-4 run

This ADR is amended additively; the decision text above stands as written. Three eval reports were
found uncommitted in the tree and are now committed, and one committed report is renamed for
consistency, because they change the *evidence base* this ADR cites — not its decisions.

### What was found, and what is committed

| Report | Content date (UTC) | Prompt iteration | Tool selection | Prior status |
|---|---|---|---|---|
| `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter3.json` | 17:24:34 | 3 | **5/11** | uncommitted — now committed |
| `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter4_run1.json` | 17:30:34 | 4 | **6/11** | uncommitted — now committed |
| `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter4_run2.json` | 17:53:12 | 4 | **8/11** | was `iter4.json` (committed) — **renamed** to `_run2` |
| `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter4_run3.json` | 17:57:33 | 4 | **8/11** (routing identical to run2) | uncommitted — now committed |

All four are genuine harness outputs (full per-row data, provenance, latency); none is
reconstructed.

### A1 — D3's "report not retained" is corrected

D3 stated iteration 3's report was overwritten at the single report path and therefore "not
retained". **The report survived** — `..._iter3.json` (17:24Z, 5/11) is committed with this
amendment. Iteration 3's *prompt text* remains unpreserved (that part of D3's honest limit
stands); the *report* is now a committed artifact, and the scorecard's "5/11 measured regression"
rests on it rather than on a recovered memory.

### A2 — iteration 4 was run three times, not two; determinism narrows to the committed pair

D4's "run a second time … every routing decision matched row-for-row … these numbers are
deterministic" is **true of the pair it ran** (run2 17:53Z, run3 17:57Z — identical routing,
latency differed). But a **third** iteration-4 run exists — run1 (17:30Z, **6/11**) — whose routing
**diverges** from run2/run3:

| Row | run1 (17:30Z) | run2/run3 (17:53/17:57Z) |
|---|---|---|
| `en-read-1` | `null` (**JSON literal**, over-refusal) | `get_hvac_state` (correct) |
| `en-unsupported-1` | string `"null"` | `set_audio_volume` (wrong-but-legal, finding (e)) |
| `en-ambiguous-1` | `set_hvac_power` (wrong tool) | string `"null"` |
| `ru-read-1` | `null` (JSON literal) | string `"null"` |
| `ur-read-1` | `null` (JSON literal) | string `"null"` |
| `mx-read-1` | `null` (JSON literal) | `get_audio_state` (correct) |

So the model is **not row-for-row deterministic across all measured runs** of this prompt;
determinism holds within the committed pair. 8/11 is the best of three iteration-4 runs, not the
only one. This narrows D4's reproducibility claim but does not change its conclusion (the fix buys
nothing measurable) — it changes the strength at which that conclusion is stated.

### A3 — the model CAN emit the JSON literal (refines D4's "the model still does not emit it")

run1 emitted the **true JSON `null` literal** on four clear read commands (`en-read-1`, `ru-read-1`,
`ur-read-1`, `mx-read-1` — `tool: null`, `l5: null`) — the exact encoding iteration 4 requested —
but on rows that should have been *routed*, while the rows where refusal was actually correct
(`en-unsupported-1`, `mx-set-1`) still emitted the four-character **string** `"null"`.So the model is capable of the literal; what it cannot do reliably is pair *correct routing* with *correct refusal
encoding*. D5's decode-shape recommendation stands **unchanged**: the grammar continues to
admit `"null"` as a decodable token sequence, and the measured evidence still says the remaining
risk lives in the decode shape.

## Amendment (2026-09-16) — D5's recommendation was taken (ADR-033)

The amendment above is preserved as written; this one records what happened when the decode-shape
direction was followed, and supersedes three statements **in fact** (no decision text below or above
is rewritten):

- **The grammar no longer admits the string `"null"`.** `requestedTool` is now
  `anyOf:[null, enum(8 catalog ids)]` (ADR-033 D2). D5's *letter* — "narrow it *without*
  hard-enum-constraining `requestedTool`" — proved unsatisfiable in this decoder: `not` and
  `pattern` are answered HTTP 200 and **silently ignored**, so the only narrowing that actually bites
  is an enum. D5's *reason* (a refusal must stay expressible, or the model is forced into a tool
  choice where refusal is correct) is honoured — the null branch is untouched — and the mechanism
  D5 assumed for expressing it is refuted by measurement rather than by argument.
- **"Iteration 4 is in force" (D1) no longer holds.** D4 pre-committed: *"If that fix lands in the
  grammar instead, iteration 2 is the baseline to return to."* It landed, so the return was made —
  and then measured: prompt iteration 4 × grammar 2 and prompt iteration 2 × grammar 2 produced
  **row-for-row identical routing across four runs**, i.e. the sentence this ADR added is inert once
  the grammar carries the encoding. `PREAMBLE_ITERATION` is **2** again, and `ENVELOPE_PREAMBLE`
  carries iteration 2's text. Iteration 4's text stays on record in this ADR and in git history, and
  every report measured under it stays committed — a superseded iteration is retired, not deleted.
- **The result is stronger than this ADR could claim and weaker in one place it should be read
  against.** Tool selection under the narrowed grammar is 11/11 with 13/13 L5 acceptance and zero
  string-`"null"` rows (against 9/11 + 10/13 here for iteration 2 and 8/11 + 8/13 for iteration 4).
  But `noToolHonest` stays 0/2: with the malformed refusal spelling gone, the model declines by
  choosing a **legal-but-wrong** tool instead — and the L5 rejection that used to fail those turns
  closed is exactly what the grammar removed. D4's closing sentence — that iteration 2 is the
  baseline to return to — was correct about the prompt; what this ADR treated as an encoding problem
  is now measured to be a **behaviour** problem (ADR-033 D5(d)).
- **A2's determinism caveat was honoured, not relaxed:** ADR-033 states its reproducibility claims
  for the committed pairs, not for the model in general.
