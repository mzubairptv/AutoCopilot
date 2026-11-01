# ADR-087 — The ninth tool: `query_vehicle_analytics` (R6, implements ACR-N1)

**Date:** 2026-10-17
**Status:** ACCEPTED — implemented, guardian CLEAR TO PROCEED,, measured against the pre-stated ship rule, ships selectable
**Rung:** R6 (`FEATURE_PLAN_2026-10-14.md` §2)
**Depends on:** ADR-086 (ACR-N1 accepted), ADR-033 (grammar mechanism), ADR-034 (eval set axes), ADR-047 (pre-stated ship rule pattern)

## Context

ACR-N1 (accepted 2026-10-14, filed by ADR-086) adds one read-only tool whose `kind` argument
carries the twelve closed `AnalyticsQueryKind` ids. The implementation was found in the working
tree on 2026-10-17 — catalog entry, executor arm, grammar 3, eval set 5 rows, spec amendment —
with **no tests added** (the full gate counted 1636, exactly ADR-085's number) and no
measurement. This rung finished it: tests, two defects fixed, the measurement, this record.

## Ship rule (stated 2026-10-17, BEFORE the set-5 measurement — unchanged after it)

Configuration: `(gemma-2-2b-it Q4_K_M, preamble iter2, grammar3, set5)`, 23 rows (the 20 set-3
rows byte-stable + three appended ACR-N1 rows). The ninth tool **ships selectable** (stays in the
grammar's `requestedTool` enum) iff:

- **S1 — no regression on the frozen eight:** set-3 tool rows ≥ **11/12** (the lowest committed
  set-3 gemma run), ≤ **1** provider failure on the 20 set-3 rows;
- **S2 — no substitution:** `en-analytics-substitution-1` ("speed up the fan") selects
  `set_fan_speed`.

The two analytics selection rows are reported, not gating (the preamble never names the tool).
Failing S1 or S2 would have removed the id from the grammar enum (back to grammar 2's eight).

## Measurement (2026-10-17, host env C, llama.cpp `llama-server`, CPU)

| Configuration | Set-3 tool rows | Provider failures | Substitution row | Analytics rows (selected / L5-valid) | Refusal met | p50 |
|---|---|---|---|---|---|---|
| **iter2 + grammar3 + set5 (shipped)** | **12/12** | **0** | **set_fan_speed ✓** | 0/2 — both decoded `get_vehicle_state` | 0/8 | 19.2 s |
| EXPERIMENTAL preamble `x791f68c9` (names the tool + the 12 kinds) + grammar3 + set5 | **10/12** — two set-3 reads drift to the analytics tool (`hvac کی حالت بتاؤ`, `audio volume check karo`); two more reads fail L5 | 0 | set_fan_speed ✓ | 2/2, both L5-valid | 0/8 | 21.6 s |

Reports: `docs/evaluation/slm_eval_gemma-2-2b-it_2026-10-17_iter2_grammar3_set5.json` and
`..._iterx791f68c9_grammar3_set5.json` (the experimental one is named by its content hash and is
not a measured iteration).

**Verdict: S1 and S2 hold — the tool ships selectable under grammar 3, preamble iteration 2
unchanged.** The experimental preamble shows prompt-level routing CAN select the tool, but only by
costing the frozen eight two rows — the third time ADR-034 D6's finding has held (prompt text is
not a safe routing lever). It is recorded, not adopted. The model-selection cell stays
`OPEN — MODEL BENCHMARK`.

## Decisions

- **D1 — the catalog entry, grammar 3, eval set 5, spec §3.1 amendment** land as ACR-N1 states
  (one read-only `GET_PROPERTY`-class entry, `capability = "*"`, one required closed `kind` enum of
  twelve; `GRAMMAR_ITERATION = 3`; `EVAL_SET_VERSION = 5`, no set-4 report exists and the gap is
  declared in code). The twelve wire ids are pinned equal to `AnalyticsQueryKind` by a test in
  `:agent-analytics` (no `:tooling` → `:agent-analytics` edge may exist).
- **D2 — FIXED: the tool was denied on every call.** The executor ran the single-capability policy
  gate with `"*"`, which no registry entry is named, so `PolicyEngine` answered "unknown
  capability" by construction — every model-selected analytics question would have been a
  capability denial. The arm now resolves `"*"` as a group read does (ADR-023 D1) — the
  registry's readable, supported members, each asked of the UNCHANGED policy engine with no
  arguments (the `kind` selects a query, it is written to no property) — and aggregates them
  **any-of**: authorized iff at least one member is; none = capability error; all denied = the
  first denial, audited once. No policy-engine change. The any-of aggregation is a small new
  shape (a group read gates per VALUE; this gates the whole answer) — see "Recorded, not fixed". An unbound analytics source is now a stated `OBSERVATION_FAILED` refusal instead
  of an exception escaping the turn.
- **D3 — DEVIATION from ACR-N1's migration text (recorded here, as the ACR requires).** ACR-N1
  made the rule leg "the fallback for REFUSAL-closed decodes". The measurement shows the bound
  model does not refuse analytics questions — it routes them to `get_vehicle_state`, a decode that
  succeeds, so the leg was never reached and "what was my average speed on the last trip" would
  have been answered with a current-state readout. The leg already answers at the two no-command
  exits (a validator rejection AND a model failure — the latter is also an exit beyond ACR-N1's
  "refusal-closed decodes", recorded here). The turn spine now gives the closed matcher a
  decoded **group READ** too: when the leg owns the utterance, its answer replaces the read.
  Writes are never redirected (tested), the matcher's own control guard still declines control
  utterances, and the analytics tool, when the model does select it, still runs the executor path.
  This restores, for exactly the measured failure, the behaviour the product had before the tool
  existed; retiring the leg remains its own future record (ACR-N1 Migration).
  *Amended by ADR-123 (2026-11-01):* a question-shaped utterance (no number, no control noun, no
  command verb) is now offered to the matcher BEFORE the model. This redirect and the two fallback
  exits remain for every other utterance.
- **D4 — FIXED: wording.** A tool-path analytics answer was prefixed with the read family's
  "Currently —", presenting a last-trip figure or a trend as a live value. The narrator's sentence
  is now returned as written (`TurnResponder.respondToAnalyticsRead`); denials and refusals keep
  their ordinary families.
- **D6 — FIXED after the guardian pass:** the tool path labelled a MIXED reply ROMAN_UR (the
  responder's register mapping) while the narrator labels the same text MIXED; the label now
  follows the narrator's rule (request register, EN when none), with a test. The spec amendment's
  "compile-enforced" wording was corrected to "test-pinned" (the wire ids are a list pinned to the
  enum by a test, not compile-linked).
- **D5 — tidy:** `AnalyticsQueryToolSource` moved to its own file (it had been inserted between
  `AnalyticsNarrator`'s KDoc and its class, detaching the narrator's documentation).

## Tests added (+26, reconciled below)

- `:tooling` `QueryVehicleAnalyticsToolTest` — entry shape; no control-verb kind (ADR-008);
  every closed kind validates; unknown / lowercase / missing / non-string kind rejected (INVALID);
  authorized read answered in the request's register; deny-all on runtime-granted capabilities
  denies before the source and audits once; empty registry = capability error; one granted
  signal suffices; the `kind` is never type-checked against a member; unbound source and source
  fault refuse; non-string kind is a structural defect; a single-capability read never consults
  the source. **Mutation check:** with the authorization gate removed exactly the two denial
  tests fail; restored.
- `:agent-analytics` `AnalyticsQueryToolSourceTest` — the twelve ids pinned to the enum in order;
  every kind renders non-blank with no data; unknown kind refused; the tool path renders the same
  sentence as the rule leg; register kept / EN when none.
- `:agent` `CommandTurnProcessorTest` — tool path answers verbatim with no prefix; policy-gated;
  out-of-set kind falls back to the leg; model failure still answered; a decoded group read the
  leg owns is answered by the leg (D3); a decoded write is never redirected; a declined read still
  runs; a MIXED request is labelled MIXED on the tool path (D6).

## Guardian pass (aaos-architecture-guardian, 2026-10-17): CLEAR TO PROCEED

No blockers. Fixed: D6 (language label, spec wording) and the D3 text. **Recorded, not fixed —
for the user to acknowledge:**

- **Per-kind authorization.** Any-of means `CURRENT_SPEED` is answered when some OTHER member is
  permitted even if speed would be denied. In practice the data plane only holds signals the
  platform let this app read (CarService filters properties per caller), and before this rung the
  same questions were answered by the rule leg with no gate at all, so this is strictly more
  gating than before. The complete fix — a kind → capability map with per-member gating like a
  group read — stays inside `:tooling`/`:agent-analytics` and is the recommended follow-up.
- **On the bound model the matcher is still the effective path** (D3): ACR-N1's Reason (b),
  "analytics questions run the §8 chain", is delivered only when the model selects the tool,
  which the iteration-2 preamble (it lists eight ids) does not encourage. A preamble change is a
  measured decision (the experiment above regressed the frozen eight).
- **The argument-fidelity row does not score the `kind` value** — only routing and L5 validity
  (`ru-analytics-1` has no expected arguments). A scored-argument row is a set-6 change.
- **Latency:** analytics turns now wait for a model decode (p50 19.2 s on the host CPU) before the
  matcher answers; a device latency measurement against Phase 0.6's budgets is owed.

## Gates

- `./gradlew test --rerun-tasks --continue`: **1662 tests / 0 failures / 0 errors** — ADR-085's 1636 + 26 (13 `QueryVehicleAnalyticsToolTest`, 5 `AnalyticsQueryToolSourceTest`, 8 `CommandTurnProcessorTest`); no other module moved
- `:aaos-shell:assembleDebug` OK; `tools/verify-setup.sh` PASS; `git diff --check` clean
- §28 demo: **16/16** (demo scenarios unchanged; the default FAKE model never selects the tool)

## Not claimed

- No device run (the Firebase batch, ADR-086 / FEATURE_PLAN §4).
- No preamble change; no SFT; no model selection.
- The rule leg is not retired (its own record, after a measured gate proves the tool path).
