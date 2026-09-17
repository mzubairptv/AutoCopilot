# `tools/eval/` — the bound SLM's dev/eval runbook

Everything here serves the **real-SLM rung**: the base instruct model bound at the
`LocalModelProvider` port through `OnDeviceLlmInference` → llama.cpp `llama-server`
(ADR-028 D2/D3). The engine code lives in `:app`
(`com.aurocopilot.app.engine.LlamaServerInference`) and the scored harness in
`com.aurocopilot.app.eval.RealSlmEvalMain`.

- **Bound model:** `gemma-2-2b-it` Q4_K_M (~1.59 GB) — ADR-030.
- **Posture:** BOUND and MEASURED, still not SELECTED. The bound model's row is in
  `docs/evaluation/MODEL_SELECTION_SCORECARD.md` (Sprint 17, ADR-031), but roadmap §30.7 is
  per-candidate: one measured candidate is evidence, not a selection, so the scorecard's
  selection cell stays `OPEN — MODEL BENCHMARK`.
- **Prompt, decode shape and dataset:** all three versioned like the model. The preamble in force
  is `LlamaServerInference.PREAMBLE_ITERATION` (ADR-032), the grammar in force is
  `LlamaServerInference.GRAMMAR_ITERATION` (ADR-033) and the eval row set in force is
  `RealSlmEvalMain.EVAL_SET_VERSION` (ADR-034); the eval report records all three in provenance
  *and* carries all three in its filename, so numbers taken under two configurations can never be
  confused or silently overwritten. Each axis earned its place the hard way: a decode-shape change
  moves the decodable token space without touching the prompt (ADR-033 D4), and a row-set change
  moves every denominator in the file without touching either (ADR-034 D2) — a widened dataset
  briefly shared a filename with its narrower predecessor.

## Running the bound model

1. **Download the model** (GGUF for llama.cpp). The repo's fetchers verify the sha256 against
   the Hugging Face LFS oid and refuse a truncated artifact — prefer them over a bare
   `huggingface-cli` call:

   ```bash
   py tools/eval/download_eval_model.py            # default dest: ~/aaos-eval
   py tools/eval/download_eval_model_parallel.py   # parallel-range fallback
   bash tools/eval/fetch_eval_model.sh             # 16 ranged-curl fallback
   ```

   (Gemma is license-gated — accept it on the HF account you download with. The
   `lmstudio-community` GGUF mirror is ungated; the sha256 check pins integrity to the
   canonical LFS object either way.)

2. **Start llama-server** (any recent llama.cpp build — CPU or CUDA both work; the adapter is
   build-agnostic):

   ```bash
   # Native Windows binaries cannot open a Git-Bash path like /c/Users/... — the argument is
   # received literally and the load fails with "No such file or directory". Pass a Windows-style
   # path, or cd into the model's directory and pass a bare filename.
   llama-server -m C:/Users/me/aaos-eval/gemma-2-2b-it-Q4_K_M.gguf --port 8082
   ```

   **Pick the port deliberately, and pass `--base-url` explicitly everywhere.** `8080` is the
   adapter's code default, but on a developer host it is often already taken — on the machine that
   produced the committed reports it is Oracle's TNS listener (`TNSLSNR.EXE`), and the eval engine
   has had to move (8081, then 8082). Nothing here depends on a particular port; the harness
   records the one it actually used in the report's `baseUrl`.

3. **Drive the platform on the real model** — the §28 demo with the SLM seam live (ASR / TTS /
   embeddings stay deterministic fakes):

   ```bash
   ./gradlew :app:run -Daaos.demo.slm=llama-server
   ```

4. **Run the scored eval harness** and feed the resulting JSON into
   `docs/evaluation/MODEL_SELECTION_SCORECARD.md`. It writes
   `build/eval/slm_eval_<model>_iter<N>_grammar<M>_set<V>.json` — the filename names the model
   measured, the prompt iteration it was measured under, the grammar iteration that decoded it
   *and* the eval row set it was measured on, so neither a model swap, a preamble edit, a
   decode-shape change nor a dataset change can overwrite another row's numbers:

   ```bash
   ./gradlew :app:installDist
   java -cp "app/build/install/app/lib/*" com.aurocopilot.app.eval.RealSlmEvalMainKt \
     --base-url=http://127.0.0.1:8082 --reports-dir=build/eval
   ```

   `--limit=N` runs the first N rows as a smoke pass. The original 13 rows stay first for exactly
   that reason, so `--limit=13` still selects the pre-ADR-034 dataset and a row-for-row diff
   against any report from ADR-031 onward still lines up.

   **The report is not the whole story.** The harness measures; it does not gate, and it writes no
   run axis — the `_run<N>` suffix on committed reports is applied by hand. That manual step has
   already gone wrong once: a hardcoded copy source silently duplicated one run over another, and
   the overwritten report was not recoverable (ADR-034 D7). If you script this, delete the target
   before the run and refuse to copy a file that was not just written.

Everything is localhost-only (ADR-005): llama-server is a local process, the adapter has no
native dependency, and there is no remote fallback anywhere — an unreachable engine fails
CLOSED with a structured AI_ERROR.

## Verifying a grammar narrowing (falsification probes)

The `json_schema` field is **not self-verifying**. llama-server *silently ignores* schema keywords it
does not recognize, answering HTTP 200 as though it had honoured them — ADR-033 D1 probed exactly
that: `not` and `pattern` were both dropped, while `enum` was enforced. (An unrecognized *schema*,
by contrast, is a hard HTTP 400, so the fail-closed guarantee is per schema, not per keyword.) Any
narrowing must therefore be verified by **falsification**, not by reading the schema text:

1. Build a request body exactly as `LlamaServerInference` sends it — top-level `json_schema`, the
   real preamble, `temperature: 0.0` — and choose an utterance on which you expect the forbidden
   answer (to test the refusal encoding: an unsupported request such as "turn on the interior
   lights", where the model wants to decline).
2. Send the candidate schema. A literal `null` in the output proves **nothing yet**: an unconstrained
   decode could have produced it too.
3. **Remove the permissive branch** and send it again — for `requestedTool`, drop the `null`
   alternative. Only a constraint that actually *bites* can stop the forbidden token here; an ignored
   keyword lets the model emit it. Under iteration 2 the `enum` forced a catalog id where the string
   `"null"` had been the model's preference, and `not`/`pattern` both let the string through.
4. Record the probe in the ADR that ships the narrowing.

The L5 `IntentValidator` stays the correctness gate either way (ADR-028 D2): a silently dropped
keyword must never be the reason a bad intent becomes a command.

## Not here anymore: the SFT / notebook track

The Gemma 3n fine-tuning track (Colab + Kaggle notebooks, their generator, the dataset
generator under `data/language/`, and the NaN-loss diagnosis) was **removed** — ADR-031. It
targeted a base the runtime no longer binds, and this page is now only the runbook for the
model actually in use. The removed files remain in git history (last present in `92255fe`);
the decisions that produced them are still on record in ADR-024 and ADR-028.
