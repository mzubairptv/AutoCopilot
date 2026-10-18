package com.aurocopilot.domain.analytics

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Maintenance schedule (dashboard-features rung, inspired by the maintenance-reminder pattern of
 * consumer car apps): items the DRIVER defines, and the services the driver logs against them.
 *
 * Honesty rules this file encodes:
 *  - no interval is ever supplied by the app — there is no licensed make/model service schedule in
 *    this project, so every interval is the driver's own entry;
 *  - distance-based status needs a CURRENT odometer reading from the vehicle; when the vehicle does
 *    not publish one, the distance half is [MaintenanceDistance.UNKNOWN], never guessed;
 *  - nothing here is a vehicle warning: a due item is the driver's reminder, and is labelled so.
 */
data class MaintenanceItem(
    val id: UUID,
    val name: String,
    /** Service every this many km; null = not distance-based. */
    val intervalKm: Double?,
    /** Service every this many calendar months; null = not time-based. */
    val intervalMonths: Int?,
    /** Odometer at the last service, as the driver entered or the vehicle reported it; null = not recorded. */
    val lastServiceKm: Double?,
    val lastServiceDate: LocalDate,
) {
    init {
        require(name.isNotBlank()) { "a maintenance item needs a name" }
        require(name.length <= MAX_NAME_LENGTH) { "a maintenance item name is at most $MAX_NAME_LENGTH characters" }
        require(intervalKm != null || intervalMonths != null) { "a maintenance item needs a distance or a time interval" }
        require(intervalKm == null || intervalKm > 0.0) { "intervalKm must be positive, was $intervalKm" }
        require(intervalMonths == null || intervalMonths in 1..MAX_INTERVAL_MONTHS) { "intervalMonths must be 1..$MAX_INTERVAL_MONTHS, was $intervalMonths" }
        require(lastServiceKm == null || lastServiceKm >= 0.0) { "lastServiceKm must not be negative, was $lastServiceKm" }
    }

    companion object {
        const val MAX_NAME_LENGTH: Int = 60
        const val MAX_INTERVAL_MONTHS: Int = 120
    }
}

/** One logged service: what was done, when, and at what odometer reading (if known). */
data class ServiceRecord(
    val itemId: UUID,
    val itemName: String,
    val date: LocalDate,
    val odometerKm: Double?,
)

/** Everything the store holds. */
data class MaintenanceLog(
    val items: List<MaintenanceItem> = emptyList(),
    val history: List<ServiceRecord> = emptyList(),
)

/**
 * Why a saved file could not be (fully) read — a closed set the UI localises. The English [problem]
 * strings on the load results stay as the diagnostic detail; only the kind reaches the screen.
 */
enum class StoreProblem {
    /** The file could not be parsed at all, or broke the model's rules. */
    UNREADABLE,

    /** The file is from a format version this build does not read. */
    UNSUPPORTED_VERSION,

    /** Some entries were unreadable and skipped; the rest were recovered. */
    ENTRIES_SKIPPED,
}

/** A load that may have recovered only part of the file; [problem] states what was lost (diagnostic). */
data class MaintenanceLoadResult(
    val log: MaintenanceLog,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the driver's maintenance schedule. */
interface MaintenanceStore {
    fun load(): MaintenanceLoadResult
    fun save(log: MaintenanceLog)
}

/** The closed due states of one interval half. */
enum class MaintenanceDue { OK, DUE_SOON, OVERDUE }

/** Distance half: a due state, or UNKNOWN when the current odometer or the last reading is missing. */
enum class MaintenanceDistance { NOT_TRACKED, UNKNOWN, KNOWN }

/** Where one service item stands right now: due state, and the distance/time remaining when they can be known. */
data class MaintenanceStatus(
    val item: MaintenanceItem,
    /** The most urgent of the two halves that are known; null when neither half can be judged. */
    val due: MaintenanceDue?,
    val distance: MaintenanceDistance,
    val kmRemaining: Double?,
    /** Days until due (negative = overdue); null when not time-based. */
    val daysRemaining: Long?,
)

/**
 * The status of [item]. A half is DUE_SOON within [DUE_SOON_FRACTION] of its interval (the app's
 * reminder window on the driver's OWN interval — not a manufacturer rule), OVERDUE past it.
 */
fun maintenanceStatus(item: MaintenanceItem, currentOdometerKm: Double?, today: LocalDate): MaintenanceStatus {
    val distance: MaintenanceDistance
    var kmRemaining: Double? = null
    var kmDue: MaintenanceDue? = null
    if (item.intervalKm == null) {
        distance = MaintenanceDistance.NOT_TRACKED
    } else if (currentOdometerKm == null || item.lastServiceKm == null || currentOdometerKm < item.lastServiceKm) {
        // A reading below the last service is not trusted (odometer replaced, mistyped entry).
        distance = MaintenanceDistance.UNKNOWN
    } else {
        distance = MaintenanceDistance.KNOWN
        val remaining = item.intervalKm - (currentOdometerKm - item.lastServiceKm)
        kmRemaining = remaining
        kmDue = dueFor(remaining, item.intervalKm)
    }

    var daysRemaining: Long? = null
    var timeDue: MaintenanceDue? = null
    if (item.intervalMonths != null) {
        // Calendar months, not 30-day blocks: "every 6 months" from 31 Jan is due on 31 Jul.
        val dueDate = item.lastServiceDate.plusMonths(item.intervalMonths.toLong())
        val remaining = ChronoUnit.DAYS.between(today, dueDate)
        daysRemaining = remaining
        timeDue = dueFor(remaining.toDouble(), ChronoUnit.DAYS.between(item.lastServiceDate, dueDate).toDouble())
    }

    val due = listOfNotNull(kmDue, timeDue).maxByOrNull { it.ordinal }
    return MaintenanceStatus(item, due, distance, kmRemaining, daysRemaining)
}

private fun dueFor(remaining: Double, interval: Double): MaintenanceDue = when {
    remaining < 0.0 -> MaintenanceDue.OVERDUE
    remaining <= interval * DUE_SOON_FRACTION -> MaintenanceDue.DUE_SOON
    else -> MaintenanceDue.OK
}

/** Reminder window: the last tenth of the driver's own interval. */
const val DUE_SOON_FRACTION: Double = 0.1

/** Marks [item] serviced today at [odometerKm] (null when the vehicle publishes no odometer). */
fun MaintenanceLog.markServiced(itemId: UUID, today: LocalDate, odometerKm: Double?): MaintenanceLog {
    val item = items.firstOrNull { it.id == itemId } ?: return this
    val updated = item.copy(lastServiceDate = today, lastServiceKm = odometerKm ?: item.lastServiceKm)
    return copy(
        items = items.map { if (it.id == itemId) updated else it },
        history = (listOf(ServiceRecord(itemId, item.name, today, odometerKm)) + history).take(MAX_HISTORY),
    )
}

/** Bound on the service log, newest first. */
const val MAX_HISTORY: Int = 200
