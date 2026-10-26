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
    fun `the rail keeps the touch floor and scrolls instead of clipping`() {
        // ADR-102 (guardian F4): the measured AAOS window is 1408x792 PX at density ~1.43, i.e. ~554 dp
        // tall. Ten 76 dp items cannot fit it, so the claim that holds is: every item keeps the floor
        // and the rail scrolls. (The old check budgeted 792 dp - pixels read as dp - and proved nothing.)
        val source = Files.readString(moduleRoot.resolve("src/main/kotlin/com/aurocopilot/aaos/CockpitScreen.kt"))
        val rail = source.substringAfter("if (railOffered(drivingMode, needsAttention)) Column(").substringBefore(".testTag(NAV_RAIL_TEST_TAG)")
        assertTrue(".verticalScroll(" in rail, "the rail must scroll rather than clip items")
        val item = source.substringAfter("private fun RailItem(").substringBefore(".testTag(navItemTestTag(item))")
        assertTrue(".heightIn(min = 76.dp)" in item, "every rail item keeps the 76 dp touch floor")
        assertEquals(0, RAIL_GAP.value.toInt())
    }
}
