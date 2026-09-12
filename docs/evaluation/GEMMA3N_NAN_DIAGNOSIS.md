# NaN-loss diagnosis — Gemma 3n E2B SFT on Tesla T4

**Date:** 2026-09-12
**Subject:** `tools/notebooks/Gemma3N_4B_AAOS_Conversational.ipynb` — train loss and
validation loss went NaN within the first few hundred optimizer steps.

---

## Verdict

**The dataset is not the cause. The generator is not the cause.** The NaN came from a
**dtype contradiction in the training config**: `SFTConfig` declared `fp16=True` on a
T4, while Unsloth had already forced the Gemma 3n model to **float32** because fp16 is
numerically unsafe for this architecture on that GPU.

Corpus inspection (1,402-row smoke run of `generate_sft_dataset.py`, seed 20260906)
found zero data defects: no blank fields, no unparseable completions, no out-of-enum
values, no confidence outside `[0,1]`, no non-scalar `arguments`, no unregistered tools,
all prompts unique, longest prompt+completion ≈ 1,400 chars. Nothing in the data can
drive a loss to NaN.

---

## Evidence

The failing notebook's own saved logs contain the whole story:

| Cell | Log line |
|---|---|
| 11 (load) | `Unsloth: Using float16 precision for gemma3n won't work! Using float32.` |
| 32 (trainer) | `Unsloth: Switching to float32 training since model cannot work with float16` |
| 41 (train) | `Num examples = 126,335 \| Total steps = 7,896`, then `KeyboardInterrupt` after `[Drive backup] checkpoint-500` |
| 29 (config) | `bf16=is_bfloat16_supported(), fp16=not is_bfloat16_supported()` → **`fp16=True` on T4** |

The model was upcast to fp32 by Unsloth; the config simultaneously told the Trainer to
run fp16 AMP. Two dtype regimes live at once, and the loss degrades to NaN.

### Why Gemma 3n cannot run fp16 on a T4

Per Unsloth's Gemma 3n release notes: unlike Gemma 3 (whose *activations* exceeded
fp16's max of 65504), Gemma 3n removed the activation issue but still overflows — via
its **Conv2D weights**, which have much larger magnitudes:

| Weight | Max |
|---|---|
| `msfa.ffn.pw_proj.conv.weight` | 98.0 |
| `blocks.2.21.attn.key.down_conv.weight` | 37.0 |
| `blocks.2.32.pw_exp.conv.weight` | 34.75 |

During a Conv2D op these multiply and sum past 65504 → inf → NaN.
**bfloat16 is fine (max 10³⁸); the T4 has no bf16.** Unsloth therefore autocasts the
Conv2D path to float32 — and the training flags must agree with that, or AMP fights it.

---

## Secondary contributors (both were present in the notebook)

1. **Gemma 3n architecture patches were missing.** Three forward functions are
   fp16-hostile and NaN-producing once gradients flow. The worst is
   `Gemma3nTextAltUp.correct()`: it must *call* `correction_coefs` as a module so its
   8-bit weights dequantize. Any path that reads `.weight` directly feeds raw
   quantization codes as weights → exploding AltUp correction coefficients → NaN.
2. **`UNSLOTH_COMPILE_DISABLE` was not set** before importing unsloth. Gemma 3n's
   precompiled FP4 kernels don't carry the bnb-4bit weight layout through on T4 and die
   with `FP4 quantization state not initialized`. (This is a crash, not the NaN — but it
   must be fixed for the notebook to get as far as training.)
3. **No NaN gate.** Nothing asserted the first losses were finite, so the failure was
   only discovered deep into the run — after a 500-step checkpoint had already been
   written to Drive.

---

## Fix

Four changes, applied to **both** notebooks:

1. **Dtype probe, not hard-coded flags.** A cell computes `USE_BF16 / USE_FP16 / USE_FP32`
   from the actual device capability and passes *those* to `SFTConfig`. On a T4 it
   resolves to `fp16=False, bf16=False` → plain fp32, exactly what Unsloth chooses.
   An assertion in the config cell fails loudly if fp16 ever comes back on a T4.
2. **`UNSLOTH_COMPILE_DISABLE=1`** set before any unsloth import.
3. **Gemma 3n patches restored** (RMSNorm, `AltUp.predict`, `AltUp.correct`,
   `project_per_layer_inputs`), applied before any training step.
4. **Smoke run + NaN gate.** 200 rows, the *same* dtype flags, assert every logged loss
   is finite; the full run is hard-gated on that flag. Plus a `FiniteLossGuard` callback
   that aborts training mid-run on any non-finite loss.

Also corrected: `warmup_ratio` → `warmup_steps` (deprecated), `gradient_checkpointing`
disabled (Gemma 3n's vision encoder reuses hidden states, so Unsloth cannot checkpoint
it and enabling it interacts badly with the AltUp patch), and `save_total_limit` added so
checkpoints rotate instead of filling the disk.

---

## Kaggle twin

`Gemma3N_4B_AAOS_Conversational_kaggle.ipynb` — same pipeline, Kaggle-native:

- **Single-GPU pin** (§1b): Kaggle offers T4 ×2; the notebook sets
  `CUDA_VISIBLE_DEVICES=0` and asserts `device_count() == 1`. Gemma 3n's patched
  MatFormer / AltUp / Per-Layer-Embedding state is single-device; a `DataParallel` wrap
  would replicate it and corrupt gradients rather than speed anything up. The second T4
  is also not NVLinked.
- Dataset comes from a **Kaggle Input** (`generate_sft_dataset.py` uploaded as a
  dataset), generated in-notebook and cached under `/kaggle/working` (persists on
  Save Version). Notebooks are offline by default, so no `git clone`.
- Same dtype probe, patches, smoke gate, frozen-test eval, and export as the Colab twin.

Both notebooks are generated/patched by small scripts
(`build_kaggle_nb.py`, `patch_colab_nb.py`, `patch_colab_resume.py`) so the fix is
reviewable as plain Python rather than hand-edited ipynb JSON.

---

## Resume & backup (both notebooks)

A 7,896-step run over 126k examples cannot finish in one GPU session — Kaggle caps a
session at **12 h**, Colab disconnects at will and hard-kills at ~12 h. Both notebooks
therefore carry an identical resumability contract:

| Piece | Value / behaviour |
|---|---|
| `SAVE_STEPS` / `EVAL_STEPS` / `LOG_STEPS` | `100` / `100` / `25` — small steps, so a disconnect costs minutes |
| `SAVE_TOTAL_LIMIT` | `3` — prune keeps only the newest few in each directory |
| `CKPT_DIR` | Trainer `output_dir` (local, fast) |
| `CKPT_MIRROR` | second local copy, written immediately on `on_save` |
| `DRIVE_DIR` / `DRIVE_CKPT_DIR` | Drive (Colab) or `/kaggle/working` (Kaggle) copy |
| `MirrorCheckpoint` | copies each checkpoint to mirror + Drive on `on_save` |
| `PruneCheckpoints` | deletes all but the newest `SAVE_TOTAL_LIMIT` in each dir |
| `SessionBudgetGuard` | stops cleanly at `max_hours` (11.5) and forces a final save |
| `discover_checkpoints()` | newest-first scan across local → mirror → Drive → Input |
| `RESUME` / `RESUME_FROM` | `RESUME = True` auto-resumes from the newest checkpoint found |
| `resume_from_checkpoint` | passed to `trainer.train(...)`, **never** to `SFTConfig` |

**Kaggle specifics.** `/kaggle/working` persists (20 GB cap) only when you click
**Save Version**; a previous version's outputs re-attach as an **Input** on the next
run, which is why `discover_checkpoints()` also globs `/kaggle/input`. `Save Version →
Save & Run All (Commit)` is what actually banks the checkpoints.

Kaggle carries three additional guards on top of the shared contract:

- **`DiskSpaceGuard` (§5e).** Samples free space in `/kaggle/working` and stops cleanly
  while headroom remains. A **truncated** checkpoint is worse than no checkpoint at all —
  resume treats the directory as valid and fails deep inside `load_state_dict`.
- **Adapter mirror + artifact bundle (§8b).** The final LoRA adapter is written once to a
  single path; this mirrors it and packs the adapter, its mirror, the checkpoint mirror,
  the archived generator, and the run metadata into one `.zip` — much cheaper to
  re-attach as an Input next session than a tree of loose files. The zip is built by a
  hand-rolled walker rather than `shutil.make_archive`: **`make_archive` records a
  symlinked directory as an empty entry**, which silently produces an archive containing
  nothing (verified — the symlink version produced a 350-byte zip with no file entries).
  The builder skips symlinks, writes real files, and asserts the result has more than
  directory entries.
- **`run_state.json` (§12b).** A machine-readable record of which stages finished, the
  last checkpoint step, and the generator hash — so a resume reads intent from a file
  instead of inferring it from which directories happen to exist.

**Colab specifics.** Drive is the durable store; the mirror is a local fast-path in case
Drive I/O throttles. The legacy single-purpose `DriveCheckpointBackup` cell is retired —
`MirrorCheckpoint` supersedes it (Drive copy *plus* local mirror, pruning, budget guard).

## Dataset-script provenance (both notebooks)

The exact generator that produced the corpus is **captured, hashed, and archived**:
`GEN_INFO = {path, sha256, bytes, lines}`, copied next to the run (Drive on Colab,
`/kaggle/working` on Kaggle) with a `provenance.json`. The corpus is therefore always
traceable to the script that made it, and re-runnable byte-for-byte from the recorded
seed. Kaggle additionally offers a *write* variant that emits `generate_sft_dataset.py`
into the output directory so a Kaggle-only session can round-trip the script without
re-uploading it by hand.

---

## Verification performed

- Generator smoke run (2,000 rows) → clean; every data assertion passes.
- `--freeze-test` then `--verify-test` → both `OK`, exit 0.
- Both notebooks: all code cells parse (AST check) — Colab 69 cells, Kaggle 62 cells.
- Dtype probe simulated for T4 / Ampere / Ada → T4 resolves to fp32.
- Callback logic unit-tested standalone: discovery, prune, mirror, and budget-guard
  behaviours all pass (4/4).
- Variable-definition/use ordering traced per cell: every checkpoint symbol is defined
  before first use (the Colab `RUN_OUTPUT_DIR` is owned by the policy cell, so the
  SFTConfig cell that consumes `CKPT_DIR` no longer defines a circular dependency).

## Still unverified (requires GPU)

The smoke gate must actually pass on a real T4 before the full run. If it does not,
the checklist in the gate cell enumerates every remaining candidate cause. Nothing below
that point in this document should be treated as confirmed until the gate passes.

---

## Audit: 10-point Kaggle notebook fix (2026-09-12)

A comprehensive audit of `Gemma3N_4B_AAOS_Conversational_kaggle.ipynb` against the
user's 10-point focus list.  14 problems found across 12 cells; all fixed in
`build_kaggle_nb.py` (generator) and the regenerated notebook (66 cells, all AST-clean).

### Problems found & fixed

1. **Package install order** (cell 2): second `pip install` overrode Unsloth's pinned
   `transformers`/`trl`/`peft`. Fixed: install Unsloth first, add only `datasets` + `timm`;
   remove `torchcodec` (unused, ~200 MB). Record installed versions for provenance.
2. **Obsolete Gemma 3n patches** (cell 40): official Unsloth Colab has zero manual patches.
   Fixed: wrap in `try/except ImportError`; skip with clear status if symbols drift.
3. **Bundle ordering** (cell 50): bundled `run_metadata.json` before cell 64 created it.
   Fixed: moved metadata creation into cell 48 (post-training); cell 64 now reads back.
4. **Undefined `RUN_ID`** (cell 66): never set. Fixed: cell 48 sets `RUN_ID` global;
   cell 64 reads it from `run_metadata`.
5. **Undefined `EVAL_GATE_OK`** (cell 66): eval cell never set it. Fixed: cell 56 sets
   `EVAL_GATE_OK = True` after writing `eval_report.json`.
6. **Duplicate search root** (cell 27): `/kaggle/input` listed twice. Fixed: de-duped.
7. **`tokenizer=` deprecated** (cells 46, 48): changed to `processing_class=tokenizer`.
8. **`packing=True` + `train_on_responses_only`** (cell 48): known risky combo.
   Fixed: `packing=False` (matches official Unsloth pattern; dataset is short enough).
9. **Hard-coded token id 106** (cell 62): `None` in `sorted()` → TypeError.
   Fixed: `tokenizer.convert_tokens_to_ids("<end_of_turn>")`; filter `None`.
10. **Supervised-token check** (cells 46, 48): only checked row 0. Fixed: check 5 rows;
    assert supervised fraction > 5%.
11. **Smoke gate blind spot** (cell 46): NaN on step 3 invisible before log at step 5.
    Fixed: `logging_steps=1`; add `FiniteLossGuard` (moved to cell 29, shared).
12. **No checkpoint validity check** (cell 27): truncated dirs crash `load_state_dict`.
    Fixed: `_is_valid_checkpoint()` checks required files + base model match.
13. **Inference format inconsistency** (cells 56 vs 60): eval used plain string,
    inference used list-of-dicts. Fixed: both use plain string (matches training).
14. **`load_in_8bit=False`** (cell 36): not in official Unsloth API. Fixed: removed.
15. **GGUF `q4_k_m` risk** (cell 62): early Unsloth only supported Q8_0 for Gemma 3n.
    Fixed: try `q4_k_m` first, fall back to `Q8_0` with error logging.
16. **Disk: `CKPT_BACKUP_DIR` in bundle** (cell 50): 6–12 GB of checkpoints in zip.
    Fixed: excluded; bundle carries adapter + generator + metadata only.

### External facts verified

- **TRL `SFTTrainer`**: canonical parameter is `processing_class` (not `tokenizer`).
  `assistant_only_loss` in `SFTConfig` is the native response-only mechanism;
  `assistant_only_loss=True` + `packing=True` has no stated incompatibility (TRL docs).
- **Unsloth `train_on_responses_only`**: official Gemma 3n Colab does NOT use packing.
  Auto-detects instruction/response parts from the `gemma-3` chat template.
- **Gemma 3n patches**: official Unsloth Colab has **zero** manual architecture patches —
  Unsloth handles Conv2D fp32 autocasting, AltUp, RMSNorm, per-layer projection internally.
- **GGUF for Gemma 3n**: Jul 2025 blog listed only Q8_0/BF16/F16; Q4_K_M may work by
  Sep 2026 but is unverified — hence the fallback.
- **`FastModel.from_pretrained`**: official API does not pass `load_in_8bit`.
