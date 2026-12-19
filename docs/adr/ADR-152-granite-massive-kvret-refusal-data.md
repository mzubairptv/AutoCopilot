# ADR-152 — Granite training data: MASSIVE and KVRET as "not supported" and "which value?" rows

**Status:** accepted 2026-12-19 by the owner. The owner asked for KVRET ("use this dataset along too Stanford in-car
assistant dialogues (KVRET)") and then for this record ("yes write the ADR and commit it"). **Kind:** ADR. It moves no
frozen boundary:
- it changes only the training data of `tools/notebooks/granite_vhal_finetune_colab.ipynb` (ADR-134's candidate);
- the tool catalog, the contract and the app are unchanged.

It extends ADR-148's CarTool-Instruct section (the first outside data in this notebook). Committed at `1aa0afc`.

## Context

The notebook's rows are built from the app's own tools (synthetic, four registers) plus CarTool-Instruct (VHAL calls,
English). Two gaps were known:
- **Few refusals in Urdu script.** The synthetic set has 15 unsupported car functions in three registers.
- **No real assistant requests from outside the car domain.** Calendar, weather, navigation, alarms and lights are what a
  driver also asks, and the model must answer them with `requestedTool: null`, never with an invented tool.

No public dataset holds the app's tools in Urdu, so the outside data is used only for those two shapes.

## Decisions

- **D1 — MASSIVE 1.1** (Amazon, **CC-BY-4.0**), the `ur-PK` (Urdu script) and `en-US` train splits.
  - **Source:** `AmazonScience/massive` on Hugging Face, Parquet branch pinned at `ed58ac42…`. Amazon's S3 tarball returned 404.
  - **Refusals:** intents outside the app become "not supported" (`intent: unsupported_<massive intent>`).
  - **Clarifications:** `audio_volume_up` / `audio_volume_down` with no number become a clarification
    (`NEEDS_CLARIFICATION`), because the app refuses a write whose value was not said (ADR-125/126).
  - **Not used:** `audio_volume_mute`, `audio_volume_other`, `general_greet`, and any volume request with a number.
  - **Language label:** Urdu rows with Latin words are labelled `MIXED`.
- **D2 — KVRET** (Stanford in-car assistant dialogues, Eric et al. 2017).
  - **Source:** via `ConvLab/kvret`, pinned at `2e3934c4…`; Stanford's server did not answer on 2026-12-19.
  - **Rows:** the driver's **first** request of each training dialogue (navigation, weather, calendar) becomes
    "not supported". Later turns depend on the conversation and are not used.
  - **Split:** the dialogue number is the template id, so no dialogue is in both training and validation.
- **D3 — A refusal never names what the app controls.** A row is dropped, never relabelled, if it mentions:
  - temperature, degrees, fan, blower, AC, climate, heat or cool;
  - volume, sound or loud, or the Urdu words for these.

  Otherwise the model would learn to refuse real commands. The evaluation blocklist, the app normalizer and the
  one-sentence-one-answer check apply as for every row.
- **D4 — Caps keep refusals near the earlier share.** Uncapped, "not supported" plus "which value?" reached 38 % of all
  rows. The caps are:
  - MASSIVE refusals: 20 English, 50 Urdu script;
  - MASSIVE clarifications: 12 per language;
  - KVRET: 30;
  - CarTool refusals: 110, down from 150.

  The share is then **28.8 %**. Urdu script gets the larger share because it had the fewest refusals.
- **D5 — KVRET's licence is not stated, so it is switchable and recorded.**
  - Neither the Stanford release nor the ConvLab copy states one.
  - `USE_KVRET` (default `True`, the owner's choice) turns it off. `dataset_stats.json` records `kvretUsed` and every
    file's revision, size and SHA-256.
  - **A model trained with KVRET must not ship commercially** until the licence is confirmed with its authors. Otherwise,
    retrain with `USE_KVRET = False`.
  - MASSIVE's CC-BY-4.0 requires attribution in the product's notices if a model trained on it ships.

## Evidence

The data cells were dry-run on this host with the real downloads (cells 5–20; training cells skipped):

| | Before | After |
|---|---|---|
| Rows (unique) | 1,360 | 1,444 |
| Train / validation | 1,387 / 172 | 1,452 / 191 |
| Not supported + which value | 24.4 % | 28.8 % |
| Urdu-script rows | 196 | 256 |
| Sources | synthetic 1,019, CarTool 341 | + MASSIVE 94, KVRET 30 (CarTool 301) |

Two outside sentences matched evaluation sentences and were blocked. Sampled rows checked by eye. For example:
- "set an alarm for me at eight am" → `unsupported_alarm_set`
- "رہنے والے کمرے کی روشنی روشن کریں" → `unsupported_iot_hue_lightup`
- "more volume please" → `ambiguous_request`
- "directions to the grocery store" → `unsupported_navigate`

## Consequences

- The first GPU run trains on these rows. The adoption rule in the notebook's section 11 is unchanged: set 5 ≥ 12/15,
  calibration ≥ 56/87, every row decoded, no more writes named on refusal rows than the base, `SUBSTITUTED_WRITE` = 0.
- If the tuned model refuses supported commands more than the base, the first fix is lower caps, not removing D3.

## Not claimed

- The notebook has never trained on a GPU. Whether these rows help is unmeasured.
- MASSIVE's Urdu is translated from English by its annotators: some sentences read unnaturally, and none was reviewed by
  a native speaker here.
- KVRET's licence is unknown. This ADR records the risk, it does not resolve it.
- The 28.8 % share is a choice made to match the earlier balance, not a tuned value.
