package com.aurocopilot.ui.analytics

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.ActivityEntry
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityLoadResult
import com.aurocopilot.domain.analytics.ActivityLogStore
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.DriverProfile
import com.aurocopilot.domain.analytics.DriverRoster
import com.aurocopilot.domain.analytics.DriverRosterBook
import com.aurocopilot.domain.analytics.DriverRosterStore
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionBook
import com.aurocopilot.domain.analytics.RetentionLoadResult
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.RetentionPolicyStore
import com.aurocopilot.domain.analytics.RetentionSweeper
import com.aurocopilot.domain.analytics.RetentionTarget
import com.aurocopilot.domain.analytics.RosterLoadResult
import com.aurocopilot.domain.analytics.StoreProblem
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR-089 host validation — NO emulator: the Drivers, Activity and Data-and-privacy surfaces
 * composed under Robolectric, asserted on the semantics tree, captured by Roborazzi. Not an AAOS
 * display (approximate theme, no rail); layout floors stay device proofs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h792dp-land-mdpi")
class ProfileSurfacesHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)

    private val t0: Instant = Instant.parse("2026-10-17T08:00:00Z")
    private var ids = 0
    private fun id(): UUID = UUID.nameUUIDFromBytes("host-${ids++}".toByteArray())

    private class Roster(var roster: DriverRoster = DriverRoster()) : DriverRosterStore {
        override fun load() = RosterLoadResult(roster, null)
        override fun save(roster: DriverRoster) {
            this.roster = roster
        }
    }

    private class Activity(var entries: List<ActivityEntry> = emptyList()) : ActivityLogStore {
        override fun load() = ActivityLoadResult(entries, null)
        override fun save(entries: List<ActivityEntry>) {
            this.entries = entries
        }
    }

    private class Retention(val result: RetentionLoadResult = RetentionLoadResult(RetentionPolicy(), null)) : RetentionPolicyStore {
        var saved: RetentionPolicy? = null
        override fun load() = result
        override fun save(policy: RetentionPolicy) {
            saved = policy
        }
    }

    private fun render(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            // ADR-090: the shell's own scheme, so a render shows the colours a driver will see.
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp)) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun sam() = DriverProfile(id(), "Sam", ProfileLanguage.EN, t0)
    private fun ayesha() = DriverProfile(id(), "Ayesha", ProfileLanguage.UR, t0)

    // ------------------------------------------------------------------ drivers

    @Test
    fun `parked - the roster shows who is driving, and a new driver can be added`() {
        val s = sam(); val a = ayesha()
        val store = Roster(DriverRoster(listOf(s, a), activeId = s.id))
        val book = DriverRosterBook(store, { t0 }, ::id)
        render { DriversSurface(book, activity = null, drivingMode = UxMode.PARKED) }

        compose.onNodeWithText("Sam").assertExists()
        compose.onNodeWithText("Ayesha").assertExists()
        assertEquals(1, compose.onAllNodesWithTag("driver-active", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/drivers_parked.png")

        compose.onNodeWithTag("driver-field-name").performScrollTo().performTextInput("Bilal")
        compose.onNodeWithTag("driver-add").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("Sam", "Ayesha", "Bilal"), store.roster.profiles.map { it.name }, "saved, then shown")
        compose.onNodeWithText("Bilal").assertExists()
    }

    @Test
    fun `a duplicate name is refused with the stated reason and nothing is saved`() {
        val store = Roster(DriverRoster(listOf(sam())))
        val book = DriverRosterBook(store, { t0 }, ::id)
        render { DriversSurface(book, activity = null, drivingMode = UxMode.PARKED) }
        compose.onNodeWithTag("driver-field-name").performScrollTo().performTextInput("sam")
        compose.onNodeWithTag("driver-add").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_drivers_refused_taken)).assertExists()
        assertEquals(1, store.roster.profiles.size)
    }

    @Test
    fun `switching driver is recorded, deleting one erases their activity`() {
        val s = sam(); val a = ayesha()
        val book = DriverRosterBook(Roster(DriverRoster(listOf(s, a), activeId = s.id)), { t0 }, ::id)
        val activityStore = Activity(listOf(ActivityEntry(id(), t0, a.id, ActivityKind.TEXT_REQUEST, ActivityOutcome.ANSWERED, "knowledge")))
        val activity = ActivityBook(activityStore, { t0 }, ::id)
        render { DriversSurface(book, activity, drivingMode = UxMode.PARKED) }

        compose.onNodeWithTag("driver-select").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(a.id, book.active?.id)
        assertEquals(ActivityKind.DRIVER_SWITCHED, activity.entries.value.first().kind)

        // ADR-168: deleting is behind "more" and asks first.
        compose.onNodeWithTag("driver-more-${a.id}").performScrollTo().performClick()
        compose.onNodeWithTag("driver-delete").performClick()
        compose.onNodeWithTag("driver-delete-keep").performClick()
        compose.waitForIdle()
        assertEquals(2, book.roster.value.profiles.size)
        compose.onNodeWithTag("driver-more-${a.id}").performClick()
        compose.onNodeWithTag("driver-delete").performClick()
        compose.onNodeWithTag("driver-delete-confirm").performClick()
        compose.waitForIdle()
        assertTrue(activity.entries.value.none { it.profileId == a.id }, "Ayesha's activity went with her profile")
    }

    @Test
    fun `while driving there is no form and no switch or delete`() {
        val book = DriverRosterBook(Roster(DriverRoster(listOf(sam(), ayesha()))), { t0 }, ::id)
        render { DriversSurface(book, activity = null, drivingMode = UxMode.DRIVING) }
        compose.onNodeWithTag(DRIVERS_FORM_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithTag("driver-select").assertDoesNotExist()
        compose.onNodeWithTag("driver-delete").assertDoesNotExist()
        compose.onNodeWithText("⋯").assertDoesNotExist()
        compose.onNodeWithText(str(R.string.analytics_drivers_form_locked)).assertExists()
    }

    @Test
    fun `an absent driving mode locks like driving`() {
        val book = DriverRosterBook(Roster(), { t0 }, ::id)
        render { DriversSurface(book, activity = null, drivingMode = null) }
        compose.onNodeWithTag(DRIVERS_FORM_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.analytics_drivers_empty)).assertExists()
    }

    // ------------------------------------------------------------------ activity

    @Test
    fun `activity reads as kind, subject and outcome per driver, and filters by driver`() {
        val s = sam(); val a = ayesha()
        val roster = DriverRosterBook(Roster(DriverRoster(listOf(s, a), s.id)), { t0 }, ::id)
        val activity = ActivityBook(
            Activity(
                listOf(
                    ActivityEntry(id(), t0.plusSeconds(30), a.id, ActivityKind.VOICE_REQUEST, ActivityOutcome.DENIED, "set_audio_volume"),
                    ActivityEntry(id(), t0.plusSeconds(20), s.id, ActivityKind.TEXT_REQUEST, ActivityOutcome.VERIFIED, "set_hvac_temperature"),
                    ActivityEntry(id(), t0.plusSeconds(10), null, ActivityKind.TRIP_RECORDED, null, null),
                ),
            ),
            { t0 },
            ::id,
        )
        render { ActivitySurface(activity, roster, UxMode.PARKED, zone = ZoneOffset.UTC) }

        val verified = listOf(
            str(R.string.analytics_activity_kind_text),
            str(R.string.analytics_activity_subject_temperature),
            str(R.string.analytics_activity_outcome_verified),
        ).joinToString(" · ")
        compose.onNodeWithText(verified).assertExists()
        compose.onNode(hasText("Oct 17, 2026", substring = true) and hasText(str(R.string.analytics_activity_unattributed), substring = true)).assertExists()
        compose.onNodeWithText(str(R.string.analytics_activity_count, 3)).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/activity_log.png")

        compose.onNodeWithTag("activity-filter-${a.id}").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.analytics_activity_count, 1)).assertExists()
    }

    @Test
    fun `a subject id this build has no label for is never shown raw`() {
        val activity = ActivityBook(
            Activity(listOf(ActivityEntry(id(), t0, null, ActivityKind.TEXT_REQUEST, ActivityOutcome.ANSWERED, "future_tool_id"))),
            { t0 },
            ::id,
        )
        render { ActivitySurface(activity, roster = null, drivingMode = UxMode.PARKED, zone = ZoneOffset.UTC) }
        assertEquals(0, compose.onAllNodesWithText("future_tool_id", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `no activity is a stated empty line`() {
        render { ActivitySurface(ActivityBook(Activity(), { t0 }, ::id), roster = null, drivingMode = UxMode.PARKED) }
        compose.onNodeWithText(str(R.string.analytics_activity_empty)).assertExists()
    }

    // ------------------------------------------------------------------ data and privacy

    @Test
    fun `erasing the activity list asks first`() {
        val store = Activity(listOf(ActivityEntry(id(), t0, null, ActivityKind.TEXT_REQUEST, ActivityOutcome.ANSWERED, "knowledge")))
        val activity = ActivityBook(store, { t0 }, ::id)
        render { DataPrivacyCard(RetentionBook(Retention()), sweeper = null, onEraseTrips = null, activity = activity, drivingMode = UxMode.PARKED) }
        compose.onNodeWithTag("erase-activity").performClick()
        compose.waitForIdle()
        assertEquals(1, activity.entries.value.size)
        compose.onNodeWithTag("erase-activity-confirm").performClick()
        compose.waitForIdle()
        assertEquals(0, activity.entries.value.size)
    }

    /** The store writes one thing at a time; a confirmed erase waiting for its turn must survive the page going away. */
    @Test
    fun `a confirmed erase still happens when the page is left before it starts`() {
        val queued = mutableListOf<Runnable>()
        val slow = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queued += block }
        }
        var shown by androidx.compose.runtime.mutableStateOf(true)
        var erased = 0
        render {
            androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides slow) {
                if (shown) DataPrivacyCard(RetentionBook(Retention()), sweeper = null, onEraseTrips = { erased++; 1 }, activity = null, drivingMode = UxMode.PARKED)
            }
        }
        compose.onNodeWithTag("erase-trips").performClick()
        compose.onNodeWithTag("erase-trips-confirm").performClick()
        compose.waitForIdle()
        shown = false
        compose.waitForIdle()
        compose.onNodeWithTag("erase-trips").assertDoesNotExist()
        queued.toList().forEach { it.run() }
        assertEquals(1, erased)
    }

    @Test
    fun `choosing a period saves it and sweeps, and the report states counts`() {
        val store = Retention()
        val book = RetentionBook(store)
        val sweeper = RetentionSweeper(book, RetentionTarget { 4 }, activity = null, conversation = RetentionTarget { 2 }, clock = { t0 })
        var erased = 0
        render { DataPrivacyCard(book, sweeper, onEraseTrips = { erased++; 7 }, activity = null, drivingMode = UxMode.PARKED) }

        compose.onNodeWithText(str(R.string.analytics_data_last_sweep_none)).assertExists()
        // ADR-168: a shorter period deletes at once, so it asks; a longer one does not.
        compose.onNodeWithTag("retention-trips-7").performClick()
        compose.onNodeWithTag("retention-trips-7-keep").performClick()
        compose.waitForIdle()
        assertEquals(null, store.saved)
        compose.onNodeWithTag("retention-trips-365").performClick()
        compose.waitForIdle()
        assertEquals(RetentionPeriod.DAYS_365, store.saved?.trips)
        compose.onNodeWithTag("retention-trips-7").performClick()
        compose.onNodeWithTag("retention-trips-7-confirm").performClick()
        compose.waitForIdle()
        assertEquals(RetentionPeriod.DAYS_7, store.saved?.trips)
        compose.onNodeWithText(str(R.string.analytics_data_last_sweep, 4, 0, 2)).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/data_privacy.png")

        compose.onNodeWithTag("erase-trips").performClick()
        compose.waitForIdle()
        assertEquals(0, erased, "the first press only asks")
        compose.onNodeWithTag("erase-trips-confirm").performClick()
        compose.waitForIdle()
        assertEquals(1, erased)
        compose.onNodeWithText(str(R.string.analytics_data_erased, 7)).assertExists()
    }

    @Test
    fun `an unreadable policy states that nothing is being removed`() {
        val book = RetentionBook(Retention(RetentionLoadResult(RetentionPolicy(), "broken", StoreProblem.UNREADABLE)))
        render { DataPrivacyCard(book, sweeper = null, onEraseTrips = null, activity = null, drivingMode = UxMode.PARKED) }
        compose.onNodeWithTag("retention-paused").assertExists()
    }

    @Test
    fun `while driving the retention choices are shown but cannot be changed, and nothing can be erased`() {
        val book = RetentionBook(Retention())
        render { DataPrivacyCard(book, sweeper = null, onEraseTrips = { 1 }, activity = null, drivingMode = UxMode.DRIVING) }
        compose.onNodeWithTag("retention-trips-7").assertIsNotEnabled()
        compose.onNodeWithTag("erase-trips").assertDoesNotExist()
    }

    // ---- ACR-D1 (ADR-118): the driving-data section ----

    private class FakeArchive(var chunks: Int = 0) : com.aurocopilot.domain.analytics.SampleArchive {
        var erasedCalls = 0
        override fun append(samples: List<com.aurocopilot.domain.analytics.ArchivedSample>) = Unit
        override fun flush() = Unit
        override fun discardPending() = Unit
        override fun read(from: Instant, to: Instant, metricIds: Set<String>?) = com.aurocopilot.domain.analytics.ArchiveReadResult(emptyList())
        override fun erase(): Int { erasedCalls++; return chunks.also { chunks = 0 } }
        override fun exportCsv(from: Instant, to: Instant, out: java.io.Writer) = com.aurocopilot.domain.analytics.ArchiveExportResult(0)
        override fun status() = com.aurocopilot.domain.analytics.ArchiveStatus(sizeBytes = chunks * 1_600L, chunks = chunks, oldest = null, evictedForCap = 0)
        override fun removeBefore(cutoff: Instant): Int = 0
        override fun removeSignalsBefore(cutoffs: Map<com.aurocopilot.domain.analytics.DrivingSignalGroup, Instant>) =
            com.aurocopilot.domain.analytics.SignalPruneResult(0, 0)
    }

    private class ClockRecord(var last: Instant?) : com.aurocopilot.domain.analytics.SweepClockStore {
        override fun load() = com.aurocopilot.domain.analytics.SweepClockLoadResult(last)
        override fun save(at: Instant) { last = at }
    }

    private val heldNow: Instant = Instant.parse("2031-05-01T10:00:00Z")

    private fun heldSweeper(record: ClockRecord) = com.aurocopilot.domain.analytics.RetentionSweeper(
        RetentionBook(Retention()), trips = null, activity = null, conversation = null, clock = { heldNow }, clockStore = record,
    ).also { assertEquals(null, it.sweep()) }

    /** ACR-D5 (ADR-141 D3): the date is stated, and confirming it clears the hold. */
    @Test
    fun `a cleanup held for its date is stated, and the driver can confirm the date`() {
        val record = ClockRecord(Instant.parse("2026-11-09T09:00:00Z"))
        val sweeper = heldSweeper(record)
        render {
            DataPrivacyCard(
                RetentionBook(Retention()), sweeper = sweeper, onEraseTrips = null, activity = null, drivingMode = UxMode.PARKED,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
        val shown = heldNow.atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        compose.onNodeWithText(str(R.string.analytics_data_sweep_clock_hold, shown)).assertExists()
        compose.onNodeWithTag("retention-clock-confirm").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(heldNow, record.last)
        compose.onNodeWithTag("retention-clock-hold").assertDoesNotExist()
    }

    @Test
    fun `while driving a held cleanup is still stated but the date cannot be confirmed`() {
        val sweeper = heldSweeper(ClockRecord(Instant.parse("2026-11-09T09:00:00Z")))
        render {
            DataPrivacyCard(RetentionBook(Retention()), sweeper = sweeper, onEraseTrips = null, activity = null, drivingMode = UxMode.DRIVING)
        }
        compose.onNodeWithTag("retention-clock-hold").assertExists()
        compose.onNodeWithTag("retention-clock-confirm").assertDoesNotExist()
    }

    /** ACR-D5 (ADR-141). */
    @Test
    fun `a signal limit is saved and cleared without deleting anything yet, and off says how long what was kept stays`() {
        val store = Retention(RetentionLoadResult(RetentionPolicy(drivingData = RetentionPeriod.DAYS_30), null))
        val book = RetentionBook(store)
        var passes = 0
        val sweeper = com.aurocopilot.domain.analytics.RetentionSweeper(
            book, trips = null, activity = null, conversation = null,
            drivingSignals = com.aurocopilot.domain.analytics.SignalRetentionTarget { passes++; com.aurocopilot.domain.analytics.SignalPruneResult(0, 0) },
        )
        render {
            DataPrivacyCard(
                book, sweeper = sweeper, onEraseTrips = null, activity = null, drivingMode = UxMode.PARKED,
                modifier = Modifier.verticalScroll(rememberScrollState()),
                drivingData = FakeArchive(chunks = 90),
                drivingDataExport = DrivingDataExport({ _, _ -> }, kotlinx.coroutines.flow.MutableStateFlow(null)),
            )
        }
        val movement = com.aurocopilot.domain.analytics.DrivingSignalGroup.MOVEMENT
        compose.onNodeWithTag("driving-signal-MOVEMENT-1").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(0, passes, "a tap saves the limit; the next cleanup removes the readings")
        assertEquals(mapOf(movement to com.aurocopilot.domain.analytics.DrivingSignalLimit.DAY_1), store.saved?.drivingSignalLimits)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/data_privacy_signal_limits.png")
        compose.onNodeWithTag("driving-signal-MOVEMENT-same").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(true, store.saved?.drivingSignalLimits?.isEmpty())

        compose.onNodeWithTag("driving-data-off").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(RetentionPeriod.DAYS_30, store.saved?.drivingDataAfterOff)
        compose.onNodeWithText(str(R.string.analytics_driving_data_off_kept, 30)).assertExists()
    }

    @Test
    fun `driving data is off by default, the driver opts in, exports and erases`() {
        val store = Retention()
        val book = RetentionBook(store)
        val archive = FakeArchive(chunks = 90)
        val ranges = mutableListOf<Pair<Instant, Instant>>()
        val outcome = kotlinx.coroutines.flow.MutableStateFlow<DrivingDataExportOutcome?>(null)
        val export = DrivingDataExport(start = { from, to -> ranges += from to to; outcome.value = DrivingDataExportOutcome(1_200, 0) }, outcome = outcome)
        render {
            DataPrivacyCard(
                book, sweeper = null, onEraseTrips = null, activity = null, drivingMode = UxMode.PARKED,
                modifier = Modifier.verticalScroll(rememberScrollState()),
                drivingData = archive, drivingDataExport = export,
            )
        }
        compose.onNodeWithText(str(R.string.analytics_driving_data_explain)).assertExists()
        compose.onNodeWithTag("driving-data-off").assertIsSelected()
        compose.onNodeWithTag("driving-data-30").performClick()
        compose.waitForIdle()
        assertEquals(null, store.saved, "90 minutes are kept from before, and 30 days may delete some of them")
        compose.onNodeWithTag("driving-data-30-confirm").performClick()
        compose.waitForIdle()
        assertEquals(RetentionPeriod.DAYS_30, store.saved?.drivingData, "opted in")
        val res = RuntimeEnvironment.getApplication().resources
        compose.onNodeWithText(res.getQuantityString(R.plurals.analytics_driving_data_kept, 90, 90, "144 KB")).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/data_privacy_driving_data.png")

        compose.onNodeWithTag("driving-data-export-day").performClick()
        compose.waitForIdle()
        val (from, to) = ranges.single()
        assertTrue(java.time.Duration.between(from, to) in java.time.Duration.ofHours(24)..java.time.Duration.ofHours(24).plusSeconds(2), "$from..$to")
        compose.onNodeWithText(str(R.string.analytics_driving_data_exported, 1_200)).assertExists()

        compose.onNodeWithTag("driving-data-erase").performClick()
        compose.onNodeWithTag("driving-data-erase-confirm").performClick()
        compose.waitForIdle()
        assertEquals(1, archive.erasedCalls)
        compose.onNodeWithText(res.getQuantityString(R.plurals.analytics_driving_data_erased, 90, 90)).assertExists()
    }

    @Test
    fun `while driving the driving-data choice cannot change and nothing can be exported or erased`() {
        val book = RetentionBook(Retention())
        render {
            DataPrivacyCard(
                book, sweeper = null, onEraseTrips = null, activity = null, drivingMode = UxMode.DRIVING,
                drivingData = FakeArchive(chunks = 5),
                drivingDataExport = DrivingDataExport({ _, _ -> error("no export while driving") }, kotlinx.coroutines.flow.MutableStateFlow(null)),
            )
        }
        compose.onNodeWithTag("driving-data-30").assertIsNotEnabled()
        compose.onNodeWithTag("driving-signal-MOVEMENT-1").assertIsNotEnabled()
        compose.onNodeWithTag("driving-data-erase").assertDoesNotExist()
        compose.onNodeWithTag("driving-data-export-all").assertDoesNotExist()
    }
}
