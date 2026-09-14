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
- **Prompt:** versioned like the model. The preamble in force is
  `LlamaServerInference.PREAMBLE_ITERATION` (ADR-032); the eval report records it in
  provenance *and* carries it in its filename, so numbers taken under two prompt iterations
  can never be confused or silently overwritten.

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
   llama-server -m ~/aaos-eval/gemma-2-2b-it-Q4_K_M.gguf --port 8080
   ```

3. **Drive the platform on the real model** — the §28 demo with the SLM seam live (ASR / TTS /
   embeddings stay deterministic fakes):

   ```bash
   ./gradlew :app:run -Daaos.demo.slm=llama-server
   ```

4. **Run the scored eval harness** and feed the resulting JSON into
   `docs/evaluation/MODEL_SELECTION_SCORECARD.md`. It writes
   `build/eval/slm_eval_<model>_iter<N>.json` — the filename names the model measured *and*
   the prompt iteration it was measured under, so neither a model swap nor a preamble edit can
   overwrite another row's numbers:

   ```bash
   ./gradlew :app:installDist
   java -cp "app/build/install/app/lib/*" com.aurocopilot.app.eval.RealSlmEvalMainKt \
     --base-url=http://127.0.0.1:8080 --reports-dir=build/eval
   ```

   `--limit=N` runs the first N rows as a smoke pass.

Everything is localhost-only (ADR-005): llama-server is a local process, the adapter has no
native dependency, and there is no remote fallback anywhere — an unreachable engine fails
CLOSED with a structured AI_ERROR.

## Not here anymore: the SFT / notebook track

The Gemma 3n fine-tuning track (Colab + Kaggle notebooks, their generator, the dataset
generator under `data/language/`, and the NaN-loss diagnosis) was **removed** — ADR-031. It
targeted a base the runtime no longer binds, and this page is now only the runbook for the
model actually in use. The removed files remain in git history (last present in `92255fe`);
the decisions that produced them are still on record in ADR-024 and ADR-028.
