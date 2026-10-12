package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.MetricIds
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Deterministic unit handling (Phase 16).
 *
 * ## Why this is code and not a prompt instruction
 *
 * "Convert 62.5 km/h to mph" is a question with one right answer, and a model asked to do it
 * is a source of silent arithmetic drift in a safety-adjacent cockpit. Every conversion the
 * product offers — km/miles, km/h/mph, °C/°F, L/100 km vs km/L, Wh/km — is therefore applied
 * here, in one place, with the factor named next to it. Stored values stay SI; only what a
 * driver reads changes, exactly as the analytics domain requires.
 *
 * ## Two shapes of fuel efficiency
 *
 * L/100 km and km/L are inverses, and getting that backwards is the single most common
 * conversion bug in this domain. Both directions are implemented explicitly rather than by
 * dividing by a flag, so the reciprocal cannot be mis-specified.
 *
 * The choice is explicit per [Units] instance rather than inferred from locale: a driver
 * whose car is measured in imperial units is a preference, and locale is not that preference.
 */
sealed interface Units {

    /**
     * Stable name for this system, used as the stored-preference value.
     *
     * An explicit id rather than a reflected class name: the preference must keep working
     * if either implementation is ever compiled as something the runtime reports anonymously.
     */
    val id: String

    /** The unit this system displays distances in. */
    val distanceUnit: String

    /** The unit this system displays speeds in. */
    val speedUnit: String

    /** The unit this system displays temperatures in. */
    val temperatureUnit: String

    /** The unit this system displays fuel consumption in (lower is better). */
    val fuelEfficiencyUnit: String

    /** km / °C / L per 100 km. The default, and the unit the analytics engine stores in. */
    data object METRIC : Units {
        override val id: String = "METRIC"
        override val distanceUnit: String = "km"
        override val speedUnit: String = "km/h"
        override val temperatureUnit: String = "°C"
        override val fuelEfficiencyUnit: String = "L/100km"

        override fun distanceKmToDisplay(km: Double): Double = km
        override fun distanceDisplayToKm(display: Double): Double = display

        override fun speedKphToDisplay(kph: Double): Double = kph
        override fun speedDisplayToKph(display: Double): Double = display

        override fun celsiusToDisplay(celsius: Double): Double = celsius
        override fun fahrenheitToDisplay(fahrenheit: Double): Double =
            (fahrenheit - 32.0) / 1.8

        override fun fuelPer100KmToDisplay(per100Km: Double): Double = per100Km

        /** L/100 km → km/L. Named so the inversion cannot be applied by accident. */
        fun per100KmToKmPerLitre(per100Km: Double): Double =
            if (per100Km <= 0.0) 0.0 else 100.0 / per100Km

        fun kmPerLitreToPer100Km(kmPerLitre: Double): Double =
            if (kmPerLitre <= 0.0) 0.0 else 100.0 / kmPerLitre
    }

    /** miles / mph / °F / MPG (US). */
    data object IMPERIAL : Units {
        override val id: String = "IMPERIAL"
        override val distanceUnit: String = "mi"
        override val speedUnit: String = "mph"
        override val temperatureUnit: String = "°F"
        override val fuelEfficiencyUnit: String = "mpg"

        override fun distanceKmToDisplay(km: Double): Double = km / MILES_TO_KM
        override fun distanceDisplayToKm(display: Double): Double = display * MILES_TO_KM

        override fun speedKphToDisplay(kph: Double): Double = kph / MILES_TO_KM
        override fun speedDisplayToKph(display: Double): Double = display * MILES_TO_KM

        override fun celsiusToDisplay(celsius: Double): Double = celsius * 1.8 + 32.0
        override fun fahrenheitToDisplay(fahrenheit: Double): Double = fahrenheit

        override fun fuelPer100KmToDisplay(per100Km: Double): Double =
            METRIC.per100KmToKmPerLitre(per100Km) * MILES_TO_KM
    }

    fun distanceKmToDisplay(km: Double): Double
    fun distanceDisplayToKm(display: Double): Double
    fun speedKphToDisplay(kph: Double): Double
    fun speedDisplayToKph(display: Double): Double
    fun celsiusToDisplay(celsius: Double): Double
    fun fahrenheitToDisplay(fahrenheit: Double): Double

    /** L/100 km → the unit this system displays. */
    fun fuelPer100KmToDisplay(per100Km: Double): Double

    /** The display unit for one metric id, or null for a dimensionless/coded signal. */
    fun unitFor(metricId: String): String? = when (metricId) {
        MetricIds.VEHICLE_SPEED -> speedUnit
        MetricIds.AMBIENT_TEMP, MetricIds.COOLANT_TEMP -> temperatureUnit
        MetricIds.ODOMETER -> distanceUnit
        // The vehicle's range arrives in metres and is stated as a distance.
        MetricIds.RANGE_REMAINING -> distanceUnit
        MetricIds.ENGINE_FUEL_RATE -> "L/h"
        // Dimensionless in every unit system: engine speed is revs per minute on both sides
        // of the Atlantic, and fuel level is a fraction of the tank.
        MetricIds.ENGINE_RPM -> "rpm"
        MetricIds.FUEL_LEVEL -> "%"
        // Gear and ignition are CODES, not quantities. Returning null is what keeps them
        // out of the charted/quantified path — a "gear 4" must never read as "4 km/h".
        MetricIds.GEAR_SELECTION, MetricIds.IGNITION_STATE, MetricIds.ENGINE_OIL_LEVEL -> null
        else -> null
    }

    companion object {

        /** The one distance factor, named. 1 mile = 1.609344 km (exact, by definition). */
        const val MILES_TO_KM: Double = 1.609344

        /** m/s → km/h. SI in, display out. */
        const val MPS_TO_KPH: Double = 3.6

        /**
         * Magnitude-banded rounding: whole numbers at/above 100, one decimal at/above 1, two
         * below it. Small-unit signals (fan level, a percentage) keep their precision.
         */
        fun formatNumber(value: Double): String = when {
            abs(value) >= 100.0 -> value.roundToLong().toString()
            abs(value) >= 1.0 -> trimZero(kotlin.math.round(value * 10.0) / 10.0)
            else -> trimZero(kotlin.math.round(value * 100.0) / 100.0)
        }

        private fun trimZero(value: Double): String =
            value.toString().let { if (it.endsWith(".0")) it.dropLast(2) else it }

        /**
         * Every display system, in the order a settings list would show them.
         *
         * Computed rather than stored: a `val` initialised here would run during the
         * interface's companion <clinit>, and on this JVM target the nested data objects'
         * INSTANCE fields are not yet assigned at that point — the list would hold two
         * nulls and every lookup through it would throw. A getter reads them at call time,
         * when they are real.
         */
        val ALL: List<Units> get() = listOf(METRIC, IMPERIAL)

        /** The default when nothing has been chosen or the stored choice is unreadable. */
        val DEFAULT: Units get() = METRIC

        /**
         * Resolves a STORED PREFERENCE name ("METRIC" / "IMPERIAL"), case-insensitively.
         *
         * Unlike a wire enum this does not throw on an unknown value, and the difference is
         * deliberate rather than a slip of the fail-closed rule: spec §0 governs values
         * arriving across a module boundary, and this one is a user's own stored setting.
         * Refusing to display analytics because a setting was renamed under them is a worse
         * failure than speaking in the documented default unit — and the fallback is the
         * unit the platform has always used, not an invented third one.
         */
        fun byName(raw: String?): Units =
            ALL.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: DEFAULT
    }
}