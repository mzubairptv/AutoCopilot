package com.aurocopilot.domain.analytics

import java.time.Instant

/**
 * OBD-UI plan P4: the diagnostics read model and its port.
 *
 * What a source may say is deliberately narrow: a set of five-character trouble codes, where they
 * came from, and when — or a stated reason it has none. A code's MEANING is not part of this model:
 * meanings must come from an authoritative source (SAE J2012 is licensed; plan J-4), and until one
 * is supplied the shell explains only a code's STRUCTURE, from the knowledge base.
 *
 * Read-only by design: nothing here clears, resets or writes a code, and no tool reaches it.
 */
data class TroubleCode(val code: String) {
    init {
        require(TROUBLE_CODE_PATTERN.matches(code)) { "not a five-character trouble code: '$code'" }
    }

    /** The system the first character names. */
    val system: DtcSystem get() = DtcSystem.entries.first { it.letter == code[0] }

    /** True for a code a manufacturer defines (second character 1) — its meaning differs per maker. */
    val isManufacturerSpecific: Boolean get() = code[1] == '1'
}

/** The closed system set of a trouble code's first character. */
enum class DtcSystem(val letter: Char) {
    POWERTRAIN('P'),
    BODY('B'),
    CHASSIS('C'),
    NETWORK('U'),
}

/** `[PBCU][0-3][0-9A-F]{3}` — the SAE J2012 / ISO 15031-6 code shape. */
val TROUBLE_CODE_PATTERN: Regex = Regex("[PBCU][0-3][0-9A-F]{3}")

/** Why a source reports no codes at all (distinct from "no codes stored"). Closed set. */
enum class DiagnosticsUnavailableReason {
    /** The platform gives ordinary apps no access to stored codes (true of app-level AAOS). */
    NO_APP_LEVEL_API,

    /** ACR-O1: the chosen OBD-II adapter could not be reached (off, out of range, not paired any more). */
    OBD_ADAPTER_UNREACHABLE,

    /** ACR-O1: the app may not use Bluetooth (the driver has not allowed BLUETOOTH_CONNECT). */
    OBD_PERMISSION_NEEDED,

    /**
     * ACR-O1: the adapter answered but the CAR did not (`NO DATA`, or nothing at all). Deliberately
     * NOT "no codes": some cars say NO DATA when they will not answer, and the app cannot tell.
     */
    OBD_NO_RESPONSE,

    /** ACR-O1: the reply could not be read in full — never a partial list presented as the codes. */
    OBD_UNREADABLE_RESPONSE,
}

/** One diagnostics answer. */
sealed interface DiagnosticsReading {
    /** The source's codes — possibly empty, which means "none stored", not "unknown". */
    data class Codes(
        val codes: List<TroubleCode>,
        val origin: VehicleDataOrigin,
        val timestamp: Instant,
        /**
         * ACR-D2 (ADR-119): PENDING codes (mode 07) — detected once, not yet confirmed by the car.
         * Null = not read or unreadable (never "none"); empty = the car answered with none pending.
         */
        val pendingCodes: List<TroubleCode>? = null,
        /** ACR-D2: the validated VIN (mode 09 PID 02), or null when the car did not give a valid one. */
        val vin: String? = null,
    ) : DiagnosticsReading {
        /** Guardian F3: a reading that reaches a log or an error message never carries the full VIN. */
        override fun toString(): String =
            "Codes(codes=$codes, origin=$origin, timestamp=$timestamp, pendingCodes=$pendingCodes, vin=${vin?.let(Vin::masked)})"
    }

    /** The source cannot report codes at all; the reason is stated, never a clean bill of health. */
    data class NotAvailable(val reason: DiagnosticsUnavailableReason) : DiagnosticsReading

    /** EV telemetry read from the vehicle layer (per ACR-E). May report battery level,
     * charge port status, capacity, and instantaneous charge rate. */
    data class EvTelemetry(
        val batteryLevel: MetricValue?,
        val chargePortConnected: MetricValue?,
        val batteryCapacity: MetricValue?,
        val instantaneousChargeRate: MetricValue?,
        val timestamp: Instant,
    ) : DiagnosticsReading
}

/** The port a vehicle binding provides for diagnostics. */
fun interface DiagnosticsSource {
    fun readDiagnostics(): DiagnosticsReading
}
