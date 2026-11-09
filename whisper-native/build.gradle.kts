plugins {
    alias(libs.plugins.android.library)
}

// ACR-H6 (ADR-140): whisper.cpp's native library, in its own module for one reason. whisper.cpp v1.9.2 and llama.cpp b11539 each
// bundle a different ggml (0.18.1 and 0.26.0) under the same CMake target names, so one CMake project cannot build both, and
// neither would then run the ggml it was tested with. This module holds no Kotlin: the JNI seam is
// com.aurocopilot.app.engine.NativeWhisperEngine in :app. Consumed by :aaos-shell only when aaos.asrBinding=IN_PROCESS_WHISPER,
// and it compiles no C++ otherwise.
val whisperRequested = ((findProperty("aaos.asrBinding") as String?) ?: "").substringAfterLast('.').trim() == "IN_PROCESS_WHISPER"

android {
    namespace = "com.aurocopilot.whispernative"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
    }

    if (whisperRequested) {
        ndkVersion = "28.2.13676358"
        defaultConfig {
            // The same list and the same override as the language model's native build: CI builds one ABI at a time.
            ndk { abiFilters += (findProperty("aaos.slmAbi") as String?)?.let(::listOf) ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.31.6"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
