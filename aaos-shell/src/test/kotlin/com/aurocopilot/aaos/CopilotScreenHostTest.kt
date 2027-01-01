package com.aurocopilot.aaos

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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

    /** A microphone problem that appears after the first frame. */
    private var laterMicProblem by androidx.compose.runtime.mutableStateOf<LabelSpec?>(null)

    private fun render(
        state: UiScreenState?,
        mode: UxMode = UxMode.PARKED,
        origin: VehicleDataOrigin = VehicleDataOrigin.PLATFORM,
        language: ChromeLanguage = ChromeLanguage.EN,
        phase: UiTurnPhase = UiTurnPhase.IDLE,
        benchMode: Boolean = false,
        micProblem: LabelSpec? = null,
        micAction: LabelSpec? = null,
        failure: com.aurocopilot.ui.UiTurnFailure? = null,
        handsFree: com.aurocopilot.ui.HandsFreePhase? = null,
        micLine: LabelSpec? = null,
        memoryExpanded: Boolean = false,
        wakeWord: ShellWakeWord? = null,
        onWakeWord: (Boolean) -> Unit = {},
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
                            turnFailure = failure,
                            chromeLanguage = language,
                            onToggleChromeLanguage = {},
                            memoryExpanded = memoryExpanded,
                            onToggleMemoryExpanded = {},
                            analyticsExpanded = false,
                            onToggleAnalyticsExpanded = {},
                            analyticsUiState = null,
                            onSend = {},
                            onPushToTalk = {},
                            pushToTalkStatusLabel = micLine,
                            handsFreePhase = handsFree,
                            micStatusLabel = laterMicProblem ?: micProblem,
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
                            wakeWord = wakeWord,
                            onToggleWakeWord = onWakeWord,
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
    @Config(qualifiers = AAOS_1408_WINDOW)
    fun `driving - text input is locked and the badge says why`() {
        render(UiScreenState(conversation = conversation.take(2), lastOutcome = verified), mode = UxMode.DRIVING)
        compose.onNodeWithText("Driving. Typing is locked, use the mic.").assertExists()
        compose.onNode(androidx.compose.ui.test.hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithTag(MORE_CONTROLS_TEST_TAG).assertDoesNotExist()
        capture("copilot_driving")
    }

    @Test
    @Config(qualifiers = AAOS_1024_WINDOW)
    fun `driving in Urdu on the smaller window`() {
        render(
            UiScreenState(conversation = listOf(urduTurn), lastOutcome = verified),
            mode = UxMode.DRIVING, language = ChromeLanguage.UR, handsFree = com.aurocopilot.ui.HandsFreePhase.LISTENING,
        )
        capture("copilot_driving_urdu_1024")
    }

    // ------------------------------------------------------------------ ADR-166: the horizon

    /** A row that appears under the conversation takes its height from the list; the answer must not end up behind it. */
    @Test @Config(qualifiers = AAOS_1408_PANE)
    fun `the newest answer stays whole when a row appears under it`() {
        render(UiScreenState(conversation = conversation, lastOutcome = verified))
        laterMicProblem = LabelSpec(R.string.shell_mic_permission_blocked)
        compose.waitForIdle()
        val answer = compose.onNodeWithText("An amber light means", substring = true).fetchSemanticsNode()
        val list = compose.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val bottom = answer.positionInRoot.y + answer.size.height
        kotlin.test.assertTrue(bottom <= list.bottom + 1f, "the answer ends at $bottom, the list at ${list.bottom}")
    }

    private val urduTurn = UiConversationTurn("اے سی 22 کر دو", reply("ہو گیا — درجہ حرارت 22 °C ہے", Language.UR_SCRIPT))

    private fun result() = compose.onNodeWithTag(HORIZON_RESULT_TEST_TAG)

    @Test @Config(qualifiers = AAOS_1408_PANE)
    fun `listening again keeps the last result beside it`() {
        render(UiScreenState(conversation = conversation.take(2), lastOutcome = verified), handsFree = com.aurocopilot.ui.HandsFreePhase.LISTENING)
        compose.onNodeWithText("Listening… speak now").assertExists()
        result().assertTextEquals("Confirmed by the car: 22\u00A0°C")
        assertListHeight("listening, last result on the same line", 200f)
        capture("horizon_listening_with_result")
    }

    @Test @Config(qualifiers = AAOS_1024_PANE)
    fun `on the smaller window a long result takes its own line and loses no word`() {
        val close = UiCommandOutcome.VerifiedOutcome(VerificationState.CLOSE_MATCH, false, "22 °C", "21.5 °C", "HVAC_TEMPERATURE_CONTROL")
        render(UiScreenState(conversation = conversation.take(2), lastOutcome = close), handsFree = com.aurocopilot.ui.HandsFreePhase.LISTENING)
        result().assertTextEquals("Close, not exact — the car reports 21.5\u00A0°C, you asked for 22\u00A0°C")
        val said = compose.onNodeWithText("Listening… speak now").fetchSemanticsNode().boundsInRoot
        kotlin.test.assertTrue(result().fetchSemanticsNode().boundsInRoot.top >= said.bottom - 1f, "the result shares a line it does not fit")
        assertListHeight("listening, result on its own line", 127f)
        capture("horizon_close_match_1024")
    }

    @Test @Config(qualifiers = AAOS_1408_PANE)
    fun `a denied command says the whole reason in the strip`() {
        render(UiScreenState(conversation = listOf(oneTurn), lastOutcome = UiCommandOutcome.DeniedOutcome(com.aurocopilot.domain.DenyReason.CAPABILITY_ABSENT_ON_IMAGE)))
        result().assertTextEquals("Denied: this vehicle does not expose that capability")
        capture("horizon_denied")
    }

    @Test @Config(qualifiers = AAOS_1408_PANE)
    fun `a failure has one row with its reason and Dismiss, and the microphone waits behind it`() {
        render(
            UiScreenState(conversation = listOf(oneTurn), lastOutcome = null),
            failure = com.aurocopilot.ui.UiTurnFailure("IllegalStateException"),
            micProblem = LabelSpec(R.string.shell_mic_permission_blocked), micAction = LabelSpec(R.string.shell_mic_action_settings),
        )
        compose.onNodeWithText("The request failed unexpectedly (IllegalStateException). Try again.").assertExists()
        compose.onNodeWithText("Dismiss").assertExists()
        compose.onNodeWithText("Mic: microphone blocked in system settings").assertDoesNotExist()
        assertListHeight("failure", 127f)
        capture("horizon_failure")
    }

    @Test @Config(qualifiers = AAOS_1408_PANE)
    fun `a question comes before a failure and before the microphone`() {
        render(
            UiScreenState(
                conversation = listOf(oneTurn), lastOutcome = UiCommandOutcome.ConfirmationOutcome,
                confirmation = UiConfirmationPrompt("set_hvac_temperature", "temperature=20.0", "HVAC_TEMPERATURE_CONTROL", "20 °C"),
            ),
            failure = com.aurocopilot.ui.UiTurnFailure("IllegalStateException"), micProblem = LabelSpec(R.string.shell_mic_permission_blocked),
        )
        compose.onNodeWithTag(CONFIRMATION_CARD_TEST_TAG).assertExists()
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        result().assertTextEquals("Needs your answer")
    }

    @Test @Config(qualifiers = AAOS_1024_PANE)
    fun `opening the memory settings leaves the conversation readable`() {
        render(
            UiScreenState(
                conversation = listOf(oneTurn), lastOutcome = null, storedTurns = 12,
                memoryPersistence = listOf(com.aurocopilot.memory.MemoryStoreId.CONVERSATION, com.aurocopilot.memory.MemoryStoreId.PREFERENCE, com.aurocopilot.memory.MemoryStoreId.VEHICLE_MEMORY)
                    .map { com.aurocopilot.ui.UiMemoryScope(it, it.name, allowed = it == com.aurocopilot.memory.MemoryStoreId.CONVERSATION) },
            ),
            memoryExpanded = true,
        )
        assertListHeight("memory settings open", 48f)
        capture("copilot_memory_open_1024")
    }

    @Test @Config(qualifiers = AAOS_1408_WINDOW)
    fun `the wake word can be switched off while driving, from anywhere on its row`() {
        var asked: Boolean? = null
        render(
            UiScreenState(conversation = conversation.take(1), lastOutcome = null), mode = UxMode.DRIVING,
            wakeWord = ShellWakeWord(enabled = true, status = LabelSpec(R.string.shell_wake_word_listening)), onWakeWord = { asked = it },
        )
        compose.onNodeWithTag(WAKE_WORD_CARD_TEST_TAG).performClick()
        kotlin.test.assertEquals(false, asked)
        capture("copilot_wake_word_driving")
    }

    private fun suggestionsAreWhole() {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null))
        val list = compose.onNodeWithTag(CONVERSATION_LIST_TEST_TAG).fetchSemanticsNode().boundsInRoot
        val shown = SUGGESTIONS.indices.flatMap { compose.onAllNodesWithTag(suggestionTestTag(it)).fetchSemanticsNodes() }.filter { it.boundsInRoot.height > 0f }
        kotlin.test.assertTrue(shown.size >= 4, "only ${shown.size} suggestions are shown")
        shown.forEach {
            kotlin.test.assertTrue(it.boundsInRoot.height >= 76f * compose.density.density - 1f, "a suggestion is cut: ${it.boundsInRoot}")
            kotlin.test.assertTrue(it.boundsInRoot.bottom < list.bottom, "a suggestion touches the list's edge: ${it.boundsInRoot} in $list")
        }
    }

    @Test @Config(qualifiers = AAOS_1408_PANE) fun `1408x792 - no suggestion is cut`() = suggestionsAreWhole()
    @Test @Config(qualifiers = AAOS_1024_PANE) fun `1024x768 - no suggestion is cut`() = suggestionsAreWhole()

    /** ADR-101's defect was a button squeezed into a column of letters and a field with no width. */
    private fun inputRowIsOneLine(fieldMin: Float) {
        render(UiScreenState(conversation = emptyList(), lastOutcome = null))
        val d = compose.density.density
        val controls = listOf("Start a voice conversation", "Send the request", "More controls: language, memory and analytics").map { compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot }
        controls.forEach { kotlin.test.assertTrue(it.height in 75f * d..90f * d && it.width >= 75f * d, "$it") }
        kotlin.test.assertTrue(controls.maxOf { it.top } - controls.minOf { it.top } < 8f * d)
        val field = compose.onNode(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        kotlin.test.assertTrue(field.width >= fieldMin * d, "the field is ${field.width / d} dp wide")
    }

    @Test @Config(qualifiers = AAOS_1408_PANE) fun `1408x792 - the input row is one line`() = inputRowIsOneLine(300f)
    @Test @Config(qualifiers = AAOS_1024_PANE) fun `1024x768 - the input row is one line`() = inputRowIsOneLine(200f)
    @Test @Config(qualifiers = "w460dp-h500dp-land-mdpi") fun `a very narrow window - the input row is still one line`() = inputRowIsOneLine(INPUT_FIELD_MIN_WIDTH.value - 1f)

    @Test
    @Config(qualifiers = AAOS_1408_PANE)
    fun `urdu chrome with an urdu reply`() {
        render(
            UiScreenState(
                conversation = listOf(
                    UiConversationTurn("آواز 40 کر دیں", reply("ہو گیا — آواز 40 ہے", Language.UR_SCRIPT)),
                    urduTurn,
                ),
                lastOutcome = verified,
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
        compose.onNodeWithText("Driving. Typing is locked, use the mic.").assertExists()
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
        /** The app window after Android's own bars, minus the 96 dp rail. */
        const val AAOS_1408_PANE = "w888dp-h433dp-land-mdpi"
        const val AAOS_1024_PANE = "w620dp-h417dp-land-mdpi"

        /** The same windows while driving: there is no rail. */
        const val AAOS_1408_WINDOW = "w984dp-h433dp-land-mdpi"
        const val AAOS_1024_WINDOW = "w716dp-h417dp-land-mdpi"
    }
}
