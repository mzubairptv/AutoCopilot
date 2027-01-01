package com.aurocopilot.aaos

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.aurocopilot.aaos.ui.theme.AuroCopilotTheme
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ChromeLanguageProvider
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiConfirmationPrompt
import com.aurocopilot.ui.UiConversationTurn
import com.aurocopilot.ui.UiReply
import com.aurocopilot.ui.UiScreenState
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR-143: host renders of the Copilot screen — NO emulator. The surface is composed on the JVM under
 * Robolectric in the shell's own theme and chrome language, and captured by Roborazzi.
 *
 * What this is NOT: the AAOS display. The window approximates the automotive content area beside the
 * rail (no system bars, no rail, no CockpitScreen around it), and no car service exists. The measured
 * layout floors (LayoutRegressionDeviceTest) stay device proofs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h680dp-land-mdpi")
class CopilotScreenHostTest {

    /**
     * The compose rule launches `ComponentActivity`. A library module gets it from the ui-test-manifest; an
     * APPLICATION module's unit-test manifest does not merge it, so it is registered with Robolectric's
     * package manager before the rule starts (test only — the app's manifest is unchanged).
     */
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

    private fun render(
        state: UiScreenState?,
        mode: UxMode = UxMode.PARKED,
        origin: VehicleDataOrigin = VehicleDataOrigin.PLATFORM,
        language: ChromeLanguage = ChromeLanguage.EN,
        phase: UiTurnPhase = UiTurnPhase.IDLE,
        benchMode: Boolean = false,
        micProblem: LabelSpec? = null,
        micAction: LabelSpec? = null,
    ) {
        compose.setContent {
            ChromeLanguageProvider(language) {
                AuroCopilotTheme {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background)) {
                        AuroCopilotScreen(
                            state = state,
                            drivingMode = mode,
                            dataOrigin = origin,
                            turnPhase = phase,
                            partialTokenCount = 0,
                            turnFailure = null,
                            chromeLanguage = language,
                            onToggleChromeLanguage = {},
                            memoryExpanded = false,
                            onToggleMemoryExpanded = {},
                            analyticsExpanded = false,
                            onToggleAnalyticsExpanded = {},
                            analyticsUiState = null,
                            onSend = {},
                            onPushToTalk = {},
                            pushToTalkStatusLabel = null,
                            micStatusLabel = micProblem,
                            micActionLabel = micAction,
                            onMicPermissionAction = {},
                            onTogglePersistence = { _, _ -> },
                            onClearConversation = {},
                            onConfirm = {},
                            onDeny = {},
                            onResetMemory = {},
                            onRetryVehicleBind = {},
                            onDismissTurnFailure = {},
                            benchMode = benchMode,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun reply(text: String, language: Language = Language.EN, sources: List<String> = emptyList()) =
        UiReply(text = text, language = language, mode = ResponseMode.CONFIRM_RESULT, sources = sources)

    private val verified = UiCommandOutcome.VerifiedOutcome(
        state = VerificationState.MATCHED, claimed = true, target = "22 °C", observed = "22 °C",
        capability = "HVAC_TEMPERATURE_CONTROL",
    )

    private val conversation = listOf(
        UiConversationTurn("turn on the AC", reply("Done — climate is on")),
        UiConversationTurn("set the temperature to 22", reply("Done — the temperature is 22 °C")),
        UiConversationTurn(
            "what does an amber warning light mean?",
            reply(
                "An amber light means the car found something to check soon. It is not an emergency: keep driving carefully and have it looked at.",
                sources = listOf("Warning lights"),
            ),
        ),
    )

    @Test
    fun `first launch - the welcome card and the input row`() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null))
        compose.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).assertExists()
        // ADR-156: the parked launch screen carries the background clip (Robolectric decodes no video, so
        // the render shows its opaque cover — the same picture a clip that cannot play leaves).
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertExists()
        capture("copilot_welcome")
    }

    /** ADR-156: the measured AAOS Copilot pane (1408x792 px at ~1.43, beside the rail) — much shorter than the render above. */
    @Test
    @Config(qualifiers = "w893dp-h554dp-land-mdpi")
    fun `first launch at the automotive pane's own size`() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null))
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertExists()
        capture("copilot_welcome_aaos_pane")
    }

    @Test
    fun `the background clip never shows while driving`() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null), mode = UxMode.DRIVING)
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `an unknown driving state shows no clip, and bench mode does not open it`() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null), mode = UxMode.UNKNOWN, origin = VehicleDataOrigin.INFO_ONLY, benchMode = true)
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `no clip while the app is still starting`() {
        render(state = null)
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `no clip behind a stated microphone problem`() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null), micProblem = LabelSpec(R.string.shell_mic_voice_unavailable))
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `the background clip goes away once a conversation starts`() {
        render(UiScreenState(conversation = conversation.take(1), lastOutcome = null))
        compose.onNodeWithTag(BACKDROP_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `a conversation with a verified command and a grounded answer`() {
        render(UiScreenState(conversation = conversation, lastOutcome = verified))
        compose.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).assertExists()
        capture("copilot_conversation")
    }

    @Test
    fun `a write waiting for the driver's yes`() {
        render(
            UiScreenState(
                conversation = listOf(UiConversationTurn("set the temperature to 20", reply("Set the temperature to 20 °C? Say yes or no."))),
                lastOutcome = UiCommandOutcome.ConfirmationOutcome,
                confirmation = UiConfirmationPrompt("set_hvac_temperature", "temperature=20.0", "HVAC_TEMPERATURE_CONTROL", "20 °C"),
            ),
        )
        // ADR-143: the prompt names the setting in words and keeps the "Confirm: " opening the device proofs match.
        compose.onNodeWithText("Confirm: set the temperature to 20 °C").assertExists()
        capture("copilot_confirmation")
    }

    @Test
    fun `driving - text input is locked and the badge says why`() {
        render(UiScreenState(conversation = conversation, lastOutcome = verified), mode = UxMode.DRIVING)
        capture("copilot_driving")
    }

    @Test
    fun `urdu chrome with an urdu reply`() {
        render(
            UiScreenState(
                conversation = listOf(
                    UiConversationTurn("آواز 40 کر دیں", reply("ہو گیا — آواز 40 ہے", Language.UR_SCRIPT)),
                ),
                lastOutcome = UiCommandOutcome.VerifiedOutcome(VerificationState.MATCHED, true, "40", "40", "AUDIO_VOLUME_CONTROL"),
            ),
            language = ChromeLanguage.UR,
        )
        capture("copilot_urdu")
    }

    @Test
    fun `simulated data and a turn in flight`() {
        render(UiScreenState(conversation = conversation.take(1), lastOutcome = null), origin = VehicleDataOrigin.SIMULATED, phase = UiTurnPhase.IN_FLIGHT)
        capture("copilot_in_flight_simulated")
    }

    @Test
    @Config(qualifiers = "w720dp-h600dp-land-mdpi")
    fun `a narrow head-unit window - the compact input row`() {
        render(UiScreenState(conversation = conversation, lastOutcome = verified))
        capture("copilot_compact")
    }

    @Test
    @Config(qualifiers = "w600dp-h560dp-land-mdpi")
    fun `a narrow window while driving on simulated data - pills wrap whole, the verdict keeps its words`() {
        val close = UiCommandOutcome.VerifiedOutcome(VerificationState.CLOSE_MATCH, false, "22 °C", "21.5 °C", "HVAC_TEMPERATURE_CONTROL")
        render(UiScreenState(conversation = conversation.take(2), lastOutcome = close), mode = UxMode.DRIVING, origin = VehicleDataOrigin.SIMULATED)
        compose.onNodeWithText("DRIVING — text input locked, use the mic").assertExists()
        capture("copilot_narrow_driving_simulated")
    }

    /** ADR-145: the 1024x768 emulator's Copilot pane is about 650 dp wide; the question and its answers share one line there. */
    @Test
    @Config(qualifiers = "w650dp-h560dp-land-mdpi")
    fun `a 650 dp pane puts the question and its answers on one line`() {
        render(
            UiScreenState(
                conversation = listOf(UiConversationTurn("set the temperature to 24", reply("Set the temperature to 24 °C? Say yes or no."))),
                lastOutcome = UiCommandOutcome.ConfirmationOutcome,
                confirmation = UiConfirmationPrompt("set_hvac_temperature", "temperature=24.0", "HVAC_TEMPERATURE_CONTROL", "24 °C"),
            ),
        )
        val card = compose.onNodeWithTag(CONFIRMATION_CARD_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val prompt = compose.onNodeWithText("Confirm: set the temperature to 24 °C").fetchSemanticsNode().boundsInRoot
        // One row: the question's vertical centre lies inside the card's single 76 dp answer row (+ padding).
        kotlin.test.assertTrue(card.height < 110f * compose.density.density, "card is ${card.height / compose.density.density} dp tall")
        kotlin.test.assertTrue(prompt.top > card.top && prompt.bottom < card.bottom)
        capture("copilot_confirmation_650dp")
    }

    // ------------------------------------------------------------------ the conversation list's height, at the real panes

    /**
     * The same three states and floors as `LayoutRegressionDeviceTest`, on the JVM, so a layout that starves the
     * conversation is seen before an emulator runs. The panes are what the Copilot really gets (the window after
     * Android's bars, minus the rail). Fonts differ from a device, so the device test stays the proof.
     */
    private fun assertListHeight(state: String, floorDp: Float) {
        val height = compose.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).fetchSemanticsNode().size.height / compose.density.density
        val window = compose.onRoot().fetchSemanticsNode().size
        val out = java.io.File("build/outputs/ui-audit/list-heights.tsv")
        out.parentFile.mkdirs()
        out.appendText("${window.width}x${window.height}\t$state\t$height\tfloor $floorDp\n")
        kotlin.test.assertTrue(height >= floorDp - 1f, "$state at ${window.width}x${window.height}: the list is $height dp, the floor is $floorDp dp")
    }

    private val oneTurn = UiConversationTurn("set the temperature to 24", reply("That isn't something I can do yet."))

    private fun listAtLaunch() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null))
        assertListHeight("launch", 200f)
    }

    private fun listWithTheMicBlocked() {
        render(
            UiScreenState(conversation = listOf(oneTurn), lastOutcome = null),
            micProblem = LabelSpec(R.string.shell_mic_permission_blocked),
            micAction = LabelSpec(R.string.shell_mic_action_settings),
        )
        assertListHeight("mic blocked", 127f)
    }

    private fun listWhileAsking() {
        render(
            UiScreenState(
                conversation = listOf(UiConversationTurn("set the temperature to 24", reply("Set the temperature to 24 °C? Say yes or no."))),
                lastOutcome = UiCommandOutcome.ConfirmationOutcome,
                confirmation = UiConfirmationPrompt("set_hvac_temperature", "temperature=24.0", "HVAC_TEMPERATURE_CONTROL", "24 °C"),
            ),
        )
        assertListHeight("asking", 99f)
    }

    @Test @Config(qualifiers = AAOS_1408_PANE) fun `1408x792 - the list at launch`() = listAtLaunch()
    @Test @Config(qualifiers = AAOS_1408_PANE) fun `1408x792 - the list with the microphone blocked`() = listWithTheMicBlocked()
    @Test @Config(qualifiers = AAOS_1408_PANE) fun `1408x792 - the list while the car asks yes or no`() = listWhileAsking()
    @Test @Config(qualifiers = AAOS_1024_PANE) fun `1024x768 - the list at launch`() = listAtLaunch()
    @Test @Config(qualifiers = AAOS_1024_PANE) fun `1024x768 - the list with the microphone blocked`() = listWithTheMicBlocked()
    @Test @Config(qualifiers = AAOS_1024_PANE) fun `1024x768 - the list while the car asks yes or no`() = listWhileAsking()

    private companion object {
        /** The app window after Android's own bars, minus the 140 dp rail. */
        const val AAOS_1408_PANE = "w844dp-h433dp-land-mdpi"
        const val AAOS_1024_PANE = "w576dp-h417dp-land-mdpi"
    }
}
