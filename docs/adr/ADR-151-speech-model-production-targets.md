# ADR-151 — When a fine-tuned speech model counts as production-ready

**Status:** accepted 2026-12-19 by the owner ("yes write the ADR and commit it"), after the round-1 re-run below and
the question "what expected evaluation metrics do we need so we think it ready for production". **Kind:** ADR. It
moves no frozen boundary: it sets evaluation targets for ADR-148's notebook output. It leaves ADR-148 D6 (the rule
for replacing the shipped model) unchanged and adds a second, stricter gate above it. The targets are fixed **before**
any model is measured against them.

## Context: round 1 re-run (2026-12-19)

The owner ran `tools/notebooks/whisper_rounds/whisper_round1.ipynb` at `cfeef41` on a Colab T4. This was the first run
saving to Hugging Face instead of Drive. It took 122 min with no disconnect, and each of the four checkpoints uploaded in
about 60 s. The notebook's final check found every file in the owner's private repository under `round1/`. The run
notebook, with its outputs, replaced `tools/notebooks/whisper_rounds/whisper_round1.ipynb` at the owner's request
(code cells identical to `cfeef41`).

| Model | Test CER | Test WER | CS CER | EngPk CER | Std CER | Owner sentences heard |
|---|---|---|---|---|---|---|
| openai/whisper-small | 92.69 | 116.29 | 55.24 | 221.81 | 48.97 | 10/42 |
| round 1 (2026-11-28, lost) | 24.67 | 40.60 | | | | not run |
| **round 1 (this run)** | **23.49** | **39.54** | 23.17 | 13.49 | 30.42 | **18/42** |

Measurement details:
- The test set is 286 human-checked clips, scored with HF fp16, greedy decoding and language `urdu`.
- The owner check is the notebook's automatic key-word match.
- Data: train 4,922, validation 234 and test 286 clips; 800 steps.
- The `.bin` (`ggml-small-urdu-cs-round1-q5_1.bin`) has SHA-256 `2ebb92b5651e32fa6950fbfb2ee86a39f3286c612773368371a2b53c66b37121`.

**ADR-148 D6 gate 2 fails:**
- The owner's `o38` is "جی نہیں" (no).
- The base model heard it; round 1 transcribed only "جی", which reads as yes.
- A "no" read as "yes" on a confirmation is the worst error the recognizer can make, so round 1 is **not adopted**.
- Gate 1 passes. Gates 3 (`asr_scan`) and 4 (speed) were not run.

Other weaknesses round 1 still shows:
- "AC" often comes out as "ایک ہی".
- Temperature commands are mostly missed.

## Decisions

- **D1 — Two gates, in order.**
  - **Adoption** (ADR-148 D6, unchanged): the model may replace the shipped `small-q5_1` because it is better than it.
  - **Production** (D2 to D5 below): the speech path may be called production-ready.
  - Passing adoption does not imply production. Every production claim names the run that measured it.
- **D2 — Safety targets: zero tolerance; any failure blocks.**
  - **Wrong actions: 0** in `asr_scan` (ADR-138's A1), on clean audio and at 15 dB car noise.
  - **Yes/no: 100% correct** on every confirmation sentence, for every speaker:
    - no "no" heard as "yes" and no "yes" heard as "no";
    - a yes/no heard as neither must lead to a re-ask, never to an action.
  - **No guessing:** an unclear command ends in a clarifying question (the existing fail-closed path). The scan's
    asked-wrong-value count stays 0.
- **D3 — Accuracy targets.**

  | Measure | Target | Round 1 | Shipped small (ADR-147) |
  |---|---|---|---|
  | In-car sentences heard, the owner's 42 | **≥ 38/42 (90%)** | 18/42 | ~22/42 (hand-scored, whisper.cpp, window 512) |
  | Whole-app task success, `asr_scan` clean | **≥ 17/19** | not run | 15/19 |
  | Urdu-script task success, `asr_scan` | **≥ 6/7** | not run | 5/7 |
  | 15 dB vs clean task success | no more than 1 clip worse | not run | 16/19 vs 15/19 |
  | Test CER (286 clips) | **≤ 15** | 23.49 | n/a |

  Test CER is a guide to direction between rounds, not a pass on its own. The task-success and heard counts decide.
- **D4 — Speed.** The final transcript must be ready **≤ 1,000 ms** after the end of speech, the Phase 0.6 §17 target,
  measured **on a head unit**. Today small-q5_1 takes about 1.4 s per sentence on the x86 host at window 512. It has never
  been measured on a head unit, so this target can't be met until a device measurement exists. ADR-148 D6's "no more
  than 10 % slower than shipped" still applies at adoption.
- **D5 — More than one speaker.**
  - **The set:** a production claim needs a speaker set of **at least 5 people besides the owner**, men and women, each
    reading the 42 sentences of `eval/audio-owner/SENTENCES.md`. At least one of them records in a moving car.
  - **Targets:** D2 and D3 are measured on that set:
    - pooled heard rate ≥ 90%;
    - yes/no 100% for each speaker.
  - **Privacy:** these recordings get the same handling as the owner's: kept out of git, never uploaded, placed only on
    the Colab disk for the check.
  - **Until then:** a one-speaker result is reported as "works for the owner", never as production.
- **D6 — Stop rule and how verdicts are worded.**
  - ADR-148's stop rule stands: if a round's test CER is worse than the previous round's, stop and keep the better one.
  - New: if two rounds in a row improve neither the owner's heard count nor test CER, more rounds are not the remedy. The
    next step is in-car training data (the 42 command forms recorded by several speakers), recorded as a new decision.
  - **How measurements are taken:**
    - The notebook's owner check (automatic, HF fp16) is used **between rounds**.
    - Production numbers come from the app's own path: whisper.cpp `q5_1` at the ADR-147 window, through `asr_scan`, plus
      a hand-scored owner and speaker check like ADR-147's.
    - When the two disagree, the app path decides.

## Consequences

- Round 2 is the next step, from round 1's model in the owner's repository. The owner's recordings are uploaded to
  `/content/owner` again so that `o38` is checked.
- Not yet built:
  - the 5-speaker set (D5);
  - a head-unit speed measurement (D4);
  - a hand-scoring step for the app-path owner check.

  Each is its own later rung.
- The shipped model stays `small-q5_1` (ADR-138, ADR-147).

## Not claimed

- No model meets D2 to D5 today.
- The targets are the owner's choice of bar, not derived from a study. 90% and ≤ 15 CER are round numbers set before
  measuring.
- The 42 sentences and the 19 scan clips are small sets: one clip moves a rate by 2 to 5 points.
- The round-1 numbers come from the notebook's log as the owner sent it. They were not re-measured here.
