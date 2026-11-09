# ACR-H6 (ADR-140): whisper.cpp, pinned by the third_party/whisper.cpp submodule at v1.9.2, plus a small JNI bridge.
# Built only when aaos.asrBinding=IN_PROCESS_WHISPER. Its own CMake project, so it keeps the ggml it was tested with.
cmake_minimum_required(VERSION 3.22)
project(aurocopilot_asr CXX C)

set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/whisper.cpp")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
# ADR-140: the llamafile speed-up uses half-precision NEON intrinsics (vld1q_f16) that 32-bit ARM does not have (CI 42580218349).
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory("${WHISPER_DIR}" whisper-build EXCLUDE_FROM_ALL)

add_library(aurocopilot_asr SHARED aurocopilot_asr.cpp)
target_compile_features(aurocopilot_asr PRIVATE cxx_std_17)
target_link_libraries(aurocopilot_asr PRIVATE whisper log)
