# ADR-093 — The real models on the host: writes must be grounded in what was said, and the decode grammar closes `arguments`

**Date:** 2026-10-18 (measured), recorded 2026-10-22
**Status:** ACCEPTED: implemented, gated, guardian **CLEAR TO PROCEED** (no ACR). Device paths under the
new grammar are owed to the Firebase batch.
**Rung:** real-model host pass (after ADR-092)
**Depends on:** ADR-028 (L5 is the correctness gate; constrained decoding is an optimisation), ADR-033
(grammar iteration mechanism, falsification probes), ADR-034 (refusal scoring, `SUBSTITUTED_WRITE`),
ADR-046 D9 (the semantic-risk guard), ADR-047 D3 (training format = inference format), ADR-087 (set 5)
**Does not change:** any default binding. The shell's SLM and ASR defaults stay `FAKE` (ADR-092). No
model selection changed; `gemma-2-2b-it` stays the measured choice.

## Context

The user asked to replace what is mocked with the real thing, without device work, and to try the
Liquid AI models alongside `gemma-2-2b-it` because Gemma is heavy for AAOS. In a default build the
mocked piece that matters is the language model: the app answers from `DemoSlmScripts`. Everything
below was measured on this host. Each model was served by `llama-server` and run through the scored
eval (set 5, 23 rows, greedy) and through the §28 16-scenario demo across the whole graph.

Two defects surfaced, and both are independent of the model:

1. **Writes the driver never asked for.** On set 5, gemma-2-2b-it **and** LFM2.5-1.2B both answered
   "کچھ ٹھنڈا کر دو" ("make it a bit cooler") with `set_hvac_temperature` and an invented setpoint,
   L5-accepted (`SUBSTITUTED_WRITE`: the car changes). ADR-046 D9's guard had only the Roman-Urdu
   spelling, and its `\b` patterns never match around Urdu letters. A later LFM run also decoded
   "درجہ حرارت 22 ڈگری کر دو" (set the temperature to 22) as `set_hvac_power`.
2. **Right tool, invented arguments.** Read tools were sent made-up keys (`get_hvac_state` +
   `current_temperature`), and "turn on the ac" was sent `power: "ON"` (a string). L5 rightly refused
   both. The grammar allowed them because `arguments` was a free object.

A third finding was in the tooling: **the eval server measured stale code.** `aaos_eval_mcp.py` built
the `:app` distribution only when it was missing, so any eval after a code change silently ran the
old build. The validator change was invisible to the first re-run, which is how this was found.

## Decisions

- **D1: a write must be grounded in the utterance (`IntentValidator`, the D9 gate).** This is a new
  *kind* of rule at D9's gate, not just more patterns. It is argued here rather than leaning on D9:
  - It is the same gate, and it only refuses. It exits through the existing AMBIGUOUS/clarification
    route, adds no state and no error type, and the freeze §8 chain is unchanged.
  - It reads `rawUtterance` (spec §1: "for audit/debug") only as a **fail-closed veto input**, as D9
    already does.
  - Freeze §10 is unmoved: code-switch interpretation stays the SLM's job. The rule never produces or
    changes an Intent or a tool; it can only refuse one.

  The rule, per write tool (reads are never gated, because a substituted read moves nothing):
  - temperature: a temperature word, or a number when no fan/audio is named;
  - *Amended by ADR-125 (2026-11-01): a numeric write's VALUE must be grounded too.*
  - power: an on/off/power word, no fan/audio named, and **no number** (a power write would drop a
    setpoint: "AC 22 pe chala do" decoded as power);
  - fan and volume: their own device word, or a number when no other device is named;
  - any other write tool → **refused** (fail-closed). A new write joins this table or asks for
    clarification. Tool names come from `MvpToolCatalog`.

  Vocabulary is English, Roman Urdu and Urdu script. Quality words ("cooler", "thanda", "گرم") are
  deliberately not device words, which is why "کچھ ٹھنڈا کر دو" is refused. Urdu diacritics and
  ZWNJ are dropped before matching (as spaces they split one word into two), and "ۂ" is folded to
  "ہ". D9 also gains Urdu-script and Roman-Urdu unsupported-domain phrases (lights, windows, doors,
  boot, wipers…), matched as whole phrases. "سیٹ" is excluded because it is also the loanword "set".

  **Claimed:** a write's *device* must be named, or its value given. **Not claimed:** value
  grounding. "lower the temperature" names the device, so an invented setpoint still passes, and any
  digit counts as "a number" ("make it cooler in 5 minutes").
- **D2: decode grammar iteration 4.** `RESPONSE_JSON_SCHEMA` is iteration 3 byte for byte, except
  `arguments`: one **closed** object (`additionalProperties: false`) of every catalog-declared
  argument name with its declared type, all optional. It is built from `MvpToolCatalog`, and two tools
  declaring one name differently fail at class load.
  - **Not per-tool `anyOf`.** That draft bound each tool to its own arguments, but gemma-2-2b-it
    (≈256k-token vocabulary) stalled under it: one turn took 383 s and a full run never finished.
    LFM2.5-1.2B was unaffected.
  - **Field order and the required set unchanged.** A draft that moved `requestedTool` after
    `target`/`confidence`/`language` cut Gemma's tool selection from 13/15 to 9/15, because llama.cpp
    emits properties in schema order.
  - **Falsification-probed live** (ADR-033's rule): asked for invented keys, the model emitted none;
    asked for `"ON"`, it emitted `true`.
  - **Limit:** a flat object lets a model fill in *another* tool's keys (`temperature` on a read). L5
    still refuses those.
  - The same constant feeds llama-server, streaming, device-capable and in-process (JNI) decoding.
  - `tools/notebooks/contract/slm_contract.json` carries iteration 4 (pinned by
    `SlmContractArtifactTest`).
- **D3: the eval measures what production runs.**
  - The harness passes each row through `TextNormalizer` before the model, as `CommandTurnProcessor`
    does. Reports before iteration 4 measured raw row text.
  - Rows gain an additive `l5Reason`: the validator's detail with ids removed.
  - Provenance gains `build`, the commit plus `+dirty`, and `inputNormalization`.
  - The eval server always runs the incremental `:app:installDist`.

## Measured (set 5, 23 rows, greedy, this host's CPU; build `1187450+dirty` = this commit's tree)

| | gemma-2-2b-it, grammar 3 (committed 10-17) | **gemma-2-2b-it, this ADR** | **LFM2.5-1.2B, this ADR** |
|---|---|---|---|
| Tool selection | 13/15 | **13/15** | 9/15 |
| Sets / reads | 9/9 · 4/6 | **9/9 · 4/6** | 8/9 · 1/6 |
| Unasked writes (`SUBSTITUTED_WRITE`) | 1 | **0** | **0** |
| Refusal rows stopped before execution | 7/8 | **8/8** | **8/8** |
| Declared refusal met (honest null / clarify) | 0/8 | 0/8 | 0/8 |
| "turn on the ac" | refused (`power:"ON"`) | **executes** | clarification (picked temperature) |
| p50 per turn | 19.2 s | 20.4 s | 7.9 s |
| §28 demo, whole graph, real model | 13/16 (2026-09-14) | **15/16** | **14/16** |

- **Gemma demo miss (#4):** the first-turn "AC 22 pe kar do" was decoded as a status read. The same
  sentence executed and verified later in the run, so this is prompt-context sensitivity.
- **LFM demo misses:** #5 re-set 22 instead of 24 for "make it 24"; #6 read refused for invented
  arguments.
- In September, Gemma's demo set the volume for "turn on the interior lights" (#7). That no longer
  happens with either model.
- **LFM2.5-350M** (measured once, before the stale-build fix, so indicative only): tools 4/15, sets
  2/9, 2.6 s per turn. Not viable.
- Reports: `docs/evaluation/slm_eval_gemma-2-2b-it_2026-10-18_iter2_grammar4_set5.json`,
  `docs/evaluation/slm_eval_LFM2.5-1.2B-Instruct_2026-10-18_iter2_grammar4_set5.json`.

**Verdict on the user's question:**
- **LFM2.5-1.2B** is the lighter option: 0.73 GB against 1.7 GB, and about 2.6× faster on this CPU.
  It is now equally *safe* (no unasked writes), but weaker: reads 1/6 and tool selection 9/15. It is
  usable through the existing `-Paaos.slmModelFile` seam.
- **gemma-2-2b-it** stays the measured choice.
- Whether the speed gap holds on the car's SoC is a device measurement.
- Refusal itself is still 0/8 for every model: no model declines on its own. Refusals are the
  deterministic layer's work, now covering Urdu script.

## Guardian (2026-10-18): CLEAR TO PROCEED, no ACR

**Fixed in a separate pass after the audit:**
- catalog constants instead of tool-name literals, and the fail-closed default for unlisted writes;
- the power-with-number rule;
- the missing words: lagao/laga/kholo, bandh/bund, enable/disable/shut, gaana/گانا/موسیقی,
  temprature;
- the diacritics/ZWNJ split;
- the eval normalising like production;
- the build fingerprint;
- the grammar-description and comment drift.

**Recorded, not fixed:**
- **DATA REQUIRED:**
  - Urdu-script number words ("بائیس") are not turned into digits by `TextNormalizer`, so "اے سی بائیس
    پر کر دو" asks for clarification. That is safe but a false refusal.
  - The form the platform recognizer's Urdu output takes is unmeasured.
- **EXPERIMENT REQUIRED:**
  - There is no LFM grammar-3 baseline on set 5 measured after the stale-build fix, so grammar 4's
    effect on LFM is unattributed (LFM's 1/6 reads are partly the flat object's other-tool keys).
  - The 2026-10-17 committed grammar-3 reports may have measured a stale build; they predate the
    build fingerprint.
- **ADR-047 D3 training side:** `01-dataset-prep.ipynb` passes source datasets' argument maps through
  unchecked, so a training target can contain an envelope grammar 4 cannot produce. Before any SFT
  run, the notebook must validate each response against `responseJsonSchema` and the catalog types,
  and count what it drops.
- **Optional:** tightening power grounding when a temperature word and a number are present.

## Gates

- `./gradlew test --rerun-tasks --continue`: **1812 / 0 / 0** (1805 + 7: six validator tests, one
  grammar test).
- §28 demo (scripted) **16/16**.
- `:aaos-shell:assembleDebug` and `assembleDebugAndroidTest`: OK. Device tests compiled, **not run**.
- `lintDebug`, all modules: 0 errors (the one intentional `OldTargetApi` warning).
- `verify-setup`: PASS. `git diff --check`: clean.

## Owed to the device session

- The in-process (JNI) and device llama-server paths under grammar 4: a decoded turn with arguments
  on the image (in-process `json_schema_to_grammar` conversion of the closed object).
- LFM2.5-1.2B against Gemma on the car's SoC: latency and memory. That decides whether the lighter
  model is worth its weaker reads.
