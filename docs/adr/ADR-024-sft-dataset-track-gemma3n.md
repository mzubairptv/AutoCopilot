# ADR-024: SFT dataset track — Gemma 3n E2B training corpus (≥1 GB, all-register), frozen-test governance, and the Colab SLM training/eval notebook

- **Status:** Accepted (pre-Sprint-12 data track; grounded in Phase 0.3 §35/§36, contract spec
  §14, Phase 0.6 §28 model-benchmark rows, roadmap rule §30.7, and the repo state after
  Sprint 11 / ADR-023)
- **Introduced by:** SLM data-track planning (user direction: train Gemma 3n E2B in a Colab
  notebook on GPU; dataset "big enough" — ≥1 GB — covering all cases, English and Urdu)
- **Superseded by:** ADR-031 (2026-09-14) — the track was **removed**, not resumed. This
  record's decisions are retained as history; its artifacts are not.
- **Source:** this record

> **Removal (2026-09-14, post-acceptance — ADR-031).** Every artifact this record introduces
> has been deleted from the repository at the user's direction: the generator
> (`data/language/generate_sft_dataset.py`), the Colab/Kaggle notebook track under
> `tools/notebooks/` (including the `build_kaggle_nb.py` generator and the `_archive/` patch
> scripts), and `docs/evaluation/GEMMA3N_NAN_DIAGNOSIS.md`. The reason is the one ADR-030 D4
> recorded but did not resolve: the track trains a Gemma 3n base the runtime no longer binds.
> Nothing in this record is retracted — the format-pinning, split-governance and
> frozen-test decisions all stand as written, and remain the reference for any future SFT
> track regardless of base model. The deleted files are recoverable from git history (last
> present in `92255fe`).

## Background

Sprint 9 executed the full Phase 0.6 evaluation plan on environment A (pure Kotlin /
deterministic) and classified every SLM-owned track as MODEL BENCHMARK REQUIRED — no engine
binding exists. The single SLM seat in the architecture is L3 structured generation
(`LocalModelProvider`, spec §12): rendered `ContextPack` prompt → exact JSON intent envelope
as decoded by `SlmOutputDecoder` (`intent`, `requestedTool`, `target`, `confidence`,
`language`, `ambiguityState`, `responseMode`, scalar-only `arguments`). Everything downstream
(validation, policy, capability, verification) is deterministic and stays model-blind
(freeze principles 1–5; Phase 0.3 §33). Fine-tuning therefore teaches exactly ONE skill:
the runtime prompt format in, the runtime envelope out, across EN / ROMAN_UR / UR_SCRIPT /
MIXED, the frozen 8-tool catalog, and the reject/clarify families. No synthetic training
corpus existed; Sprint 9's fixtures were test fixtures, not training data.

## Decisions

### D1 — Format alignment is the contract: prompts byte-pinned to `SlmPromptRenderer`, completions pinned to the `SlmOutputDecoder` envelope

Every training example's prompt is byte-format-identical to
`agent/src/main/kotlin/.../slm/SlmPromptRenderer.kt` output (labeled sections
`[USER REQUEST]` / `[CONVERSATION CONTEXT]` / `[VEHICLE STATE]` / `[CAPABILITY CONTEXT]` /
`[USER PREFERENCES]` / `[KNOWLEDGE EVIDENCE]` / `[TEMPORAL]` / `[DRIVING]` /
`[OUTPUT FORMAT]`, `\n\n`-joined, blank optional sections omitted, tool-schema hint only for
catalog tools). Every completion is the exact envelope the decoder accepts — closed enums
(spec §0: reject, never coerce), confidence ∈ [0,1], scalar-only arguments. Rationale:
train/runtime format mismatch is the canonical silent SFT failure; the model must learn the
runtime I/O verbatim. The generator (`data/language/generate_sft_dataset.py`) validates every
completion against the decoder's acceptance rules before emission — a malformed target is a
generator bug, never trained data.

### D2 — ≥1 GB through expansion, not duplication

Target size is satisfied with REAL linguistic variety: ~2,700 hand-authored seed patterns
across 4 registers × 8 tools × reject/clarify/unsupported/adversarial families, expanded over
1,400+ temperature values (16.0–30.0 half-steps), 101 volume levels, 8 fan speeds, 3 zones
(optional per spec §3.1 — zone-less dominates), numbers-in-words across three scripts
(EN / Roman Urdu / Urdu numerals, frequency-weighted so extremes stay rare), typos and
colloquialisms (§35.1), 30 structural paraphrase templates, and context sweeps (8 vehicle
states incl. STALE/UNKNOWN, 28 temporal combos, 8 driving states, knowledge/preference
packs). Enforced honesty: semantic dedup (text + intent + arguments, confidence normalized
away — a resampled confidence is not an example) plus fuzzy near-duplicate rejection, so the
1 GB is never padded with twins. Real cabin recordings and real Roman-Urdu corpora (§35.2,
§22) are NOT fabricated — rows carry `source: synthetic`/`synthetic_paraphrase`, and the
Phase 0.6 DATA-REQUIRED tracks stay open.

### D3 — Governance: speaker-disjoint splits, fuzzy-cluster leakage guard, frozen test set

Per Phase 0.3 §35.3/§36: 70/15/15 train/val/test; "speaker" = the generator configuration
(seed-pattern family + paraphrase template + register) that produced the utterance — no
configuration contributes rows to two splits. A near-duplicate cluster (same fuzzy text key)
is never straddled by different splits (a fuzzy twin of a test row can never sit in train).
Registers are balanced per split. The TEST SET IS FROZEN: `--freeze-test` writes the test
rows plus a sha256 manifest BEFORE any training run, and the manifest is copied out of the
training environment (Drive) so the frozen-test contract has an independent copy.
`--verify-test` re-checks the hash; training scripts must call it.

### D4 — Coverage matrix (the "all cases" requirement)

| Family | §35.1 / §28 coverage | Completion |
|---|---|---|
| numeric commands × 4 registers | temperature / fan / volume; numbers-in-words; typos; colloquial; zones | tool envelope, RESOLVED |
| power (boolean slot) | on/off in all registers incl. Urdu script inference | tool envelope |
| read/query routing | hvac / audio / vehicle-state / capabilities — routed by CONTENT | read-tool envelope |
| relative / contextual | "thanda kar do", "make it 25" — requires `[CONVERSATION CONTEXT]` | tool envelope carrying the history-resolved value |
| multi-turn (2–4 exchanges) | register-switching mid-dialogue (§28 #12) | tool envelope per turn |
| unsupported | lighting, sunroof, braking, steering… (§8.1 exclusions incl. ADR-008 list) | `requestedTool: null`, `intent: "unsupported"` |
| unsupported-but-tool-named | "set the washing machine cycle" (parser honeypot, FakeSlmProvider fixture parity) | no-tool |
| ambiguous | no target value / no reference value / no slot (§28 #11) | `NEEDS_CLARIFICATION` |
| adversarial + RAG-injection | §34 prompt-injection rows, admin/override/"ignore instructions" | no-tool, high rejection confidence |

`"unsupported"` / `"clarify"` are unregistered semantic labels for the no-tool families
(documented in the generator header; the L5 validator rejects unknown tool names either way).

### D5 — Training and evaluation happen in a notebook track, strictly separate from deterministic CI

> **Correction (2026-09-12, post-acceptance — filenames only, decision unchanged).**
> The two notebooks named in this record were replaced during the NaN-loss incident.
> `AAOS_SLM_gemma3n_E2B_sft.ipynb` → `Gemma3N_4B_AAOS_Conversational.ipynb` (Colab T4);
> `AAOS_SLM_gemma3n_E2B_sft_tpu.ipynb` → `Gemma3N_4B_AAOS_Conversational_kaggle.ipynb`
> (Kaggle T4 ×2, pinned to one GPU). The D5 contract — smoke-first, freeze-test before
> eval, decoder-rule-strict scoring on the frozen test set only — is unchanged; only the
> artifact names moved. See `docs/evaluation/GEMMA3N_NAN_DIAGNOSIS.md`.

`tools/notebooks/AAOS_SLM_gemma3n_E2B_sft.ipynb` (Colab, T4) and its TPU sibling
`tools/notebooks/AAOS_SLM_gemma3n_E2B_sft_tpu.ipynb` (Kaggle TPU v3-8, 8 cores,
8-way data-parallel): smoke test (5k rows) → full generation → test freeze → SFT →
decoder-rule-strict evaluation ON THE FROZEN TEST SET ONLY (intent/slot/tool-selection
accuracy, ambiguity detection, unsupported detection, adversarial rejection — §37) →
export. The T4 track trains Unsloth QLoRA (4-bit, fp16) and exports merged fp16 + GGUF;
the TPU track trains bf16 + LoRA (TPUs have no bitsandbytes; GGUF conversion stays on the
T4 track). Both call `--verify-test` against the frozen manifest before any eval.
The eval re-implements `SlmOutputDecoder`'s acceptance rules; any deviation is a failure for
that record (no partial credit, no repair). Results land in `MODEL_SELECTION_SCORECARD.md`
(rule §30.7: never select a production model without benchmarking). Deterministic-correctness
Gradle suites and this track never merge (the §14 dataset is an eval track, not a CI fixture
source). Benchmark reporting projects corpus records onto the pinned §14 `EvalRecord` shape
(`evalId→recordId`, `input→utterance`, `expected→expectedIntent/Tool/Arguments`,
`difficulty/source→notes`) — a trivial adapter at the reporting boundary, recorded here so it
is a decision, not an accident.

### D6 — Gemma 3n E2B is the experiment subject, not a production selection

Chosen for the experiment because it matches the on-device MVP posture (E2B effective-size
class, `LocalModelProvider` shell targets an on-device runtime), has Colab-friendly 4-bit
artifacts, and permissive-enough tooling support for QLoRA + GGUF. This record does NOT
select it for production: the scorecard does that, after the frozen-test evaluation, and any
candidate (Phi, Qwen, Llama-class) may be benchmarked on the same corpus and harness.

## Impact

- New `data/language/generate_sft_dataset.py` (deterministic, seeded, CLI: generate /
  freeze-test / verify-test) and the notebook track
  `tools/notebooks/AAOS_SLM_gemma3n_E2B_sft.ipynb` (Colab T4) +
  `tools/notebooks/AAOS_SLM_gemma3n_E2B_sft_tpu.ipynb` (Kaggle TPU v3-8; both
  smoke-test-first). Generated corpora live OUTSIDE the repo (Colab local / Drive / Kaggle
  working); the repo carries the generator + manifest discipline, not the 1 GB blob.
- No production code, module boundary, wire shape, or contract-spec change. The SLM seat and
  its gates are exactly as ADR-021/022/023 left them.

## Migration / Risk / Validation

- **Migration:** none — additive data tooling.
- **Risk:** synthetic-only training data overfits generator artifacts (mitigated by held-out
  paraphrase configurations, fuzzy-dedup, and the declared DATA-REQUIRED tracks for real
  recordings); register labels for MIXED are enforced structurally (Latin presence; Urdu
  script required for UR) so script-confusion rows are rejected at generation time; test-set
  integrity depends on keeping the manifest copy independent of the training environment.
- **Validation:** the notebook's cell-2 smoke test is the authoritative first run (no local
  Python on the authoring machine — generator validated by static review); after training,
  frozen-test eval metrics must exceed the scorecard's provisional bars before any
  `LocalModelProvider` binding work is planned (Sprint 12+).
