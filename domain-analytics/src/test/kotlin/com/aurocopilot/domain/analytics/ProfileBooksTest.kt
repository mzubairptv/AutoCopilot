package com.aurocopilot.domain.analytics

import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-089: driver roster rules, the activity log, retention, and the three books' persistence
 * discipline (save before publish; a load problem stays stated; class names only).
 */
class ProfileBooksTest {

    private val t0 = Instant.parse("2026-10-17T08:00:00Z")
    private var now = t0
    private var ids = 0
    private fun id(): UUID = UUID.nameUUIDFromBytes("profile-${ids++}".toByteArray())

    // ------------------------------------------------------------------ roster rules

    @Test
    fun `the first profile becomes the active driver`() {
        val roster = (DriverRoster().add("Ayesha", ProfileLanguage.UR, id(), t0) as RosterEdit.Applied).roster
        assertEquals("Ayesha", roster.active?.name)
    }

    @Test
    fun `names are trimmed, required, bounded and unique ignoring case`() {
        val one = (DriverRoster().add("  Sam ", ProfileLanguage.EN, id(), t0) as RosterEdit.Applied).roster
        assertEquals("Sam", one.profiles.single().name)
        assertEquals(RosterRefusal.NAME_BLANK, (one.add("   ", ProfileLanguage.EN, id(), t0) as RosterEdit.Refused).reason)
        assertEquals(RosterRefusal.NAME_TOO_LONG, (one.add("x".repeat(31), ProfileLanguage.EN, id(), t0) as RosterEdit.Refused).reason)
        assertEquals(RosterRefusal.NAME_TAKEN, (one.add("sam", ProfileLanguage.EN, id(), t0) as RosterEdit.Refused).reason)
    }

    @Test
    fun `the roster is bounded`() {
        var roster = DriverRoster()
        repeat(DriverRoster.MAX_PROFILES) { i ->
            roster = (roster.add("Driver $i", ProfileLanguage.EN, id(), t0) as RosterEdit.Applied).roster
        }
        assertEquals(RosterRefusal.ROSTER_FULL, (roster.add("One more", ProfileLanguage.EN, id(), t0) as RosterEdit.Refused).reason)
    }

    @Test
    fun `removing the active driver hands over to the first remaining one, and the last leaves none`() {
        val a = id(); val b = id()
        var roster = (DriverRoster().add("A", ProfileLanguage.EN, a, t0) as RosterEdit.Applied).roster
        roster = (roster.add("B", ProfileLanguage.EN, b, t0) as RosterEdit.Applied).roster
        roster = (roster.select(b) as RosterEdit.Applied).roster
        roster = (roster.remove(b) as RosterEdit.Applied).roster
        assertEquals(a, roster.activeId)
        roster = (roster.remove(a) as RosterEdit.Applied).roster
        assertNull(roster.activeId)
        assertTrue(roster.profiles.isEmpty())
    }

    @Test
    fun `selecting or removing an unknown driver is refused, never ignored`() {
        assertEquals(RosterRefusal.UNKNOWN_PROFILE, (DriverRoster().select(id()) as RosterEdit.Refused).reason)
        assertEquals(RosterRefusal.UNKNOWN_PROFILE, (DriverRoster().remove(id()) as RosterEdit.Refused).reason)
    }

    @Test
    fun `a dangling active id is repaired to a real profile`() {
        val p = DriverProfile(id(), "A", ProfileLanguage.EN, t0)
        assertEquals(p.id, DriverRoster(listOf(p), activeId = id()).normalized().activeId)
    }

    // ------------------------------------------------------------------ activity entries

    @Test
    fun `an activity subject must be a closed id - free text cannot be stored`() {
        ActivityEntry(id(), t0, null, ActivityKind.TEXT_REQUEST, ActivityOutcome.VERIFIED, "set_hvac_temperature")
        assertFailsWith<IllegalArgumentException> {
            ActivityEntry(id(), t0, null, ActivityKind.TEXT_REQUEST, ActivityOutcome.VERIFIED, "set the temperature to 22")
        }
    }

    // ------------------------------------------------------------------ books

    private class MemoryRosterStore(var failSave: Boolean = false, val load: RosterLoadResult = RosterLoadResult(DriverRoster(), null)) : DriverRosterStore {
        var saved: DriverRoster? = null
        override fun load() = load
        override fun save(roster: DriverRoster) {
            if (failSave) throw IOException("/data/user/0/secret/path")
            saved = roster
        }
    }

    private class MemoryActivityStore(var failSave: Boolean = false, val initial: List<ActivityEntry> = emptyList(), val kind: StoreProblem? = null) : ActivityLogStore {
        var saved: List<ActivityEntry>? = null
        override fun load() = ActivityLoadResult(initial, kind?.name, kind)
        override fun save(entries: List<ActivityEntry>) {
            if (failSave) throw IOException("disk full")
            saved = entries
        }
    }

    private class MemoryRetentionStore(val load: RetentionLoadResult = RetentionLoadResult(RetentionPolicy(), null)) : RetentionPolicyStore {
        var saved: RetentionPolicy? = null
        override fun load() = load
        override fun save(policy: RetentionPolicy) {
            saved = policy
        }
    }

    @Test
    fun `the roster book saves before it publishes, and a failed save changes nothing on screen`() {
        val store = MemoryRosterStore()
        val book = DriverRosterBook(store, { t0 }, ::id)
        assertNull(book.add("Sam", ProfileLanguage.EN))
        assertEquals("Sam", store.saved?.active?.name)

        store.failSave = true
        assertNull(book.add("Ayesha", ProfileLanguage.UR))
        assertEquals(listOf("Sam"), book.roster.value.profiles.map { it.name }, "the failed edit is not shown")
        assertEquals(BookIssue.SaveFailed("IOException"), book.issue.value, "class name only — never the path")
    }

    @Test
    fun `the roster book returns the refusal reason and saves nothing`() {
        val store = MemoryRosterStore()
        val book = DriverRosterBook(store, { t0 }, ::id)
        assertEquals(RosterRefusal.NAME_BLANK, book.add(" ", ProfileLanguage.EN))
        assertNull(store.saved)
    }

    @Test
    fun `a load problem stays stated after later successful saves`() {
        val store = MemoryRosterStore(load = RosterLoadResult(DriverRoster(), "1 skipped", StoreProblem.ENTRIES_SKIPPED))
        val book = DriverRosterBook(store, { t0 }, ::id)
        book.add("Sam", ProfileLanguage.EN)
        assertEquals(BookIssue.Load(StoreProblem.ENTRIES_SKIPPED), book.issue.value)
    }

    @Test
    fun `activity is recorded newest first and bounded`() {
        val book = ActivityBook(MemoryActivityStore(), { now }, ::id)
        book.record(ActivityKind.TEXT_REQUEST, ActivityOutcome.ANSWERED, "knowledge", null)
        now = now.plusSeconds(1)
        book.record(ActivityKind.VOICE_REQUEST, ActivityOutcome.VERIFIED, "set_fan_speed", null)
        assertEquals(ActivityKind.VOICE_REQUEST, book.entries.value.first().kind)

        repeat(MAX_ACTIVITY_ENTRIES + 5) { book.record(ActivityKind.TEXT_REQUEST, null, null, null) }
        assertEquals(MAX_ACTIVITY_ENTRIES, book.entries.value.size)
    }

    @Test
    fun `deleting a driver's activity removes only theirs`() {
        val sam = id(); val ayesha = id()
        val book = ActivityBook(MemoryActivityStore(), { t0 }, ::id)
        book.record(ActivityKind.TEXT_REQUEST, null, null, sam)
        book.record(ActivityKind.TEXT_REQUEST, null, null, ayesha)
        book.record(ActivityKind.TEXT_REQUEST, null, null, null)
        assertEquals(1, book.removeForProfile(sam))
        assertEquals(listOf(null, ayesha), book.entries.value.map { it.profileId })
    }

    @Test
    fun `a turn that ends after its driver was deleted leaves no entry behind`() {
        // ADR-089's recorded race: the turn picks its driver at its end; the driver was deleted
        // while it ran. The late entry must not survive the delete as "No driver".
        val sam = id()
        val book = ActivityBook(MemoryActivityStore(), { t0 }, ::id)
        book.record(ActivityKind.TEXT_REQUEST, null, null, sam)
        book.removeForProfile(sam)
        book.record(ActivityKind.VOICE_REQUEST, ActivityOutcome.VERIFIED, "set_fan_speed", sam)
        assertEquals(emptyList(), book.entries.value)
        // Unattributed activity and other drivers are unaffected.
        book.record(ActivityKind.TEXT_REQUEST, null, null, null)
        book.record(ActivityKind.TEXT_REQUEST, null, null, id())
        assertEquals(2, book.entries.value.size)
    }

    @Test
    fun `a failed activity save reports nothing removed and keeps the entries shown`() {
        val store = MemoryActivityStore()
        val book = ActivityBook(store, { t0 }, ::id)
        book.record(ActivityKind.TEXT_REQUEST, null, null, null)
        store.failSave = true
        assertEquals(0, book.clear(), "a removal that was not saved did not happen")
        assertEquals(1, book.entries.value.size)
        assertIs<BookIssue.SaveFailed>(book.issue.value)
    }

    // ------------------------------------------------------------------ retention

    private fun trip(endedAt: Instant?): TripSummary = TripSummary(
        tripId = id(), vehicleScope = "test", startTime = (endedAt ?: t0).minusSeconds(600), endTime = endedAt,
    )

    @Test
    fun `a trip is past retention by when it ENDED, and a trip in progress never is`() {
        val cutoff = t0.minusSeconds(3600)
        assertTrue(trip(cutoff.minusSeconds(1)).isPastRetention(cutoff))
        assertFalse(trip(cutoff.plusSeconds(1)).isPastRetention(cutoff))
        assertFalse(trip(null).copy(startTime = cutoff.minusSeconds(99_999)).isPastRetention(cutoff))
    }

    @Test
    fun `the sweep applies each period to its own store and records counts only`() {
        val cutoffs = mutableMapOf<String, Instant>()
        val activity = ActivityBook(MemoryActivityStore(initial = listOf(
            ActivityEntry(id(), t0.minus(RetentionPeriod.DAYS_30.duration).minusSeconds(1), null, ActivityKind.TEXT_REQUEST, null, null),
            ActivityEntry(id(), t0.minusSeconds(60), null, ActivityKind.TEXT_REQUEST, null, null),
        ).sortedByDescending { it.at }), { t0 }, ::id)
        val sweeper = RetentionSweeper(
            policy = RetentionBook(MemoryRetentionStore(RetentionLoadResult(RetentionPolicy(RetentionPeriod.DAYS_7, RetentionPeriod.DAYS_30, RetentionPeriod.DAYS_90), null))),
            trips = RetentionTarget { cutoffs["trips"] = it; 2 },
            activity = activity,
            conversation = RetentionTarget { cutoffs["conversation"] = it; 5 },
            clock = { t0 },
        )
        val report = sweeper.sweep()!!
        assertEquals(t0.minus(RetentionPeriod.DAYS_7.duration), cutoffs["trips"])
        assertEquals(t0.minus(RetentionPeriod.DAYS_90.duration), cutoffs["conversation"])
        assertEquals(2, report.tripsRemoved)
        assertEquals(1, report.activityRemoved)
        assertEquals(5, report.conversationTurnsRemoved)
        assertEquals(ActivityKind.DATA_PRUNED, activity.entries.value.first().kind, "the sweep is itself recorded")
    }

    private class MemoryClockStore(var last: Instant? = null, val kind: StoreProblem? = null, val failSave: Boolean = false) : SweepClockStore {
        override fun load() = SweepClockLoadResult(last, kind)
        override fun save(at: Instant) {
            if (failSave) throw IOException("/path/leak")
            last = at
        }
    }

    private fun clockSweeper(store: SweepClockStore, clockNow: () -> Instant, removed: MutableList<Instant>) = RetentionSweeper(
        RetentionBook(MemoryRetentionStore()),
        trips = RetentionTarget { removed += it; 1 },
        activity = null,
        conversation = null,
        clock = clockNow,
        clockStore = store,
    )

    /** ACR-D5 (ADR-141 D3). */
    @Test
    fun `the clock rule - no record, behind, within a year, and past it`() {
        assertNull(sweepClockProblem(t0, null), "a first cleanup has nothing to compare with")
        assertEquals(SweepClockProblem.BEHIND_LAST_CLEANUP, sweepClockProblem(Instant.parse("2020-01-01T00:00:00Z"), null), "a clock from before this feature")
        assertNull(sweepClockProblem(t0, t0))
        assertEquals(SweepClockProblem.BEHIND_LAST_CLEANUP, sweepClockProblem(t0.minusSeconds(1), t0))
        assertNull(sweepClockProblem(t0.plus(MAX_SWEEP_CLOCK_JUMP), t0))
        assertEquals(SweepClockProblem.TOO_FAR_AHEAD, sweepClockProblem(t0.plus(MAX_SWEEP_CLOCK_JUMP).plusSeconds(1), t0))
    }

    @Test
    fun `a clock far ahead deletes nothing, keeps the reference, and resumes when the date is good again`() {
        val store = MemoryClockStore(last = t0)
        val removed = mutableListOf<Instant>()
        var clockNow = t0.plus(java.time.Duration.ofDays(4000))
        val sweeper = clockSweeper(store, { clockNow }, removed)
        assertNull(sweeper.sweep())
        assertEquals(emptyList(), removed)
        assertEquals(t0, store.last)
        assertEquals(SweepClockHold(SweepClockProblem.TOO_FAR_AHEAD, clockNow), sweeper.clockHold.value)

        clockNow = t0.plusSeconds(3600)
        assertNotNull(sweeper.sweep())
        assertNull(sweeper.clockHold.value)
        assertEquals(clockNow, store.last)
        assertEquals(1, removed.size)
    }

    @Test
    fun `a clock behind the last cleanup deletes nothing, and the driver can confirm a date`() {
        val store = MemoryClockStore(last = t0)
        val removed = mutableListOf<Instant>()
        val clockNow = t0.plus(java.time.Duration.ofDays(500))
        val ahead = clockSweeper(store, { clockNow }, removed)
        assertNull(ahead.sweep())
        assertNotNull(ahead.confirmClock(clockNow), "a car parked for over a year is not stuck")
        assertNull(ahead.clockHold.value)
        assertEquals(clockNow, store.last)
        assertEquals(1, removed.size)

        val behind = clockSweeper(MemoryClockStore(last = t0), { t0.minusSeconds(60) }, removed)
        assertNull(behind.sweep())
        assertEquals(SweepClockProblem.BEHIND_LAST_CLEANUP, behind.clockHold.value?.problem)
        assertEquals(1, removed.size)
    }

    /** Guardian: the driver confirmed the date on the card, so a clock that moved since then was not confirmed. */
    @Test
    fun `a clock that moved after the card was drawn deletes nothing and updates the card`() {
        val store = MemoryClockStore(last = t0)
        val removed = mutableListOf<Instant>()
        var clockNow = t0.plus(java.time.Duration.ofDays(500))
        val sweeper = clockSweeper(store, { clockNow }, removed)
        assertNull(sweeper.sweep())
        val shown = clockNow

        clockNow = clockNow.plus(java.time.Duration.ofDays(3000))
        assertNull(sweeper.confirmClock(shown))
        assertEquals(emptyList(), removed)
        assertEquals(t0, store.last)
        assertEquals(clockNow, sweeper.clockHold.value?.clock)

        // A card some hours old is the normal case.
        clockNow = clockNow.plusSeconds(6 * 3600)
        assertNotNull(sweeper.confirmClock(clockNow.minusSeconds(6 * 3600)))
        assertEquals(clockNow, store.last)
        assertEquals(1, removed.size)
    }

    @Test
    fun `an unreadable record holds the cleanup, and a confirmation that cannot be saved keeps the hold`() {
        val removed = mutableListOf<Instant>()
        val unreadable = clockSweeper(MemoryClockStore(kind = StoreProblem.UNREADABLE), { t0 }, removed)
        assertNull(unreadable.sweep())
        assertEquals(SweepClockProblem.RECORD_UNREADABLE, unreadable.clockHold.value?.problem)

        val failing = clockSweeper(MemoryClockStore(kind = StoreProblem.UNREADABLE, failSave = true), { t0 }, removed)
        failing.sweep()
        assertNull(failing.confirmClock(t0))
        assertEquals(SweepClockProblem.RECORD_UNREADABLE, failing.clockHold.value?.problem)
        assertEquals(emptyList(), removed)
    }

    @Test
    fun `a cleanup whose time cannot be saved still runs and says so`() {
        val removed = mutableListOf<Instant>()
        val report = clockSweeper(MemoryClockStore(last = t0, failSave = true), { t0.plusSeconds(60) }, removed).sweep()!!
        assertEquals(listOf("IOException"), report.failures)
        assertEquals(1, report.tripsRemoved)
    }

    /** ACR-D5 (ADR-141): turning recording off does not make what was kept permanent. */
    @Test
    fun `an archive turned off still ages out at the period last chosen`() {
        val book = RetentionBook(MemoryRetentionStore())
        assertTrue(book.set(RetentionPolicy(drivingData = RetentionPeriod.DAYS_30)))
        assertTrue(book.set(book.policy.value.copy(drivingData = null)))
        assertEquals(RetentionPeriod.DAYS_30, book.policy.value.drivingDataAfterOff)
        var cutoff: Instant? = null
        val sweeper = RetentionSweeper(book, null, null, null, { t0 }, drivingData = RetentionTarget { cutoff = it; 3 })
        assertEquals(3, sweeper.sweep()!!.drivingDataChunksRemoved)
        assertEquals(t0.minus(RetentionPeriod.DAYS_30.duration), cutoff)

        // On again at another period and off again: the newer choice is the one remembered.
        assertTrue(book.set(book.policy.value.copy(drivingData = RetentionPeriod.DAYS_7)))
        assertTrue(book.set(book.policy.value.copy(drivingData = null)))
        assertEquals(RetentionPeriod.DAYS_7, book.policy.value.drivingDataKeptFor)
        // Saving something unrelated while off keeps it.
        assertTrue(book.set(book.policy.value.copy(trips = RetentionPeriod.DAYS_365)))
        assertEquals(RetentionPeriod.DAYS_7, book.policy.value.drivingDataKeptFor)
    }

    @Test
    fun `an archive turned off before the period was remembered falls back to the longest choice`() {
        var cutoff: Instant? = null
        val sweeper = RetentionSweeper(RetentionBook(MemoryRetentionStore()), null, null, null, { t0 }, drivingData = RetentionTarget { cutoff = it; 0 })
        sweeper.sweep()
        assertEquals(t0.minus(DRIVING_DATA_CHOICES.maxOf { it.days }.let { java.time.Duration.ofDays(it) }), cutoff)
    }

    @Test
    fun `each limited signal group gets its own cutoff, and the change is reported and recorded`() {
        val limits = mapOf(DrivingSignalGroup.MOVEMENT to DrivingSignalLimit.DAY_1, DrivingSignalGroup.FUEL to DrivingSignalLimit.DAYS_7)
        val book = RetentionBook(MemoryRetentionStore(RetentionLoadResult(RetentionPolicy(drivingData = RetentionPeriod.DAYS_30, drivingSignalLimits = limits), null)))
        var seen: Map<DrivingSignalGroup, Instant>? = null
        val activity = ActivityBook(MemoryActivityStore(), { t0 }, ::id)
        val report = RetentionSweeper(book, null, activity, null, { t0 }, drivingSignals = SignalRetentionTarget { seen = it; SignalPruneResult(4, 0) }).sweep()!!
        assertEquals(
            mapOf(DrivingSignalGroup.MOVEMENT to t0.minus(java.time.Duration.ofDays(1)), DrivingSignalGroup.FUEL to t0.minus(java.time.Duration.ofDays(7))),
            seen,
        )
        assertEquals(4, report.drivingSignalChunksChanged)
        assertEquals(ActivityKind.DATA_PRUNED, activity.entries.value.first().kind)
    }

    @Test
    fun `no limit means no pass, and minutes that cannot be cleaned are stated`() {
        var called = false
        val none = RetentionSweeper(RetentionBook(MemoryRetentionStore()), null, null, null, { t0 }, drivingSignals = SignalRetentionTarget { called = true; SignalPruneResult(0, 0) })
        assertEquals(emptyList(), none.sweep()!!.failures)
        assertFalse(called)

        val limits = mapOf(DrivingSignalGroup.CABIN to DrivingSignalLimit.DAY_1)
        val book = RetentionBook(MemoryRetentionStore(RetentionLoadResult(RetentionPolicy(drivingSignalLimits = limits), null)))
        val partial = RetentionSweeper(book, null, null, null, { t0 }, drivingSignals = SignalRetentionTarget { SignalPruneResult(1, 2) }).sweep()!!
        assertEquals(1, partial.drivingSignalChunksChanged)
        assertEquals(2, partial.drivingSignalMinutesUnreadable)
        val failed = RetentionSweeper(book, null, null, null, { t0 }, drivingSignals = SignalRetentionTarget { throw IOException("/path/leak") }).sweep()!!
        assertEquals(listOf("IOException"), failed.failures)
    }

    @Test
    fun `signals fall into one group, and a signal nothing names is everything else`() {
        assertEquals(DrivingSignalGroup.MOVEMENT, DrivingSignalGroup.of(MetricIds.VEHICLE_SPEED))
        assertEquals(DrivingSignalGroup.ENGINE, DrivingSignalGroup.of(MetricIds.THROTTLE_POSITION))
        assertEquals(DrivingSignalGroup.FUEL, DrivingSignalGroup.of(MetricIds.EV_BATTERY_LEVEL))
        assertEquals(DrivingSignalGroup.CABIN, DrivingSignalGroup.of(MetricIds.HVAC_TEMPERATURE))
        assertEquals(DrivingSignalGroup.OTHER, DrivingSignalGroup.of(MetricIds.BAROMETRIC_PRESSURE))
        assertEquals(DrivingSignalGroup.OTHER, DrivingSignalGroup.of("SOMETHING_NEW"))
        val named = DrivingSignalGroup.entries.flatMap { it.metricIds }
        assertEquals(named.size, named.toSet().size, "no signal is in two groups")
    }

    @Test
    fun `one failing store does not stop the others and is reported by class name`() {
        val sweeper = RetentionSweeper(
            policy = RetentionBook(MemoryRetentionStore()),
            trips = RetentionTarget { throw IllegalStateException("/path/leak") },
            activity = null,
            conversation = RetentionTarget { 3 },
            clock = { t0 },
        )
        val report = sweeper.sweep()!!
        assertEquals(listOf("IllegalStateException"), report.failures)
        assertEquals(3, report.conversationTurnsRemoved)
    }

    @Test
    fun `an unreadable policy prunes nothing - a guessed period could delete history the driver kept`() {
        var touched = false
        val book = RetentionBook(MemoryRetentionStore(RetentionLoadResult(RetentionPolicy(), "broken", StoreProblem.UNREADABLE)))
        val sweeper = RetentionSweeper(book, RetentionTarget { touched = true; 1 }, null, null, { t0 })
        assertNull(sweeper.sweep())
        assertFalse(touched)

        // A save that FAILS does not turn pruning back on while the policy is still the guess.
        val failing = object : RetentionPolicyStore {
            override fun load() = RetentionLoadResult(RetentionPolicy(), "broken", StoreProblem.UNREADABLE)
            override fun save(policy: RetentionPolicy) = throw IOException("disk full")
        }
        val failingBook = RetentionBook(failing)
        assertFalse(failingBook.set(RetentionPolicy()))
        assertIs<BookIssue.SaveFailed>(failingBook.issue.value)
        assertFalse(failingBook.prunable, "a failed save after a failed load must not re-enable pruning")

        // Once the driver saves a policy again, pruning resumes.
        assertTrue(book.set(RetentionPolicy()))
        assertEquals(1, sweeper.sweep()!!.tripsRemoved)
    }
}
