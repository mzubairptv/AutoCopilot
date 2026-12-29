# ADR-160 — The app's speech model is the owner's round 4 Whisper

**Status:** accepted 2026-12-29 by the owner ("yes", to making round 4 the app's speech model and accepting that it misses "nahi rehne
do"). **Kind:** ACR (freeze §15). **Amends:** ADR-138 and ADR-140 (model choice), ADR-115 (the recognizer CI measures with).

## Reason

With the app's language set to Urdu, the stock small-q5_1 heard 7 of the owner's 42 recordings. Round 4 heard 23.

## Change

**D1 — `InProcessWhisperInference.MODEL_FILE_NAME` is `ggml-small-urdu-cs-round4-q5_1.bin`**, SHA-256 `ab08911d08082732323108e704a46fe3afc0b4b57e5740f0ac278ad5d43d02d4`. It is
side-loaded, never in the APK, as before. `-Paaos.asrModelFile=ggml-small-q5_1.bin` still selects the stock model.

**D2 — CI measures with it:** the spoken corpus in the full run and the in-app speech test. The file is in a private repository, so both
need the `HF_TOKEN` secret and stop with an error without it. `asr_scan` still scores the stock model next to it.

Unchanged: size and architecture, whisper.cpp v1.9.2, decoding settings, the audio window (ADR-147), the language the app names, the
confirmation of every spoken change, and "jee" alone asking again (ADR-155).

## Measured

| | Stock small-q5_1 | Round 2 | Round 4 |
|---|---|---|---|
| Owner's 42 recordings, language `ur` | 7 | 21 | **23** |
| Owner's 42 recordings, language `en` | 16 | 18 | **17** |
| Of the 15 yes/no recordings, `ur` / `en` | 6 / 7 | 12 / 7 | **12 / 7** |
| Spoken corpus, clean / 15 dB noise, of 19 | 17 / 17 | 18 / 17 | **19 / 19** |
| Vehicle changes nobody asked for | 0 | 0 | **0** |
| Hold-out rows the command rules got right | 10 | 15 | **17** |
| Server memory | 395 MB | 395 MB | **397 MB** |

Sources: the owner's Colab run of part 2 (2026-12-29, whisper.cpp q5_1, matched on key words) and `asr_scan` run 52374818416, with Gemma
as the language model. A turn the language model did not decide took a median 3,626 ms against 3,595 ms, on separate CI machines.

## ADR-148 D6, gate by gate

1. Lower test error than the base: yes (word error 26.9 % against 112.1 %, 286 clips).
2. More owner sentences, no yes/no loss: more sentences, yes. Compared in the same language setting, no yes/no recording is lost.
   Compared with the stock model in `en`, `o42` ("nahi rehne do") is lost. The owner accepted this.
3. `asr_scan`, no wrong action: yes.
4. No more than 10 % slower: yes on CI. Not measured on a device.

## Risk

- In one noisy hold-out clip round 4 heard "Volume 60" as 16. The other two models heard it right. The app reads the number back and asks
  before a spoken change, so the driver can say no.
- An earlier full-precision check heard "جی نہیں" as "جی" once. ADR-155 makes a lone "جی" ask again.
- "اے سی" was still written "ایک ہی" in 4 of the owner's clips.

## Not claimed

This is adoption, not production (ADR-151 D1): 23 of 42 is below the target of 38, only one real speaker has been measured, the corpus is
synthetic speech, and nothing has run on a head unit. A device that holds only the old file reports no speech model until the new one is
copied.

## Added 2026-12-29: against other published Urdu models

The owner's Kaggle run of `tools/notebooks` "other people's Urdu whisper models" (no training; whisper.cpp v1.9.2, q5_1). WER is on the 286
test clips of the training rounds, and round 4 came out at exactly its training value (26.93), so the table can be compared with them.

| Model | WER, normalized | Owner's 42, `ur` | Owner's 42, `en` |
|---|---|---|---|
| **Round 4** | **26.93** | **21** | 16 |
| Round 2 | 28.92 (from round 4's training run) | 20 | 18 |
| `abdullah090809/whisper-small-urdu` | 64.60 | 16 | 15 |
| `Fatima6216/whisper-small-urdu` | 70.66 | 9 | 13 |
| `cheetos18/whisper-small-roman-urdu` (writes Roman Urdu) | not scored | 10 (14 on `auto`) | 7 |
| Stock small | 112.14 (from round 4's training run) | 8 | 17 |

`Loudness-ai/urdu-sukhan-asr-v1` was not measured: its repository needs access. The decision stands: no published model comes near round 4.

**The owner's recordings are not an exact ruler.** This run gives round 4 21 with `ur` and the stock model 17 with `en`; the run in the table
above gave 23 and 16. Here the GPU build failed and whisper.cpp ran on the CPU, which is also how the app runs it. A difference of one or
two sentences between models means nothing. Beam search 5 gave round 4 23 here and no gain in the earlier run, so it is not adopted.
