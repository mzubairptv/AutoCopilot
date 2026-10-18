package com.aurocopilot.aaos

import androidx.compose.ui.graphics.Color
import com.aurocopilot.aaos.ui.theme.ShellColors
import com.aurocopilot.ui.analytics.theme.AuroColors
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * OBD-UI plan P1/P3/P6: the palette has one source, the window frame matches it, every rail item
 * has its own stable tag, and the cockpit exposes its tags to UIAutomator/Maestro.
 */
class CockpitTokensTest {

    private val moduleRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        (dir ?: fail("no repository root above the working directory")).resolve("aaos-shell")
    }

    private fun windowColor(name: String): Color {
        val xml = Files.readString(moduleRoot.resolve("src/main/res/values/colors.xml"))
        // Other attributes (e.g. tools:ignore) may follow the name; only the name and value matter.
        val hex = Regex("""<color name="$name"[^>]*>#([0-9A-Fa-f]{8})</color>""").find(xml)?.groupValues?.get(1)
            ?: fail("colors.xml has no $name")
        return Color(java.lang.Long.parseLong(hex, 16))
    }

    @Test
    fun `the window frame colours equal the Compose tokens`() {
        assertEquals(AuroColors.Background, windowColor("shell_background"))
        assertEquals(AuroColors.Surface, windowColor("shell_surface"))
        assertEquals(AuroColors.OnSurface, windowColor("shell_on_surface"))
        assertEquals(AuroColors.Outline, windowColor("shell_outline"))
    }

    @Test
    fun `the shell palette keeps its meanings and reads the tokens`() {
        assertEquals(AuroColors.Verified, ShellColors.ShellVerified)
        assertEquals(AuroColors.Caveat, ShellColors.ShellCaveat)
        assertEquals(AuroColors.Error, ShellColors.ShellError)
        assertEquals(3, setOf(ShellColors.ShellVerified, ShellColors.ShellCaveat, ShellColors.ShellError).size)
    }

    @Test
    fun `every rail item has a distinct stable tag`() {
        val tags = ShellDestination.entries.map(::navItemTestTag)
        assertEquals(tags.size, tags.toSet().size)
        assertEquals("nav-diagnostics", navItemTestTag(ShellDestination.DIAGNOSTICS))
    }

    @Test
    fun `the cockpit root exposes test tags as resource ids`() {
        val source = Files.readString(moduleRoot.resolve("src/main/kotlin/com/aurocopilot/aaos/CockpitScreen.kt"))
        assertTrue("testTagsAsResourceId = true" in source, "Maestro/UIAutomator flows would have no stable ids")
    }

    @Test
    fun `the rail still fits the measured window with the touch floor`() {
        // N targets at the 76 dp floor + (N-1) gaps of RAIL_GAP + 2 x 12 dp padding, against the 792 dp
        // automotive window measured in Sprint 30. ARITHMETIC ONLY: the nine-item rail (ADR-090; it
        // also scrolls rather than clip) is owed a LayoutRegressionDeviceTest re-measurement on a device.
        val gap = RAIL_GAP.value.toInt()
        val railHeight = ShellDestination.entries.size * 76 + (ShellDestination.entries.size - 1) * gap + 24
        assertTrue(railHeight <= 792, "rail needs $railHeight dp")
    }
}
