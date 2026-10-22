package com.aurocopilot.ui.analytics

/**
 * EV unit conversions as NAMED, unit-labelled steps (ADR-083 Rung 2, ACR-070 ACR-E): every
 * unit conversion between the raw AOSP unit the bindings carry (Wh, mW) and a display unit
 * happens here, once, with its own test — never inline in a card, and never built from a
 * compile-time capacity constant (the AndroidAutomotive `MAX_WH` defect: capacity is a
 * RUNTIME read, the hardcoded number is at most a named fallback — here, not even that:
 * `batteryPercent` REFUSES to divide by anything but a caller-provided capacity).
 */
object EvUnits {

    /** Wh -> kWh (AndroidAutomotive's WH_TO_KWH = 1000, kept as the named step). */
    fun wattHoursToKilowattHours(wattHours: Double): Double = wattHours / 1_000.0

    /**
     * mW -> kW, SIGN-PRESERVING: the instantaneous charge-rate property is sign-aware and
     * a negative rate is DISCHARGING (never displayed as charging speed — the caller
     * branches on the sign, the conversion never abs() it away).
     */
    fun milliwattsToKilowatts(milliwatts: Double): Double = milliwatts / 1_000_000.0

    /** A negative converted rate is a discharging battery, in the raw mW domain. */
    fun isDischarging(chargeRateMilliwatts: Double): Boolean = chargeRateMilliwatts < 0.0

    /**
     * Battery percentage from the RUNTIME capacity (Wh, out of `INFO_EV_BATTERY_CAPACITY`),
     * never from a compile-time constant. Fails closed: a capacity that is not a positive
     * finite number (0, negative, NaN) is a typed fail-closed rejection — the
     * caller renders "unavailable", never a fabricated percentage from a guessed divisor.
     */
    fun batteryPercent(batteryLevelWattHours: Double, capacityWattHoursWhenNew: Double): Int {
        require(
            capacityWattHoursWhenNew.isFinite() && capacityWattHoursWhenNew > 0.0,
        ) {
            "batteryPercent requires a positive runtime capacity (got $capacityWattHoursWhenNew) — " +
                "refusing to divide by a non-capacity (the MAX_WH smell, corrected)"
        }
        require(batteryLevelWattHours.isFinite()) {
            "batteryPercent requires a finite battery level (got $batteryLevelWattHours)"
        }
        // ADR-094 (amends ADR-084 D4): one rule with the analytics provider — a level below zero
        // or above the vehicle's own capacity (beyond a 0.5-point band) is REFUSED, never clamped
        // into a plausible 0 % or 100 %. Clamping turned a data fault into a confident reading.
        require(batteryLevelWattHours >= 0.0) { "batteryPercent refuses a negative battery level" }
        val raw = batteryLevelWattHours * 100.0 / capacityWattHoursWhenNew
        require(raw <= 100.5) { "batteryPercent refuses a level above the vehicle's own capacity" }
        return raw.coerceAtMost(100.0).toInt()
    }
}
