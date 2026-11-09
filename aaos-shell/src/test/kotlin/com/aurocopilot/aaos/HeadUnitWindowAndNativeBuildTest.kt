package com.aurocopilot.aaos

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR-140: the head-unit builds' window on Android 15+, 32-bit native builds, and the in-process speech binding's wiring. */
class HeadUnitWindowAndNativeBuildTest {

    private val repo = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
    private val shell = repo.resolve("aaos-shell")
    private fun buildScript() = shell.resolve("build.gradle.kts").readText()

    @Test
    fun `only the head-unit builds opt out of edge-to-edge, and only on Android 15 and later`() {
        val v35 = shell.resolve("src/main/res/values-v35/themes.xml").readText()
        assertTrue(Regex("""name="Theme\.AuroCopilot\.HeadUnit"[\s\S]*windowOptOutEdgeToEdgeEnforcement">true""").containsMatchIn(v35), v35)
        val base = shell.resolve("src/main/res/values/themes.xml").readText()
        assertTrue("Theme.AuroCopilot.HeadUnit" in base, "the theme must exist below API 35 too")
        assertFalse("windowOptOutEdgeToEdgeEnforcement" in base, "the attribute exists only from API 35")
        assertTrue("\${shellTheme}" in shell.resolve("src/main/AndroidManifest.xml").readText())
        val placeholder = Regex("""manifestPlaceholders\["shellTheme"] =[\s\S]{0,200}""").find(buildScript())?.value.orEmpty()
        assertTrue("\"OBD_ADAPTER\", \"INFO_ONLY\" -> \"@style/Theme.AuroCopilot.HeadUnit\"" in placeholder, placeholder)
        assertTrue("else -> \"@style/Theme.AuroCopilot\"" in placeholder, placeholder)
    }

    @Test
    fun `the native builds include 32-bit ARM by default`() {
        assertTrue(""""arm64-v8a", "armeabi-v7a", "x86_64"""" in buildScript())
        assertTrue(""""arm64-v8a", "armeabi-v7a", "x86_64"""" in repo.resolve("whisper-native/build.gradle.kts").readText())
    }

    @Test
    fun `the speech engine is packaged only when its binding is selected`() {
        val script = buildScript()
        assertTrue(Regex("""if \(resolvedAsrBinding == "IN_PROCESS_WHISPER"\) \{\s+implementation\(project\(":whisper-native"\)\)""").containsMatchIn(script))
        assertEquals(1, Regex("""project\(":whisper-native"\)""").findAll(script).count(), "no unconditional dependency")
        assertTrue("\"IN_PROCESS_WHISPER\"" in script.substringAfter("val asrBindingNames").substringBefore("\n"))
    }
}
