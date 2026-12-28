# Plan Phase 2 (J-1): the in-process engine's native library, libaurocopilot_llm.so.
#
# llama.cpp is the pinned submodule at third_party/llama.cpp. Only the core library and its
# `common` helpers are built — no server, tools, examples, tests, networking or TLS: the shipped
# engine reads a local file and never opens a socket (ADR-005).
cmake_minimum_required(VERSION 3.22)
project(aurocopilot_llm CXX C)

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp")

# One plain build cannot use a chip's fast matrix instructions (AVX2; ARM dot product, i8mm), because it must also run on
# chips without them. So the 64-bit ABIs ship llama.cpp's CPU code once per chip family, and at start-up it picks the best
# one this chip supports (aurocopilot_llm.cpp, load_cpu_backend). 32-bit ARM has no such variants: one static library.
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(AUROCOPILOT_CPU_VARIANTS OFF)
else()
    set(AUROCOPILOT_CPU_VARIANTS ON)
endif()
set(BUILD_SHARED_LIBS ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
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

if(AUROCOPILOT_CPU_VARIANTS)
    # The variants are loaded by name at run time, so nothing links them: build them, and put every library where the
    # Android build collects what it packages (llama.cpp sets its own output folder).
    get_property(variant_dirs DIRECTORY "${LLAMA_DIR}/ggml/src" PROPERTY BUILDSYSTEM_TARGETS)
    set(cpu_variants ${variant_dirs})
    list(FILTER cpu_variants INCLUDE REGEX "^ggml-cpu-[a-z0-9_.]+$")
    list(FILTER cpu_variants EXCLUDE REGEX "-feats$")
    if(NOT cpu_variants)
        message(FATAL_ERROR "llama.cpp defined no CPU variants for ${ANDROID_ABI}")
    endif()
    message(STATUS "CPU variants for ${ANDROID_ABI}: ${cpu_variants}")
    add_dependencies(aurocopilot_llm ${cpu_variants})
    set_target_properties(ggml ggml-base llama llama-common ${cpu_variants} PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
endif()
