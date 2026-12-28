# ADR-159 — The prompt no longer repeats the answer format; the speed work so far

**Status:** accepted 2026-12-28 by the owner ("yes", to removing the format text from the app's prompt and to recording the speed
work here), built the same day. **Kind:** ACR (freeze §15). **Amends:** ADR-024 D1 (training prompts pinned to `SlmPromptRenderer`)
and the template in ADR-047 D3's contract file.

## Reason

The owner's target is 5 to 6 seconds from request to response. Slower than that, the driver does it by hand.

The engine reuses what it has already read only up to the first changed token. The constant `[OUTPUT FORMAT]` section came after the
driver's words, so every turn re-read its 99 tokens. The system preamble already states the same fields, and the grammar enforces them.

## Change

**D1 — `SlmPromptRenderer` leaves out `[OUTPUT FORMAT]`** (`PromptLayout.APP = NO_FORMAT`). A structured call that
passes a tool schema (`generateStructured`) keeps the section, because the schema is stated nowhere else. All other sections, their order, the
preamble, the grammar, the decoder and every check after the model are unchanged.

**D2 — `slm_contract.json` carries the new template.** The next training round uses it. The round 1 and 2 notebooks keep their own copy
of the old one, because that is what those models were trained on.

**D3 — Reports name the prompt.** New files carry `_prompt-NO_FORMAT`. A report without a tag used the old prompt.

## Also recorded: speed work already in the app, with no change to the contract

- `cf0335a`, `0238feb`: the decoder reuses the shared start of the prompt, checks drafted text against the model, and warms up at
  start. CI replayed 144 of 144 prompts bit for bit (run 52319174835). 9 of 144 answers differ from the plain loop, through rounding
  when tokens are read in a different batch.
- `9d477c8`: the CPU library is chosen for the device's chip at start. The ARM builds have been configured but never built or run.

## Measured (round 2 Granite, 2026-12-28)

| | Old prompt | Without the format text |
|---|---|---|
| Set 5, llama-server: tools / refusals | 14/15, 8/8 | 14/15, 7/8 |
| Calibration v2, plain: tools / refusals | 63/69, 48/53 | 65/69, 46/53 |
| Calibration v2, routed as the app does: tools / refusals | 63/69, 45/53 | 65/69, 45/53 |
| Set 5 in the app, emulator: tools / refusals | 14/15, 7/8 | 14/15, 7/8 |
| Emulator average / median | 15.3 s / 14.6 s | 12.3 s / 12.1 s |
| Emulator reading / writing, average | 7.5 s / 7.8 s | 4.7 s / 7.6 s |

Runs 52346574664 (llama-server, four layouts) and 52355780549 (emulator, two jobs). Two other layouts, with the format text first,
chose 61 and 62 tools of 69 and were not taken.

- Every write the model named on a refusal row was rejected by the validator, under both prompts.
- In the emulator, "average speed on the last trip" still chose the right tool but asked for distance instead of average speed.
- The old prompt averaged 24.0 s in run 52335000510 and 15.3 s in this one with the same app code. CI machines differ that much, so
  times are compared only within one run. The two jobs here may also have had different machines; their writing speeds were close.

## Risk

The round 2 model was trained on the old prompt. The tool scores differ by two sentences, which is too few to call an improvement.
Gemma, the full CI run's model, has not been measured without the format text. The AI quality gate will compare it with its old baseline.

## Not reached

12.3 s is not 5 to 6 s. Writing the answer is now the largest part. A shorter answer needs a new training round and its own ACR. Reading
the vehicle state while the driver speaks needs another prompt order. The first command took 21.5 s. Whisper's time is not included.
Nothing has run on an ARM device or a real head unit.

## Validation

`SlmPromptRendererUnitTest`, `OnDeviceSlmProviderTest`, `SlmOverrideWiringTest`, `SlmContractArtifactTest`, `EvalReportNamingTest`.
