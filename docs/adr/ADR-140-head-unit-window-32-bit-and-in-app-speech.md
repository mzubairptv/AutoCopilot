# ADR-140 — The head-unit window on Android 15+, 32-bit native builds, and speech inside the app (ACR-H6)

**Date:** 2026-11-09
**Status:** Accepted. ACR-H6 was **approved explicitly by the owner on 2026-11-09**, in answer to a question stating this scope. D1 and D2
are ADR-level. Nothing was built on the owner's PC, at the owner's instruction: GitHub compiled and tested it. Nothing has run on a real head unit.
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

CI run 42580218349's first 32-bit build failed in ggml's optional llamafile speed-up, whose half-precision NEON intrinsics (`vld1q_f16`) do not exist on 32-bit ARM. `GGML_LLAMAFILE` is now off for `armeabi-v7a` only, in llama.cpp, where language-model inference on 32-bit ARM is slower without it. whisper.cpp's ggml has that speed-up off on every ABI already, so it changes nothing there.

**Limits:** a 32-bit process has about 3 GB of address space, and the mapped model and the speech model share it. Whisper and llama.cpp
are slower on 32-bit ARM. Neither has run on such a unit, and the TS7's `abilist` and RAM are still unknown.

## D3 — ACR-H6: whisper.cpp inside the app

| | |
|---|---|
| **Change** | `third_party/whisper.cpp`, a submodule at v1.9.2 (MIT). A new module `:whisper-native`, holding only its CMake build and JNI bridge. `AsrBinding.IN_PROCESS_WHISPER`, selected with `-Paaos.asrBinding=IN_PROCESS_WHISPER`. `InProcessWhisperInference` in `:app`, behind the existing `OnDeviceAsrInference` port. |
| **Problem** | A driver on Android 10 to 12, or on a head unit with no on-device recognizer, has no voice input at all. |
| **Impact** | A new submodule, a new Gradle module (a §15 layout choice: no project dependencies, consumed only by `:aaos-shell` and only for this binding), one more closed `AsrBinding`, and one more native library in builds that select it. No frozen boundary or wire type moves. |
| **Migration** | None. Builds that do not name the binding are unchanged. |
| **Reason** | The platform recognizer takes the app's audio only from Android 13, and many head units have no on-device recognizer. The owner chose an offline engine over Android's recognizer with "prefer offline", which may send audio online. |
| **Why a module** | whisper.cpp v1.9.2 and llama.cpp b11539 bundle different ggml versions (0.18.1 and 0.26.0) under the same CMake target names. One CMake project cannot hold both, so each engine keeps the ggml it was measured with. |
| **Model** | ADR-138's choice, `ggml-small-q5_1.bin` (190 MB), side-loaded into the app's models directory beside the language model. Never in the APK. |
| **Not changed** | No INTERNET permission. A transcript enters the same voice, confirmation, validation and policy path as every other recognizer. The default binding stays `PLATFORM_ON_DEVICE`. |
| **Fail-closed** | An absent model or library, too little free memory, a failed load, audio that is not whole 16-bit samples at 16 kHz, a C++ exception in the engine, and a transcript that is blank or only non-speech tags are each a stated ASR failure, with no fall-back to another recognizer. ggml's own hard aborts cannot be caught and would end the process. |
| **Settings** | As the CI scan measured through whisper-server: greedy with `best_of` 2, no carried-over context, the driver's language named (the selected driver's language first, as the platform recognizer does). |
| **Risk** | A second native engine adds build time and memory. The memory allowance (300 MiB over the file) comes from whisper-server on a runner. Nothing has measured both engines loaded together, and two static copies of ggml have never been loaded in one process: `System.loadLibrary` keeps them apart, which is expected but untested. |
| **Validation** | `InProcessWhisperInferenceTest`, `HeadUnitWindowAndNativeBuildTest`, and `InProcessWhisperDeviceTest` on an Android 10 emulator (workflow job E, entry INFO_ONLY-WHISPER). |

## Results

All from `info-only-android10.yml` on GitHub.

- **Run 42580218349 at `08d232a`:** jobs A (JVM tests), B and C (the Android 10 builds), D (release protection) and E (the Android 10 emulator) passed. On the emulator the real engine and model heard
  `en-cmd-fan` as "Set the fan speed to 3." in 138 s, including the load, and `ur-cmd-fan` as "پنکھے کی رفتار تین کر دے" in 74 s. Job F (32-bit) failed.
- **Run 42581720902 at `dc0e01b`:** job F passed, so both engines build and are packaged for `armeabi-v7a`. That is a build; nothing has run on a 32-bit device.

The fixes below came after those runs, and the next run on `verify/info-only-android10` is what tests them.

## Fixed after the guardian audit

- **M1:** the in-app engine now removes non-speech tags such as `[BLANK_AUDIO]`, with the same code as the server binding. Before this, a cough could reach the agent as a turn whose words were the tag.
- **M2:** every JNI entry point catches C++ exceptions and reports a failed load or transcription, so an out-of-memory error during load no longer ends the process.
- **M3:** the selected driver's language now wins, through one rule shared with the platform recognizer.
- **Docs:** `THIRD_PARTY_LICENSES.md` lists whisper.cpp; the "voice needs Android 13" lines name this binding.

## Recorded, not fixed

- Whisper hearing only noise is a stated failure that ends a hands-free conversation, while the platform's no-speech path is not a failure. It matches `LOCAL_SERVER`.
- With the model file absent on Android 10, a press still asks for the microphone, records, and then fails generically. Model delivery is owed.
- `InProcessWhisperDeviceTest` calls the engine directly, so the graph, language, microphone and VAD path on API 29 is not exercised.
- `transcribe` has no deadline, and Stop cannot interrupt it. The time is finite but unmeasured.
- No test pins `targetSdk` below 36 for the edge-to-edge opt-out.

## Owed

- A head-unit build on an Android 15 or 16 screen.
- Whether a build binds whisper by default on the head-unit target (today it is opt-in).
- Delivery of the model file to a real unit.
- Speed, and memory with both engines loaded, on a real head unit.
