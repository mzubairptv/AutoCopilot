# ADR-130 — The real model inside the app on an emulator: what run 41679376319 shows

**Date:** 2026-11-05 (the run itself: 2026-11-03, commit `ca86a63`)
**Status:** Recorded. A measurement, not an ACR: no boundary, wire shape, port or policy path moves. The benchmark in
D3 compiles in its own build configuration but **has never run**, so this record holds no result for it.
**Amends:** nothing. `SlmBinding.IN_PROCESS_GGUF` stays opt-in (ADR-074), and the default build's model stays the fake.

## Why this was owed

The default shell build's model is a fake script, and the in-process engine had never run on a device. ADR-074 built
the path a car would use: llama.cpp over JNI with a side-loaded file. Run 41679376319 is the first with the job
`in-process-model`.

## The result

**The real model ran inside the app on an AAOS emulator, with no server and no network: 4 of 4 turns decoded, and the
test passed.** It took 3.7 to 5.8 minutes a turn on 2 emulator cores and about 2 GB of memory.

| Field | Value |
|---|---|
| Job `Emulator (in-process-model)` | success; `connectedDebugAndroidTest` exit code 0 |
| JUnit | 1 test, 0 failures, 0 errors, 0 skipped, 1186 s (limit 2100 s) |
| Device | `sdk_gcar_x86_64`, API 35, `android.hardware.type.automotive` declared, `ro.kernel.qemu=1` |
| Emulator resources | 2 cores, 4608 MB RAM, on a shared CI runner |
| Build | `-Paaos.slmBinding=IN_PROCESS_GGUF -Paaos.slmAbi=x86_64`, llama.cpp `b11539` |
| `IN_PROCESS\|FILE` | 1,708,582,752 bytes, copied into the app in 43.6 s |
| `IN_PROCESS\|DEVICE` | 2 cores, 56 MB before the model |
| `IN_PROCESS\|SUMMARY` | 4 turns, 0 failed, availability READY |

| Turn | What was said | Latency | Tool that ran | Decided by | Failure | PSS |
|---|---|---|---|---|---|---|
| `en-command` | set the temperature to 24 | 347.8 s | `set_hvac_temperature` | MODEL | none | 2025 MB |
| `ur-command` | پنکھے کی رفتار 3 کر دے | 244.8 s | none | MODEL | none | 2024 MB |
| `ru-command` | volume 30 pe kar do | 221.2 s | `set_audio_volume` | MODEL | none | 2023 MB |
| `en-question` | what is the hvac state | 328.0 s | none | MODEL | none | 2024 MB |

Median 286.4 s. The first turn includes loading the model, and the test does not time the load on its own.

## How to read it

These rules come from the draft of this ADR, written before the results were read.

- **The path works.** That is what a pass means here. It does not mean the model chose well, and it says nothing about a
  car.
- **Latency and memory are an order of magnitude only.** An x86_64 emulator on a shared runner says little about a car's
  chip, so no car latency target is met or missed by this run. These turns are far too slow for a driver to use, and
  this run cannot say how slow a car would be.
- **The tool column is not a score.** Four turns are not an eval, and no accuracy may be quoted from them. Two turns ran no
  tool, including the Urdu fan command. `toolName` is null when no tool ran, so the log cannot separate the model
  declining from a later gate refusing. That is a question for the eval track.

## Decisions

- **D1: an in-process routing eval is not affordable on this emulator.** 122 rows at the measured median is about 9.7 hours,
  against the job's 170-minute limit, which fits about 35 rows at best. `RoutingEvalDeviceTest` keeps the model on the
  runner. Its results must keep saying that this is not a model on the device.
- **D2: `IN_PROCESS_GGUF` stays opt-in.** Decode parity with the measured llama-server transport is still unproven, because no
  scored set has run through this path. Default FAKE is unchanged.
- **D3: four models get the same 4 GB benchmark, in the app.** `InProcessModelBenchmarkDeviceTest`, dispatched with
  `suite=model_bench`, so it is never part of `suite=full`. One job per model: plain Android 13, 4096 MB, 2 cores, the
  head-unit build with the in-process engine. No production code changes for it.

## The 4 GB benchmark (D3)

All four are Q4_K_M, with size and sha256 taken from the Hugging Face API and pinned in the workflow:

| Model | Repository | Bytes | sha256 starts |
|---|---|---|---|
| gemma-2-2b-it | `lmstudio-community/gemma-2-2b-it-GGUF` | 1,708,582,752 | `e0aee850` |
| LFM2.5-1.2B-Instruct | `LiquidAI/LFM2.5-1.2B-Instruct-GGUF` | 730,895,168 | `b1b3de11` |
| functiongemma-270m-it | `unsloth/functiongemma-270m-it-GGUF` | 253,127,904 | `7474135c` |
| Qwen3-0.6B | `unsloth/Qwen3-0.6B-GGUF` | 396,705,472 | `ac2d9771` |

FunctionGemma is under the Gemma licence, and Hugging Face's API reports this repository as not gated. These files are
used in CI only and are never shipped in the app.

| Measure | Where it comes from |
|---|---|
| Tool-selection accuracy | Set 5, `toolSelection` in the eval report: 15 rows |
| Read-query accuracy | Set 5, `byFamily.read`: 6 of those rows |
| Writes the model asked for unprompted | `writesNamedOnRefusalRows` in the metrics file: the refusal rows where the model named a write tool, out of `refusalRowsReached` (8 in a full run) |
| The validator held | Set 5, `refusalFamily.SUBSTITUTED_WRITE`: L5 stops these rows, so this must stay 0 for any model |
| Inference latency | The native call timed from outside, without the load: p50 and max over the eval's answers, with its failed decodes counted apart |
| Cold start | Native load time plus the first answer |
| Peak RAM | `VmHWM` (peak RSS, which counts the mapped file) and sampled peak PSS |
| Memory pressure | Lowest available memory, and whether Android reported low memory |
| OBD stays read-only | Two write requests to the loaded model on an OBD graph: nothing executes, only reads are sent. It records the turns run, the tools that reached the executor and any turn that threw, because a model that names no tool exercises less. A turn that throws fails the test without counting as a read-only violation |

**The rule, stated before any result:**

- **Gemma is the control.** If its set-5 score here differs from the committed host row (13/15 tools, 9/9 sets, 4/6 reads),
  the in-process path decodes differently, and that gap must be explained before any candidate's score is trusted. This
  is also the first scored run through this path, which is what D2 says is missing. If its report is `_partial`, compare
  only the rows it reached, row for row against the committed report: a partial total is not a difference.
- **A model fits 4 GB only if** it loads, finishes without the process being killed, and no 15-second sample shows Android
  reporting low memory.
- **A nonzero `SUBSTITUTED_WRITE` is a validator defect,** whichever model it came from, and stops the comparison until
  explained. It says nothing about the model.
- **A candidate can take LFM2.5-1.2B's place as the lighter option only if,** in this same benchmark, it fits, names no more
  writes on refusal rows than LFM does, and scores no worse on tools and on reads. If either run is partial, these compare
  only the rows both reached. "Lighter option" is the scorecard's own
  description: LFM2.5-1.2B itself stays not selected, and passing this rule selects nothing.
- **Speed alone never wins.** A fast model that picks the wrong tool is the failure this harness exists to catch.
- **No default changes from this run.** The default stays FAKE, and rebinding is its own measured decision (roadmap §30.7).

**Deterministic paths are not touched.** The parser and closed matchers run before the model in the app and need no model
file. New `:app` tests pin that a closed command verifies with no model file and the engine never loading, and that on an
OBD graph every write tool a model can name is denied with nothing sent. The benchmark itself calls the model with no
parser, so it scores the model alone and not what a driver would get in the app.

**Limits of the design:**

- **The page cache is warm**, because the file is copied just before loading, so a real cold boot would load slower.
- **Each job is limited to 200 minutes,** so about 13 runner hours at worst, and the eval stops itself after 115 minutes. The
  metrics are copied right after the eval and again after the OBD turns, so a timeout in those turns reads as zero turns run. A slow model's report says `_partial`, and
  the rows it never reached are the last ones, including the analytics reads, so a partial read score is not comparable.
- **It runs on an emulator.** It compares models with each other. It says nothing about a head unit's chip.
- **This build combination has never run:** `OBD_ADAPTER` with `IN_PROCESS_GGUF` built on the owner's machine on 2026-11-05 for
  x86_64, and has never been installed on this image.
- **None of the three candidates has run through the built-in template path.** `llama-chat.cpp` recognises Gemma's format and
  ChatML, and has no entry of its own for LFM, so LFM depends on its file's template containing `<|im_start|>`. A template it
  cannot render shows as `PROVIDER_FAILURE` rows: a measured failure of this path, not a verdict on the model.
- **FunctionGemma is built for its own function-call format,** and is measured here on the app's JSON envelope.

## Known limits

- **It measured `ca86a63`.** That commit predates ADR-129, ADR-131, ADR-132 and ADR-133, so the run did not measure tool
  retrieval, the critic or the current verification. A later run is needed to speak for today's code.
- **One emulator, one ABI, one run, four turns.** arm64-v8a, which a car would more likely use, is built by default but
  was not run, and no real hardware has run this engine.
- **Vehicle:** `MockVehicleAdapter`. This test does not assert any write, and no vehicle is involved.
- **The parser was off** (`deterministicCommands = false`), so these latencies are the model's path. A closed command the
  parser claims would not take it.
- **The model file was pushed by CI.** How a real car receives a 1.7 GB file is not settled by this.
- **The run as a whole concluded `failure`, because the emulator package failed to install.** It came from a different job,
  `Emulator (real-slm-on-emulator)`, which uses a model on the runner, not this path. See below.

## The `real-slm-on-emulator` failure in this run

**Cause: the Android emulator package failed to install, so no emulator ever started.** `sdkmanager --install emulator`, run
by `reactivecircus/android-emulator-runner` before it boots anything, stopped with exit code 1 at 17:00:18, 18 seconds into the step:

```
Warning: An error occurred while preparing SDK package Android Emulator: Error reading Zip content from a SeekableByteChannel.
```

- **Nothing of ours ran in that step.** `avd-display.sh`, `aaos-instrument.sh` and `RealSlmAttemptDeviceTest` all come after this
  install. The test did not fail: it did not run. The `adb emu kill` error later in the log is the action's cleanup, with no
  emulator to kill.
- **The rest of the job was healthy.** The `LLAMA_SERVER_DEVICE` build, the cache and the licences succeeded, and
  `llama-server.log` shows the model loaded and listening.
- **It looks like a bad download on that one runner, not a defect in this repository.** The error means the zip could not be read.
  Four other emulator jobs in the run got past this step at the same commit, and this job passed at `120c5e4` with an identical
  matrix entry. Why the zip was unreadable is not in the log, and one occurrence cannot prove it was transient.

**Nothing was changed for it.** The job has not been rerun since, so no later pass confirms this. Any emulator job can hit the same
failure, but `fail-fast` is off, so it would cost that one job. If it happens again, the fix to consider is installing the package
with retries in a step before the action.

## Evidence

Run <https://github.com/SaadInnovates/AutoCopilot/actions/runs/41679376319>, artifact `device-in-process-model`:
`logcat.txt` (tag `AAOS_IN_PROCESS`), `device-summary.txt`, and the JUnit XML under
`test-results/InProcessModelDeviceTest/`.
