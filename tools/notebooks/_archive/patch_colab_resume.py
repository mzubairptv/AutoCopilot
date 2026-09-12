#!/usr/bin/env python3
"""Second-pass patch: add resume-capable checkpointing + generator provenance to
the ALREADY-PATCHED Colab notebook.

`patch_colab_nb.py` applies the NaN fix (dtype probe, patches, smoke gate). This
script layers the Colab-side resume features on top, mirroring the Kaggle twin:

  * checkpoint policy: mirror + prune + session-budget guard
  * resume discovery across local / content / Drive
  * training cell rewired to use them (resume_from_checkpoint)
  * generator script captured, hashed, archived to Drive

Idempotent: refuses to run twice.

Run:  python tools/notebooks/patch_colab_resume.py
"""

import json
from pathlib import Path

NB = Path(__file__).resolve().parent / "Gemma3N_4B_AAOS_Conversational.ipynb"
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


if any("CKPT_CALLBACKS" in "".join(c.get("source", [])) for c in cells):
    raise SystemExit(f"{NB.name} already carries the resume patch; nothing to do.")

# ------------------------------------------------------------ checkpoint policy
# Insert before the training-configuration (SFTConfig) cell.
i = find_cell(lambda s: "SFTConfig(" in s and "num_train_epochs" in s)
assert i is not None, "SFTConfig cell not found"
cells.insert(i, new_md(r"""
### Checkpointing & resume — survive a Colab disconnect

Colab kills a runtime on disconnect or after ~12 h. This cell builds the policy
that makes a run resumable: checkpoint every 100 optimizer steps, mirror each one
to a second local directory **and** to Drive, prune to the newest few, and stop
cleanly before the runtime wall so the final save completes.

`RESUME = True` makes the training cell continue from the newest checkpoint it
can find — local, or on Drive from a previous disconnected session.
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

# The SFTConfig cell below retargets output_dir at CKPT_DIR, so the run root must
# be defined HERE (this cell runs first). Everything — checkpoints, mirror, Drive
# copies — hangs off this one path.
RUN_OUTPUT_DIR = f"/content/outputs/{RUN_ID}"

SAVE_STEPS = 100          # optimizer steps (packing keeps the real step count low)
EVAL_STEPS = 100
LOG_STEPS = 25
SAVE_TOTAL_LIMIT = 3

CKPT_DIR = f"{RUN_OUTPUT_DIR}/ckpt"
CKPT_MIRROR = f"{RUN_OUTPUT_DIR}/ckpt_mirror"
DRIVE_CKPT_DIR = str(RUN_DIR_DRIVE / "checkpoints")

RESUME = True             # set False to force a fresh run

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
        try:
            key = p.resolve()
        except Exception:
            key = str(p)
        if key in seen:
            continue
        seen.add(key)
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
        dests = [Path(CKPT_MIRROR)]
        if IN_COLAB:
            dests.append(Path(DRIVE_CKPT_DIR))
        for dest_root in dests:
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
    """Keep only the newest SAVE_TOTAL_LIMIT checkpoints in each directory."""

    def on_save(self, args, state, control, **kwargs):
        dirs = [Path(args.output_dir), Path(CKPT_MIRROR)]
        if IN_COLAB:
            dirs.append(Path(DRIVE_CKPT_DIR))
        for d in dirs:
            if not d.exists():
                continue
            ckpts = sorted(
                (p for p in d.glob("checkpoint-*") if p.is_dir()),
                key=_ckpt_step, reverse=True,
            )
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
            control.should_save = True          # force a final checkpoint
            print("[budget] reached — stopping cleanly and saving. Re-run with RESUME=True.")


CKPT_CALLBACKS = [MirrorCheckpoint(), PruneCheckpoints(), SessionBudgetGuard()]
print("checkpoint callbacks ready:", [type(c).__name__ for c in CKPT_CALLBACKS])
'''))

# ------------------------------------------------- generator provenance
# The Colab notebook's generator lives in a `Path("/content/generate_sft_dataset.py")`
# lookup inside a larger data-locating cell (GEN_DIR is a Kaggle-twin name).
i = find_cell(lambda s: "generate_sft_dataset.py" in s and "subprocess" in s)
assert i is not None, "generator-locate cell not found"
cells.insert(i + 1, new_code(r'''
# @title Dataset-script auto-capture, provenance + self-heal
# The corpus is worthless without the exact script that produced it. This cell:
#   1. hashes the generator (sha256 + size + line count) so the corpus is always
#      traceable to its producing script;
#   2. archives a copy with a provenance.json next to the run (Drive when mounted);
#   3. optionally inlines the whole script into the notebook (INLINE_GENERATOR = True)
#      so the notebook is self-contained even if the file is missing.
# A previously-inlined copy is written back out and used if nothing else is found —
# the notebook heals itself.
import hashlib
import json as _json
from pathlib import Path

INLINE_GENERATOR = True
GEN_SENTINEL = Path("/content/generate_sft_dataset.py")


def _sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


# 1. Self-heal: restore a previously inlined generator before looking anywhere else.
if not GEN_SENTINEL.exists():
    _inlined = globals().get("GENERATOR_SOURCE_INLINED")
    if _inlined:
        GEN_SENTINEL.write_text(_inlined, encoding="utf-8")
        print("restored generator from the inlined copy")

# 2. Locate: the cell above binds `gen`; else the conventional upload locations.
if not GEN_SENTINEL.exists():
    for _cand in (globals().get("gen"),
                  Path("/content/drive/MyDrive/generate_sft_dataset.py"),
                  DATASET_DIR_DRIVE / "generate_sft_dataset.py",
                  RUN_DIR_DRIVE / "generator" / "generate_sft_dataset.py"):
        if _cand and Path(_cand).exists():
            GEN_SENTINEL = Path(_cand)
            break

if not GEN_SENTINEL.exists():
    print("generator not found — upload generate_sft_dataset.py to /content/ "
          "(or place the corpus on Drive) to record provenance")
else:
    GEN_SENTINEL = Path(GEN_SENTINEL)
    GEN = GEN_SENTINEL
    GEN_INFO = {
        "path": str(GEN),
        "sha256": _sha256(GEN),
        "bytes": GEN.stat().st_size,
        "lines": sum(1 for _ in GEN.open(encoding="utf-8")),
    }
    print("generator provenance:")
    for k, v in GEN_INFO.items():
        print(f"  {k}: {v}")

    # 3. Archive next to the run.
    if IN_COLAB:
        try:
            _dst = RUN_DIR_DRIVE / "generator"
            _dst.mkdir(parents=True, exist_ok=True)
            shutil.copy2(GEN, _dst / "generate_sft_dataset.py")
            (_dst / "provenance.json").write_text(_json.dumps(GEN_INFO, indent=2))
            print("archived ->", _dst)
        except Exception as e:
            print("archive skipped:", e)

    # 4. Optionally inline the source so this notebook survives losing the file.
    if INLINE_GENERATOR:
        globals()["GENERATOR_SOURCE_INLINED"] = GEN.read_text(encoding="utf-8")
        print(f"generator inlined ({GEN_INFO['lines']} lines) — notebook is self-contained")
'''))

print("inserted Colab generator provenance cell")

# ------------------------------------------------- rewire the SFTConfig cell
# NOTE: in the Colab notebook the SFTConfig lives in its OWN cell, separate from
# the trainer cell — so target the config cell by its distinctive content, not
# by the presence of trainer.train().
i = find_cell(lambda s: "training_args = SFTConfig(" in s)
assert i is not None, "SFTConfig cell not found"
src = "".join(cells[i]["source"])

# The config cell hard-codes its own output_dir; retarget it at the checkpoint dir
# so the TrainerCallback mirror/prune callbacks (which read args.output_dir) and the
# resume discovery agree on one location.
_shared_output = (
    "RUN_OUTPUT_DIR = f\"/content/outputs/{RUN_ID}\"\n\n"
)

replacements = [
    ("    output_dir=RUN_OUTPUT_DIR,\n", "    output_dir=str(CKPT_DIR),\n"),
    ("logging_steps=25,", "logging_steps=LOG_STEPS,"),
    ("save_steps=200,", "save_steps=SAVE_STEPS,"),
    ("eval_steps=200,", "eval_steps=EVAL_STEPS,"),
    ("save_total_limit=2,", "save_total_limit=SAVE_TOTAL_LIMIT,"),
]
for old, new in replacements:
    if old in src:
        src = src.replace(old, new)
        print("rewired [config]:", old.strip(), "->", new.strip())
    else:
        print("NOTE: pattern not found in config cell:", old.strip())

# Drop the now-duplicate RUN_OUTPUT_DIR definition: the policy cell above owns it,
# and leaving a second (identical) assignment here just invites drift.
_drop = 'RUN_OUTPUT_DIR = f"/content/outputs/{RUN_ID}"\n\n'
if _drop in src:
    src = src.replace(_drop, "")
    print("dropped duplicate RUN_OUTPUT_DIR from config cell (owned by policy cell)")

cells[i]["source"] = src.splitlines(keepends=True)

# ------------------------------------------------- rewire the trainer cell
j = find_cell(lambda s: "trainer = SFTTrainer(" in s)
assert j is not None, "SFTTrainer cell not found"
src = "".join(cells[j]["source"])
if "callbacks=callbacks" in src:
    src = src.replace("callbacks=callbacks", "callbacks=CKPT_CALLBACKS")
    print("rewired [trainer]: callbacks=callbacks -> callbacks=CKPT_CALLBACKS")
else:
    print("NOTE: callbacks=callbacks not found in trainer cell")
cells[j]["source"] = src.splitlines(keepends=True)

# ------------------------------------------------- retire the legacy Drive cell
# The old `DriveCheckpointBackup` cell is now superseded by MirrorCheckpoint
# (which also handles the local mirror + pruning + session budget). Neutralise it
# so nothing double-copies to Drive.
k = find_cell(lambda s: "class DriveCheckpointBackup" in s)
assert k is not None, "legacy DriveCheckpointBackup cell not found"
cells[k]["source"] = new_code(
    "# Legacy single-purpose Drive backup — SUPERSEDED by `CKPT_CALLBACKS` above\n"
    "# (MirrorCheckpoint does the same Drive copy *plus* a local mirror, pruning,\n"
    "# and a session-budget guard). Left as a no-op for reference.\n"
    "# callbacks = [DriveCheckpointBackup(RUN_DIR_DRIVE / \"checkpoints\", enabled=IN_COLAB)]\n"
)["source"]
print("retired legacy DriveCheckpointBackup cell ->", k)

# Its markdown header now describes a cell that no longer does anything — retitle.
h = k - 1
if h >= 0 and cells[h]["cell_type"] == "markdown":
    md_src = "".join(cells[h]["source"])
    if "Checkpoint backups to Drive" in md_src:
        cells[h]["source"] = new_md(
            "### Legacy backup callback (retired)\n\n"
            "Kept only as a reference. The live backup path is the "
            "`CKPT_CALLBACKS` policy cell above."
        )["source"]
        print("retitled stale markdown header ->", h)

# ------------------------------------------------- rewire the full-train cell
m = find_cell(lambda s: "trainer_stats = trainer.train(" in s)
assert m is not None, "full-train cell not found"
src = "".join(cells[m]["source"])
if "resume_from_checkpoint" not in src:
    src = src.replace(
        "trainer_stats = trainer.train()",
        "trainer_stats = trainer.train(\n"
        "    resume_from_checkpoint=str(RESUME_FROM) if RESUME_FROM else None\n"
        ")",
    )
    cells[m]["source"] = src.splitlines(keepends=True)
    print("rewired [train]: resume_from_checkpoint wired to RESUME_FROM")
else:
    print("NOTE: resume_from_checkpoint already present in train cell")

NB.write_text(json.dumps(nb, indent=1, ensure_ascii=False), encoding="utf-8")
print(f"\npatched {NB} ({len(cells)} cells)")
