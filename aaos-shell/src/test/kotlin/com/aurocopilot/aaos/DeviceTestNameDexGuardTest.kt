package com.aurocopilot.aaos

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guard: every backtick-quoted function name in the DEVICE test sources must be a valid DEX simple
 * name. Kotlin compiles such names happily and the JVM accepts them, but D8 rejects them when the test
 * APK is built — CI run 40561240221 lost all four emulator jobs to one comma in a test name
 * ("…unavailable, clip by clip"), which `compileDebugAndroidTestKotlin` had passed locally.
 *
 * Allowed (DEX format 040, minSdk ≥ 30): ASCII letters, digits, space, `$`, `-`, `_`, and characters from U+00A0
 * upward. Everything else in ASCII (`,` `.` `'` `(` `)` `:` `;` `/` `[` `]` …) is refused, and the failure names the
 * file and the offending name.
 *
 * ADR-135, ACR-H5: the INFO_ONLY and OBD_ADAPTER builds have minSdk 29, so every device-test folder is held to DEX format
 * 035, which also refuses the space.
 */
class DeviceTestNameDexGuardTest {

    private val androidTestRoot: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
        .resolve("aaos-shell/src/androidTest")

    /** ADR-135, ACR-H5 (ADR-137): the OBD and INFO_ONLY builds are minSdk 29, so every device-test folder is held to DEX 035. */
    private val strictRoots: List<Path> = listOf("androidTest", "androidTestInfoOnly", "androidTestShared").map { androidTestRoot.resolveSibling(it) }

    private val backtickName = Regex("""fun\s+`([^`]+)`""")

    private fun dexSafe(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == ' ' || c == '$' || c == '-' || c == '_' || c.code >= 0xA0

    @Test
    fun `device test names are representable in dex`() {
        assertTrue(Files.isDirectory(androidTestRoot), "device test sources not found at $androidTestRoot")
        val offenders = Files.walk(androidTestRoot).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.extension == "kt" }.collect(java.util.stream.Collectors.toList())
        }.flatMap { file ->
            backtickName.findAll(file.readText()).map { it.groupValues[1] }
                .filter { name -> name.any { !dexSafe(it) } }
                .map { "${androidTestRoot.relativize(file)}: `$it`" }
                .toList()
        }
        assertTrue(offenders.isEmpty(), "DEX cannot represent these device-test names:\n" + offenders.joinToString("\n"))
    }

    /** ADR-135: minSdk 29 means DEX format 035, where a space is not allowed either. */
    @Test
    fun `every device test name is representable in dex before API 30`() {
        val offenders = strictRoots.flatMap { root ->
            assertTrue(Files.isDirectory(root), "device test sources not found at $root")
            Files.walk(root).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.extension == "kt" }.collect(java.util.stream.Collectors.toList())
            }
        }.flatMap { file ->
            backtickName.findAll(file.readText()).map { it.groupValues[1] }
                .filter { name -> name.any { it == ' ' || !dexSafe(it) } }
                .map { "${file.fileName}: `$it`" }
                .toList()
        }
        assertTrue(offenders.isEmpty(), "DEX 035 cannot represent these device-test names:\n" + offenders.joinToString("\n"))
    }
}
