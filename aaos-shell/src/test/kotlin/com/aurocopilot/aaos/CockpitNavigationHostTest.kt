package com.aurocopilot.aaos

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurocopilot.aaos.ui.theme.AuroCopilotTheme
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ChromeLanguageProvider
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR-165: five rail buttons that are all on screen, and every page reachable through them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CockpitNavigationHostTest {

    /** As in [CopilotScreenHostTest]: an application module's unit-test manifest lacks ComponentActivity. */
    @get:Rule(order = 0)
    val registerHostActivity = object : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = org.robolectric.RuntimeEnvironment.getApplication()
            val component = android.content.ComponentName(app.packageName, androidx.activity.ComponentActivity::class.java.name)
            val pm = org.robolectric.Shadows.shadowOf(app.packageManager)
            pm.addActivityIfNotPresent(component)
            pm.addIntentFilterForActivity(
                component,
                android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) },
            )
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private var page by mutableStateOf(ShellDestination.HOME)
    private var mode by mutableStateOf(UxMode.PARKED)

    private fun render(language: ChromeLanguage = ChromeLanguage.EN) {
        compose.setContent {
            ChromeLanguageProvider(language) {
                AuroCopilotTheme {
                    CockpitScreen(
                        destination = page,
                        onNavigate = { page = it },
                        systemStatus = UiSystemStatus(VehicleLink.CONNECTED, VehicleDataOrigin.SIMULATED, null, null),
                        drivingMode = mode,
                        analyticsUiState = null,
                        needsAttention = false,
                        copilot = {},
                        systemControls = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun everyButtonIsWhole(language: ChromeLanguage) {
        render(language)
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        ShellSection.entries.forEach { section ->
            val node = compose.onNodeWithTag(sectionTestTag(section)).fetchSemanticsNode()
            assertTrue(node.boundsInRoot.height >= node.size.height - 0.5f && node.boundsInRoot.bottom <= window.bottom, "$section is cut off: ${node.boundsInRoot} in $window")
            assertTrue(node.size.height / density >= 76f, "$section is ${node.size.height / density} dp tall")
        }
    }

    @Test @Config(qualifiers = "w984dp-h433dp-land-mdpi") fun `1408x792 - every button is whole`() = everyButtonIsWhole(ChromeLanguage.EN)
    @Test @Config(qualifiers = "w716dp-h417dp-land-mdpi") fun `1024x768 - every button is whole`() = everyButtonIsWhole(ChromeLanguage.EN)
    @Test @Config(qualifiers = "w716dp-h417dp-land-mdpi") fun `1024x768 - every button is whole in Urdu`() = everyButtonIsWhole(ChromeLanguage.UR)
    @Test @Config(qualifiers = "w1024dp-h516dp-land-mdpi") fun `head unit - every button is whole`() = everyButtonIsWhole(ChromeLanguage.EN)

    @Test
    @Config(qualifiers = "w716dp-h417dp-land-mdpi")
    fun `the tabs fit beside the badges, and a section reopens on its last page`() {
        render()
        compose.onNodeWithTag("nav-section-car").performClick()
        assertEquals(ShellDestination.LIVE, page)
        ShellSection.CAR.pages.forEach { tab ->
            val node = compose.onNodeWithTag(navItemTestTag(tab)).fetchSemanticsNode()
            assertTrue(node.boundsInRoot.width >= node.size.width - 0.5f, "$tab is cut off")
        }
        compose.onNodeWithTag("nav-service").performClick()
        compose.onNodeWithTag("nav-service").assertIsSelected()
        compose.onNodeWithTag("nav-section-car").assertIsSelected()
        compose.onNodeWithTag("nav-home").performClick()
        assertEquals(ShellDestination.HOME, page)
        compose.onNodeWithTag("nav-section-car").performClick()
        assertEquals(ShellDestination.SERVICE, page)
    }

    @Test
    fun `a moving or unmeasured car has no rail and no tabs`() {
        page = ShellDestination.GRAPHS
        mode = UxMode.DRIVING
        render()
        for (m in listOf(UxMode.DRIVING, UxMode.UNKNOWN)) {
            mode = m
            compose.waitForIdle()
            compose.onAllNodesWithTag(NAV_RAIL_TEST_TAG).assertCountEquals(0)
            compose.onAllNodesWithTag("nav-graphs").assertCountEquals(0)
        }
    }

    @Test
    fun `every page is in exactly one section, and a stray last page falls back to the first`() {
        assertEquals(ShellDestination.entries.sorted(), ShellSection.entries.flatMap { it.pages }.sorted())
        assertEquals(ShellSection.entries.size, ShellSection.entries.map(::sectionTestTag).toSet().size)
        assertEquals(ShellSection.entries.size, ShellSection.entries.map(::sectionIcon).toSet().size)
        assertEquals(ShellDestination.LIVE, sectionTarget(ShellSection.CAR, mapOf(ShellSection.CAR to ShellDestination.TRIPS)))
    }
}
