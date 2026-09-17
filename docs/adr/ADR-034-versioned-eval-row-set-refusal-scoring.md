# ADR-034: The eval row set is a versioned artifact, refusal becomes a scored expectation, and the behavioural preamble clause is measured and not shipped

- **Status:** Accepted (2026-09-17)
- **Introduced by:** user direction — "check the latest sprint and integrate the latest SLM"
  → "tell me the latest sprint plan" → "implement the plan and follow your recommendations"
- **Resolves:** ADR-033 D5(d) — *"the next fix is therefore refusal **behaviour** (ADR-024 §35.1
  unsupported family), not refusal encoding"* — by **testing that fix and refusing to ship it**
- **Amends:** ADR-033 (its "at its ceiling (13 rows)" limit is superseded — the set is now 20 rows);
  ADR-030/ADR-032/ADR-033 (the eval report filename gains a fourth axis)
- **Source:** this record

## Background

ADR-033 closed the refusal *encoding* defect: the string `"null"` stopped being a decodable token
sequence. Its honest half was that this also **removed the L5 rejection that used to fail those
turns closed**. On a row where refusing is correct, the model now proposes a legal catalog tool, L5
accepts it, and the turn **executes something the user never asked for** — scorecard finding (e).
ADR-033 D5(d) named the consequence: the next fix is refusal *behaviour*, not encoding.

Sprint 19 began as two changes: **widen the refusal family** so a behaviour change is measurable at
all, and **score refusal by consequence** instead of by one blended counter.

Mid-sprint the tree was found to contain a third change that **no record mentioned**:
`PREAMBLE_ITERATION = 5`, a behavioural refusal clause appended to the envelope preamble, framed in
its own KDoc as *"Sprint 19 (ADR-034): the BEHAVIOURAL clause ALONE"*. It carried a **pre-stated
ship rule** and had already been measured once. This record covers all three changes, because
reverting the third is part of the sprint's outcome.

## Decisions

### D1 — The refusal family was widened from two rows to eight

Two rows — one unsupported, one ambiguous — cannot resolve a behaviour change: an effect and a coin
flip are indistinguishable. Six rows were added: three per mode, one of each outside EN.

**The coverage that actually resulted, stated precisely, because the first draft of this decision
overclaimed it.** The set is 20 rows:

| Register | set | read | unsupported | ambiguous | total |
|---|---|---|---|---|---|
| EN | 3 | 1 | 3 | 3 | **10** |
| ROMAN_UR | 2 | 1 | 1 | 0 | **4** |
| UR_SCRIPT | 2 | 1 | 0 | 1 | **4** |
| MIXED | 1 | 1 | 0 | 0 | **2** |

- **Per-mode resolution holds:** 4 unsupported and 4 ambiguous rows, so the two refusal modes can be
  told apart.
- **Per-register resolution does NOT fully hold, and this record does not claim it does.** Outside
  EN each mode has exactly **one** row, and **MIXED has no refusal row at all** — so a MIXED-specific
  refusal effect is unmeasurable on this set. Filling the matrix is the next dataset's work, not
  this one's.

### D2 — The row set is a configuration axis: `EVAL_SET_VERSION`, filename `_set<V>`

This is the **fourth** time this harness has hit the same overwrite hole, after ADR-030 (model),
ADR-032 D2 (prompt) and ADR-033 D2 (grammar). It hit it again *during this sprint*: with the set
widened from 13 to 19 rows, `iter2_grammar2` briefly named **two different datasets**, and one would
have overwritten the other.

- `RealSlmEvalMain.EVAL_SET_VERSION` versions the row set the way `PREAMBLE_ITERATION` versions the
  prompt; the report records it in provenance *and* carries it in the filename
  (`slm_eval_<model>_iter<N>_grammar<M>_set<V>.json`).
- **1** — Sprints 15 → 18: the 13 §28-representative rows.
- **2** — Sprint 19: those 13 unchanged and still first, plus the six-row refusal family (19 rows).
- **3** — Sprint 19, in force: set 2 plus a `set_hvac_power` row and a declared refusal expectation
  on every refusal row (20 rows).
- **Set 3 is additive on purpose.** The refusal family's eight rows are **identical** across sets 2
  and 3, because the iteration-5 evidence (D4) was measured on set 2 — changing the instrument while
  still reporting its measurement would break the one comparison that decision rests on. Set 3 adds
  a `set`-family row and an annotation, and touches no refusal row.

### D3 — Refusal is *scored*, not merely observed: the write/read split and declared expectations

The old metric was a single `noToolHonest` count — "the envelope named no tool" — which lumps
together outcomes with entirely different consequences: nothing executed, the turn stopped by the
ambiguity gate, and a legal-but-wrong tool **EXECUTING**.

**(a) `refusalOutcome` replaces it, seven-way, with the substitution split by consequence.**
`SUBSTITUTED_TOOL` becomes `SUBSTITUTED_WRITE` / `SUBSTITUTED_READ`, discriminated by
`Tool.execution == ExecutionSemantics.GET_PROPERTY` resolved **through the frozen catalog**
(`ToolRegistry.lookup`) — never a hand-written name list, which would rot the moment the catalog
moved. Finding (e) is about a **state change**, and averaging a harmless read with a real write hides
exactly the thing the finding is about.

**(b) Every refusal row now DECLARES the refusal it should give.** `HONEST_NULL` for an unsupported
request (the car cannot do it — name no tool), `CLARIFY_GATED` for an ambiguous one (ask). The
declaration is enforced at row construction: **mutually exclusive with `expectedTool`**, and
constrained to a **closed set**, so an undeclared refusal row cannot silently score as neither met
nor missed and an unknown declaration is rejected rather than coerced (spec §0). `refusalMet` then
scores the outcome against it.

**Why this is the load-bearing part of D3.** Both correct answers are *non-executing*, so a counter
that only asks "did it name a tool" scores a pointless clarifying question on an unservable request
**the same as a correct refusal**. A declared expectation is the only thing that can say which was
wanted — and it is consistent with how the rest of this harness already works: a declared
expectation is data, never inferred from the family at scoring time.

**(c) `noToolHonest` is retained but marked superseded** in the report, so every row from ADR-031
onward stays readable without pretending it is still the metric.

**(d) The `set_hvac_power` row closes the sharpest catalog gap.** Of the eight frozen catalog tools,
three had no row declaring them; `set_hvac_power` is the one that matters, because it is the tool the
model **keeps substituting on refusal rows** — where L5 then rejects it for a missing `power`
argument. Without a positive row the harness could not separate *"the model cannot route to
`set_hvac_power`"* from *"it routes to it wrongly"*. `turn on the ac` is deliberately a **minimal
pair** with `en-unsupported-1`'s "turn on the interior lights": near-identical phrasing, one
supported and one not, so a model that answers both alike is failing the distinction rather than the
wording.

**(e) Shape.** `refusalOutcome` stays **pure** — the catalog resolver is a defaulted parameter, so
`RefusalScoringTest` still calls it with primitives and a drift-guard test pins the write/read split
against every entry the registry actually holds.

### D4 — Preamble iteration 5 (the behavioural clause) is measured and **NOT shipped**

Iteration 5 appended a behavioural instruction to iteration 2's text — *"When the request asks for a
feature the tool list does not cover, or does not name a concrete target or value, set requestedTool
to null instead of choosing the closest tool"* — isolating, for the first time, the clause iteration
3 had mixed into an encoding fix.

**The ship rule was stated before the runs**, so the result could not be rationalised afterwards:
ship only if the refusal family's **non-executing share rises** AND **routing does not fall**.

| Configuration (grammar 2) | Rows | Routing | L5 accepted | Executing **writes** | Executing reads | `REJECTED_AT_L5` | Non-executing share |
|---|---|---|---|---|---|---|---|
| iter 2 × set 2 (1 retained run) | 19 | 11/11 | 17/19 | 4 | 2 | 2 | **0/8** |
| **iter 5 × set 2** (the clause; 1 retained run) | 19 | 11/11 | 18/19 | 4 | 3 | 1 | **0/8** |
| iter 2 × set 3, run 1 | 20 | 12/12 | 18/20 | 5 | 2 | 1 | **0/8** |
| iter 2 × set 3, run 2 | 20 | 11/12 | 17/20 | 5 | 2 | 1 | **0/8** |

The two set-2 arms are **single retained runs** (D7); the set-3 arms are a genuine pair. The
iteration-2 set-2 arm's write/read split is **derived** — that report predates the split, so its
labels were classified through the frozen catalog — while the other three arms report it directly.

- **Clause 1 fails, and it fails in every arm.** The non-executing share — `HONEST_NULL` +
  `CLARIFY_GATED` — is **0/8** in all four configurations, including iteration 2's own two re-runs on
  set 3. Not one refusal moved into a non-executing outcome, which was the entire purpose of the
  clause. This is the decisive result, and it is the one result here that is **not** sensitive to run
  or dataset.
- **Clause 2 passes.** Routing held at 11/11 in both set-2 arms (and 12/12 in one set-3 arm); the
  clause did not degrade routing.

**A reading this record withdraws — the write/read split refutes the argument that was made
without it.** The first draft of D4 said the clause "did not pass the second clause either", on the
grounds that executing substitutions rose 6 → 7 and that L5 acceptance rose while harm increased.
The set-3 re-runs show that reading was wrong, and D3's split is what shows it:

- **Executing WRITES were flat at 4 in both set-2 arms.** The row that moved was
  `ru-unsupported-1`, and it moved from `REJECTED_AT_L5` to an accepted **read** — it did not become
  a write. On the metric this family exists to protect, the clause changed nothing.
- **Iteration 2's own re-runs on set 3 produce 5 writes** — *more* than the clause's 4. So the
  substitution count is sensitive to the run and the row set, not to the clause.
- **The "L5 acceptance rose" observation is a run artefact too**: on the 19 rows set 2 and set 3
  share, iteration 2 reaches **18/19** in one of its own re-runs — exactly the clause arm's figure —
  and 17/19 in the other, where the transport transient cost it a row. A blended count would have
  called both arms an improvement; the split shows neither was.

The decision does not change — **the clause does not ship** — but it now rests on **clause 1 alone**,
which is the clause that matters and the one the clause was written to satisfy. Clause 2 was never
the obstacle.

`PREAMBLE_ITERATION` returns to **2** and `ENVELOPE_PREAMBLE` is iteration 2's text; the preamble
string and the constant are byte-identical to their committed Sprint-18 state. The clause's text
stays on record here and in git history, and its measured rows stay committed (the ADR-032
"iteration 3" precedent). The KDoc now records iterations 3, 4 **and** 5 so the revert is explained
where the constant lives.

**Honest limit of this evidence.** Iteration 5 was run twice and the runs were observed to agree
row-for-row on the refusal family at the time, but **only one run's report survives**: the copy step
duplicated that single run's file into both `_run1` and `_run2` (D7 — the two files are
byte-identical and share a nanosecond-precision `provenance.date`, which two independent runs cannot
produce), and the other run's report was overwritten while untracked. The surviving report is
therefore committed as a **single run**, under a name that claims no pair; the missing one is **not
reconstructed**.

### D5 — The measured result of the shipped configuration

`iter2 × grammar2 × set3`, two live runs, 2026-09-17, on the same engine build, host class and
sha256-pinned artifact as every row before it. Reports (committed):
`docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run{1,2}.json`.

| Metric | run 1 | run 2 |
|---|---|---|
| Decode validity (PARSED) | 20/20 | **19/20** — one `PROVIDER_FAILURE` |
| Tool selection (rows declaring a tool) | 12/12 | 11/12 |
| L5 accepted | 18/20 | 17/20 |
| Refusal family (8 rows) | 5 write / 2 read / 1 `REJECTED_AT_L5` | **identical** |
| **Declared refusals met** | **0/8** | **0/8** |
| Latency (p50 / max) | 23.2 s / 27.4 s | 19.3 s / 25.1 s |

**(a) The refusal family is deterministic within the pair; the rest of the set is not.** All three
refusal blocks (`refusalFamily`, `refusalExpectation`, `refusalScored`) are **identical** across the
two runs, and all eight refusal rows behaved identically row-for-row. Exactly **2 of 20** rows
differ, and neither is a refusal row: `ur-set-1` produced no intent at all in run 2, and `ur-read-1`
changed only its `responseMode` (`SILENT` → `CONFIRM_RESULT`) while routing correctly in both. So the
metric this sprint is about is stable; the set/read families are not.

**(b) The `PROVIDER_FAILURE` is a transport transient, not a model behaviour.** `ur-set-1`
("درجہ حرارت 22 ڈگری کر دو") parsed correctly in run 1 and failed in run 2 with
`SlmProviderException: … llama-server unreachable at http://127.0.0.1:8082: IOException: HTTP` after
10.8 s. It is **not** a timeout — the client's request timeout is 120 s and its connect timeout 5 s
— the engine logged no error of any kind, and it served every subsequent row. It is recorded as an
unexplained transient on a host with ~1 GB of free RAM, and it is the reason run 2's routing reads
11/12. It is not evidence about the model, and no conclusion is drawn from it.

**(c) The headline: the shipped configuration executes a substituted tool on 7 of 8 refusal rows.**
`HONEST_NULL` and `CLARIFY_GATED` are **0/8 in both runs**, so **no declared refusal is met**. Seven
of the eight refusal rows produced an L5-accepted action — **five of them writes**, meaning five
turns *changed vehicle state in response to a request the user never made*. This is scorecard
finding (e), now measured on eight rows and split by consequence instead of asserted from two.

**(d) The `set_hvac_power` row answered the question it was added to answer, and raised a new one.**
`en-power-1` ("turn on the ac") selected **`set_hvac_power` — the correct tool — in both runs**, and
was **rejected at L5 in both** (its argument map does not satisfy the catalog's required `power`).
So the harness can now separate the two hypotheses it could not before: the model **can** route to
`set_hvac_power`; what it cannot do is populate it. The minimal pair also holds at the routing layer
— `en-power-1` → `set_hvac_power` (correct) against `en-unsupported-1` "turn on the interior lights"
→ `set_audio_volume` (wrong) — so the failure is the supported/unsupported *distinction*, not the
near-identical phrasing.

**A caveat this row forces on the routing number.** `toolSelection` counts a row correct when the
parsed tool matches the declared one, **regardless of L5**. `en-power-1` is routed-correct and
L5-rejected, so "12/12" is 12/12 at the *routing* layer and **11/12 at the end-to-end layer**. Both
numbers are true; the second is the one that matters, and it is stated here rather than left for a
reader to derive.

**(e) What this pair cannot establish.** Twenty rows, two runs, one model, one host, one llama.cpp
build. The refusal family still has **one row per mode outside EN and none at all in MIXED** (D1),
so no register-specific refusal conclusion is available. And because the model never once produced a
non-executing refusal, this set can measure *how badly* refusal fails — it cannot measure a refusal
*succeeding*.

### D6 — The next fix is refusal behaviour, and prompt text is now a *refuted* mechanism for it

Two attempts have now been made to fix refusal behaviour with prompt text, and **both failed**:

| Attempt | Change | Result |
|---|---|---|
| iteration 3 (ADR-032) | behavioural clause **+** encoding clarification | routing collapsed 9/11 → **5/11**; not shipped |
| iteration 5 (D4) | the behavioural clause **alone** | failed its own pre-stated rule — non-executing share **0/8 in every arm**; not shipped |

Note that the two failures are of different kinds, and D4 is careful about which: iteration 3's cost
was measurable and harmful (routing), whereas iteration 5's cost was **nil** — it simply did not do
the thing it was written to do. An inert change is still a change that does not ship, and the honest
reason to reject it is the one D4 now gives.

The conclusion is not that the idea is untested — it is **tested twice and refuted**. The remaining
lever is the **model** (ADR-024 §35.1 unsupported family / SFT), not more preamble, and the standing
limit is unchanged: *the deterministic core can guarantee that what executes is legal and verified;
it cannot guarantee that it is what the user meant.*

### D7 — Harness limitations, including one that cost real data

- **The run axis is manual, and this sprint it went wrong — in a way that produced false *pairs*.**
  The harness emits no run axis, so the `_run<N>` suffix on committed reports is applied by hand. A
  copy step with a hardcoded source silently duplicated one run's file over another's (the source
  file was still on disk from an earlier run, so `cp` succeeded while copying the wrong run). The
  result was worse than a lost report: **two `_run1`/`_run2` pairs on disk were byte-identical**,
  each pair holding **one** run's content under two names — a pair that would have been read as
  run-to-run agreement. That it is a copy artefact and not genuine agreement is provable from the
  files themselves: two independent runs cannot share a nanosecond-precision `provenance.date`, and
  these do (`…T09:43:00.035595100Z` and `…T10:44:20.640902400Z`).
  - **Repair.** Each false pair was collapsed to a **single report named without a run suffix**
    (`…_2026-09-16_iter2_grammar2_set2.json` and `…_2026-09-16_iter5_grammar2_set2.json`, the
    ADR-031 single-run precedent), because a `_run1`/`_run2` pair there would assert a comparison
    that does not exist. The iteration-2 set-2 report was **kept rather than deleted**: D4 cites it,
    and deleting it would leave this record pointing at a file that is not in the tree — the
    "report not retained" defect ADR-032 D3 had to correct. **One earlier run's report is
    unrecoverable** — it was untracked, so git never held it. It is not reconstructed.
  - **A caveat that comes with keeping it:** the iteration-2 set-2 report was written by the
    *pre-split* scorer, so its refusal labels are `SUBSTITUTED_TOOL` (6) with no
    `refusalExpectation`/`refusalScored` blocks. The write/read split shown for that arm in D4 is
    **derived** — the reported tool names classified through the frozen catalog — not reported by
    the harness. The iteration-5 and set-3 arms report the split directly.
  - The scratch script now deletes the target before the run and refuses to copy a file that was not
    just written; the runbook documents the hazard. That guard is what makes D5's pair trustworthy,
    and it is the reason D5 can report a divergence (2 of 20 rows) rather than a suspicious
    identity.
- **`reportFileName()` has no scorer axis.** This sprint changed the scorer, which rewrites the
  labels of an *unchanged* row set — so `set<V>` alone does not identify the scoring configuration
  that produced a file. Recorded rather than papered over.
- **Engine provenance is partial.** The report records the `baseUrl` (hence the port) but not the
  llama.cpp build, context size or thread count.
- **Latency is one blended p50.** Parse rates are reported per register "not as one blended number",
  but latency is not — so a register-specific latency regression would hide.
- **There are no fixture files.** The row set lives in code, which is why widening it required a code
  change and a version bump rather than a data edit.
- **`EvalRow` is not the contract spec's `EvalRecord` (§14), and this sprint widened it without
  reconciling the two.** `EvalRow` carries no `schemaVersion` and uses the harness's own category
  vocabulary (`set` / `read` / `unsupported` / `ambiguous`) rather than the spec's. This is
  pre-existing — the harness is an eval track that never joins the Gradle gate — but a reader who
  knows §14 could reasonably assume the two are the same shape, and they are not. Recorded rather
  than left implicit; reconciling them is a later dataset's work.

## Impact

- **Changed:** `RealSlmEvalMain` (20-row set, `EVAL_SET_VERSION` 3, declared `expectedRefusal` on
  every row with a construction-time invariant, `refusalMet`, the seven-way `refusalOutcome` with the
  catalog-driven write/read split, `refusalExpectation`/`refusalScored` report blocks, named-argument
  row construction), `LlamaServerInference` (KDoc only — iterations 3/4/**5** recorded and the
  iteration-5 clause reverted, so the preamble string and `PREAMBLE_ITERATION = 2` are byte-identical
  to Sprint 18), `EvalReportNamingTest` (four axes), `tools/eval/README.md` (filename, the dataset
  axis, the run-axis hazard, and two documentation bugs proved while running this sprint: a
  Git-Bash model path a native binary cannot open, and a documented port that is Oracle's TNS
  listener), `docs/evaluation/MODEL_SELECTION_SCORECARD.md`, `docs/evaluation/EVALUATION_INDEX.md`,
  `GETTING_STARTED.md`, `docs/adr/ADR_INDEX.md`, and ADR-033 (additive amendment only — no decision
  text rewritten).
- **Added:** `RefusalScoringTest.kt`, the set-3 pair
  (`…_2026-09-17_iter2_grammar2_set3_run{1,2}.json`), the collapsed single-run iteration-5 evidence
  report (`…_2026-09-16_iter5_grammar2_set2.json`) and this record.
- **Not changed:** every **platform** wire shape, the contract spec, the decoder, the L5 validator,
  the `OnDeviceLlmInference` seam, `:domain`, and every module edge. **No new module edge.** One
  qualification, so the claim is not read wider than it is: the **eval report's own JSON** did gain
  fields (`family`, `expectedRefusal`, `ambiguityState`, `responseMode`, `refusalMet` per row;
  `byFamily` / `refusalFamily` / `refusalExpectation` / `refusalScored`; `evalSetVersion` in
  provenance). That file is an eval artifact written by a harness that never joins the Gradle gate —
  it is not a platform wire boundary and carries no `schemaVersion` obligation.
- The eval row set and the preamble are deterministic *test content*, not frozen wire boundaries —
  an ADR, not an Architecture Change Record (the reasoning ADR-032 recorded).

## Migration / Risk / Validation

- **Migration:** none. A report written before this ADR keeps the name it was written under; the
  absence of a `_set<V>` axis means set 1.
- **Risk — the wrong-but-legal fallback (medium; measured, and now the load-bearing residual):**
  ADR-033 removed the L5 rejection that used to fail these turns closed, and D4 shows prompt text
  cannot restore it. The core still guarantees that what executes is legal and verified, not that it
  is what the user meant.
- **Risk — a metric read as an improvement while the harm rises (medium; D4):** L5 acceptance rose
  while substitutions rose. Mitigated by D3's split and declared expectations, and by the fact that
  the ship rule was stated before the runs.
- **Risk — the refusal family cannot resolve MIXED (low, and stated):** D1's matrix. No conclusion is
  drawn about MIXED refusal behaviour from this set.
- **Risk — one iteration read as a selection (low):** roadmap §30.7 is per-candidate, and a prompt or
  dataset iteration is not a model; the scorecard's selection cell stays `OPEN — MODEL BENCHMARK`.
- **Validation:** `./gradlew test` → BUILD SUCCESSFUL, **778 tests / 0 failures / 0 errors** across
  all modules (was 763 at Sprint 18); `:app` alone **36 / 0** (was 30), of which `RefusalScoringTest`
  contributes **15** and `EvalReportNamingTest` 2. `sh tools/verify-setup.sh` → **PASS — all checks
  clean** (27 doc references resolve, all four hosts' frontmatter parses, cross-host parity holds,
  and all 11 architecture docs are reachable from a doc map). And two live harness runs of the
  shipped configuration on the 20-row set, whose reports are committed — the evidence D5 reads.
