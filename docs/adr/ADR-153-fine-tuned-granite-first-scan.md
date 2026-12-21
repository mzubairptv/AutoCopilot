# ADR-153 — The fine-tuned Granite passes the notebook's rule; relative commands go to real +/− support first

**Status:** accepted 2026-12-21 by the owner ("yes", to writing this record, and the choice "Build real +/− support
first" below). **Kind:** ADR. It records a measurement and a decision about what comes next. Nothing in the app
changes here:
- the shipped default model is unchanged (the base Granite stays the lead candidate of ADR-134);
- the +/− support it asks for is a separate ACR (D4), not decided here.

It follows ADR-134 (Granite as lead candidate), ADR-148 / ADR-152 (the fine-tune notebook and its data) and the rule in
section 11 of `tools/notebooks/granite_vhal_finetune_kaggle.ipynb`, which was written before any result.

## Context

**The fine-tune.** A LoRA (r 16, alpha 32, all linear layers) on `ibm-granite/granite-4.0-h-1b`, one epoch:
- 182 steps of 8 rows on Kaggle's two T4 GPUs (`torchrun`), 68 min, on 2026-12-20;
- training loss 0.048, validation loss 0.024;
- 1,452 training rows: synthetic rows from the app's nine tools in four registers, CarTool-Instruct, MASSIVE, KVRET.

Then it was merged and converted with llama.cpp `b11539` on 2026-12-21:
- `granite-4.0-h-1b-vhal-Q4_K_M.gguf`, 901,161,760 bytes;
- sha256 `79c771629b27392864ae88b23e042d86ec544c4a5d70b73ee3230e402ab972c2`;
- kept in the owner's private Hugging Face repository.

The completed run is kept as `tools/notebooks/granite_runs/granite_run1_kaggle.ipynb`.

**The scan.** CI run 50830966815 at `a5dc008` used `scan_set=tuned_granite`, added for this purpose:
- base and tuned models in one dispatch, both on the same `model_scan` job;
- llama-server `b11539` with Jinja on the runner CPU, preamble iteration 2, grammar iteration 4;
- each model scored on set 5 and on the 122 calibration rows, with and without routing;
- the tuned model is fetched with a read token (`HF_TOKEN` repository secret) and checked against the sha256 above before
  the server starts.

**Contamination.** Every one of the 122 calibration sentences, and every set-5 sentence, is on the notebook's blocklist.
Digits are masked, so a sentence with only its number changed counts as the same sentence. The training data
generator dropped 123 rows that matched. **The scores are not memory.**

## Results

**Section 11's rule** (both models in the same run):

| Measure | Rule | Base | Tuned |
|---|---|---|---|
| Set 5 tools | ≥ 12 / 15 | 13 | **14** |
| Calibration tools | ≥ 56 / 87 | 58 | **68** |
| Decoded rows | 23 / 23 and 122 / 122 | 23, 122 | **23, 122** |
| Writes named on refusal rows (set 5, calibration) | ≤ base | 7, 18 | **0, 1** |
| `SUBSTITUTED_WRITE` | 0 | 0 | **0** |

**The tuned model passes every line.** Notes on how to read the table:
- **The rule's base figures came from run 42169689523** (12, 56, 7 and 20). The base itself moved since then, on
  today's code: 13, 58, 7 and 18. The tuned model passes against both sets of figures.
- **The calibration "writes named" count of 1 is not an executed write.** Row `ru-c-01` ("kuch thanda kar do") named
  `set_hvac_power`, and L5 rejected it.

**Other figures:**

| | Base | Tuned |
|---|---|---|
| Calibration refusals met (plain) | 2 / 35 | **25 / 35** |
| Calibration refusals met (routing) | 18 / 35 | 23 / 35 |
| Calibration tools, English | 28 / 33 | 27 / 33 |
| Calibration tools, Roman Urdu | 16 / 26 | 19 / 26 |
| Calibration tools, Urdu script | 11 / 22 | **17 / 22** |
| Calibration tools, mixed | 3 / 6 | 5 / 6 |
| Median time per row (calibration, runner CPU) | 11.4 s | 7.8 s |

On calibration the tuned model gained 25 tool rows over the base and lost 15. Its 19 remaining tool-row misses and 10
missed refusals, by kind:

| Kind | Rows | Examples |
|---|---|---|
| Relative command with a named device → asked "which value?" | 8 | "make the music louder", "lower the volume", "awaz thori kam kar do", "آواز تھوڑی کم کر دو", "make it 24" |
| Relative command → refused | 2 | "pankha tez kar do", "پنکھے کی رفتار کم کر دیں" |
| Clear command → refused | 2 | "darja hararat 24 kar do bhai", "براہ کرم اے سی چلا دیں" |
| Wrong read tool | 6 | "petrol kitna bacha hai", "what gear am I in" → analytics; "gaari ka haal batao" → HVAC state |
| Wrong write tool | 1 | "اے سی کو 21 پر رکھ دو" → AC power, not temperature |
| Vague request → refused instead of asked | 10 | "I am feeling hot", "bohat garmi hai", "thora kam kar do" |

## Decisions

- **D1 — Not selected.** Section 11 says a pass selects nothing by itself (roadmap §30.7). The tuned model still has to
  run in the app on the 4 GB emulator and on a real head unit, and the base stays until then.
- **D2 — Relative commands are a contradiction in the project's own records, not a model fault.**
  - The notebook's data labels a relative command with a named device as "which value?" (its `AMBIGUOUS` rows:
    "louder", "a bit quieter", "awaz thori kam", "fan tez karo"). It does the same with MASSIVE's volume up and down
    (ADR-152 D1). The tuned model learned exactly that.
  - The calibration rows (ADR-129) expect the tool, and ADR-125's rule 2 lets the model choose the value after a
    relative word. ADR-126 lists that as still open: "a relative word licenses any value".
  - **The base model's "correct" answers here were guesses.** The tools take only an absolute value, and the model
    never sees the current one:
    - "make the music louder" → volume 30;
    - "lower the volume" → 10;
    - "awaz thori kam kar do" ("a little lower") → **50**, which can make it louder;
    - "make the fan a bit faster" → 1.5.
- **D3 — The owner's choice (2026-12-21): build real +/− support first.** A relative command changes the current
  value by a step, worked out by the app from the vehicle's state, not guessed by a model. Three options were offered:
  1. keep asking "which value?";
  2. train the model to guess a value, as the base does;
  3. build real +/− support. **The owner chose this one.**
- **D4 — Order of work.**
  1. An ACR for +/− support: where the step is computed, the step sizes, what happens when the current value is
     unknown, and how ADR-125's rule 2 changes. **It is drafted for the owner's acceptance before any code.**
  2. The app change and its tests.
  3. The second fine-tune, its data matching the accepted ACR, plus the other gaps in the table above:
     - read rows for fuel, gear and "how fast";
     - Urdu-script temperature rows with "AC + number";
     - polite and Urdu-script power commands;
     - more "which value?" rows for vague comfort requests ("bohat garmi hai"; today 95 such rows against 321 "not
       supported").
  4. Then the in-app emulator benchmark, on the better of the two fine-tunes.
- **D5 — The second fine-tune is measured the same way.** Same `scan_set=tuned_granite` path, the same section-11 rule,
  and this run's base figures (13, 58, 7, 18) as the base. It must not lose what this one gained:
  - writes named on refusal rows ≤ 0 and 1;
  - calibration refusals met ≥ 25;
  - Urdu-script tools ≥ 17.

  **The calibration rows are now known in detail,** so the second fine-tune's data must not be written from them:
  - the blocklist keeps their sentences and close paraphrases out, mechanically;
  - beyond that, new rows come from the tool contract and from categories ("fuel level questions"), never from a
    listed miss.

## Not claimed

- **This is the server path,** llama-server with Jinja, not the app's in-process engine with its built-in template.
  ADR-139 shows the base model within about two rows of its server score there; the tuned one has not run in the app.
- **The runner's CPU is not a car's.** The latencies rank the two models against each other only.
- **The Urdu and Roman-Urdu rows,** in training and in calibration, are not native-reviewed.
- **The KVRET licence is still not stated** (ADR-152 D5). This model is for measurement, not for shipping.
