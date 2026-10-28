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

    private val READ_ONLY_OBD = Regex("0[123][0-9A-F]*")

    fun isAllowed(command: String): Boolean = command in SETUP || READ_ONLY_OBD.matches(command)

    fun requireAllowed(command: String): String {
        if (!isAllowed(command)) throw ObdCommandRefusedException()
        return command
    }
}

/**
 * ADR-110: the one ELM327 reply cleaner. An adapter reply as its lines: upper-case, the "SEARCHING..."
 * protocol-search notice removed, split at line breaks and the `>` prompt, spaces removed, blank lines
 * dropped. Every decoder in the analytics modules reads replies through this. (`:vehicle-integration`,
 * which cannot depend on this module, keeps `PidDecoder.replyLines`, pinned equal to this by
 * `ObdPolicyParityTest`.)
 */
object ObdReply {
    fun lines(reply: String): List<String> = reply.uppercase()
        .replace("SEARCHING...", "")
        .split('\r', '\n', '>')
        .map { it.trim().replace(" ", "") }
        .filter { it.isNotEmpty() }
}

/** A command outside [ObdCommandPolicy] was attempted — a structural defect, never an adapter problem. */
class ObdCommandRefusedException : IllegalArgumentException("OBD command refused: only AT setup and read-only modes 01-03 may be sent")

/**
 * A transport that cannot send anything outside [ObdCommandPolicy] — the source wraps every adapter
 * in it, and the shell's Bluetooth transport ALSO checks the policy itself (defence in depth: a
 * future caller cannot bypass it by holding the raw transport).
 */
class PolicedObdTransport(private val inner: ObdTransport) : ObdTransport {
    override fun send(command: String): String = inner.send(ObdCommandPolicy.requireAllowed(command))
    override fun close() = inner.close()
}
