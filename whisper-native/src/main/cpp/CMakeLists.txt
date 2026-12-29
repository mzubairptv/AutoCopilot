# ACR-H6 (ADR-140): whisper.cpp, pinned by the third_party/whisper.cpp submodule at v1.9.2, plus a small JNI bridge.
# Built only when aaos.asrBinding=IN_PROCESS_WHISPER. Its own CMake project, so it keeps the ggml it was tested with.
cmake_minimum_required(VERSION 3.22)
project(aurocopilot_asr CXX C)

set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/whisper.cpp")

# 2026-12-29: as the language model's build (aaos-shell/src/main/cpp), the 64-bit ABIs ship ggml's CPU code once per chip family
# and pick one at start-up. The two engines carry different ggml versions, so every library here gets its own file name.
if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(AUROCOPILOT_CPU_VARIANTS OFF)
else()
    set(AUROCOPILOT_CPU_VARIANTS ON)
endif()
set(BUILD_SHARED_LIBS ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ${AUROCOPILOT_CPU_VARIANTS} CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)

add_subdirectory("${WHISPER_DIR}" whisper-build EXCLUDE_FROM_ALL)

add_library(aurocopilot_asr SHARED aurocopilot_asr.cpp)
target_compile_features(aurocopilot_asr PRIVATE cxx_std_17)
target_link_libraries(aurocopilot_asr PRIVATE whisper log)

if(AUROCOPILOT_CPU_VARIANTS)
    get_property(cpu_variants DIRECTORY "${WHISPER_DIR}/ggml/src" PROPERTY BUILDSYSTEM_TARGETS)
    list(FILTER cpu_variants INCLUDE REGEX "^ggml-cpu-[a-z0-9_.]+$")
    list(FILTER cpu_variants EXCLUDE REGEX "-feats$")
    if(NOT cpu_variants)
        message(FATAL_ERROR "whisper.cpp defined no CPU variants for ${ANDROID_ABI}")
    endif()
    message(STATUS "Whisper CPU variants for ${ANDROID_ABI}: ${cpu_variants}")
    add_dependencies(aurocopilot_asr ${cpu_variants})
    # libasr-ggml*.so: neither a second libggml.so in the APK, nor a file the language model's own search (libggml-cpu-*) finds.
    foreach(library ggml ggml-base ${cpu_variants})
        set_target_properties(${library} PROPERTIES OUTPUT_NAME "asr-${library}" LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    endforeach()
    set_target_properties(whisper PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
endif()
