# The decoder parity check (CI: aaos-cloud-test.yml, suite=decoder_parity). A runner build of the app's own decoder header
# against the pinned llama.cpp. Not part of the app.
cmake_minimum_required(VERSION 3.22)
project(aurocopilot_decoder_parity CXX C)

set(ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../..")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
foreach(part TESTS TOOLS EXAMPLES SERVER APP)
    set(LLAMA_BUILD_${part} OFF CACHE BOOL "" FORCE)
endforeach()
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)

add_subdirectory("${ROOT}/third_party/llama.cpp" llama-build EXCLUDE_FROM_ALL)

add_executable(decoder_parity decoder_parity.cpp)
target_include_directories(decoder_parity PRIVATE "${ROOT}/aaos-shell/src/main/cpp")
target_compile_features(decoder_parity PRIVATE cxx_std_17)
target_link_libraries(decoder_parity PRIVATE llama llama-common)
