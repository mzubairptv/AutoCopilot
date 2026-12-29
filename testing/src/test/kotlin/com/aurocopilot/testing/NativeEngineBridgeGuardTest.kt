package com.aurocopilot.testing

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Plan Phase 2 (decision J-1; guardian findings A and D1): the in-process engine's native bridge.
 *
 * 1. **ADR-046 D8, re-argued.** The shell may now carry native code that names the engine — but
 *    ONLY in the named JNI bridge directory (`aaos-shell/src/main/cpp`), and that code, like the
 *    Kotlin, may name NO loopback or emulator-host endpoint: the engine reads a local file and never
 *    opens a socket. `SlmEngineBoundaryTest` scans `.kt` only; this extends the scope to C/C++ and
 *    CMake without loosening the Kotlin rule.
 * 2. **The JNI contract.** The C++ export names hard-code `:app`'s Kotlin FQN. A rename on either
 *    side fails at RUNTIME (a LinkageError) — so the names are pinned here, at build time.
 */
class NativeEngineBridgeGuardTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    private val bridgeDir: Path get() = repoRoot.resolve("aaos-shell/src/main/cpp")

    private fun nativeSources(): List<Path> {
        if (!bridgeDir.isDirectory()) return emptyList()
        return Files.walk(bridgeDir).use { s ->
            s.filter { p -> p.name.endsWith(".cpp") || p.name.endsWith(".h") || p.name.endsWith(".c") || p.name == "CMakeLists.txt" }
                .toList()
        }
    }

    @Test
    fun `the native bridge names no endpoint (ADR-005, ADR-046 D8 extended to native code)`() {
        val endpoint = Regex("""(?i)(localhost|127\.0\.0\.1|10\.0\.2\.2|https?://)""")
        val offenses = nativeSources().flatMap { file ->
            Files.readAllLines(file).mapIndexedNotNull { i, line ->
                if (endpoint.containsMatchIn(line)) "${repoRoot.relativize(file)}:${i + 1}: ${line.trim()}" else null
            }
        }
        if (offenses.isNotEmpty()) fail("the in-process engine must not name an endpoint:\n" + offenses.joinToString("\n"))
    }

    @Test
    fun `engine-naming native code lives only in the named bridge directory`() {
        val shellMain = repoRoot.resolve("aaos-shell/src/main")
        val stray = Files.walk(shellMain).use { s ->
            s.filter { p -> !p.isDirectory() && (p.name.endsWith(".cpp") || p.name.endsWith(".c") || p.name.endsWith(".h") || p.name == "CMakeLists.txt") }
                .filter { p -> !p.startsWith(bridgeDir) }
                .toList()
        }
        assertTrue(stray.isEmpty(), "native sources outside aaos-shell/src/main/cpp: $stray")
    }

    @Test
    fun `the C++ exports match the Kotlin external declarations`() {
        val cpp = Files.readString(bridgeDir.resolve("aurocopilot_llm.cpp"))
        val kotlin = Files.readString(repoRoot.resolve("app/src/main/kotlin/com/aurocopilot/app/engine/InProcessGgufInference.kt"))
        // `$` in the nested class name is mangled as `_00024` by the JNI naming rules.
        val prefix = "Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_"
        assertTrue("package com.aurocopilot.app.engine" in kotlin && "object Jni : NativeGgufEngine" in kotlin,
            "the Kotlin side moved: update the C++ export names with it")
        for (fn in listOf("nativeLoad", "nativeComplete", "nativeFree", "nativeWarmUp")) {
            assertTrue("$prefix$fn(" in cpp, "C++ must export $prefix$fn")
            assertTrue(Regex("""@JvmStatic\s+private\s+external\s+fun\s+$fn\(""").containsMatchIn(kotlin), "Kotlin must declare static external $fn")
        }
        // The completion crosses as BYTES (decoded as UTF-8 in Kotlin), never a JNI-built string.
        assertTrue("jbyteArray JNICALL\n${prefix}nativeComplete" in cpp.replace("\r\n", "\n"), "nativeComplete must return jbyteArray")
        assertTrue(Regex("""external fun nativeComplete\([^)]*\): ByteArray\?""").containsMatchIn(kotlin), "Kotlin must receive ByteArray?")
        assertTrue("NewStringUTF" !in cpp, "no NewStringUTF: modified-UTF-8 input from a cut generation aborts under CheckJNI")
    }

    @Test
    fun `the per-chip CPU libraries are built, unpacked and loaded together`() {
        val cmake = Files.readString(bridgeDir.resolve("CMakeLists.txt"))
        val cpp = Files.readString(bridgeDir.resolve("aurocopilot_llm.cpp"))
        val gradle = Files.readString(repoRoot.resolve("aaos-shell/build.gradle.kts"))
        // Any one of these missing leaves the engine with no CPU code at all, or with the slow plain build.
        assertTrue("set(GGML_CPU_ALL_VARIANTS \${AUROCOPILOT_CPU_VARIANTS}" in cmake && "set(GGML_BACKEND_DL \${AUROCOPILOT_CPU_VARIANTS}" in cmake)
        assertTrue("useLegacyPackaging = true" in gradle, "the libraries must be files on the device to be chosen from")
        assertTrue("ggml_backend_load_all_from_path(" in cpp, "the bridge must load the variant for this chip")
    }

    @Test
    fun `the speech engine's per-chip libraries have their own names and are chosen by the bridge`() {
        val native = repoRoot.resolve("whisper-native/src/main/cpp")
        val cmake = Files.readString(native.resolve("CMakeLists.txt"))
        val cpp = Files.readString(native.resolve("aurocopilot_asr.cpp"))
        val gradle = Files.readString(repoRoot.resolve("aaos-shell/build.gradle.kts"))
        assertTrue("set(GGML_CPU_ALL_VARIANTS \${AUROCOPILOT_CPU_VARIANTS}" in cmake && "OUTPUT_NAME \"asr-\${library}\"" in cmake)
        // libggml-cpu-* is the language model's, of another ggml version: loading one here would crash or give wrong numbers.
        assertTrue("libasr-ggml-cpu-" in cpp && "ggml_backend_load_all" !in cpp)
        assertTrue(gradle.split("useLegacyPackaging = true").size == 3, "both engines need their libraries as files")
    }
}
