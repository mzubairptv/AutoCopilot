package com.aurocopilot.aaos

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import com.aurocopilot.app.ModelStatus
import com.aurocopilot.aaos.ui.theme.AuroCopilotTheme
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.ChromeLanguageProvider
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.ActivityEntry
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityLoadResult
import com.aurocopilot.domain.analytics.ActivityLogStore
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.DashboardPreferences
import com.aurocopilot.domain.analytics.DashboardPreferencesLoadResult
import com.aurocopilot.domain.analytics.DashboardPreferencesStore
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.DriverProfile
import com.aurocopilot.domain.analytics.DriverRoster
import com.aurocopilot.domain.analytics.DriverRosterBook
import com.aurocopilot.domain.analytics.DriverRosterStore
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLoadResult
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.MaintenanceStore
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionBook
import com.aurocopilot.domain.analytics.RetentionLoadResult
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.RetentionPolicyStore
import com.aurocopilot.domain.analytics.RetentionSweeper
import com.aurocopilot.domain.analytics.RetentionTarget
import com.aurocopilot.domain.analytics.RosterLoadResult
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.TripHistoryProblem
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiConversationTurn
import com.aurocopilot.ui.UiReply
import com.aurocopilot.ui.UiScreenState
import com.aurocopilot.ui.UiTurnPhase
import com.aurocopilot.ui.analytics.AnalyticsUiState
import com.aurocopilot.ui.analytics.MaintenanceController
import com.aurocopilot.ui.analytics.MetricPoint
import com.aurocopilot.ui.analytics.MetricSeries
import com.aurocopilot.ui.analytics.PinnedSignalsController
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI audit (docs/evaluation/ui-audit-2026-12): the WHOLE shell — rail, page header and page — for every
 * [ShellDestination], in English and Urdu, at the three windows CI's emulators show, parked and driving, populated,
 * empty and with stated failures. Evidence for a human review, NOT a gate: nothing here asserts a design rule, and the
 * measurements below are written to `build/outputs/ui-audit/` for the report rather than asserted.
 *
 * Windows (dp): what the app is left with after Android's own bars, which take 172 px on the AAOS images. The earlier
 * sizes here (984x554, 790x540, 1024x528) were taller than any real window, so the renders showed room nobody has.
 * - AAOS 1408x792: 984 x 433 dp.
 * - AAOS 1024x768: 716 x 417 dp.
 * - Android 13 head unit, 7in WSVGA at mdpi: 1024 x 516 dp.
 *
 * What this is NOT: an AAOS display (no system bars, Robolectric's fonts and an approximated window), real data (the
 * fixtures are fakes), or the System page's memory/language controls (an Activity member; the CI screen tour has them).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ShellAuditHostTest {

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

    // ------------------------------------------------------------------ fixtures

    private val now: Instant = Instant.now()
    private val today: LocalDate = LocalDate.now()
    private var ids = 0
    private fun id(): UUID = UUID.nameUUIDFromBytes("audit-${ids++}".toByteArray())

    private fun metric(id: String, category: MetricCategory, type: MetricDataType, unit: String?) = MetricDescriptor(
        id = id, label = id, category = category, dataType = type, unit = unit, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )

    private val speed = metric(MetricIds.VEHICLE_SPEED, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "m/s")
    private val rpm = metric(MetricIds.ENGINE_RPM, MetricCategory.POWERTRAIN, MetricDataType.INT, "rpm")
    private val coolant = metric(MetricIds.COOLANT_TEMP, MetricCategory.POWERTRAIN, MetricDataType.FLOAT, "°C")
    private val load = metric(MetricIds.ENGINE_LOAD, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val fuel = metric(MetricIds.FUEL_LEVEL, MetricCategory.ENERGY, MetricDataType.FLOAT, "%")
    private val fuelLow = metric(MetricIds.FUEL_LEVEL_LOW, MetricCategory.ENERGY, MetricDataType.BOOLEAN, null)
    private val outside = metric(MetricIds.AMBIENT_TEMP, MetricCategory.ENVIRONMENT, MetricDataType.FLOAT, "°C")
    private val ignition = metric(MetricIds.IGNITION_STATE, MetricCategory.POWERTRAIN, MetricDataType.INT, "code")
    private val cabin = metric(MetricIds.HVAC_TEMPERATURE, MetricCategory.HVAC, MetricDataType.FLOAT, "°C")
    private val oil = metric(MetricIds.ENGINE_OIL_LEVEL, MetricCategory.POWERTRAIN, MetricDataType.INT, "code")
    private val range = metric(MetricIds.RANGE_REMAINING, MetricCategory.ENERGY, MetricDataType.FLOAT, "m")
    private val odometer = metric(MetricIds.ODOMETER, MetricCategory.CHASSIS, MetricDataType.FLOAT, "km")

    /** One reading per second for the last [seconds], shaped by [f] (t = 0 is the oldest). */
    private fun ramp(d: MetricDescriptor, seconds: Int = 75, f: (Int) -> Double) =
        MetricSeries(d.id, d.unit, (0 until seconds).map { t -> MetricPoint(now.minusSeconds((seconds - 1 - t).toLong()).toEpochMilli(), f(t)) })

    private val driveSeries = mapOf(
        speed.id to ramp(speed) { t -> 8.0 + t * 0.12 + 1.2 * sin(t / 5.0) },
        rpm.id to ramp(rpm) { t -> 1_700.0 + t * 9 + 260 * sin(t / 4.0) },
        coolant.id to ramp(coolant) { t -> 82.0 + t * 0.09 },
        load.id to ramp(load) { t -> 34.0 + 6 * sin(t / 7.0) },
        fuel.id to ramp(fuel) { 41.0 },
    )

    private fun n(v: Double) = MetricValue.Success(Value.NumberValue(v), now.minusSeconds(2))
    private fun b(v: Boolean) = MetricValue.Success(Value.BooleanValue(v), now.minusSeconds(2))

    private val score = DrivingScore(
        overall = 82.0,
        components = listOf(
            DrivingScoreComponent(ScoreComponentIds.SMOOTH_ACCELERATION, "Smooth acceleration", 0.3, 76.0, true, null, "f", "1 hard acceleration"),
            DrivingScoreComponent(ScoreComponentIds.BRAKING_BEHAVIOR, "Braking behavior", 0.3, 88.0, true, null, "f", "1 hard braking"),
        ),
        coverage = 0.6,
        unavailableReason = null,
    )

    private fun trip(daysAgo: Long, km: Double, minutes: Long) = TripSummary(
        tripId = UUID.nameUUIDFromBytes("audit-trip-$daysAgo-$km".toByteArray()), vehicleScope = "default_vehicle",
        startTime = now.minusSeconds(daysAgo * 86_400 + minutes * 60), endTime = now.minusSeconds(daysAgo * 86_400),
        distanceKm = km, durationSeconds = minutes * 60, avgSpeedKph = 38.0, maxSpeedKph = 71.0, idleSeconds = 140,
        hardAccelerationEvents = 1, hardBrakingEvents = 2, speedConsistency = 0.8, fuelConsumptionLPer100Km = 7.4,
        drivingScore = score,
    )

    private val trips = listOf(trip(0, 12.4, 24), trip(1, 6.1, 15), trip(2, 31.8, 47), trip(4, 3.2, 9), trip(6, 18.5, 33))

    private fun fullAnalytics(mode: UxMode) = AuditAnalyticsState(
        metrics = listOf(speed, rpm, coolant, load, fuel, fuelLow, cabin, oil, range, odometer, outside, ignition),
        readings = driveSeries.mapValues { (_, s) -> MetricValue.Success(Value.NumberValue(s.points.last().value), Instant.ofEpochMilli(s.points.last().timestampEpochMs)) } +
            mapOf(fuelLow.id to b(false), cabin.id to n(21.5), oil.id to n(2.0), range.id to n(412_000.0), odometer.id to n(62_400.0), outside.id to n(31.0), ignition.id to n(4.0)),
        origin = VehicleDataOrigin.PLATFORM,
        diagnostics = DiagnosticsReading.Codes(listOf(TroubleCode("P0133")), VehicleDataOrigin.OBD_ADAPTER, now, pendingCodes = listOf(TroubleCode("P0301"))),
        mode = mode,
        trips = trips,
        score = score,
        series = driveSeries,
    )

    /** Stated failures: diagnostics not offered by the platform, a trip file that could not be read. */
    private fun failingAnalytics() = AuditAnalyticsState(
        metrics = listOf(speed),
        readings = mapOf(speed.id to n(0.0)),
        origin = VehicleDataOrigin.PLATFORM,
        diagnostics = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API),
        mode = UxMode.PARKED,
        trips = emptyList(),
        score = null,
        series = emptyMap(),
        historyProblem = TripHistoryProblem.UNREADABLE,
    )

    private class Roster(var roster: DriverRoster) : DriverRosterStore {
        override fun load() = RosterLoadResult(roster, null)
        override fun save(roster: DriverRoster) { this.roster = roster }
    }

    private class Activity(var entries: List<ActivityEntry>) : ActivityLogStore {
        override fun load() = ActivityLoadResult(entries, null)
        override fun save(entries: List<ActivityEntry>) { this.entries = entries }
    }

    private class Retention(var policy: RetentionPolicy = RetentionPolicy()) : RetentionPolicyStore {
        override fun load() = RetentionLoadResult(policy, null)
        override fun save(policy: RetentionPolicy) { this.policy = policy }
    }

    private class Maintenance(var saved: MaintenanceLog) : MaintenanceStore {
        override fun load() = MaintenanceLoadResult(saved, null)
        override fun save(log: MaintenanceLog) { saved = log }
    }

    private class Pins(var saved: DashboardPreferences) : DashboardPreferencesStore {
        override fun load() = DashboardPreferencesLoadResult(saved, null)
        override fun save(preferences: DashboardPreferences) { saved = preferences }
    }

    private fun books(): ProfileBooks {
        val sam = DriverProfile(id(), "Sam", ProfileLanguage.EN, now.minusSeconds(86_400 * 30))
        val ayesha = DriverProfile(id(), "Ayesha", ProfileLanguage.UR, now.minusSeconds(86_400 * 20))
        val roster = DriverRosterBook(Roster(DriverRoster(listOf(sam, ayesha), activeId = sam.id)), { now }, ::id)
        val activity = ActivityBook(
            Activity(
                listOf(
                    ActivityEntry(id(), now.minusSeconds(300), ayesha.id, ActivityKind.VOICE_REQUEST, ActivityOutcome.DENIED, "set_audio_volume"),
                    ActivityEntry(id(), now.minusSeconds(900), sam.id, ActivityKind.TEXT_REQUEST, ActivityOutcome.VERIFIED, "set_hvac_temperature"),
                    ActivityEntry(id(), now.minusSeconds(1_800), sam.id, ActivityKind.TEXT_REQUEST, ActivityOutcome.ANSWERED, "knowledge"),
                    ActivityEntry(id(), now.minusSeconds(3_600), null, ActivityKind.TRIP_RECORDED, null, null),
                ),
            ),
            { now }, ::id,
        )
        val retention = RetentionBook(Retention())
        val sweeper = RetentionSweeper(retention, RetentionTarget { 4 }, activity = null, conversation = RetentionTarget { 2 }, clock = { now })
        return ProfileBooks(roster = roster, activity = activity, retention = retention, sweeper = sweeper, eraseTrips = { 0 })
    }

    private val failingBooks = ProfileBooks(roster = null, activity = null, retention = null, sweeper = null, eraseTrips = null, activityCustodyUnavailable = true)

    private fun maintenance() = MaintenanceController(
        Maintenance(
            MaintenanceLog(
                items = listOf(
                    MaintenanceItem(UUID.nameUUIDFromBytes("oil".toByteArray()), "Oil change", 10_000.0, 12, 52_000.0, today.minusMonths(4)),
                    MaintenanceItem(UUID.nameUUIDFromBytes("cabin".toByteArray()), "Cabin air filter", null, 12, null, today.minusMonths(11).minusDays(20)),
                    MaintenanceItem(UUID.nameUUIDFromBytes("tyres".toByteArray()), "Tyre rotation", 8_000.0, null, null, today.minusMonths(2)),
                ),
            ),
        ),
    )

    private fun reply(text: String, language: Language = Language.EN, sources: List<String> = emptyList()) =
        UiReply(text = text, language = language, mode = ResponseMode.CONFIRM_RESULT, sources = sources)

    private val verified = UiCommandOutcome.VerifiedOutcome(
        state = VerificationState.MATCHED, claimed = true, target = "22 °C", observed = "22 °C", capability = "HVAC_TEMPERATURE_CONTROL",
    )

    private val conversationEn = UiScreenState(
        conversation = listOf(
            UiConversationTurn("turn on the AC", reply("Done — climate is on")),
            UiConversationTurn("set the temperature to 22", reply("Done — the temperature is 22 °C")),
            UiConversationTurn(
                "what does an amber warning light mean?",
                reply("An amber light means the car found something to check soon. It is not an emergency: keep driving carefully and have it looked at.", sources = listOf("Warning lights")),
            ),
        ),
        lastOutcome = verified,
    )

    private val conversationUr = UiScreenState(
        conversation = listOf(
            UiConversationTurn("اے سی چلا دیں", reply("ہو گیا — اے سی چل رہا ہے", Language.UR_SCRIPT)),
            UiConversationTurn("temperature 22 kar do", reply("ہو گیا — درجہ حرارت 22 °C ہے", Language.UR_SCRIPT)),
            UiConversationTurn(
                "پیلی وارننگ لائٹ کا کیا مطلب ہے؟",
                reply("پیلی لائٹ کا مطلب ہے کہ گاڑی نے جلد دیکھنے والی کوئی چیز پائی ہے۔ یہ ہنگامی نہیں: احتیاط سے چلائیں اور چیک کروائیں۔", Language.UR_SCRIPT, listOf("Warning lights")),
            ),
        ),
        lastOutcome = verified,
    )

    // ------------------------------------------------------------------ the shell, once per test

    private enum class Data { FULL, EMPTY, FAILING }

    private var page by mutableStateOf(ShellDestination.COPILOT)
    private var language by mutableStateOf(ChromeLanguage.EN)
    private var mode by mutableStateOf(UxMode.PARKED)
    private var data by mutableStateOf(Data.FULL)

    private fun renderShell() {
        val parked = fullAnalytics(UxMode.PARKED)
        val driving = fullAnalytics(UxMode.DRIVING)
        val failing = failingAnalytics()
        val profiles = books()
        val service = maintenance()
        val pins = PinnedSignalsController(Pins(DashboardPreferences(listOf(coolant.id))))
        compose.setContent {
            val analytics: AnalyticsUiState? = when (data) {
                Data.FULL -> if (mode == UxMode.PARKED) parked else driving
                Data.EMPTY -> null
                Data.FAILING -> failing
            }
            val status = when (data) {
                Data.EMPTY -> UiSystemStatus(VehicleLink.NOT_CONNECTED, null, ModelStatus.ON_DEVICE_MODEL_ABSENT, null)
                else -> UiSystemStatus(VehicleLink.CONNECTED, VehicleDataOrigin.PLATFORM, ModelStatus.ON_DEVICE_READY, 42)
            }
            ChromeLanguageProvider(language) {
                AuroCopilotTheme {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background)) {
                        CockpitScreen(
                            destination = page,
                            onNavigate = {},
                            systemStatus = status,
                            drivingMode = mode,
                            analyticsUiState = analytics,
                            needsAttention = false,
                            maintenance = if (data == Data.FULL) service else null,
                            pins = if (data == Data.FULL) pins else null,
                            profiles = when (data) {
                                Data.FULL -> profiles
                                Data.EMPTY -> null
                                Data.FAILING -> failingBooks
                            },
                            contextProbe = null,
                            copilot = {
                                AuroCopilotScreen(
                                    state = when {
                                        data == Data.EMPTY -> UiScreenState(conversation = emptyList(), lastOutcome = null)
                                        language == ChromeLanguage.UR -> conversationUr
                                        else -> conversationEn
                                    },
                                    drivingMode = mode,
                                    dataOrigin = status.dataOrigin ?: VehicleDataOrigin.PLATFORM,
                                    turnPhase = UiTurnPhase.IDLE,
                                    partialTokenCount = 0,
                                    turnFailure = null,
                                    chromeLanguage = language,
                                    onToggleChromeLanguage = {},
                                    memoryExpanded = false,
                                    onToggleMemoryExpanded = {},
                                    analyticsExpanded = false,
                                    onToggleAnalyticsExpanded = {},
                                    analyticsUiState = analytics,
                                    onSend = {},
                                    onPushToTalk = {},
                                    pushToTalkStatusLabel = null,
                                    micStatusLabel = null,
                                    micActionLabel = null,
                                    onMicPermissionAction = {},
                                    onTogglePersistence = { _, _ -> },
                                    onClearConversation = {},
                                    onConfirm = {},
                                    onDeny = {},
                                    onResetMemory = {},
                                    onRetryVehicleBind = {},
                                    onDismissTurnFailure = {},
                                )
                            },
                            systemControls = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun show(window: String, p: ShellDestination, lang: ChromeLanguage, m: UxMode = UxMode.PARKED, d: Data = Data.FULL) {
        page = p; language = lang; mode = m; data = d
        compose.waitForIdle()
        val name = listOf(window, lang.name.lowercase(), p.name.lowercase(), m.name.lowercase(), d.name.lowercase()).joinToString("_")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/audit/$name.png")
        measure(name)
    }

    private fun everyPage(window: String) {
        for (lang in ChromeLanguage.entries) {
            for (p in ShellDestination.entries) show(window, p, lang)
            show(window, ShellDestination.COPILOT, lang, UxMode.DRIVING)
        }
    }

    // ------------------------------------------------------------------ measurements (reported, never asserted)

    private fun allNodes(root: SemanticsNode): List<SemanticsNode> = listOf(root) + root.children.flatMap(::allNodes)

    private fun label(node: SemanticsNode): String = listOfNotNull(
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { "#$it" },
    ).joinToString(" | ").replace('\t', ' ').replace('\n', ' ').take(120)

    /**
     * One TSV row per observation: touch targets under the 76 dp floor, controls with no text or description, text
     * that overflows or is cut off, text under 16 sp, and text reaching past the window's side. The window is mdpi,
     * so a pixel here is a dp.
     */
    private fun measure(capture: String) {
        val rows = mutableListOf<String>()
        val rootNode = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val width = rootNode.boundsInRoot.width
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
            // The node's own laid-out size, not its visible bounds: a control scrolled half out of view is not small.
            val w = node.size.width
            val h = node.size.height
            if (w < 76 || h < 76) rows += "$capture\ttarget_under_76dp\t${w}x$h\t${label(node)}"
            val named = node.config.getOrNull(SemanticsProperties.Text) != null || node.config.getOrNull(SemanticsProperties.ContentDescription) != null
            if (!named) rows += "$capture\tcontrol_without_label\t${w}x$h\t${label(node)}"
        }
        allNodes(rootNode).forEach { node ->
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return@forEach
            val results = mutableListOf<TextLayoutResult>()
            if (action(results) != true || results.isEmpty()) return@forEach
            val layout = results.first()
            val size = layout.layoutInput.style.fontSize
            if (size.isSp && size.value < 16f) rows += "$capture\ttext_under_16sp\t${size.value}sp\t${label(node)}"
            // Cut to an ellipsis or to fewer lines than it needs, a line wider than the box it was given, or clipped
            // vertically by more than a pixel. (didOverflowWidth is not used: the semantics result is laid out against
            // the parent's maximum width, so it fires on every short label.)
            val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
            if (layout.multiParagraph.didExceedMaxLines || ellipsized) {
                rows += "$capture\ttext_truncated\t${layout.lineCount} lines\t${label(node)}"
            }
            val widest = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) - layout.getLineLeft(it) } ?: 0f
            if (widest > layout.size.width + 1f) rows += "$capture\ttext_cut_width\t${layout.size.width}/${widest.toInt()}\t${label(node)}"
            if (layout.multiParagraph.height > layout.size.height + 1f) {
                rows += "$capture\ttext_clipped_height\t${layout.size.height}/${layout.multiParagraph.height.toInt()}\t${label(node)}"
            }
            val b = node.boundsInRoot
            if (b.right > width + 0.5f || b.left < -0.5f) rows += "$capture\ttext_past_window_edge\t${b.left.toInt()}..${b.right.toInt()}\t${label(node)}"
        }
        val out = File("build/outputs/ui-audit/$capture.tsv")
        out.parentFile.mkdirs()
        out.writeText(rows.joinToString("\n", postfix = if (rows.isEmpty()) "" else "\n"))
    }

    // ------------------------------------------------------------------ the matrix

    /** AAOS 1408x792: every page in both languages, driving, then empty and failing states. */
    @Test
    @Config(qualifiers = "w984dp-h433dp-land-mdpi")
    fun `aaos 1408x792 - every page, both languages, populated, empty and failing`() {
        renderShell()
        everyPage("a1408")
        for (lang in ChromeLanguage.entries) {
            for (p in ShellDestination.entries) show("a1408", p, lang, d = Data.EMPTY)
            show("a1408", ShellDestination.COPILOT, lang, UxMode.UNKNOWN)
            for (p in listOf(ShellDestination.HOME, ShellDestination.DIAGNOSTICS, ShellDestination.TRIPS, ShellDestination.ACTIVITY, ShellDestination.DRIVERS)) {
                show("a1408", p, lang, d = Data.FAILING)
            }
        }
    }

    @Test
    @Config(qualifiers = "w716dp-h417dp-land-mdpi")
    fun `aaos 1024x768 - every page, both languages`() {
        renderShell()
        everyPage("a1024")
    }

    @Test
    @Config(qualifiers = "w1024dp-h516dp-land-mdpi")
    fun `android 13 head unit 1024x600 - every page, both languages`() {
        renderShell()
        everyPage("hu1024")
    }

    /** Below the fold: a tall window shows each page's whole content in one image. */
    @Test
    @Config(qualifiers = "w984dp-h2400dp-port-mdpi")
    fun `full length - every page, both languages`() {
        renderShell()
        for (lang in ChromeLanguage.entries) for (p in ShellDestination.entries) show("tall", p, lang)
    }

    // ------------------------------------------------------------------ the fixes that ARE gated

    /** Moves the shell to a page without a capture. */
    private fun go(p: ShellDestination, lang: ChromeLanguage, d: Data) {
        compose.runOnIdle { page = p; language = lang; mode = UxMode.PARKED; data = d }
        compose.waitForIdle()
    }

    private fun text(id: Int): String = org.robolectric.RuntimeEnvironment.getApplication().getString(id)

    /** F01: Compose's default text colour is black, and these sentences were drawn with it on a near-black page. */
    @Test
    @Config(qualifiers = "w984dp-h554dp-land-mdpi")
    fun `F01 - a page's fallback sentence is not drawn in black`() {
        renderShell()
        for ((p, id) in listOf(
            ShellDestination.HOME to R.string.shell_vehicle_unavailable,
            ShellDestination.TRIPS to R.string.shell_vehicle_unavailable,
        )) {
            go(p, ChromeLanguage.EN, Data.EMPTY)
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(text(id)).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layouts)
            org.junit.Assert.assertEquals(com.aurocopilot.ui.analytics.theme.AuroColors.OnSurface, layouts.single().layoutInput.style.color)
        }
    }

    /** F02: "Trips 0" for trips that exist and could not be read is a false statement. */
    @Test
    @Config(qualifiers = "w984dp-h2400dp-port-mdpi")
    fun `F02 - an unreadable trip history is stated, never shown as no trips`() {
        renderShell()
        for (p in listOf(ShellDestination.TRIPS, ShellDestination.HOME)) {
            go(p, ChromeLanguage.EN, Data.FAILING)
            compose.onNodeWithTag("trip-history-problem").assertExists()
            compose.onAllNodesWithText("No trip recorded", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("No scored trip", substring = true).assertCountEquals(0)
        }
        go(ShellDestination.TRIPS, ChromeLanguage.EN, Data.FULL)
        compose.onNodeWithTag("trip-history-problem").assertDoesNotExist()
    }

    /** F03: the Urdu page wrote its dates in the device's language. */
    @Test
    @Config(qualifiers = "w984dp-h2400dp-port-mdpi")
    fun `F03 - Urdu pages write dates in Urdu`() {
        renderShell()
        go(ShellDestination.HOME, ChromeLanguage.UR, Data.FULL)
        // The month's name, in whichever month the test runs; CLDR's Urdu keeps the Latin "AM" and "PM".
        fun month(locale: java.util.Locale) = java.time.format.DateTimeFormatter.ofPattern("MMM", locale).format(now.atZone(java.time.ZoneId.systemDefault()))
        org.junit.Assert.assertTrue(compose.onAllNodesWithText(month(java.util.Locale.forLanguageTag("ur")), substring = true).fetchSemanticsNodes().isNotEmpty())
        compose.onAllNodesWithText(month(java.util.Locale.ENGLISH) + " ", substring = true).assertCountEquals(0)
    }
}

/** The audit's analytics state: fixed readings, series, trips and diagnostics; [historyProblem] states a failed trip file. */
private class AuditAnalyticsState(
    metrics: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    diagnostics: DiagnosticsReading?,
    mode: UxMode,
    trips: List<TripSummary>,
    score: DrivingScore?,
    series: Map<String, MetricSeries>,
    historyProblem: TripHistoryProblem? = null,
) : AnalyticsUiState {
    override val isAnalyticsActive: Boolean = true
    override val availableMetrics: List<MetricDescriptor> = metrics
    override val latestReadings: StateFlow<Map<String, MetricValue>> = MutableStateFlow(readings)
    override val series: StateFlow<Map<String, MetricSeries>> = MutableStateFlow(series)
    override val aggregates: StateFlow<Map<String, MetricAggregates>> = MutableStateFlow(emptyMap())
    override val currentTrip: StateFlow<TripSummary?> = MutableStateFlow(null)
    override val recentTrips: StateFlow<List<TripSummary>> = MutableStateFlow(trips)
    override val latestScore: StateFlow<DrivingScore?> = MutableStateFlow(score)
    override val tripHistoryProblem: StateFlow<String?> = MutableStateFlow(historyProblem?.name)
    override val tripHistoryProblemKind: StateFlow<TripHistoryProblem?> = MutableStateFlow(historyProblem)
    private val _mode = MutableStateFlow(mode)
    override val drivingMode: StateFlow<UxMode> = _mode
    override val dataOrigin: VehicleDataOrigin? = origin
    override val diagnostics: StateFlow<DiagnosticsReading?> = MutableStateFlow(diagnostics)
    override val evBatteryLevel: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evChargePortConnected: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evBatteryCapacity: StateFlow<MetricValue?> = MutableStateFlow(null)
    override val evInstantaneousChargeRate: StateFlow<MetricValue?> = MutableStateFlow(null)
    override fun updateDrivingMode(mode: UxMode) { _mode.value = mode }
    override fun refreshTrips() = Unit
    override fun refreshDiagnostics() = Unit
}
