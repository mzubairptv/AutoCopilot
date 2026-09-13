#!/usr/bin/env python
"""Download + verify the eval model bound by the SLM rung.

Fetches the base `gemma-2-2b-it` Q4_K_M GGUF for the llama-server dev/eval rung
(see tools/notebooks/README.md, "Running the base model"). ADR-030 swapped the
bound model from `gemma-3n-E2B-it` Q4_K_M (~2.79 GB) to this one (~1.59 GB) —
roughly half the footprint. Uses hf_transfer parallel-chunk downloads when
available (much faster than a single stream) and VERIFIES the file's sha256
against the Hugging Face API's LFS oid before declaring success — a truncated or
corrupted artifact never passes.

Usage:
    py tools/eval/download_eval_model.py [--dest DIR]

Default dest: ../aaos-eval relative to this repo (C:\\Users\\<user>\\aaos-eval
on this machine). Gated mirror note: the official google/gemma-2-2b-it repo
requires accepting the Gemma license; lmstudio-community's GGUF mirror is
ungated. Either way the sha256 check pins integrity to the canonical LFS object.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import urllib.request
from pathlib import Path

REPO = "lmstudio-community/gemma-2-2b-it-GGUF"
FILENAME = "gemma-2-2b-it-Q4_K_M.gguf"
API = f"https://huggingface.co/api/models/{REPO}/tree/main"


def expected_sha256() -> str:
    with urllib.request.urlopen(API, timeout=30) as r:
        tree = json.load(r)
    for entry in tree:
        if entry.get("path") == FILENAME:
            lfs = entry.get("lfs")
            if lfs and "oid" in lfs:
                return lfs["oid"]  # sha256 of the LFS object
    raise SystemExit(f"{FILENAME} not found (or has no LFS oid) in {API}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dest", default=str(Path.home() / "aaos-eval"))
    args = ap.parse_args()
    dest = Path(args.dest)
    dest.mkdir(parents=True, exist_ok=True)
    # hf_transfer is deprecated; modern hub uses Xet high-performance transfers.
    os.environ.setdefault("HF_XET_HIGH_PERFORMANCE", "1")

    from huggingface_hub import hf_hub_download  # after env set

    want = expected_sha256()
    print(f"expected sha256: {want}", flush=True)
    print(f"downloading {REPO}/{FILENAME} -> {dest}", flush=True)

    path = hf_hub_download(repo_id=REPO, filename=FILENAME, local_dir=str(dest))
    got = hashlib.sha256(Path(path).read_bytes()).hexdigest()
    print(f"actual   sha256: {got}", flush=True)
    if got != want:
        print("SHA256 MISMATCH — artifact corrupted/truncated; DO NOT USE", flush=True)
        return 1
    print("VERIFIED — sha256 matches the HF LFS oid", flush=True)
    print(f"DONE: {path}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
