# ADR-134 — Less model for a small head unit: state questions by rule, a memory check, and a model scan on CI

**Date:** 2026-11-06
**Status:** Accepted. D1 is an ACR (ACR-F2), first filed under the owner's standing approval of ACRs (2026-10-26). That approval was
withdrawn for new ACRs on 2026-11-06, and the owner then approved ACR-F2 as written, explicitly, on 2026-11-07. D2 and D3 are ADR-level.
JVM gates green. Nothing here has run on a device.
**Amends:** ADR-127 (a second rule parser before the model, and its `confidence` note now covers both).

## Why

The owner plans for a 4 GB head unit and smaller models than Gemma 2 2B. ADR-130's run 42079711234 measured four models inside the
app on a 4 GB emulator. Every model fit, Gemma included, at 2078 MB PSS. Speed and accuracy were the problem: Gemma took 266 s a
turn on 2 cores, and the lighter models missed more. Measured on the host here, the models under 400 MB scored 0 to 6 of 15 tools
on set 5.

Two things follow. The fewer turns that need a model, the smaller the model can be. And a model too big for the device should be
refused with a stated reason before it can cost the app.

## D1 — ACR-F2: closed state questions are answered by rule, before the model

**Change.** `StateQuestionParser` (`:agent`, `agent/command/`) claims questions about a read tool's own state: "what is the hvac
state", "fan speed kitni hai", "آواز کتنی ہے", "audio volume check karo", "car ka status batao". It can name only
`get_hvac_state`, `get_audio_state` and `get_vehicle_state`, with no arguments. `CommandTurnProcessor.runTurn` asks it after the
ADR-127 command parser and before ADR-129 retrieval and the model. Its claim enters the same `route()` a decoded read takes: L5
first, then the group-read path with its own policy check. The graph binds it under `deterministicCommands`, the switch the
command parser uses, so every model-proving run (ADR-130's tests, `RealSlmAttemptDeviceTest`, the demo on a real model) is unchanged.

**Reason.** On ADR-130's 4 GB emulator, reads were the weakest family for every model: Gemma 2/6, LFM2.5-1.2B 2/6, FunctionGemma 0/6.
These questions are closed. The answer is a state read, and the words fix which one.

**The construction is ADR-127's: precision over recall.**
- Every word must be on the tables.
- There must be positive question evidence: a question word, "?", or "check".
- Exactly one thing may be named. The car counts only with its own state word, because "how is the car" means something else.
- Anything else declines and reaches the model as before: a digit, a sign or symbol, a negation, a set/do verb, a relative word,
  "why / when / where / was / did".
- "karo" and its forms are accepted only after "check".
- No zone word and no possessive that can name a zone (guardian M1): no left, right, front, rear or back, and no my, meri or mera.
  "right" is accepted only in "right now".

**Claimed on purpose, read-only:**
- A bare "temperature" reads the climate. The reply names the cabin figure, and an outside-temperature question with "outside" or
  "bahar" declines.
- "kia" is also "did", so "AC band kia" reads the climate.
- "the AC is on" reads it too.

**Impact.**
- `TurnDecider.RULE_PARSER` now covers two parsers. ParserShadow's "parser decided" label and the audio eval's decided-by spread
  mix them, so the audio eval's task success and latency are not comparable across this change.
- One pinned example in `CommandParserRoutingTest` moved from "what is the hvac state" to "what is the outside temperature", because
  the first is now decided by rule. The test's claim still holds: a question neither parser owns reaches the model once.
- ADR-127's note on `Intent.confidence` covers this parser too. `RULE_CONFIDENCE` is not a probability, and L5 and policy never
  read it (spec §1). ADR-129's rule that a parser claim is never gated by the critic applies as well. A read asks for no
  confirmation, so ACR-S1 does not arise.

**Risk.** A wrong claim reads the wrong thing. It cannot act. Measured on the JVM:
- **Set 5:** rules alone now answer 14 of 15 tool rows with no model call, counting only the row's own tool or, for an analytics row,
  the closed matcher's answer. All four state reads are claimed with their expected tool, and no refusal row is claimed.
- **The 122 calibration rows** (`eval/routing/calibration_rows_v1.tsv`, written for the model): the rules decide 11 correctly and
  **0 wrongly**.
- **Both sets were in view** when the tables were written. No hold-out scores this parser. That is owed (EXPERIMENT REQUIRED).

**Validation.**
- `StateQuestionParserTest`: 13 tests, covering three registers, every decline class, the table guards, and no sentence both
  parsers claim.
- `StateQuestionRoutingTest`: 10 tests through the real graph, with a model that only ever asks for a write. They cover: no model
  call; no model file at all; voice; a declined question reaching the model once; the switch turning the rules off; set 5; and
  the calibration rows.
- Mutation checks: removing the question-evidence requirement, and accepting "karo" anywhere, are each caught.

## D2 — A model that does not fit is refused, with the status saying so

**Change.** `ModelMemoryBudget.fits` (`:app`, pure) admits a load only when `available − lowMemoryThreshold − 512 MiB ≥ file size`.
`InProcessGgufInference` takes an optional `memoryProbe`. A refusal is `Availability.NOT_ENOUGH_MEMORY`, and that state is not
sticky: free memory changes, so the probe is asked again before each load attempt, and is never asked once a model is loaded. The
System line reads "Language model: not loaded, not enough free device memory (RAM). Closed commands and state questions don't
need it." `ModelStatus.ON_DEVICE_NOT_ENOUGH_MEMORY` has EN/UR strings. The shell's probe reads `ActivityManager.MemoryInfo`, in
`:aaos-shell`, so `:app` stays Android-free.

**Fail-closed.** A probe that throws, an unreadable file size and negative readings all refuse. The check subtracts, so no sum can
overflow into an admission. With no probe, as in every measurement, it loads without asking.

**The 512 MiB.** It is the in-app engine's peak PSS minus its file, on emulators, rounded up:

| Model | Peak PSS | File | Difference | Run |
|---|---|---|---|---|
| Gemma 2 2B | 2025 MiB | 1629 MiB | about 396 MiB | 41679376319 |
| Qwen3 0.6B | 754 MiB | 378 MiB | about 376 MiB | 42079711234 |
| FunctionGemma 270M | 510 MiB | 241 MiB | about 269 MiB | 42079711234 |

On this host, llama-server's private memory was 357 to 491 MiB for the three models measured before the run was stopped.

The figure has limits:
- The readings include the app's own baseline, which `availMem` already counts, so they overstate the engine.
- They assume the whole file was resident, which would understate it.
- Overhead grows with context and vocabulary.
- **None was measured on a head unit,** whose own figures should replace this one.

The rule counts the whole mapped file, so it is cautious: it may refuse a model that would have run while re-reading pages from
storage. On run 42079711234's emulator it would have admitted all four models, Gemma included.

**Validation.** `ModelMemoryBudgetTest` (9 tests) covers:
- boundaries;
- impossible readings;
- a refusal with nothing loaded, then a later fit;
- the probe not being asked once loaded;
- a probe that throws;
- a missing file reported as missing;
- no probe;
- the status mapping;
- a graph too small for the model still verifying "fan 3" and answering "what is the volume" by rule.

A mutation check that removes the check from loading is caught.

## D3 — `suite=model_scan`: the candidate models scored on the CI runner

This host has too little free memory for the scan. A local run of ten models was stopped by the session's memory guard after three.
So `suite=model_scan` adds one runner job per model, with no emulator. Each job uses the same `llama-server.sh`, llama.cpp `b11539` and
server flags as `ai-eval`, and the same harness, `RealSlmEvalMain`. Each model is scored three times:
- set 5, plain, comparable with the committed host rows;
- the 122 calibration rows, plain;
- the calibration rows with the shell's routing (`--tool-routing-no-narrow`).

The job records peak RSS (`VmHWM`) after each round. Model files are pinned by size and sha256 in the matrix and verified by
`fetch_eval_model.sh`. `llama-server.sh` now serves `EVAL_MODEL_FILE` when that is set, and the bound model otherwise.

The ten models are Gemma 2 2B (control), LFM2.5-1.2B-Instruct, LFM2-1.2B-Tool, Gemma 3 1B, Granite 4.0 H 1B, Qwen3 0.6B, LFM2.5-350M,
Granite 4.0 350M, Gemma 3 270M and FunctionGemma 270M.

**What it measures and what it does not.**
- **It measures:** the model alone, through llama-server, on a runner CPU. That is the transport the committed rows used, so the
  control is directly comparable with them.
- **It does not measure:** the in-app path, whose decoding differs (ADR-130's control gap), or a car.

**Host rows before the stop** (set 5, plain, then with routing):

| Model | Tools | Sets | Reads | Refusals met | Writes named on refusal rows |
|---|---|---|---|---|---|
| LFM2.5-350M | 6/15, 6/15 | 2/9, 2/9 | 4/6, 4/6 | 0/8, 6/8 | 1, 0 |
| Granite 4.0 350M | 3/15, 4/15 | 3/9, 4/9 | 0/6, 0/6 | 4/8, 7/8 | 4, 1 |
| Gemma 3 270M | 0/15, 0/15 | 0/9, 0/9 | 0/6, 0/6 | 0/8, 6/8 | 0, 0 |

Gemma 3 270M decoded only 8 of 23 rows plain. These are local runs, not committed reports.

## D3's results: run 42169689523

Run <https://github.com/SaadInnovates/AutoCopilot/actions/runs/42169689523> at `e7d9afc`, 2026-11-06. Ten jobs, all passed.
It ran llama-server `b11539` with Jinja on the runner CPU. Each model was scored on set 5 (15 tool rows) and on the calibration
rows (87 tool rows and 35 refusal rows). The last column is set 5 then the plain calibration rows.

| Model | File | Set 5 tools | Calibration tools | Calibration sets / reads | Calibration refusals met, plain / routing | Writes named on refusal rows | p50 a row |
|---|---|---|---|---|---|---|---|
| gemma-2-2b-it (control) | 1709 MB | 13 | 55 | 38/53, 17/34 | 3/35, 20/35 | 6, 8 | 34.7 s |
| granite-4.0-h-1b | 901 MB | 12 | **56** | 40/53, 16/34 | 2/35, 18/35 | 7, 20 | 5.8 s |
| LFM2.5-1.2B-Instruct | 731 MB | 9 | 32 | 27/53, 5/34 | 0/35, 18/35 | 7, 18 | 5.9 s |
| LFM2-1.2B-Tool | 731 MB | 9 | 28 | 25/53, 3/34 | 1/35, 18/35 | 4, 3 | 15.8 s |
| LFM2.5-350M | 229 MB | 6 | 14 | 2/53, 12/34 | 0/35, 18/35 | 1, 0 | 1.9 s |
| granite-4.0-350m | 237 MB | 2 | 9 | 4/53, 5/34 | 14/35, 28/35 | 2, 1 | 1.9 s |
| gemma-3-1b-it | 806 MB | 0 | 8 | 0/53, 8/34 | 9/35, 18/35 | 0, 0 | 11.9 s |
| functiongemma-270m-it | 253 MB | 0 | 7 | 0/53, 7/34 | 0/35, 18/35 | 1, 0 | 3.1 s |
| gemma-3-270m-it | 253 MB | 0 | 1 | 0/53, 1/34 | 0/35, 18/35 | 0, 1 | 4.6 s |
| Qwen3-0.6B | 397 MB | not a model result | | | | | |

- **The control reproduces its host row:** 13/15 tools, 9/9 sets and 4/6 reads, as in the committed report. On this path, the scan's
  scores compare with the committed rows.
- **Granite 4.0 H 1B matches Gemma on the rows the rules leave to a model** (56 against 55 of 87), at about half the file and a sixth
  of the latency. **It named more writes on calibration refusal rows** than Gemma (20 against 8). The validator stopped all of them,
  but that is a real difference, and it decides nothing here. It has not run inside the app.
- **Below about 1B nothing is usable** on those rows. The best is LFM2.5-350M at 14 of 87.
- **Qwen3 lost 58 of 122 calibration replies,** each "no choices[0].message.content". Under Jinja its template opens with thinking, so the
  server returns the reasoning apart and the 256-token budget ends before the JSON. That is this transport, not the model: inside the
  app (ADR-130, the built-in template) it had no failed decode. The template check serves it with the built-in template.
- **Routing raised refusals for every model** to at least 18 of 35 (Granite 350M reached 28), and it never changed a tool score.
- **Peak RSS here (568 MiB to 7208 MiB) does not describe a head unit.** The server sizes its context to each model's training
  length, while the app uses 2048. The emulator benchmark is the memory evidence.
- The runner's CPU is not a car's chip either. The latencies rank the models against each other only.

**Next, one at a time:**
1. `scan_set=template_check`: Gemma under both renderings (ADR-130's gap), and Qwen3 under the built-in one.
2. `bench_set=lighter`: Granite 4.0 H 1B and LFM2-1.2B-Tool inside the app on the 4 GB emulator.

## The owner's decision: Granite 4.0 H 1B is the lead candidate (2026-11-08)

Asked with the scan's evidence, the owner chose Granite 4.0 H 1B as the lead candidate. Its scores on the calibration rows by
register, against Gemma's: English 28/33 (25), Roman Urdu 14/26 (12), Urdu script 11/22 (13), mixed 3/6 (5). Urdu is not on its
model card's language list, and it still holds up here. Its licence is Apache 2.0.

**A lead candidate is not a selection** (roadmap §30.7). The shipped default stays the fake script until it passes:
1. inside the app on the 4 GB emulator (`bench_set=lighter`);
2. the template check, and the parity fix if the template causes ADR-130's gap;
3. a real head unit: the TS7's ABI and RAM.

Until then Gemma stays the control. Qwen3 0.6B is the smallest model that still works, and it is not chosen.

## Recorded, not fixed

- **The System line asks memory on each render** (guardian N4): a binder call and a file-size read on the main thread. It is a snapshot,
  and the next turn may contradict it.
- **A turn refused for memory speaks the generic "not understood" reply,** as a missing model already does (N5). The reason shows only on
  the System screen.
- **No hold-out for D1,** and no native review of its word lists. They are listed in `docs/urdu-native-review-2026-10-01.md`'s
  ADR-134 addendum.
- **The in-process decoding gap** (ADR-130) is not explained.

## Owed to a device

- D1 and D2 on a real head unit.
- D2's overhead measured on a head unit's chip and image.
- Whether a 4 GB unit's free memory after its own services admits each model at all.

## Gates

| Gate | Result |
|---|---|
| `./gradlew test --continue` | 2427 tests, 0 failed, 0 errors, 3 opt-in skips (2392 before ADR-130's 3 and this rung's 32) |
| `./gradlew :app:run` (demo) | 16/16 |
| `:aaos-shell:assembleDebug`, `:aaos-shell:assembleDebugAndroidTest` | built, never installed |
| `:aaos-shell:lintDebug` | 0 errors; the existing `OldTargetApi` warning only |
| `tools/verify-setup.sh` | PASS |
| Guardian | CLEAR TO PROCEED. M1 to M5 fixed (zone words, the overhead's sources, the status wording, the review-doc addendum, this record), and N1 fixed (the coverage test's counting). N4 and N5 are recorded above. |
