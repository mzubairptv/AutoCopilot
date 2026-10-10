#!/usr/bin/env python
"""Parallel-range download of the bound eval model (fallback when the HF
Xet/hf_transfer path stalls). Splits the file into N byte ranges fetched over
concurrent connections, then verifies sha256 against the HF API LFS oid.

The bound model is `gemma-2-2b-it` Q4_K_M (ADR-030, ~1.59 GB), which replaced
`gemma-3n-E2B-it` Q4_K_M (~2.79 GB).

Usage:
    py tools/eval/download_eval_model_parallel.py [--dest DIR] [--parts 16]
"""

from __future__ import annotations

import argparse
import concurrent.futures as cf
import hashlib
import json
import os
import sys
import urllib.request
from pathlib import Path

# Defaults are the ADR-030 bound model; --repo/--file select another candidate (plan Phase 2:
# Qwen2.5-1.5B-Instruct for the in-process runtime). The sha256 check below is unchanged.
REPO = "lmstudio-community/gemma-2-2b-it-GGUF"
FILENAME = "gemma-2-2b-it-Q4_K_M.gguf"
TREE = f"https://huggingface.co/api/models/{REPO}/tree/main"
URL = f"https://huggingface.co/{REPO}/resolve/main/{FILENAME}"


def select(repo: str, filename: str) -> None:
    global REPO, FILENAME, TREE, URL
    REPO, FILENAME = repo, filename
    TREE = f"https://huggingface.co/api/models/{REPO}/tree/main"
    URL = f"https://huggingface.co/{REPO}/resolve/main/{FILENAME}"


def meta() -> dict:
    req = urllib.request.Request(TREE, headers={"User-Agent": "aaos-eval"})
    with urllib.request.urlopen(req, timeout=30) as r:
        tree = json.load(r)
    for entry in tree:
        if entry.get("path") == FILENAME:
            return entry
    raise SystemExit(f"{FILENAME} not found in {TREE}")


def fetch_range(url: str, start: int, end: int, part_path: Path, total: int) -> None:
    # retry loop per part: transient CDN resets must not kill the whole fetch
    for attempt in range(6):
        try:
            done = part_path.stat().st_size if part_path.exists() else 0
            if done >= (end - start + 1):
                return  # part already complete (resume support)
            req = urllib.request.Request(
                url, headers={"User-Agent": "aaos-eval", "Range": f"bytes={start + done}-{end}"}
            )
            with urllib.request.urlopen(req, timeout=60) as r, open(part_path, "ab") as f:
                while True:
                    chunk = r.read(1 << 20)
                    if not chunk:
                        break
                    f.write(chunk)
            if part_path.stat().st_size >= (end - start + 1):
                return
        except Exception as e:
            print(f"  part {part_path.name} attempt {attempt + 1}: {type(e).__name__}: {str(e)[:80]}", flush=True)
    raise SystemExit(f"part {part_path.name} failed after retries")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dest", default=str(Path.home() / "aaos-eval"))
    ap.add_argument("--parts", type=int, default=16)
    ap.add_argument("--repo", default=REPO)
    ap.add_argument("--file", default=FILENAME)
    args = ap.parse_args()
    select(args.repo, args.file)

    entry = meta()
    total = entry["lfs"]["size"]
    want = entry["lfs"]["oid"]
    print(f"total: {total} bytes | expected sha256: {want}", flush=True)

    dest = Path(args.dest)
    dest.mkdir(parents=True, exist_ok=True)
    final = dest / FILENAME
    if final.exists() and final.stat().st_size == total:
        h = hashlib.sha256(final.read_bytes()).hexdigest()
        print("already complete; sha256:", "OK" if h == want else f"MISMATCH ({h})", flush=True)
        return 0 if h == want else 1

    bounds = []
    step = total // args.parts
    for i in range(args.parts):
        start = i * step
        end = (total - 1) if i == args.parts - 1 else (start + step - 1)
        bounds.append((start, end, dest / f"{FILENAME}.part{i:02d}"))

    t0 = __import__("time").time()
    with cf.ThreadPoolExecutor(max_workers=args.parts) as ex:
        futures = [ex.submit(fetch_range, URL, s, e, p, total) for s, e, p in bounds]
        for f in futures:
            f.result()

    # assemble
    with open(final, "wb") as out:
        for _, _, p in bounds:
            with open(p, "rb") as f:
                while True:
                    chunk = f.read(1 << 22)
                    if not chunk:
                        break
                    out.write(chunk)
    for _, _, p in bounds:
        p.unlink(missing_ok=True)

    size = final.stat().st_size
    print(f"assembled: {size} bytes (expected {total})", flush=True)
    if size != total:
        print("SIZE MISMATCH", flush=True)
        return 1
    h = hashlib.sha256(final.read_bytes()).hexdigest()
    print(f"actual sha256: {h}", flush=True)
    if h != want:
        print("SHA256 MISMATCH — do not use", flush=True)
        return 1
    dt = __import__("time").time() - t0
    print(f"VERIFIED — {size/1e6:.0f} MB in {dt:.0f}s ({size/1e6/dt:.1f} MB/s)", flush=True)
    print(f"DONE: {final}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
