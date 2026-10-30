package com.aurocopilot.domain.analytics

/**
 * ACR-O1 (ADR-086, ADR-091): the byte-stream seam to an ELM327-class OBD-II adapter. One call is one
 * command line out and the adapter's reply back (everything before its `>` prompt). The Bluetooth
 * RFCOMM implementation lives in `:aaos-shell` (it needs the Android SDK); the read-only source and
 * its command policy live in `:vehicle-integration-analytics` and never see Bluetooth.
 */
interface ObdTransport : AutoCloseable {
    /** Sends [command] (no line ending) and returns the reply text. Throws on I/O failure or timeout. */
    fun send(command: String): String
}

/** Opens a transport to the adapter the driver chose, or null when they have chosen none. */
fun interface ObdTransportFactory {
    fun open(): ObdTransport?
}

/** A Bluetooth adapter already paired with the car's head unit, as the driver sees it. */
data class PairedAdapter(val address: String, val name: String)

/**
 * ACR-O1's hard line: the ONLY commands this app may send. A fixed set of `AT` configuration
 * commands and the read-only OBD modes 01–03 (current data, freeze frame, stored codes). Mode 04
 * (clear codes) and every higher mode — anything that could change the car — is refused before a
 * byte is written. A write needs its own ACR naming it and why it is not safety-critical.
 */
object ObdCommandPolicy {
    /** Reset, echo off, linefeeds off, spaces off, headers off, automatic protocol. */
    val SETUP: List<String> = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")

    /** Read stored diagnostic trouble codes (mode 03). */
    const val READ_STORED_CODES: String = "03"

    /** ACR-D2 (ADR-119): read PENDING trouble codes (mode 07) — detected once, not yet confirmed. */
    const val READ_PENDING_CODES: String = "07"

    /** ACR-D2: the vehicle identification number (mode 09 PID 02). */
    const val READ_VIN: String = "0902"

    /** ACR-D2: the adapter's own reading of the voltage at its OBD pin 16 (an AT query, read-only). */
    const val READ_ADAPTER_VOLTAGE: String = "ATRV"

    private val READ_ONLY_OBD = Regex("0[123][0-9A-F]*")

    /**
     * ACR-D2: EXACTLY the commands it added — mode 07 (no data bytes), mode 09 PIDs 00 and 02 only, and
     * ATRV. Nothing else in modes 04-0A, and no other AT command, is ever allowed.
     */
    private val ACR_D2_READS: Set<String> = setOf(READ_PENDING_CODES, "0900", READ_VIN, READ_ADAPTER_VOLTAGE)

    fun isAllowed(command: String): Boolean =
        command in SETUP || READ_ONLY_OBD.matches(command) || command in ACR_D2_READS

    fun requireAllowed(command: String): String {
        if (!isAllowed(command)) throw ObdCommandRefusedException()
        return command
    }
}

/**
 * ADR-110: the one ELM327 reply cleaner. An adapter reply as its lines: upper-case, the "SEARCHING..."
 * protocol-search notice removed, split at line breaks and the `>` prompt, spaces removed, blank lines
 * dropped. Every decoder reads replies through this — the analytics modules' and, since ACR-P1
 * (ADR-116), the live adapter's `PidDecoder` in `:vehicle-integration` too.
 */
object ObdReply {
    fun lines(reply: String): List<String> = reply.uppercase()
        .replace("SEARCHING...", "")
        .split('\r', '\n', '>')
        .map { it.trim().replace(" ", "") }
        .filter { it.isNotEmpty() }
}

/** A command outside [ObdCommandPolicy] was attempted — a structural defect, never an adapter problem. */
class ObdCommandRefusedException : IllegalArgumentException(
    "OBD command refused: only AT setup, read-only modes 01-03, mode 07, mode 09 PIDs 00/02 and ATRV may be sent",
)

/**
 * ACR-D2 (ADR-119): the vehicle identification number, validated before it is ever shown. A value that
 * is not exactly 17 characters of the VIN alphabet (no I, O or Q) is not a VIN, and a North American
 * VIN (first character 1-5) must pass its check digit. Shown MASKED; never stored by this rung.
 */
object Vin {
    private val ALPHABET = Regex("[A-HJ-NPR-Z0-9]{17}")
    private val WEIGHTS = intArrayOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)

    private fun value(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        'A', 'J' -> 1
        'B', 'K', 'S' -> 2
        'C', 'L', 'T' -> 3
        'D', 'M', 'U' -> 4
        'E', 'N', 'V' -> 5
        'F', 'W' -> 6
        'G', 'P', 'X' -> 7
        'H', 'Y' -> 8
        'R', 'Z' -> 9
        else -> -1
    }

    /** The VIN when [candidate] is a valid one, else null — never a partial or repaired value. */
    fun validated(candidate: String): String? {
        if (!ALPHABET.matches(candidate)) return null
        if (candidate[0] in '1'..'5') {
            val sum = candidate.indices.sumOf { value(candidate[it]) * WEIGHTS[it] }
            val check = sum % 11
            val expected = if (check == 10) 'X' else '0' + check
            if (candidate[8] != expected) return null
        }
        return candidate
    }

    /** The manufacturer code and the last four characters; everything between is masked. */
    fun masked(vin: String): String = vin.take(3) + "*".repeat(vin.length - 7) + vin.takeLast(4)
}

/**
 * A transport that cannot send anything outside [ObdCommandPolicy] — the source wraps every adapter
 * in it, and the shell's Bluetooth transport ALSO checks the policy itself (defence in depth: a
 * future caller cannot bypass it by holding the raw transport).
 */
class PolicedObdTransport(private val inner: ObdTransport) : ObdTransport {
    override fun send(command: String): String = inner.send(ObdCommandPolicy.requireAllowed(command))
    override fun close() = inner.close()
}
