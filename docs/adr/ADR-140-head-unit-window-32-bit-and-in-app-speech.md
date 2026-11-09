# ADR-140 — The head-unit window on Android 15+, 32-bit native builds, and speech inside the app (ACR-H6)

**Date:** 2026-11-09
**Status:** Accepted. ACR-H6 was **approved explicitly by the owner on 2026-11-09**, in answer to a question stating this scope. D1 and D2
are ADR-level. Written without building on the owner's PC, at the owner's instruction. GitHub's run is the first compile.
**Amends:** ADR-138 (this is the engine it left owed), ADR-130's native ABI list.

## D1 — The head-unit builds opt out of edge-to-edge

An app targeting API 35 is drawn edge to edge on Android 15 and later. The shell handles no window insets, so on a plain Android
head unit its top and bottom could sit under the status and navigation bars. The OBD_ADAPTER and INFO_ONLY builds now use
`Theme.AuroCopilot.HeadUnit`, which sets `windowOptOutEdgeToEdgeEnforcement` in `values-v35`. The Automotive builds keep their theme,
because their layout floors were measured with it.

**Limit:** Android stops honouring this attribute once an app targets API 36, so raising `targetSdk` must add real inset handling
first. It has not been seen on an Android 15 or 16 screen: no CI job runs a head-unit build there.

## D2 — 32-bit ARM in the native builds

The native ABI list gains `armeabi-v7a`, for both engines, so a 32-bit head unit can load them if the TS7 proves to be one. CI's new
job F builds both for that ABI and checks they are packaged.

CI run 42580218349's first 32-bit build failed in ggml's optional llamafile speed-up, whose half-precision NEON intrinsics (`vld1q_f16`) do not exist on 32-bit ARM. `GGML_LLAMAFILE` is now off for `armeabi-v7a` only, in both engines. Inference on 32-bit ARM is slower without it.

**Limits:** a 32-bit process has about 3 GB of address space, and the mapped model and the speech model share it. Whisper and llama.cpp
are slower on 32-bit ARM. Neither has run on such a unit, and the TS7's `abilist` and RAM are still unknown.

## D3 — ACR-H6: whisper.cpp inside the app

| | |
|---|---|
| **Change** | `third_party/whisper.cpp`, a submodule at v1.9.2 (MIT). A new module `:whisper-native`, holding only its CMake build and JNI bridge. `AsrBinding.IN_PROCESS_WHISPER`, selected with `-Paaos.asrBinding=IN_PROCESS_WHISPER`. `InProcessWhisperInference` in `:app`, behind the existing `OnDeviceAsrInference` port. |
| **Reason** | The platform recognizer takes the app's audio only from Android 13, and many head units have no on-device recognizer. The owner chose an offline engine over Android's recognizer with "prefer offline", which may send audio online. |
| **Why a module** | whisper.cpp v1.9.2 and llama.cpp b11539 bundle different ggml versions (0.18.1 and 0.26.0) under the same CMake target names. One CMake project cannot hold both, so each engine keeps the ggml it was measured with. |
| **Model** | ADR-138's choice, `ggml-small-q5_1.bin` (190 MB), side-loaded into the app's models directory beside the language model. Never in the APK. |
| **Not changed** | No INTERNET permission. A transcript enters the same voice, confirmation, validation and policy path as every other recognizer. The default binding stays `PLATFORM_ON_DEVICE`. |
| **Fail-closed** | An absent model or library, too little free memory, a failed load, audio that is not whole 16-bit samples at 16 kHz, and a blank transcript are each a stated ASR failure, with no fall-back to another recognizer. |
| **Settings** | As the CI scan measured through whisper-server: greedy with `best_of` 2, no carried-over context, the driver's language named. |
| **Risk** | A second native engine adds build time and memory. The memory allowance (300 MiB over the file) comes from whisper-server on a runner. Nothing has measured both engines loaded together. |
| **Validation** | `InProcessWhisperInferenceTest`, `HeadUnitWindowAndNativeBuildTest`, and `InProcessWhisperDeviceTest` on an Android 10 emulator (workflow job E, entry INFO_ONLY-WHISPER). |

## Results

Not run yet. The gates are `info-only-android10.yml`: job A (all JVM tests), B and C (the Android 10 builds), E (the Android 10 emulator,
now including the real engine), and F (32-bit).

## Owed

- A head-unit build on an Android 15 or 16 screen.
- Whether a build binds whisper by default on the head-unit target (today it is opt-in).
- Delivery of the model file to a real unit.
- Speed, and memory with both engines loaded, on a real head unit.
