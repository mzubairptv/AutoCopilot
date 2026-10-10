# aaos-eval — the model-experiment MCP server (dev tooling)

A local [Model Context Protocol](https://modelcontextprotocol.io) server that lets an agent run the
project's **own** measurement instruments against local models and compare the results. It is dev
tooling only: nothing here is part of the app, and nothing in the app talks to it.

Registered for this repo in `.mcp.json` (Claude Code asks you to approve it the first time).
Stdlib-only Python 3.9+ — no packages to install.

## Tools

| Tool | What it does |
|---|---|
| `list_models` | GGUF files in the eval directory (`AAOS_EVAL_DIR`, default `~/aaos-eval`) |
| `start_engine(model_file, port=8084, context=4096)` | starts `llama-server` on **127.0.0.1** for one model, waits until healthy |
| `stop_engine(port)` / `engine_status` | stop / list engines this server started (all are stopped when the session ends) |
| `get_preamble` | the exact measured system preamble — the starting point for prompt experiments |
| `run_slm_eval(port, limit?, preamble?)` | the scored 20-row SLM eval (`app/eval/RealSlmEvalMain`) against that engine; returns the scorecard and report path |
| `compare_reports(set_version=3)` | every SLM scorecard for a row-set version, committed (`docs/evaluation/`) and local (`build/eval/`) |
| `run_knowledge_eval` | the knowledge-answer eval over the shipped OKF bundle |

## The rules it enforces (from the project's measurement discipline)

- **Local only.** Engines bind 127.0.0.1; no tool opens a remote connection (ADR-005).
- **A report names what it measured.** The model id comes from the file name and the quantization
  line from the file's real size and SHA-256 (cached), so a candidate's numbers can never be filed
  under the bound model's artifact line (ADR-034 D2).
- **Experiments are labelled as experiments.** A custom `preamble` is named by content hash
  (`iterx<sha8>`) in the report filename and provenance; a `limit` run is tagged `_limit<N>`.
  Neither can overwrite or pass for a measured row.
- **Nothing is committed for you.** Reports land in `build/eval/`; moving one into
  `docs/evaluation/` (and the scorecard) is a human decision. Rebinding the production model is an
  ADR decision gated on these numbers (roadmap §30.7).

## Example session

> list_models → start_engine("LFM2.5-1.2B-Instruct-Q4_K_M.gguf") → get_preamble →
> run_slm_eval(preamble="<variant>") → compare_reports → stop_engine

## Checking the server

```bash
python tools/mcp/smoke_test.py                                          # protocol + read-only tools
python tools/mcp/smoke_test.py --engine LFM2.5-1.2B-Instruct-Q4_K_M.gguf  # + a real 3-row eval
```
