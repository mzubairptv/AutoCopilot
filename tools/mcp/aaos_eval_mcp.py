#!/usr/bin/env python3
"""AuroCopilot model-experiment MCP server (dev tooling — never part of the app).

A Model Context Protocol server over stdio that lets an agent (Claude Code, or any MCP client)
run the project's OWN measurement instruments against local models and compare the results:

  list_models          GGUF files in the eval directory, with size and checksum status
  start_engine         start a local llama-server for one model (127.0.0.1 only)
  stop_engine          stop an engine this server started
  engine_status        which engines this server is running
  get_preamble         the exact measured system preamble (the starting point for prompt work)
  run_slm_eval         the scored 20-row SLM eval (app/eval/RealSlmEvalMain), optionally with an
                       EXPERIMENTAL preamble; returns the scorecard and the report path
  compare_reports      every SLM scorecard (committed + local) side by side
  run_knowledge_eval   the knowledge-answer eval (KnowledgeAnswerEvalTest) and its scorecard

Design rules, from the project's own measurement discipline:
  * Everything is local: engines bind 127.0.0.1, and no tool opens a remote connection (ADR-005).
  * A report always names what it measured: the model id comes from the file name and the
    quantization provenance from the file's real size and SHA-256 — never a hard-coded default
    (the mislabel this tool exists to prevent: a candidate's numbers filed under the bound
    model's artifact line).
  * Experimental prompts are named by content hash in the report (`iterx<sha8>`), so they never
    overwrite or pass for a measured iteration. Nothing here edits committed evaluation files —
    reports land in build/eval/; committing one is a human decision.

No third-party packages: JSON-RPC 2.0 over newline-delimited stdio, hand-rolled on the stdlib.
Run:  python tools/mcp/aaos_eval_mcp.py   (register it as a stdio MCP server in your editor)
Env:  AAOS_EVAL_DIR (default ~/aaos-eval), AAOS_LLAMA_SERVER (default <eval dir>/llama-server[.exe])
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

PROTOCOL_VERSION = "2024-11-05"
REPO = Path(__file__).resolve().parents[2]
EVAL_DIR = Path(os.environ.get("AAOS_EVAL_DIR", Path.home() / "aaos-eval"))
SERVER_EXE = Path(os.environ.get("AAOS_LLAMA_SERVER",
                                 EVAL_DIR / ("llama-server.exe" if os.name == "nt" else "llama-server")))
BUILD_EVAL = REPO / "build" / "eval"
COMMITTED_EVAL = REPO / "docs" / "evaluation"
DIST_LIB = REPO / "app" / "build" / "install" / "app" / "lib"
GRADLEW = REPO / ("gradlew.bat" if os.name == "nt" else "gradlew")
HARNESS = "com.aurocopilot.app.eval.RealSlmEvalMainKt"
SHA_CACHE = EVAL_DIR / ".aaos-sha256.json"

ENGINES: dict[int, dict] = {}  # port -> {"proc", "model", "log"}


# ------------------------------------------------------------------------------------ helpers

def _log(msg: str) -> None:
    print(f"[aaos-eval-mcp] {msg}", file=sys.stderr, flush=True)


def _sha256(path: Path) -> str:
    """SHA-256 of a model file, cached by (size, mtime) — a 1-2 GB file takes seconds to hash."""
    try:
        cache = json.loads(SHA_CACHE.read_text(encoding="utf-8"))
    except Exception:
        cache = {}
    st = path.stat()
    key = f"{path.name}|{st.st_size}|{int(st.st_mtime)}"
    if key in cache:
        return cache[key]
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(8 * 1024 * 1024), b""):
            h.update(block)
    cache[key] = h.hexdigest()
    try:
        SHA_CACHE.write_text(json.dumps(cache, indent=1), encoding="utf-8")
    except Exception:
        pass
    return cache[key]


def _model_path(model_file: str) -> Path:
    p = (EVAL_DIR / model_file).resolve()
    if p.parent != EVAL_DIR.resolve() or p.suffix.lower() != ".gguf":
        raise ValueError(f"model_file must be a .gguf file name inside {EVAL_DIR}")
    if not p.is_file():
        raise ValueError(f"no such model: {model_file} (see list_models)")
    return p


def _model_id(model_file: str) -> str:
    """Report model id = the file stem, lowercased, so the filename names what was measured."""
    return re.sub(r"[^a-z0-9._-]", "-", Path(model_file).stem.lower())


def _quantization(path: Path) -> str:
    m = re.search(r"(q\d_k_[a-z]|q\d_\d|f16|bf16|iq\d_[a-z]+)", path.name, re.I)
    quant = m.group(1).upper() if m else "unknown quantization"
    return f"{quant} ({path.name}, {path.stat().st_size:,} bytes, sha256 {_sha256(path)[:8]}...)"


def _port_free(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        return s.connect_ex(("127.0.0.1", port)) != 0


def _healthy(port: int) -> bool:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=3) as r:
            return r.status == 200
    except Exception:
        return False


def _ensure_dist() -> None:
    """The harness runs from the :app distribution; bring it up to date before every run.

    It used to build only when the distribution was MISSING, so an eval after any code change
    silently measured the old code (found 2026-10-18: a validator change was invisible to the
    harness). `installDist` is incremental, so an up-to-date tree costs a few seconds.
    """
    _log("building :app:installDist (incremental) ...")
    subprocess.run([str(GRADLEW), ":app:installDist", "-q"], cwd=REPO, check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)


def _build_fingerprint() -> str:
    """The commit being measured, `+dirty` when the tree has uncommitted changes (ADR-093)."""
    try:
        sha = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=REPO, capture_output=True,
                             text=True, check=True).stdout.strip()
        dirty = subprocess.run(["git", "status", "--porcelain"], cwd=REPO, capture_output=True,
                               text=True, check=True).stdout.strip()
        return sha + ("+dirty" if dirty else "")
    except Exception:
        return "unrecorded"


def _java(args: list[str], timeout: int) -> subprocess.CompletedProcess:
    cmd = ["java", "-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8",
           f"-Daaos.eval.build={_build_fingerprint()}",
           "-cp", str(DIST_LIB / "*"), HARNESS, *args]
    return subprocess.run(cmd, cwd=REPO, capture_output=True, timeout=timeout,
                          encoding="utf-8", errors="replace")


def _summary(report: dict) -> dict:
    fam = report.get("byFamily", {})
    tool = report.get("toolSelection", {})
    return {
        "model": report.get("provenance", {}).get("model"),
        "prompt": report.get("provenance", {}).get("prompt"),
        "quantization": report.get("provenance", {}).get("quantization"),
        "rows": report.get("totals", {}).get("rows"),
        "toolCorrect": f"{tool.get('correct')}/{tool.get('expected')}",
        "set": f"{fam.get('set', {}).get('correct')}/{fam.get('set', {}).get('rows')}",
        "read": f"{fam.get('read', {}).get('correct')}/{fam.get('read', {}).get('rows')}",
        "refusalMet": f"{report.get('refusalScored', {}).get('met')}/{report.get('refusalScored', {}).get('declared')}",
        "providerFailures": report.get("totals", {}).get("providerFailures"),
        "latencyP50Ms": report.get("latencyMs", {}).get("p50"),
    }


# -------------------------------------------------------------------------------------- tools

def list_models() -> dict:
    models = []
    for p in sorted(EVAL_DIR.glob("*.gguf")):
        st = p.stat()
        cached = False
        try:
            cache = json.loads(SHA_CACHE.read_text(encoding="utf-8"))
            cached = f"{p.name}|{st.st_size}|{int(st.st_mtime)}" in cache
        except Exception:
            pass
        models.append({"file": p.name, "sizeMB": round(st.st_size / 1e6), "modelId": _model_id(p.name),
                       "sha256Cached": cached})
    return {"evalDir": str(EVAL_DIR), "llamaServer": str(SERVER_EXE), "serverPresent": SERVER_EXE.is_file(),
            "models": models}


def start_engine(model_file: str, port: int = 8084, context: int = 4096) -> dict:
    path = _model_path(model_file)
    if port in ENGINES:
        raise ValueError(f"an engine is already running on {port} ({ENGINES[port]['model']}); stop it first")
    if not _port_free(port):
        raise ValueError(f"port {port} is in use by another process — pick another port")
    if not SERVER_EXE.is_file():
        raise ValueError(f"llama-server not found at {SERVER_EXE} (set AAOS_LLAMA_SERVER)")
    log = EVAL_DIR / f"mcp-engine-{port}.log"
    proc = subprocess.Popen(
        [str(SERVER_EXE), "-m", path.name, "--host", "127.0.0.1", "--port", str(port), "-c", str(context)],
        cwd=EVAL_DIR, stdout=log.open("w", encoding="utf-8"), stderr=subprocess.STDOUT)
    ENGINES[port] = {"proc": proc, "model": model_file, "log": str(log)}
    deadline = time.time() + 180
    while time.time() < deadline:
        if proc.poll() is not None:
            ENGINES.pop(port, None)
            tail = log.read_text(encoding="utf-8", errors="replace")[-1500:]
            raise ValueError(f"llama-server exited with {proc.returncode}:\n{tail}")
        if _healthy(port):
            return {"started": True, "port": port, "model": model_file, "baseUrl": f"http://127.0.0.1:{port}",
                    "log": str(log)}
        time.sleep(1)
    stop_engine(port)
    raise ValueError("llama-server did not become healthy within 180 s")


def stop_engine(port: int = 8084) -> dict:
    eng = ENGINES.pop(port, None)
    if eng is None:
        return {"stopped": False, "reason": f"no engine started by this server on {port}"}
    eng["proc"].terminate()
    try:
        eng["proc"].wait(timeout=15)
    except subprocess.TimeoutExpired:
        eng["proc"].kill()
    return {"stopped": True, "port": port, "model": eng["model"]}


def engine_status() -> dict:
    return {"engines": [{"port": p, "model": e["model"], "alive": e["proc"].poll() is None, "healthy": _healthy(p)}
                        for p, e in ENGINES.items()]}


def get_preamble() -> dict:
    _ensure_dist()
    r = _java(["--print-preamble"], timeout=60)
    if r.returncode != 0:
        raise ValueError(r.stderr[-1500:])
    return {"preamble": r.stdout, "note": "The measured iteration. Pass a variant as run_slm_eval(preamble=...)."}


def run_slm_eval(port: int = 8084, limit: int | None = None, preamble: str | None = None) -> dict:
    eng = ENGINES.get(port)
    if eng is None or not _healthy(port):
        raise ValueError(f"no healthy engine started by this server on {port} — call start_engine first")
    path = _model_path(eng["model"])
    _ensure_dist()
    args = [f"--base-url=http://127.0.0.1:{port}", f"--reports-dir={BUILD_EVAL}",
            f"--model-id={_model_id(path.name)}", f"--quantization={_quantization(path)}"]
    if limit:
        args.append(f"--limit={int(limit)}")
    tmp = None
    if preamble:
        tmp = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8")
        tmp.write(preamble)
        tmp.close()
        args.append(f"--preamble-file={tmp.name}")
    try:
        r = _java(args, timeout=3600)
    finally:
        if tmp:
            os.unlink(tmp.name)
    if r.returncode != 0:
        raise ValueError(f"harness failed ({r.returncode}):\n{r.stderr[-2000:]}")
    m = re.search(r"wrote (.+\.json)", r.stdout)
    if not m:
        raise ValueError("harness wrote no report:\n" + r.stdout[-2000:])
    report_path = Path(m.group(1).strip())
    if not report_path.is_absolute():
        report_path = REPO / report_path
    report = json.loads(report_path.read_text(encoding="utf-8"))
    rows = [line.strip() for line in r.stdout.splitlines() if line.strip().startswith("[")]
    return {"report": str(report_path), "summary": _summary(report), "rows": rows}


def compare_reports(set_version: int = 3) -> dict:
    out = []
    for where, d in (("committed", COMMITTED_EVAL), ("local", BUILD_EVAL)):
        for f in sorted(d.glob(f"slm_eval_*set{set_version}*.json")):
            try:
                rep = json.loads(f.read_text(encoding="utf-8"))
            except Exception:
                continue
            row = _summary(rep)
            row.update({"file": f.name, "where": where})
            out.append(row)
    return {"setVersion": set_version, "reports": out,
            "note": "Committed rows are the record; local rows are this host's build/eval runs."}


def run_knowledge_eval() -> dict:
    cmd = [str(GRADLEW), ":app:test", "--tests", "com.aurocopilot.app.KnowledgeAnswerEvalTest", "--rerun-tasks", "-q"]
    r = subprocess.run(cmd, cwd=REPO, capture_output=True, encoding="utf-8", errors="replace", timeout=1800)
    xml = REPO / "app" / "build" / "test-results" / "test" / "TEST-com.aurocopilot.app.KnowledgeAnswerEvalTest.xml"
    text = xml.read_text(encoding="utf-8", errors="replace") if xml.is_file() else ""
    out = re.search(r"<system-out><!\[CDATA\[(.*?)\]\]>", text, re.S)
    return {"passed": r.returncode == 0, "scorecard": (out.group(1) if out else "").strip(),
            "stderrTail": r.stderr[-1500:] if r.returncode else ""}


TOOLS = {
    "list_models": (list_models, "List the GGUF models in the eval directory (size, report model id, checksum cached).",
                    {}),
    "start_engine": (start_engine, "Start a local llama-server (127.0.0.1) for one model; waits until healthy.",
                     {"model_file": {"type": "string", "description": "a .gguf file name from list_models"},
                      "port": {"type": "integer", "default": 8084},
                      "context": {"type": "integer", "default": 4096}}),
    "stop_engine": (stop_engine, "Stop an engine this server started.", {"port": {"type": "integer", "default": 8084}}),
    "engine_status": (engine_status, "Engines this server is running, and whether each is healthy.", {}),
    "get_preamble": (get_preamble, "Return the exact measured system preamble (start prompt experiments from it).", {}),
    "run_slm_eval": (run_slm_eval,
                     "Run the scored 20-row SLM eval against the engine on `port`. Optional `preamble` runs an "
                     "EXPERIMENTAL system prompt (report named iterx<sha8>). Takes minutes on CPU.",
                     {"port": {"type": "integer", "default": 8084},
                      "limit": {"type": "integer", "description": "only the first N rows (smoke test)"},
                      "preamble": {"type": "string", "description": "experimental system preamble text"}}),
    "compare_reports": (compare_reports, "Every SLM scorecard for an eval set version, committed and local, side by side.",
                        {"set_version": {"type": "integer", "default": 3}}),
    "run_knowledge_eval": (run_knowledge_eval, "Run the knowledge-answer eval (shipped OKF bundle) and return its scorecard.",
                           {}),
}

REQUIRED = {"start_engine": ["model_file"]}


# ----------------------------------------------------------------------------------- protocol

def _tool_list() -> list[dict]:
    return [{"name": name, "description": desc,
             "inputSchema": {"type": "object", "properties": props, "required": REQUIRED.get(name, [])}}
            for name, (_, desc, props) in TOOLS.items()]


def _handle(msg: dict) -> dict | None:
    method, mid = msg.get("method"), msg.get("id")
    if mid is None:  # a notification (e.g. notifications/initialized): never answered
        return None
    if method == "initialize":
        result = {"protocolVersion": PROTOCOL_VERSION, "capabilities": {"tools": {}},
                  "serverInfo": {"name": "aaos-eval", "version": "1.0.0"}}
    elif method == "ping":
        result = {}
    elif method == "tools/list":
        result = {"tools": _tool_list()}
    elif method == "tools/call":
        params = msg.get("params") or {}
        name, args = params.get("name"), params.get("arguments") or {}
        if name not in TOOLS:
            return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32602, "message": f"unknown tool {name}"}}
        try:
            value = TOOLS[name][0](**args)
            result = {"content": [{"type": "text", "text": json.dumps(value, indent=2, ensure_ascii=False)}],
                      "isError": False}
        except Exception as e:  # a tool failure is a RESULT the agent reads, not a protocol error
            result = {"content": [{"type": "text", "text": f"{type(e).__name__}: {e}"}], "isError": True}
    else:
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": f"method not found: {method}"}}
    return {"jsonrpc": "2.0", "id": mid, "result": result}


def main() -> None:
    stdin = open(sys.stdin.fileno(), "r", encoding="utf-8", closefd=False)
    stdout = open(sys.stdout.fileno(), "w", encoding="utf-8", closefd=False, newline="\n")
    try:
        for line in stdin:
            line = line.strip()
            if not line:
                continue
            try:
                msg = json.loads(line)
            except json.JSONDecodeError:
                reply = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "parse error"}}
            else:
                reply = _handle(msg)
            if reply is not None:
                stdout.write(json.dumps(reply, ensure_ascii=False) + "\n")
                stdout.flush()
    finally:
        for port in list(ENGINES):  # never leave an engine running behind a closed session
            stop_engine(port)


if __name__ == "__main__":
    main()
