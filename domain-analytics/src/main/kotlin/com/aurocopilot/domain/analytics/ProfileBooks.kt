package com.aurocopilot.domain.analytics

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ADR-089: the single writers for the roster, the activity log and the retention policy — the
 * MaintenanceController convention, in plain Kotlin so the JVM composition root can own them and
 * the shell can render them:
 *
 *  - every change is SAVED before it is PUBLISHED — a save that throws leaves the shown state
 *    unchanged and states the failure, so the screen never shows what the file does not hold;
 *  - a LOAD problem stays stated after later saves (the store kept the original aside);
 *  - failures carry an exception CLASS NAME only.
 *
 * All three are thread-safe: the activity book is written from the turn thread and the trip
 * observer, the sweep runs on its own schedule, and the shell edits from the main thread.
 */
sealed interface BookIssue {
    data class Load(val kind: StoreProblem) : BookIssue
    data class SaveFailed(val cause: String) : BookIssue

    /** ADR-128: a delete is a privacy action, so its failure is never reported as a failed save. */
    data class DeleteFailed(val cause: String) : BookIssue
}

/** The driver roster's writer. */
class DriverRosterBook(
    private val store: DriverRosterStore,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) {
    private val lock = Any()
    private val loadIssue: BookIssue?
    private val _roster: MutableStateFlow<DriverRoster>
    private val _issue: MutableStateFlow<BookIssue?>

    init {
        val loaded = store.load()
        loadIssue = loaded.kind?.let { BookIssue.Load(it) }
        _roster = MutableStateFlow(loaded.roster.normalized())
        _issue = MutableStateFlow(loadIssue)
    }

    val roster: StateFlow<DriverRoster> get() = _roster
    val issue: StateFlow<BookIssue?> get() = _issue

    /** The selected driver right now, or null when there are no profiles. */
    val active: DriverProfile? get() = _roster.value.active

    fun add(name: String, language: ProfileLanguage): RosterRefusal? =
        apply { add(name, language, idGenerator(), clock()) }

    fun update(id: UUID, name: String, language: ProfileLanguage): RosterRefusal? =
        apply { update(id, name, language) }

    fun select(id: UUID): RosterRefusal? = apply { select(id) }

    fun remove(id: UUID): RosterRefusal? = apply { remove(id) }

    /** Null when applied (or when a save failed — see [issue]); otherwise the stated refusal. */
    private fun apply(edit: DriverRoster.() -> RosterEdit): RosterRefusal? = synchronized(lock) {
        when (val result = _roster.value.edit()) {
            is RosterEdit.Refused -> result.reason
            is RosterEdit.Applied -> {
                try {
                    store.save(result.roster)
                    _roster.value = result.roster
                    _issue.value = loadIssue
                } catch (e: Exception) {
                    _issue.value = BookIssue.SaveFailed(e.javaClass.simpleName)
                }
                null
            }
        }
    }
}

/** The activity log's writer. Records closed values only (see [ActivityEntry]). */
class ActivityBook(
    private val store: ActivityLogStore,
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) {
    private val lock = Any()
    private val loadIssue: BookIssue?
    private val _entries: MutableStateFlow<List<ActivityEntry>>
    private val _issue: MutableStateFlow<BookIssue?>

    init {
        val loaded = store.load()
        loadIssue = loaded.kind?.let { BookIssue.Load(it) }
        _entries = MutableStateFlow(loaded.entries)
        _issue = MutableStateFlow(loadIssue)
    }

    /** Newest first. */
    val entries: StateFlow<List<ActivityEntry>> get() = _entries
    val issue: StateFlow<BookIssue?> get() = _issue

    /**
     * ADR-094: drivers whose activity was erased in this process. A turn picks its driver when it
     * ENDS, so a turn that was running while its driver was deleted would otherwise write an entry
     * after the erase — shown as "No driver", and a deleted driver's data surviving the delete.
     * Such an entry is dropped instead. In memory only: the race is with a turn in flight, which
     * cannot outlive the process.
     */
    private val erasedProfiles = HashSet<UUID>()

    fun record(kind: ActivityKind, outcome: ActivityOutcome?, subject: String?, profileId: UUID?) {
        synchronized(lock) {
            if (profileId != null && profileId in erasedProfiles) return
            val entry = ActivityEntry(idGenerator(), clock(), profileId, kind, outcome, subject)
            commit { it.appendNewest(entry) }
        }
    }

    /** Retention: removes entries that happened before [cutoff]; returns how many. */
    fun removeBefore(cutoff: Instant): Int = commitCounting { entries -> entries.filterNot { it.isPastRetention(cutoff) } }

    /** Removes the entries attributed to one driver (their profile was deleted). */
    fun removeForProfile(profileId: UUID): Int = synchronized(lock) {
        erasedProfiles += profileId
        commitCounting { entries -> entries.filterNot { it.profileId == profileId } }
    }

    /** The driver's "erase activity". */
    fun clear(): Int = commitCounting { emptyList() }

    private fun commitCounting(change: (List<ActivityEntry>) -> List<ActivityEntry>): Int = synchronized(lock) {
        val before = _entries.value.size
        if (!commit(change)) return 0
        before - _entries.value.size
    }

    private fun commit(change: (List<ActivityEntry>) -> List<ActivityEntry>): Boolean = synchronized(lock) {
        val next = change(_entries.value)
        if (next == _entries.value) return true
        try {
            store.save(next)
            _entries.value = next
            _issue.value = loadIssue
            true
        } catch (e: Exception) {
            _issue.value = BookIssue.SaveFailed(e.javaClass.simpleName)
            false
        }
    }
}

/** The retention policy's writer. A policy that could not be READ suspends pruning (see [prunable]). */
class RetentionBook(private val store: RetentionPolicyStore) {
    private val lock = Any()
    private val _policy: MutableStateFlow<RetentionPolicy>
    private val _issue: MutableStateFlow<BookIssue?>

    /**
     * Guardian (ADR-089): set by a failed LOAD, cleared ONLY by a successful save. Kept apart from
     * [issue] because a later failed save replaces the shown issue — and must not thereby turn
     * pruning back on while the policy in memory is still the guess.
     */
    @Volatile private var loadFailed: Boolean

    init {
        val loaded = store.load()
        _policy = MutableStateFlow(loaded.policy)
        _issue = MutableStateFlow(loaded.kind?.let { BookIssue.Load(it) })
        loadFailed = loaded.kind != null
    }

    val policy: StateFlow<RetentionPolicy> get() = _policy
    val issue: StateFlow<BookIssue?> get() = _issue

    /**
     * True when the shown policy is the driver's own saved choice. False after a failed load:
     * the default shown then is a guess, and pruning on a guess could delete history the driver
     * chose to keep — so nothing is pruned until the driver saves a policy again.
     */
    val prunable: Boolean get() = !loadFailed

    fun set(requested: RetentionPolicy): Boolean = synchronized(lock) {
        // ACR-D5: every path that turns the archive off remembers the period, so what it kept still ages out.
        val policy = if (requested.drivingData == null) {
            requested.copy(drivingDataAfterOff = _policy.value.drivingData ?: requested.drivingDataAfterOff)
        } else {
            requested
        }
        try {
            store.save(policy)
            _policy.value = policy
            _issue.value = null
            loadFailed = false
            true
        } catch (e: Exception) {
            _issue.value = BookIssue.SaveFailed(e.javaClass.simpleName)
            false
        }
    }
}

/** One store the sweep prunes: removes what is older than the cutoff and returns how many. */
fun interface RetentionTarget {
    fun removeBefore(cutoff: Instant): Int
}

/** ACR-D5 (ADR-141): what one pass over the per-signal limits did. */
data class SignalPruneResult(
    /** Minutes that lost at least one signal (including those left empty and deleted). */
    val chunksChanged: Int,
    /** Minutes that could not be opened, so their signals could not be removed. */
    val unreadable: Int,
)

/** ACR-D5: a store that can remove some signals only, each up to its own cutoff. */
fun interface SignalRetentionTarget {
    fun removeSignalsBefore(cutoffs: Map<DrivingSignalGroup, Instant>): SignalPruneResult
}

/**
 * The retention sweep: applies the driver's policy to every bound store and records what it
 * removed (counts only) in the activity log. A store that throws is reported by class name and
 * the others are still pruned; a policy that could not be read prunes nothing.
 */
class RetentionSweeper(
    private val policy: RetentionBook,
    private val trips: RetentionTarget?,
    private val activity: ActivityBook?,
    private val conversation: RetentionTarget?,
    private val clock: () -> Instant = { Instant.now() },
    /** ACR-D1 (ADR-118): the driving-data archive; pruned whether or not it is still recording (ACR-D5, ADR-141). */
    private val drivingData: RetentionTarget? = null,
    /** ACR-D5 (ADR-141): the same archive, for the shorter per-signal limits. */
    private val drivingSignals: SignalRetentionTarget? = null,
    /** ACR-D5 (ADR-141 D3): null only where no cleanup is persisted, such as a test of the pruning alone. */
    private val clockStore: SweepClockStore? = null,
) {
    private val _lastReport = MutableStateFlow<RetentionSweepReport?>(null)

    /** The last sweep's report; null before the first sweep (or when pruning is suspended). */
    val lastReport: StateFlow<RetentionSweepReport?> get() = _lastReport

    private val _clockHold = MutableStateFlow<SweepClockHold?>(null)

    /** Set while cleanups are stopped because the date cannot be believed; the driver can confirm it. */
    val clockHold: StateFlow<SweepClockHold?> get() = _clockHold

    /** ACR-D5: true when this cleanup must not run. Nothing is recorded, so a good date later resumes on its own. */
    private fun clockHeldAt(now: Instant): Boolean {
        val store = clockStore ?: return false
        val loaded = try {
            store.load()
        } catch (e: Exception) {
            SweepClockLoadResult(lastSweepAt = null, kind = StoreProblem.UNREADABLE)
        }
        val problem = if (loaded.kind != null) SweepClockProblem.RECORD_UNREADABLE else sweepClockProblem(now, loaded.lastSweepAt)
        _clockHold.value = problem?.let { SweepClockHold(it, now) }
        return problem != null
    }

    /**
     * ACR-D5: the driver says the date on the card, [shown], is right (a car parked for over a year, say).
     * It becomes the new reference and the cleanup runs. If the clock has since moved by more than the
     * card can have aged, the driver did not confirm this date: the card is updated and nothing is
     * deleted. If it cannot be saved the hold stays.
     */
    fun confirmClock(shown: Instant): RetentionSweepReport? {
        val store = clockStore ?: return null
        val now = clock()
        if (Duration.between(shown, now).abs() > CLOCK_CONFIRMATION_TOLERANCE) {
            _clockHold.value = _clockHold.value?.copy(clock = now)
            return null
        }
        try {
            store.save(now)
        } catch (e: Exception) {
            return null
        }
        _clockHold.value = null
        return sweep()
    }

    fun sweep(): RetentionSweepReport? {
        if (!policy.prunable) return null
        val now = clock()
        if (clockHeldAt(now)) return null
        val chosen = policy.policy.value
        val failures = mutableListOf<String>()
        // Before anything is removed. A failed save leaves the older reference, or none, and the failure is stated.
        try {
            clockStore?.save(now)
        } catch (e: Exception) {
            failures += e.javaClass.simpleName
        }
        fun prune(target: RetentionTarget?, period: RetentionPeriod): Int = try {
            target?.removeBefore(period.cutoff(now)) ?: 0
        } catch (e: Exception) {
            failures += e.javaClass.simpleName
            0
        }
        fun pruneSignals(): SignalPruneResult {
            val none = SignalPruneResult(chunksChanged = 0, unreadable = 0)
            val target = drivingSignals ?: return none
            if (chosen.drivingSignalLimits.isEmpty()) return none
            return try {
                target.removeSignalsBefore(chosen.drivingSignalLimits.mapValues { it.value.cutoff(now) })
            } catch (e: Exception) {
                failures += e.javaClass.simpleName
                none
            }
        }
        // Whole minutes first: a minute about to go need not be opened and sealed again.
        val drivingDataRemoved = prune(drivingData, chosen.drivingDataKeptFor)
        val signals = pruneSignals()
        val report = RetentionSweepReport(
            at = now,
            tripsRemoved = prune(trips, chosen.trips),
            activityRemoved = prune(activity?.let { book -> RetentionTarget(book::removeBefore) }, chosen.activity),
            conversationTurnsRemoved = prune(conversation, chosen.conversation),
            // ACR-D5: also while off. Turning recording off does not make what was kept permanent.
            drivingDataChunksRemoved = drivingDataRemoved,
            drivingSignalChunksChanged = signals.chunksChanged,
            drivingSignalMinutesUnreadable = signals.unreadable,
            failures = failures,
        )
        if (report.removedAnything) {
            activity?.record(ActivityKind.DATA_PRUNED, outcome = null, subject = null, profileId = null)
        }
        _lastReport.value = report
        return report
    }

    private companion object {
        /** A held card is refreshed by the six-hourly sweep, so a day covers its age and is finer than the date it shows. */
        val CLOCK_CONFIRMATION_TOLERANCE: Duration = Duration.ofDays(1)
    }
}
