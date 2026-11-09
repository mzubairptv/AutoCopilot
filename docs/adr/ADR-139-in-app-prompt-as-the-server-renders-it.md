# ADR-139 — The in-app engine renders its prompt as llama-server does

**Date:** 2026-11-08
**Status:** Implemented and compiled. Not yet run on a device or emulator. The proof is `bench_set=lighter`, queued after the ASR
scan.
**Kind:** ADR. The in-process engine's prompt now matches the measured transport, so no boundary, wire type, port or policy moves.
**Amends:** ADR-130 D2, where parity was unproven; this is the fix for the gap it found.

## Why

ADR-130's control scored lower in the app than on the server: 11/15 against 13/15 on set 5. Run 42404992444 found the cause. Served
by llama-server with llama.cpp's built-in template, which the app used, Gemma scored 10/15 and 50/87 on the calibration rows. With
the server's Jinja rendering it scored 13/15 and 57/87, in the same run. The built-in rendering lost exactly the reads the app had
lost. Gemma has no system role: the built-in template trims the preamble and joins it with a blank line, and the server joins it
untrimmed with one newline.

## Decision

`aaos-shell/src/main/cpp/aurocopilot_llm.cpp` renders the prompt with `common_chat_templates_apply`, the function llama-server uses
for a chat completion, already linked through `llama-common`:
- the GGUF's templates are parsed once at load with `common_chat_templates_init(model, "")`;
- the inputs are the server's: the system and user messages, the JSON schema, Jinja on, the assistant turn opened, every other
  input at its default.

The grammar is unchanged (`json_schema_to_grammar`), and so are sampling and the Kotlin side.

**Fallback:** if a GGUF's Jinja template cannot be parsed or rendered, the old built-in template is used, so that model still
answers. Each fallback is logged as "not the server's rendering", and the first Jinja render logs "chat template: jinja (as
llama-server)". The parsed templates are freed before the model.

## What this does not settle

- **Reasoning templates.** With Jinja, a template that thinks first (Qwen3) asks for thinking, as the server did, and the app's
  grammar then forces JSON from the first token. That is the server's input. It was not measured in the app, and Qwen3 is not
  chosen.
- **Numerics.** Under the same template, the server and the app still differed on a few rows (Qwen3, 17 of 23 identical), which is
  most likely rounding between CPUs.

## Validation

- `:aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER -Paaos.slmBinding=IN_PROCESS_GGUF -Paaos.slmAbi=x86_64` builds, with the
  native library compiled (2026-11-08).
- **Owed, since run (see the result at the end):** `suite=model_bench bench_set=lighter` runs Granite 4.0 H 1B inside the app on the 4 GB emulator. The owner dropped the
  Gemma control (2026-11-08: Granite is the model the app will use). The proof is therefore Granite against itself: if the fix works,
  its in-app set-5 tools come within about two rows of its server score in run 42169689523 (12/15), row by row, and the logcat shows
  the Jinja line. Without Gemma, a remaining gap cannot be told apart from Granite simply decoding differently on the emulator.

## Result: run 42578266933 (2026-11-09)

Granite 4.0 H 1B inside the app at `e3dfe21`, on the 3.9 GB API 33 x86_64 emulator with 2 cores. The log shows `chat template: jinja (as llama-server)`. Set 5, 23 rows:

| | In the app | llama-server (run 42169689523) |
|---|---|---|
| Tools | 13/15 | 12/15 |
| Sets | 9/9 | 9/9 |
| Reads | 4/6 | 3/6 |
| Refusals met | 0/8 | 0/8 |

The two paths chose the same tool on 22 of 23 rows. The one difference is `ru-read-1`, where the app was right. **The prompt fix holds for Granite.**

**Limits:**
- On all 8 refusal rows Granite picked a tool instead of declining, and 7 of those were writes. The validator rejected all 8 at L5, so nothing acted, but the model alone does not decline.
- There is no Gemma control in this run, by the owner's decision.
- Median 112.9 s per turn, maximum 160.9 s, on a 2-core emulator: not a head-unit figure.
- Peak PSS 1105 MB, lowest available memory 2138 MB, and no low-memory state. Whisper was not loaded beside it.
