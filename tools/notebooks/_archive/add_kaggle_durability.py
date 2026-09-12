#!/usr/bin/env python3
"""Add the missing durability pieces to the KAGGLE notebook.

The Kaggle twin already has checkpoint mirroring, pruning, a session-budget
guard, a finite-loss guard, resume discovery, an inventory, and a stray-sync
sweep. This script closes the remaining gaps:

  * §5e  — DiskSpaceGuard: stop cleanly before `/kaggle/working` (20 GB cap)
           fills, instead of dying with a truncated checkpoint mid-save.
  * §8b  — adapter mirror + a single zip bundle of every artifact, so the
           final LoRA has a second copy and is cheap to carry forward as a
           Kaggle Input next session.
  * §12b — run-state sidecar (JSON): what finished, at which step, with which
           corpus hash — so a resume does not have to infer it from filenames.

Idempotent: refuses to run twice.

Run:  python tools/notebooks/add_kaggle_durability.py
"""

import json
from pathlib import Path

NB = Path(__file__).resolve().parent / "Gemma3N_4B_AAOS_Conversational_kaggle.ipynb"
nb = json.loads(NB.read_text(encoding="utf-8"))
cells = nb["cells"]


def find_cell(pred):
    for i, c in enumerate(cells):
        if c["cell_type"] == "code" and pred("".join(c.get("source", []))):
            return i
    return None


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


if any("DiskSpaceGuard" in "".join(c.get("source", [])) for c in cells):
    raise SystemExit(f"{NB.name} already carries the durability patch; nothing to do.")

# ---------------------------------------------------------------- §5e disk guard
# Insert right after the §5d callbacks cell.
i = find_cell(lambda s: "CKPT_CALLBACKS = [" in s and "SessionBudgetGuard(max_hours" in s)
assert i is not None, "§5d callbacks cell not found"
cells.insert(i + 1, new_md(r"""
### 5e. Disk-space guard — `/kaggle/working` is capped at 20 GB

Kaggle allows only **20 GB** in `/kaggle/working`, and a full Gemma 3n checkpoint
plus the corpus plus the adapter add up fast. If the disk fills mid-save, the
checkpoint is written **truncated** — it looks present but will not load, which is
worse than no checkpoint at all.

`DiskSpaceGuard` samples free space on every save and stops the run *cleanly*
while there is still headroom, so the last checkpoint is complete. It runs
alongside `SessionBudgetGuard`: whichever limit comes first, the run ends well.
"""))
cells.insert(i + 2, new_code(r'''
# @title 5e. Disk-space guard — stop before /kaggle/working fills
import shutil as _shutil

# /kaggle/working is capped at 20 GB. Stop while there is still room to write a
# COMPLETE checkpoint: a truncated checkpoint is worse than none, because resume
# treats it as valid and fails deep inside load_state_dict.
MIN_FREE_GB = 2.0          # never let free space drop below this
WATCH_DIR = WORK           # the saved output tree


def _free_gb(path=WATCH_DIR):
    try:
        return _shutil.disk_usage(str(path)).free / (1024 ** 3)
    except Exception:
        return float("inf")


class DiskSpaceGuard(TrainerCallback):
    """Stop cleanly before the working disk fills (truncated checkpoints are fatal)."""

    def __init__(self, min_free_gb=MIN_FREE_GB, check_every=10):
        self.min_free_gb = min_free_gb
        self.check_every = check_every
        self.last = None

    def on_train_begin(self, args, state, control, **kwargs):
        self.last = _free_gb()
        print(f"[disk] {self.last:.1f} GB free in {WATCH_DIR} "
              f"(stop floor {self.min_free_gb:.1f} GB)")

    def on_step_end(self, args, state, control, **kwargs):
        if state.global_step % self.check_every:
            return
        free = _free_gb()
        if free < self.min_free_gb:
            control.should_training_stop = True
            control.should_save = True
            print(
                f"[disk] FREE SPACE LOW ({free:.2f} GB < {self.min_free_gb:.1f} GB) "
                f"at step {state.global_step} — stopping cleanly and saving. "
                "Free space (or lower SAVE_TOTAL_LIMIT), then re-run with RESUME=True."
            )
        self.last = free


# Fold the guard into the callback list built in §5d — same list, used by cell 8.
CKPT_CALLBACKS.append(DiskSpaceGuard())
print("checkpoint callbacks now:", [type(c).__name__ for c in CKPT_CALLBACKS])
print("free space:", f"{_free_gb():.1f} GB")
'''))
print("inserted §5e disk guard")

# ------------------------------------------------------- §8b artifact durability
# Insert right after the full-training cell (which writes FINAL_LORA).
j = find_cell(lambda s: "FINAL_LORA" in s and "trainer_stats = trainer.train(" in s)
assert j is not None, "§8 full-training cell not found"
cells.insert(j + 1, new_md(r"""
### 8b. Adapter backup + artifact bundle

The checkpoints are mirrored, but the **final LoRA adapter** is written once to a
single path — if that write is interrupted there is no second copy. This cell:

* mirrors the adapter (and tokenizer) into `adapters_backup/`;
* zips every artifact into **one** archive, which is far easier to re-attach as a
  Kaggle Input next session than a tree of loose files.

Run it after cell 8. It is safe to re-run.
"""))
cells.insert(j + 2, new_code(r'''
# @title 8b. Adapter mirror + single-archive artifact bundle
import shutil as _shutil
import zipfile as _zipfile

if "FINAL_LORA" not in globals():
    raise RuntimeError("Run cell 8 first — no adapter to back up yet.")

ADAPTER_BACKUP = WORK / "adapters_backup"
ADAPTER_BACKUP.mkdir(parents=True, exist_ok=True)

# 1. Mirror the adapter next to the checkpoint mirror.
_dst = ADAPTER_BACKUP / FINAL_LORA.name
if _dst.exists():
    _shutil.rmtree(_dst)
_shutil.copytree(FINAL_LORA, _dst)
print(f"[adapter mirror] {FINAL_LORA} -> {_dst}")

# 2. Bundle everything worth carrying into the next session.
#    NOTE: real copies, never symlinks. `shutil.make_archive` records a symlinked
#    directory as an EMPTY zip entry, so a symlink-based bundle silently archives
#    nothing — verified, and why this copies instead.
BUNDLE = WORK / "aaos_gemma3n_artifacts"
BUNDLE.mkdir(parents=True, exist_ok=True)

_bundle_items = [FINAL_LORA, ADAPTER_BACKUP, CKPT_BACKUP_DIR]
_generator_dir = WORK / "artifacts" / "generator"
if _generator_dir.exists():
    _bundle_items.append(_generator_dir)
_run_meta = WORK / "run_metadata.json"
if _run_meta.exists():
    _bundle_items.append(_run_meta)

_staged = 0
for item in _bundle_items:
    item = Path(item)
    if not item.exists() or item.parent == BUNDLE:
        continue
    target = BUNDLE / item.name
    try:
        if target.exists():
            _shutil.rmtree(target) if target.is_dir() else target.unlink()
        if item.is_dir():
            _shutil.copytree(item, target)
        else:
            _shutil.copy2(item, target)
        _staged += 1
    except Exception as e:
        print(f"[bundle] skipped {item.name}: {e}")
print(f"bundle staged: {_staged} item(s) under {BUNDLE}")


def _zip_tree(base_no_ext, root):
    """Zip a directory without following symlinks (make_archive gets this wrong)."""
    root = Path(root)
    with _zipfile.ZipFile(base_no_ext + ".zip", "w", _zipfile.ZIP_DEFLATED) as z:
        for p in sorted(root.rglob("*")):
            if p.is_symlink():
                continue
            rel = p.relative_to(root)
            if p.is_dir():
                z.writestr(str(rel).replace("\\", "/") + "/", "")
            else:
                z.write(p, str(rel).replace("\\", "/"))
    return Path(base_no_ext + ".zip")


# 3. Zip the bundle — one file to re-attach as an Input next session.
try:
    ARTIFACT_ZIP = _zip_tree(str(WORK / "aaos_gemma3n_artifacts"), BUNDLE)
    with _zipfile.ZipFile(ARTIFACT_ZIP) as _z:
        _n = len(_z.namelist())
        _ok = _z.testzip() is None
    _size = ARTIFACT_ZIP.stat().st_size / (1024 ** 2)
    print(f"[bundle] archive written: {ARTIFACT_ZIP}  ({_size:.1f} MB, {_n} entries, valid={_ok})")
    assert _n > 1, "archive has only directory entries — the bundle would be empty"
    print("Next session: Add Input -> Notebook Outputs -> this .zip, or just the")
    print("adapters_backup/ + ckpt_backup/ trees.")
except Exception as e:
    ARTIFACT_ZIP = None
    print(f"[bundle] archive skipped: {e}")

print()
print("IMPORTANT: none of this is durable until you File -> Save Version.")
'''))
print("inserted §8b adapter backup + bundle")

# --------------------------------------------------------- §12b run-state sidecar
k = find_cell(lambda s: '"run_id"' in s or "run_metadata =" in s)
assert k is not None, "§12 run metadata cell not found"
cells.insert(k + 1, new_md(r"""
### 12b. Run-state sidecar

A single small JSON that records **what actually finished** — which stages ran,
the last checkpoint step, the corpus/generator hashes, and whether evaluation
passed. Resume logic should read intent from this file, not infer it from which
directories happen to exist.
"""))
cells.insert(k + 2, new_code(r'''
# @title 12b. Run-state sidecar — what finished, in one file
import time as _time
import json as _json

RUN_STATE_PATH = WORK / "run_state.json"

_cands_now = discover_checkpoints()
_last_step = _ckpt_step(_cands_now[0]) if _cands_now else 0

run_state = {
    "updated_at": _time.strftime("%Y-%m-%d %H:%M:%S"),
    "run_id": globals().get("RUN_ID", None),
    "stages": {
        "smoke_gate_passed": bool(globals().get("SMOKE_LOSS_OK", False)),
        "full_train_done": bool(globals().get("FULL_TRAIN_OK", False)),
        "evaluation_done": "EVAL_GATE_OK" in globals() or "eval_metrics" in globals(),
    },
    "checkpointing": {
        "last_step": _last_step,
        "resume_from": str(RESUME_FROM) if RESUME_FROM else None,
        "save_steps": SAVE_STEPS,
        "save_total_limit": SAVE_TOTAL_LIMIT,
        "num_checkpoints_found": len(_cands_now),
    },
    "dataset": {
        "generator_sha256": globals().get("GEN_INFO", {}).get("sha256"),
        "corpus_dir": str(DATA_DIR) if "DATA_DIR" in globals() else None,
    },
    "environment": {
        "precision": "bfloat16" if USE_BF16 else ("float16" if USE_FP16 else "float32"),
        "max_seq_length": MAX_SEQ_LENGTH,
    },
}

RUN_STATE_PATH.write_text(_json.dumps(run_state, indent=2), encoding="utf-8")
print("run state ->", RUN_STATE_PATH)
print(_json.dumps(run_state, indent=2))
'''))
print("inserted §12b run-state sidecar")

NB.write_text(json.dumps(nb, indent=1, ensure_ascii=False), encoding="utf-8")
print(f"\npatched {NB} ({len(cells)} cells)")
