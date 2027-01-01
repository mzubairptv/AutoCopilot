package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.MaintenanceDue
import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceStatus
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/**
 * Dashboard-features rung: the pure halves of the health report, the trip-computer totals and the
 * maintenance form. Every figure is computed from data the surfaces already hold — nothing here
 * reads a vehicle, and nothing here invents a reading, a code or a threshold.
 */

// ---------------------------------------------------------------------- health report

/**
 * The report's headline. Deliberately NO "all good" member: this app reads only the signals the car
 * offers it, so the calmest honest statement is "nothing reported" — scoped to what was read.
 */
enum class HealthHeadline {
    /** The VEHICLE reports an active warning, or a code is stored. */
    ATTENTION,

    /**
     * Guardian F8: nothing from the vehicle, but one of the DRIVER'S OWN services is overdue — a
     * reminder, kept distinct from a vehicle-raised warning.
     */
    SERVICE_DUE,

    /** Something is unread, stale or unavailable (the trip file too), or a service is due soon. */
    REVIEW,

    /** Nothing reported among the signals this app can read. */
    NOTHING_REPORTED,
}

/** The headline's words, the same on Diagnostics and on Home. */
fun healthHeadlineRes(headline: HealthHeadline): Int = when (headline) {
    HealthHeadline.ATTENTION -> R.string.analytics_report_attention
    HealthHeadline.SERVICE_DUE -> R.string.analytics_report_service_due
    HealthHeadline.REVIEW -> R.string.analytics_report_review
    HealthHeadline.NOTHING_REPORTED -> R.string.analytics_report_nothing
}

/** The data behind [HealthReportCard] — counts only, computed by [healthReport]; a figure that cannot be known is null, never zero. */
data class HealthReport(
    val headline: HealthHeadline,
    /** Vehicle-raised warnings currently active. */
    val activeWarnings: Int,
    /** Warning signals the vehicle offers this app at all. */
    val warningSignals: Int,
    /** Stored codes; null when the binding cannot read codes (never "0"). */
    val storedCodes: Int?,
    val freshSignals: Int,
    val staleSignals: Int,
    val missingSignals: Int,
    val servicesOverdue: Int,
    val servicesDueSoon: Int,
)

/** Builds the [HealthReport] from what the vehicle published and the driver's service log. Pure, so the JVM tests pin it. */
fun healthReport(
    descriptors: List<MetricDescriptor>,
    readings: Map<String, MetricValue>,
    origin: VehicleDataOrigin?,
    now: Instant,
    diagnostics: DiagnosticsReading?,
    maintenance: List<MaintenanceStatus>,
    /** The trip file could not be read: "nothing reported" must not stand above that line. */
    tripFileProblem: Boolean = false,
): HealthReport {
    val warnings = warningLines(descriptors, readings, origin, now)
    val statuses = descriptors.filter { it.id !in KNOWN_WARNING_METRICS }
        .map { dataStatusOf(true, readings[it.id], origin, now) }
    val codes = (diagnostics as? DiagnosticsReading.Codes)?.codes?.size
    val report = HealthReport(
        headline = HealthHeadline.NOTHING_REPORTED,
        activeWarnings = warnings.count { it.state == WarningState.ACTIVE },
        warningSignals = warnings.size,
        storedCodes = codes,
        freshSignals = statuses.count { it == DataStatus.LIVE || it == DataStatus.SIMULATED || it == DataStatus.CURRENT },
        staleSignals = statuses.count { it == DataStatus.STALE },
        missingSignals = statuses.count { it == DataStatus.WAITING || it == DataStatus.UNAVAILABLE || it == DataStatus.UNSUPPORTED } +
            warnings.count { it.state == WarningState.UNKNOWN },
        servicesOverdue = maintenance.count { it.due == MaintenanceDue.OVERDUE },
        servicesDueSoon = maintenance.count { it.due == MaintenanceDue.DUE_SOON },
    )
    val headline = when {
        report.activeWarnings > 0 || (codes ?: 0) > 0 -> HealthHeadline.ATTENTION
        report.servicesOverdue > 0 -> HealthHeadline.SERVICE_DUE
        report.staleSignals > 0 || report.missingSignals > 0 || report.servicesDueSoon > 0 || tripFileProblem -> HealthHeadline.REVIEW
        else -> HealthHeadline.NOTHING_REPORTED
    }
    return report.copy(headline = headline)
}

/** The signals behind the report's "stale" and "no value" figures, so the page can name them. */
data class SignalGaps(val stale: List<MetricDescriptor>, val missing: List<MetricDescriptor>)

/** The same rule [healthReport] counts by, so the names and the figures cannot disagree. */
fun signalGaps(descriptors: List<MetricDescriptor>, readings: Map<String, MetricValue>, origin: VehicleDataOrigin?, now: Instant): SignalGaps {
    val unknownWarnings = warningLines(descriptors, readings, origin, now).filter { it.state == WarningState.UNKNOWN }.map { it.metricId }
    val plain = descriptors.filter { it.id !in KNOWN_WARNING_METRICS }.map { it to dataStatusOf(true, readings[it.id], origin, now) }
    return SignalGaps(
        stale = plain.filter { it.second == DataStatus.STALE }.map { it.first },
        missing = plain.filter { it.second == DataStatus.WAITING || it.second == DataStatus.UNAVAILABLE || it.second == DataStatus.UNSUPPORTED }.map { it.first } +
            descriptors.filter { it.id in unknownWarnings },
    )
}

// ---------------------------------------------------------------------- trip computer

/** Totals over the RECORDED trips only; every figure states how many trips it covers. */
data class TripTotals(
    val trips: Int,
    val totalKm: Double?,
    val tripsWithDistance: Int,
    val totalSeconds: Long?,
    val tripsWithDuration: Int,
    val averageScore: Double?,
    val scoredTrips: Int,
    val totalIdleSeconds: Long?,
)

/** Sums the COMPLETED trips; each total counts only the trips that carried that figure (an in-progress trip is never counted). */
fun tripTotals(trips: List<TripSummary>): TripTotals {
    val done = trips.filter { !it.isInProgress }
    val km = done.mapNotNull { it.distanceKm }
    val secs = done.mapNotNull { it.durationSeconds }
    val scores = done.mapNotNull { it.drivingScore?.overall }
    val idle = done.mapNotNull { it.idleSeconds }
    return TripTotals(
        trips = done.size,
        totalKm = km.takeIf { it.isNotEmpty() }?.sum(),
        tripsWithDistance = km.size,
        totalSeconds = secs.takeIf { it.isNotEmpty() }?.sum(),
        tripsWithDuration = secs.size,
        averageScore = scores.takeIf { it.isNotEmpty() }?.average(),
        scoredTrips = scores.size,
        totalIdleSeconds = idle.takeIf { it.isNotEmpty() }?.sum(),
    )
}

// ---------------------------------------------------------------------- odometer

/**
 * The CURRENT odometer the vehicle publishes, in km — or null when it publishes none, or the last
 * reading is stale. A maintenance distance is judged only against a current reading.
 */
fun currentOdometerKm(readings: Map<String, MetricValue>, now: Instant): Double? {
    val success = readings[MetricIds.ODOMETER] as? MetricValue.Success ?: return null
    if (isStale(success.timestamp, now)) return null
    return (success.value as? Value.NumberValue)?.v?.takeIf { it >= 0.0 }
}

// ---------------------------------------------------------------------- maintenance form

/** Closed set of form problems; each has its own message resource. */
enum class MaintenanceInputError { NAME_MISSING, NAME_TOO_LONG, NO_INTERVAL, BAD_DISTANCE, BAD_MONTHS, BAD_ODOMETER }

/** The maintenance form, parsed: either a valid entry or the single reason it was refused. */
sealed interface MaintenanceInput {
    data class Valid(val name: String, val intervalKm: Double?, val intervalMonths: Int?, val lastServiceKm: Double?) : MaintenanceInput
    data class Invalid(val error: MaintenanceInputError) : MaintenanceInput
}

/**
 * Parses the form. Numbers use digits with an optional decimal point (commas and spaces are
 * accepted as thousands separators); a blank field means "not given". Out-of-range values are
 * rejected, never clamped.
 */
fun parseMaintenanceInput(name: String, intervalKm: String, intervalMonths: String, lastServiceKm: String): MaintenanceInput {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return MaintenanceInput.Invalid(MaintenanceInputError.NAME_MISSING)
    if (trimmed.length > MaintenanceItem.MAX_NAME_LENGTH) return MaintenanceInput.Invalid(MaintenanceInputError.NAME_TOO_LONG)
    val km = parseNumber(intervalKm) ?: return MaintenanceInput.Invalid(MaintenanceInputError.BAD_DISTANCE)
    val months = parseNumber(intervalMonths) ?: return MaintenanceInput.Invalid(MaintenanceInputError.BAD_MONTHS)
    val last = parseNumber(lastServiceKm) ?: return MaintenanceInput.Invalid(MaintenanceInputError.BAD_ODOMETER)
    val kmValue = km.value
    val monthsValue = months.value
    if (kmValue != null && (kmValue <= 0.0 || kmValue > MAX_INTERVAL_KM)) return MaintenanceInput.Invalid(MaintenanceInputError.BAD_DISTANCE)
    if (monthsValue != null && (monthsValue % 1.0 != 0.0 || monthsValue < 1.0 || monthsValue > MaintenanceItem.MAX_INTERVAL_MONTHS)) {
        return MaintenanceInput.Invalid(MaintenanceInputError.BAD_MONTHS)
    }
    if (last.value != null && (last.value < 0.0 || last.value > MAX_ODOMETER_KM)) return MaintenanceInput.Invalid(MaintenanceInputError.BAD_ODOMETER)
    if (kmValue == null && monthsValue == null) return MaintenanceInput.Invalid(MaintenanceInputError.NO_INTERVAL)
    return MaintenanceInput.Valid(trimmed, kmValue, monthsValue?.toInt(), last.value)
}

/** A parsed optional number: `value == null` means the field was blank; a null wrapper means malformed. */
private data class Parsed(val value: Double?)

private fun parseNumber(text: String): Parsed? {
    val cleaned = text.trim().replace(",", "").replace(" ", "")
    if (cleaned.isEmpty()) return Parsed(null)
    if (!Regex("""\d+(\.\d+)?""").matches(cleaned)) return null
    return Parsed(cleaned.toDouble())
}

const val MAX_INTERVAL_KM: Double = 200_000.0
const val MAX_ODOMETER_KM: Double = 2_000_000.0
