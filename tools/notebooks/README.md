# `tools/notebooks/` — SLM fine-tuning notebook track

Training/evaluation track for the L3 structured-generation seat (ADR-024 D5). Nothing
here runs in CI — it is a GPU notebook track, deliberately separate from the
deterministic Gradle suites.

> **Status (Sprint 15, ADR-028): the SFT track is PAUSED, not deleted.** The user
> decision: bind the BASE `gemma-3n-E2B-it` directly at the `LocalModelProvider` port and
> measure it; fine-tuning becomes an accuracy-upgrade option informed by those numbers,
> not an integration prerequisite. The notebooks below stay as the training track for
> that later decision. The real-SLM binding + live eval harness live in `:app`
> (`com.aurocopilot.app.engine.LlamaServerInference`, `com.aurocopilot.app.eval.RealSlmEvalMain`).

## Running the base model (Sprint 15 binding — no notebook needed)

1. **Download the model** (GGUF for llama.cpp — the notebooks' `unsloth/...-bnb-4bit`
   artifact is a transformers 4-bit format and is NOT usable with llama.cpp):

   ```bash
   # Q4_K_M ≈ 3 GB, recommended balance for the envelope task
   huggingface-cli download bartowski/google_gemma-3n-E2B-it-GGUF \
     google_gemma-3n-E2B-it-Q4_K_M.gguf --local-dir ./models
   ```

   (Equivalent mirrors: `lmstudio-community/gemma-3n-E2B-it-text-GGUF`,
   `second-state/gemma-3n-E2B-it-GGUF`. Gemma is license-gated — accept it on the HF
   account you download with.)

2. **Start llama-server** (any recent llama.cpp build — CPU or CUDA both work; the
   adapter is build-agnostic):

   ```bash
   llama-server -m ./models/google_gemma-3n-E2B-it-Q4_K_M.gguf --port 8080
   ```

3. **Drive the platform on the real model** — the §28 demo with the SLM seam live
   (ASR / TTS / embeddings stay deterministic fakes):

   ```bash
   ./gradlew :app:run -Daaos.demo.slm=llama-server
   ```

   ...or run the scored eval harness and feed the JSON to
   `docs/evaluation/MODEL_SELECTION_SCORECARD.md`:

   ```bash
   ./gradlew :app:installDist
   java -cp "app/build/install/app/lib/*" com.aurocopilot.app.eval.RealSlmEvalMainKt \
     --base-url=http://127.0.0.1:8080 --reports-dir=build/eval
   ```

Everything is localhost-only (ADR-005): llama-server is a local process, the adapter has
no native dependency, and there is no remote fallback anywhere — an unreachable engine
fails CLOSED with a structured AI_ERROR.

## What to open

| File | Role |
|---|---|
| `Gemma3N_4B_AAOS_Conversational_kaggle.ipynb` | **Run this on Kaggle.** T4 ×2 pinned to one GPU; Kaggle-native dataset loading (generator uploaded as a Kaggle Dataset / Input). |
| `Gemma3N_4B_AAOS_Conversational.ipynb` | **Run this on Colab.** Dataset from Drive; same pipeline. |
| `build_kaggle_nb.py` | Generates the Kaggle notebook from scratch. Source of truth for that notebook. |

Dataset generator: `data/language/generate_sft_dataset.py` (deterministic, seeded;
`--freeze-test` / `--verify-test`). Generated corpora live **outside** the repo.

## Both notebooks

- NaN-loss fix: dtype probe feeding `bf16/fp16` flags into `SFTConfig` (never hard-code
  `fp16=True` — on a T4 Gemma 3n must run fp32), plus the Gemma 3n architecture patches
  and `UNSLOTH_COMPILE_DISABLE=1`.
- Smoke / NaN gate **before** the full run.
- Resumable: checkpoint every 100 steps, mirror + Drive copy, newest-N pruning, clean stop
  before the session wall, and `resume_from_checkpoint` discovery across sessions.
- Dataset-script capture: generator hashed and archived (Kaggle can also inline it).

### Kaggle-only extras (`Gemma3N_4B_AAOS_Conversational_kaggle.ipynb`)

Kaggle's 20 GB `/kaggle/working` cap and version-based persistence make a few additional
guards worthwhile:

- **§5e `DiskSpaceGuard`** — stops cleanly before the working disk fills. A *truncated*
  checkpoint is worse than none, because resume treats it as valid and fails deep inside
  `load_state_dict`.
- **§8b adapter mirror + bundle** — the final LoRA is written once to a single path; this
  mirrors it and packs every artifact into one `.zip` for cheap re-attachment next session.
- **§12b `run_state.json`** — a machine-readable record of which stages finished, the last
  checkpoint step, and the generator hash, so resume reads intent instead of guessing.

See `docs/evaluation/GEMMA3N_NAN_DIAGNOSIS.md` for the full write-up.

## `_archive/`

One-shot patch scripts that produced the current notebooks. They have **already been
applied** and refuse to re-run by design (they edit in place and the Colab notebook has no
tracked clean copy). Kept only as a record of how the NaN fix, the resume features, and the
Kaggle durability additions were derived. Do not run them against the current notebooks.
