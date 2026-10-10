#!/usr/bin/env python3
"""Drives aaos_eval_mcp.py over stdio exactly as an MCP client would, and checks the answers.

  python tools/mcp/smoke_test.py            # protocol + read-only tools (seconds)
  python tools/mcp/smoke_test.py --engine LFM2.5-1.2B-Instruct-Q4_K_M.gguf
                                            # + start an engine, 3-row eval, stop (minutes)
"""
import json
import subprocess
import sys
from pathlib import Path

SERVER = Path(__file__).with_name("aaos_eval_mcp.py")


class Client:
    def __init__(self):
        self.p = subprocess.Popen([sys.executable, str(SERVER)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  encoding="utf-8")
        self.n = 0

    def call(self, method, params=None):
        self.n += 1
        self.p.stdin.write(json.dumps({"jsonrpc": "2.0", "id": self.n, "method": method, "params": params or {}}) + "\n")
        self.p.stdin.flush()
        reply = json.loads(self.p.stdout.readline())
        assert reply["id"] == self.n, reply
        return reply

    def notify(self, method):
        self.p.stdin.write(json.dumps({"jsonrpc": "2.0", "method": method}) + "\n")
        self.p.stdin.flush()

    def tool(self, name, **args):
        r = self.call("tools/call", {"name": name, "arguments": args})["result"]
        text = r["content"][0]["text"]
        return r["isError"], (json.loads(text) if not r["isError"] else text)

    def close(self):
        self.p.stdin.close()
        self.p.wait(timeout=60)


def main():
    c = Client()
    init = c.call("initialize", {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "smoke"}})
    assert init["result"]["serverInfo"]["name"] == "aaos-eval", init
    c.notify("notifications/initialized")
    names = {t["name"] for t in c.call("tools/list")["result"]["tools"]}
    assert {"list_models", "start_engine", "run_slm_eval", "compare_reports"} <= names, names
    assert c.call("bogus/method").get("error", {}).get("code") == -32601
    err, models = c.tool("list_models")
    assert not err and models["serverPresent"], models
    print("models:", [m["file"] for m in models["models"]])
    err, _ = c.tool("start_engine", model_file="../outside.gguf")
    assert err, "a path outside the eval dir must be refused"
    err, pre = c.tool("get_preamble")
    assert not err and "language-understanding module" in pre["preamble"], pre
    err, cmp_ = c.tool("compare_reports")
    assert not err and cmp_["reports"], cmp_
    print("reports:", [(r["file"], r["toolCorrect"]) for r in cmp_["reports"]])
    if "--engine" in sys.argv:
        model = sys.argv[sys.argv.index("--engine") + 1]
        err, started = c.tool("start_engine", model_file=model, port=8086)
        assert not err, started
        err, res = c.tool("run_slm_eval", port=8086, limit=3)
        assert not err, res
        assert model.lower().split(".gguf")[0][:8] in res["report"].lower(), res["report"]
        assert "sha256" in res["summary"]["quantization"], res["summary"]
        print("eval:", res["summary"])
        err, stopped = c.tool("stop_engine", port=8086)
        assert not err and stopped["stopped"], stopped
    c.close()
    print("SMOKE OK")


if __name__ == "__main__":
    main()
