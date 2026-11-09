# Third-party licenses

Feasibility report §17: maintained incrementally as each dependency is actually added. This file
covers code that is **linked into a shipped artifact**; build-time tooling and dev-only scripts are
not listed. JVM library dependencies (Kotlin, kotlinx, AndroidX/Compose) arrive through Gradle with
their own license metadata.

## whisper.cpp / ggml — MIT (ACR-H6, ADR-140)

Statically linked into `libaurocopilot_asr.so`, which is packaged ONLY in builds that select
`-Paaos.asrBinding=IN_PROCESS_WHISPER`. Source: git submodule `third_party/whisper.cpp`, pinned at commit
`306c88f` (tag `v1.9.2`), with its own bundled ggml. Its model is side-loaded and is not part of any artifact.

```
MIT License

Copyright (c) 2023-2026 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## llama.cpp / ggml — MIT (plan Phase 2, ADR-074 draft)

Statically linked into `libaurocopilot_llm.so`, which is packaged ONLY in builds that select
`-Paaos.slmBinding=IN_PROCESS_GGUF`. Source: git submodule `third_party/llama.cpp`, pinned at commit
`10a60cf` (tag `b11539`). Model weights are NOT part of any artifact — they are side-loaded, each
under its own license (Gemma: Gemma Terms of Use, ADR-030; Qwen2.5: Apache-2.0).

```
MIT License

Copyright (c) 2023-2026 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### Vendored by llama.cpp and linked through its `common` library

- **nlohmann/json** (`third_party/llama.cpp/vendor/nlohmann`) — MIT, Copyright (c) 2013–2025
  Niels Lohmann. The MIT text above applies with that copyright line.
- **sheredom/subprocess.h** (`third_party/llama.cpp/vendor/sheredom`) — The Unlicense (public
  domain); no notice required.
- **cpp-httplib** (`third_party/llama.cpp/vendor/cpp-httplib`) — MIT. Linked by `llama-common`'s
  CMake but **not present** in `libaurocopilot_llm.so` (no httplib/socket symbols — checked with
  `llvm-nm` on the built library); listed so a future build that does pull it in has its notice.
