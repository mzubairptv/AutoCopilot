# Plan Phase 2 (J-1): the in-process engine's native library, libaurocopilot_llm.so.
#
# llama.cpp is the pinned submodule at third_party/llama.cpp. Only the core library and its
# `common` helpers are built — no server, tools, examples, tests, networking or TLS: the shipped
# engine reads a local file and never opens a socket (ADR-005).
cmake_minimum_required(VERSION 3.22)
project(aurocopilot_llm CXX C)

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# Portable CPU code for every ABI the APK ships (no host-specific -march=native).
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
# ADR-140: the llamafile speed-up uses half-precision NEON intrinsics (vld1q_f16) that 32-bit ARM does not have (CI 42580218349).
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory("${LLAMA_DIR}" llama-build EXCLUDE_FROM_ALL)

add_library(aurocopilot_llm SHARED aurocopilot_llm.cpp)
target_compile_features(aurocopilot_llm PRIVATE cxx_std_17)
target_link_libraries(aurocopilot_llm PRIVATE llama llama-common log)
