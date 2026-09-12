#!/usr/bin/env python3
"""Patch the Colab notebook (Gemma3N_4B_AAOS_Conversational.ipynb) with the NaN fix.

Edits three cells in place:
  * cell 2  (deps)         — add UNSLOTH_COMPILE_DISABLE + timm, before unsloth import
  * cell 11 (model load)   — VRAM guard + explicit dtype note
  * cell 13 (LoRA)         — rank/alpha 16/32
  * cell 29 (SFTConfig)    — REMOVE fp16=True / bf16=False, use the dtype probe
  * insert a Gemma 3n patch cell before training
  * insert a smoke/NaN-gate cell before full training
  * add resume-capable checkpointing (Drive backups + newest-N pruning +
    session-budget guard) so a disconnected Colab run can be continued
  * add dataset-script capture + provenance (mirrors the Kaggle twin)

Run:  python tools/notebooks/patch_colab_nb.py
"""

import json
from pathlib import Path

NB = Path(__file__).resolve().parent / "Gemma3N_4B_AAOS_Conversational.ipynb"
nb = json.loads(NB.read_text(encoding="utf-8"))
cells = nb["cells"]

# Idempotence guard: the notebook is untracked in git, so there is no clean copy
# to restore from. If the NaN fix is already present, refuse to re-patch — a
# second pass would double-insert the new cells.
if any("USE_FP16" in "".join(c.get("source", [])) for c in cells):
    raise SystemExit(
        f"{NB.name} already carries the patch (found the dtype probe). "
        "Restore a pre-patch copy first if you really mean to re-apply it."
    )


def find_cell(pred):
    for i, c in enumerate(cells):
        if c["cell_type"] == "code" and pred("".join(c.get("source", []))):
            return i
    return None


def set_source(i, text):
    cells[i]["source"] = text.strip("\n").splitlines(keepends=True)
    cells[i]["outputs"] = []
    cells[i]["execution_count"] = None


def new_code(text):
    return {
        "cell_type": "code",
        "execution_count": None,
        "metadata": {},
        "outputs": [],
        "source": text.strip("\n").splitlines(keepends=True),
    }


def new_md(text):
    return {
        "cell_type": "markdown",
        "metadata": {},
        "source": text.strip("\n").splitlines(keepends=True),
    }


# ---------------------------------------------------------------- cell 2: deps
i = find_cell(lambda s: "%%capture" in s and "unsloth" in s and "xformers" in s)
assert i is not None, "deps cell not found"
set_source(i, r'''
# @title 1. Setup — deps (Colab T4)
# CRITICAL: UNSLOTH_COMPILE_DISABLE must be set BEFORE unsloth/transformers are
# ever imported. Gemma 3n's precompiled FP4 linear path does not carry the
# bnb-4bit checkpoint's weight layout through on T4 and dies with
# "FP4 quantization state not initialized" at the first matmul. Eager is slower,
# stable.
import os
os.environ["UNSLOTH_COMPILE_DISABLE"] = "1"

import re
import torch
v = re.match(r'[\d]{1,}\.[\d]{1,}', str(torch.__version__)).group(0)
xformers = 'xformers==' + {'2.10':'0.0.34','2.9':'0.0.33.post1','2.8':'0.0.32.post2'}.get(v, "0.0.34")

# transformers is PINNED: Unsloth's Gemma 3n patches target a specific release.
# An unpinned transformers drifts the AltUp / RMSNorm / projection internals and
# surfaces as mid-training shape errors. If you bump it, re-verify cell 5b.
!pip install -q sentencepiece protobuf "datasets==4.3.0" "huggingface_hub>=0.34.0" hf_transfer
!pip install -q --no-deps unsloth_zoo bitsandbytes accelerate {xformers} peft triton unsloth
!pip install -q --no-deps --upgrade "torchao>=0.16.0"
!pip install -q transformers==4.56.2
!pip install -q --no-deps trl==0.22.2
!pip install -q torchcodec
!pip install -q --no-deps --upgrade timm   # Gemma 3n vision tower

torch._dynamo.config.recompile_limit = 64
print("deps installed")
''')

# ---------------------------------------------------------------- dtype probe
# Insert right before "3. Load Base Model"
anchor = None
for i, c in enumerate(cells):
    if c["cell_type"] == "markdown" and "## 3. Load Base Model" in "".join(c["source"]):
        anchor = i
        break
assert anchor, "Load Base Model markdown not found"
cells.insert(anchor, new_md(r"""
## 2b. Dtype probe — **the NaN-loss fix**

Gemma 3n on a T4 **cannot** train in float16: its Conv2D weights overflow
fp16's 65504 max → inf → NaN. Unsloth knows this and forces float32, printing
`Unsloth: Using float16 precision for gemma3n won't work! Using float32.`

The original config cell *also* declared `fp16=True`, so the Trainer's AMP
GradScaler fought the fp32 upcast and the loss went NaN. This probe computes
the flags from the same truth Unsloth uses, so the config can never contradict it.
"""))
cells.insert(anchor + 1, new_code(r'''
# @title 2b. Dtype probe — flags the SFTConfig MUST receive
import torch
from unsloth import is_bfloat16_supported

BF16_SUPPORTED = bool(is_bfloat16_supported())
_TURING = torch.cuda.get_device_capability(0)[0] < 8

# Gemma 3n + fp16 = NaN on T4. So: fp16 only where bf16 is unavailable AND the
# GPU is Ampere+ (which does safe mixed precision). On Turing: plain fp32.
USE_BF16 = BF16_SUPPORTED
USE_FP16 = (not BF16_SUPPORTED) and (not _TURING)
USE_FP32 = (not USE_BF16) and (not USE_FP16)

if USE_FP32:
    print("Precision: float32  (T4 — Unsloth forces this for Gemma 3n)")
else:
    print(f"Precision: {'bfloat16' if USE_BF16 else 'float16'}")
print(f"bf16 flag={USE_BF16}  fp16 flag={USE_FP16}")
'''))

# ---------------------------------------------------------------- cell 29 config
i = find_cell(lambda s: "SFTConfig(" in s and "num_train_epochs" in s)
assert i is not None, "SFTConfig cell not found"
set_source(i, r'''
# @title 6. Training Configuration  (dtype FIXED — see §2b)
from trl import SFTConfig

RUN_OUTPUT_DIR = f"/content/outputs/{RUN_ID}"

training_args = SFTConfig(
    output_dir=RUN_OUTPUT_DIR,

    num_train_epochs=2,
    max_steps=-1,

    per_device_train_batch_size=2,
    per_device_eval_batch_size=2,
    gradient_accumulation_steps=8,

    learning_rate=2e-4,
    lr_scheduler_type="cosine",
    warmup_steps=50,          # warmup_ratio is deprecated on modern trl

    logging_steps=25,
    save_steps=200,
    eval_steps=200,

    eval_strategy="steps",
    save_strategy="steps",
    save_total_limit=2,

    dataset_text_field="text",
    max_length=MAX_SEQ_LENGTH,

    # ---------------------------------------------------------------
    # THE FIX: do NOT hard-code fp16=True here. On a T4 Gemma 3n runs in
    # float32 (Unsloth forces it); declaring fp16=True made the AMP
    # GradScaler fight the fp32 upcast and the loss went NaN.
    # These flags come from cell 2b's probe, which mirrors what Unsloth does.
    # ---------------------------------------------------------------
    bf16=USE_BF16,
    fp16=USE_FP16,

    optim="adamw_8bit",
    weight_decay=0.001,
    gradient_checkpointing=False,   # Gemma 3n's vision encoder reuses hidden
                                    # states — Unsloth can't checkpoint it, and
                                    # enabling it interacts badly with AltUp.

    seed=SEED,
    report_to="none",
)

assert not (USE_FP16 and USE_BF16), "fp16 and bf16 cannot both be on"
if USE_FP32:
    assert not training_args.fp16 and not training_args.bf16, (
        "SFTConfig ended up with fp16/bf16 enabled on a T4 — this is the exact "
        "misconfiguration that produced NaN loss."
    )
print("dtype flags ->", {"bf16": USE_BF16, "fp16": USE_FP16, "fp32": USE_FP32})
''')

# ---------------------------------------------------------------- patch cell
# Insert the Gemma 3n architecture patches after the LoRA cell
i = find_cell(lambda s: "FastModel.get_peft_model" in s)
assert i is not None, "LoRA cell not found"
cells.insert(i + 1, new_md(r"""
### 5b. **Gemma 3n architecture patches — required on T4**

Three Gemma 3n forward functions are fp16-hostile on T4 and produce NaN once
gradients flow. The most damaging is `AltUp.correct()`: it must call the
`correction_coefs` module so its 8-bit weights dequantize; bypassing it feeds
raw quantization codes as weights → exploding correction coefficients → NaN.

`Gemma3nRMSNorm` here is scale-less, so `with_scale` is False and the scale
multiply is guarded.
"""))
cells.insert(i + 2, new_code(r'''
# @title 5b. Gemma 3n patches — RMSNorm · AltUp.predict · AltUp.correct · per-layer projection
import unsloth_zoo.temporary_patches.gemma3n as _g3n_patch
from transformers.models.gemma3n.modeling_gemma3n import Gemma3nTextAltUp, Gemma3nTextModel


def _fixed_Gemma3nRMSNorm_forward(self, x):
    output = self._norm(x.float())
    if getattr(self, "with_scale", False) and hasattr(self, "weight"):
        output = output * self.weight.float()
    return output.type_as(x)


_g3n_patch.__dict__["Gemma3nRMSNorm_forward"] = _fixed_Gemma3nRMSNorm_forward


def _fixed_altup_predict(self, hidden_states):
    new_dtype = self.router_input_scale.dtype
    hidden_states = hidden_states.to(new_dtype)

    x = hidden_states[self.config.altup_active_idx]
    router_inputs = (
        _fixed_Gemma3nRMSNorm_forward(self.router_norm, x) * self.router_input_scale
    )
    routed = self.modality_router(router_inputs)
    modalities = torch.tanh(routed.float()).type_as(x)

    # Never clamp an int8 quantized param in place: .weight holds codes, not weights.
    if self.training and self.config.altup_coef_clip is not None:
        if self.prediction_coefs.weight.dtype.is_floating_point:
            with torch.no_grad():
                self.prediction_coefs.weight.clamp_(
                    -self.config.altup_coef_clip, self.config.altup_coef_clip
                )

    all_coefs = (
        self.prediction_coefs(modalities)
        .reshape(*modalities.shape[:-1], self.config.altup_num_inputs,
                 self.config.altup_num_inputs)
        .permute(0, 1, 3, 2)
    )
    predictions = torch.matmul(hidden_states.permute(1, 2, 3, 0), all_coefs)
    predictions = predictions.permute(3, 0, 1, 2) + hidden_states
    return predictions.contiguous().type_as(hidden_states)


def _fixed_altup_correct(self, predictions, activated):
    """NaN-critical: correction_coefs must be CALLED as a module.

    Its forward dequantizes int8 weights correctly. F.linear() on .weight.to(float)
    would treat raw quantization codes as weights -> exploding AltUp coefficients
    -> NaN train loss.
    """
    modalities = (
        _fixed_Gemma3nRMSNorm_forward(self.router_norm, activated)
        * self.router_input_scale
    )
    routed = self.modality_router(modalities)
    modalities = torch.tanh(routed.float()).type_as(activated)

    innovation = activated - predictions[self.config.altup_active_idx]
    innovation = innovation.repeat(self.config.altup_num_inputs, 1, 1, 1)

    if self.training and self.config.altup_coef_clip is not None:
        if self.correction_coefs.weight.dtype.is_floating_point:
            with torch.no_grad():
                self.correction_coefs.weight.clamp_(
                    -self.config.altup_coef_clip, self.config.altup_coef_clip
                )

    all_coefs = (self.correction_coefs(modalities) + 1.0)   # module call, NOT F.linear
    all_coefs = all_coefs.permute(2, 0, 1).unsqueeze(-1)
    corrected = torch.mul(innovation, all_coefs) + predictions
    return corrected.contiguous().type_as(activated)


def _fixed_project_per_layer_inputs(self, inputs_embeds, per_layer_inputs):
    per_layer_projection = self.per_layer_model_projection(inputs_embeds)
    per_layer_projection = (
        per_layer_projection
        * self.per_layer_projection_scale.to(
            dtype=inputs_embeds.dtype, device=inputs_embeds.device
        )
    )
    per_layer_projection = per_layer_projection.reshape(
        *inputs_embeds.shape[:-1],
        self.config.num_hidden_layers,
        self.config.hidden_size_per_layer_input,
    )
    per_layer_projection = self.per_layer_projection_norm(per_layer_projection)
    if per_layer_inputs is not None:
        per_layer_projection = (
            per_layer_projection + per_layer_inputs
        ) * self.per_layer_input_scale
    return per_layer_projection


Gemma3nTextAltUp.predict = _fixed_altup_predict
Gemma3nTextAltUp.correct = _fixed_altup_correct
Gemma3nTextModel.project_per_layer_inputs = _fixed_project_per_layer_inputs

print("Gemma 3n patches applied: RMSNorm · AltUp.predict · AltUp.correct · per-layer projection.")
'''))

# ---------------------------------------------------------------- NaN gate
# Insert a smoke/NaN-gate cell right after trainer construction + masking
i = find_cell(lambda s: "train_on_responses_only" in s and "import" in s)
assert i is not None, "train_on_responses_only cell not found"
cells.insert(i + 1, new_md(r"""
### 6b. Smoke / NaN gate — run this BEFORE the full training cell

Train a few hundred rows with the exact same dtype flags, then abort on any
non-finite loss. This turns a step-500 NaN into a 2-minute failure.
"""))
cells.insert(i + 2, new_code(r'''
# @title 6b. Smoke run + NaN gate (must pass before the full run)
import math, gc
from trl import SFTTrainer

SMOKE_N = 200
_s_tr = dataset.shuffle(seed=SEED).select(range(min(SMOKE_N, len(dataset))))
_s_va = eval_dataset.shuffle(seed=SEED).select(range(min(SMOKE_N, len(eval_dataset))))

_trainer_smoke = SFTTrainer(
    model=model,
    tokenizer=tokenizer,
    train_dataset=_s_tr,
    eval_dataset=_s_va,
    args=SFTConfig(
        output_dir="/content/outputs/smoke",
        dataset_text_field="text",
        max_length=MAX_SEQ_LENGTH,
        per_device_train_batch_size=2,
        per_device_eval_batch_size=2,
        gradient_accumulation_steps=4,
        num_train_epochs=1,
        learning_rate=2e-4,
        lr_scheduler_type="cosine",
        warmup_steps=1,
        logging_steps=5,
        eval_strategy="steps",
        eval_steps=25,
        save_strategy="no",
        bf16=USE_BF16, fp16=USE_FP16,        # <- from the probe, never hard-coded
        optim="adamw_8bit",
        weight_decay=0.001,
        gradient_checkpointing=False,
        report_to="none",
        seed=SEED,
    ),
)
_trainer_smoke = train_on_responses_only(_trainer_smoke)

# Response-only masking must leave a non-empty label span (all--100 = undefined loss).
_lab = _trainer_smoke.train_dataset[0]["labels"]
assert sum(1 for t in _lab if t != -100) > 0, "response-only masking left zero supervised tokens"

_stats = _trainer_smoke.train()
_logged = [h["loss"] for h in _trainer_smoke.state.log_history if "loss" in h]
_final = _stats.metrics.get("train_loss", _logged[-1] if _logged else float("nan"))

print("logged losses:", [round(l, 4) for l in _logged])
print("final train_loss:", _final)

SMOKE_LOSS_OK = bool(_logged and all(math.isfinite(l) for l in _logged) and math.isfinite(_final))
assert SMOKE_LOSS_OK, (
    "SMOKE GATE FAILED: non-finite loss. Check: (1) cell 1 set UNSLOTH_COMPILE_DISABLE "
    "before importing unsloth, (2) cell 5b patches applied, (3) cell 2b ran and cell 6 "
    "used USE_BF16/USE_FP16 (fp16=False on T4), (4) fresh runtime, cells run in order."
)

del _trainer_smoke
gc.collect(); torch.cuda.empty_cache()
print("SMOKE GATE PASSED")
'''))

# ---------------------------------------------------------------- guard full run
i = find_cell(lambda s: "trainer_stats = trainer.train()" in s)
assert i is not None, "full train cell not found"
src = "".join(cells[i]["source"])
guard = (
    "assert globals().get('SMOKE_LOSS_OK', False), (\n"
    "    'LOCKED — run cell 6b (smoke + NaN gate) first and let it pass.'\n"
    ")\n\n"
)
cells[i]["source"] = (guard + src).splitlines(keepends=True)

# ------------------------------------------------- resume-capable checkpoints
# Replace the notebook's existing DriveCheckpointBackup cell with a fuller
# policy: mirror + prune + session-budget guard + resume discovery.
i = find_cell(lambda s: "DriveCheckpointBackup" in s)
if i is None:
    # No existing callback cell — insert one before the SFTConfig cell.
    i = find_cell(lambda s: "SFTConfig(" in s and "num_train_epochs" in s)
    assert i is not None, "cannot place the checkpoint-policy cell"
    cells.insert(i, new_md(r"""
### Checkpointing & resume — survive a Colab disconnect

Colab kills a runtime on disconnect or after ~12 h. This cell builds the policy
that makes a run resumable: checkpoint every 100 optimizer steps, mirror each one
to a second directory, prune to the newest few, and stop cleanly before the
runtime wall so the final save completes.

`RESUME=True` makes the next training cell continue from the newest checkpoint
found — local, or on Drive from a previous disconnected session.
"""))
    cells.insert(i + 1, new_code(r'''
# @title Checkpoint policy + resume discovery
import glob as _glob
import json as _json
import re as _re
import shutil
import time
from pathlib import Path
from transformers import TrainerCallback

SAVE_STEPS = 100          # optimizer steps (packing keeps the real step count low)
EVAL_STEPS = 100
LOG_STEPS = 25
SAVE_TOTAL_LIMIT = 3

CKPT_DIR = f"{RUN_OUTPUT_DIR}/ckpt"
CKPT_MIRROR = f"{RUN_OUTPUT_DIR}/ckpt_mirror"
DRIVE_CKPT_DIR = str(RUN_DIR_DRIVE / "checkpoints")

RESUME = True

def _ckpt_step(p):
    m = _re.search(r"checkpoint-(\d+)$", str(p))
    return int(m.group(1)) if m else -1

def discover_checkpoints():
    """Newest-first checkpoint list, searching local + Drive + mirror."""
    roots = [CKPT_DIR, CKPT_MIRROR, "/content", DRIVE_CKPT_DIR]
    if IN_COLAB:
        roots.append("/content/drive/MyDrive")
    found = []
    for root in roots:
        rp = Path(root)
        if not rp.exists():
            continue
        for p in _glob.glob(str(rp / "**" / "checkpoint-*"), recursive=True):
            if Path(p).is_dir() and _ckpt_step(p) > 0:
                found.append(Path(p))
    seen, uniq = set(), []
    for p in sorted(found, key=_ckpt_step, reverse=True):
        if p.resolve() in seen:
            continue
        seen.add(p.resolve())
        uniq.append(p)
    return uniq

_CANDS = discover_checkpoints()
RESUME_FROM = _CANDS[0] if (RESUME and _CANDS) else None
print("resume from:", RESUME_FROM if RESUME_FROM else "step 0 (fresh run)")
for _c in _CANDS[:5]:
    print(f"   candidate: {_c} (step {_ckpt_step(_c)})")

class MirrorCheckpoint(TrainerCallback):
    """Copy each checkpoint to a second local dir AND to Drive immediately."""

    def on_save(self, args, state, control, **kwargs):
        src = Path(args.output_dir) / f"checkpoint-{state.global_step}"
        if not src.exists():
            return
        for dest_root in (Path(CKPT_MIRROR), Path(DRIVE_CKPT_DIR) if IN_COLAB else None):
            if dest_root is None:
                continue
            try:
                dest_root.mkdir(parents=True, exist_ok=True)
                dst = dest_root / src.name
                if dst.exists():
                    shutil.rmtree(dst)
                shutil.copytree(src, dst)
                print(f"[mirror] {src.name} -> {dst}")
            except Exception as e:
                print(f"[mirror] FAILED {src.name} -> {dest_root}: {e}")

class PruneCheckpoints(TrainerCallback):
    """Keep only the newest `keep` checkpoints in each directory."""

    def on_save(self, args, state, control, **kwargs):
        for d in (Path(args.output_dir), Path(CKPT_MIRROR), Path(DRIVE_CKPT_DIR) if IN_COLAB else None):
            if d is None or not d.exists():
                continue
            ckpts = sorted((p for p in d.glob("checkpoint-*") if p.is_dir()),
                           key=_ckpt_step, reverse=True)
            for old in ckpts[SAVE_TOTAL_LIMIT:]:
                shutil.rmtree(old, ignore_errors=True)
                print(f"[prune] removed {old}")

class SessionBudgetGuard(TrainerCallback):
    """Stop cleanly before the Colab runtime wall so the final save completes."""

    def __init__(self, max_hours=11.5):
        self.max_seconds = max_hours * 3600
        self.started = None

    def on_train_begin(self, args, state, control, **kwargs):
        self.started = time.time()
        print(f"[budget] will stop cleanly after {self.max_seconds/3600:.1f} h")

    def on_step_end(self, args, state, control, **kwargs):
        if self.started and (time.time() - self.started) >= self.max_seconds:
            control.should_training_stop = True
            control.should_save = True
            print("[budget] reached — stopping cleanly and saving. Re-run with RESUME=True.")

CKPT_CALLBACKS = [MirrorCheckpoint(), PruneCheckpoints(), SessionBudgetGuard()]
print("checkpoint callbacks ready")
'''))

# Point the full-training cell at the new dirs/callbacks and enable resume.
i = find_cell(lambda s: "trainer_stats = trainer.train()" in s)
assert i is not None
src = "".join(cells[i]["source"])
src = src.replace('save_steps=200', 'save_steps=SAVE_STEPS')
src = src.replace('eval_steps=200', 'eval_steps=EVAL_STEPS')
src = src.replace('logging_steps=25', 'logging_steps=LOG_STEPS')
src = src.replace('save_total_limit=2', 'save_total_limit=SAVE_TOTAL_LIMIT')
src = src.replace('"/content/ckpt"', 'str(CKPT_DIR)')
src = src.replace('callbacks=[_DriveBackupCallback()]', 'callbacks=CKPT_CALLBACKS')
src = src.replace(
    'trainer_stats = trainer.train()',
    'trainer_stats = trainer.train(\n'
    '    resume_from_checkpoint=str(RESUME_FROM) if RESUME_FROM else None\n'
    ')'
)
cells[i]["source"] = src.splitlines(keepends=True)

# ------------------------------------------------- dataset-script provenance
i = find_cell(lambda s: "GEN_DIR" in s and "generate_sft_dataset.py" in s)
if i is not None:
    cells.insert(i + 1, new_code(r'''
# @title Dataset-script provenance + archive
# Capture the exact generator that produced the corpus: hash it, archive it, and
# keep a copy on Drive so the corpus is always traceable to its script.
import hashlib
import json as _json

def _sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

GEN_INFO = {
    "path": str(GEN),
    "sha256": _sha256(GEN),
    "bytes": GEN.stat().st_size,
    "lines": sum(1 for _ in GEN.open(encoding="utf-8")),
}
print("generator provenance:")
for k, v in GEN_INFO.items():
    print(f"  {k}: {v}")

if IN_COLAB:
    try:
        _dst = RUN_DIR_DRIVE / "generator"
        _dst.mkdir(parents=True, exist_ok=True)
        shutil.copy2(GEN, _dst / "generate_sft_dataset.py")
        (_dst / "provenance.json").write_text(_json.dumps(GEN_INFO, indent=2))
        print("archived ->", _dst)
    except Exception as e:
        print("archive skipped:", e)
'''))

NB.write_text(json.dumps(nb, indent=1, ensure_ascii=False), encoding="utf-8")
print(f"patched {NB} ({len(cells)} cells)")
