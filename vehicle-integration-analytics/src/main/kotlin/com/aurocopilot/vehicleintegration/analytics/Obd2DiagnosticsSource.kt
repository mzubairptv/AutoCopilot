package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.ObdReply
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.ObdTransportFactory
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/** The outcome of decoding a mode-03 reply. */
sealed interface Mode03Result {
    data class Codes(val codes: List<TroubleCode>) : Mode03Result
    data class Unreadable(val reason: DiagnosticsUnavailableReason) : Mode03Result
}

/**
 * Decodes an ELM327 mode-03 reply. Fail-closed: anything it cannot read in full is UNREADABLE —
 * never a partial list presented as the car's codes, and never "no codes" for a car that did not
 * answer (`NO DATA` is "no response", because some ECUs say it when they have codes they will not
 * send and others when they are not listening — the app cannot tell, so it does not claim clean).
 */
object Mode03Decoder {
    private val ERRORS = listOf("?", "UNABLE TO CONNECT", "ERROR", "STOPPED", "BUFFER FULL", "BUS BUSY", "FB ERROR", "DATA ERROR")

    /**
     * [responsePrefix] is the mode's positive-response byte: `43` for stored codes (mode 03), `47` for
     * pending codes (mode 07, ACR-D2) — the reply layout is the same, and so is every fail-closed rule.
     */
    fun decode(reply: String, responsePrefix: String = "43"): Mode03Result {
        val raw = ObdReply.lines(reply)
        val lines = isoTpMessage(raw)?.let { listOf(it) }
            // A single-frame CAN line may still carry a "0:" frame index — the index, not data.
            ?: raw.map { it.substringAfter(':') }
        if (lines.isEmpty()) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE)
        if (lines.any { it == "NODATA" }) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_NO_RESPONSE)
        if (lines.any { line -> ERRORS.any { line.contains(it.replace(" ", "")) } }) {
            return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
        }
        val codes = mutableListOf<TroubleCode>()
        for (line in lines) {
            if (!line.startsWith(responsePrefix) || line.length % 2 != 0 || line.any { it !in HEX }) {
                return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
            }
            val bytes = line.drop(2).chunked(2)
            val pairs = if (bytes.size % 2 == 1) {
                // CAN (ISO 15765): a count byte, then exactly that many code pairs.
                val count = bytes.first().toInt(16)
                val rest = bytes.drop(1)
                if (rest.size != count * 2) return Mode03Result.Unreadable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
                rest.chunked(2)
            } else {
                // Pre-CAN protocols: three pairs per frame, padded with 0000.
                bytes.chunked(2).filterNot { it == listOf("00", "00") }
            }
            for (pair in pairs) codes += decodePair(pair[0].toInt(16), pair[1].toInt(16))
        }
        return Mode03Result.Codes(codes.distinct())
    }

    /**
     * ISO 15765-2 (ISO-TP) multi-frame reply, as the ELM327 prints it with headers off: a 3-hex-digit
     * BYTE COUNT line, then frames "0:", "1:", … whose data runs on without the `43` prefix. A car with
     * three or more stored codes answers this way. Reassembled in frame order and cut to the count;
     * null when [lines] are not that shape (a missing or out-of-order frame, or too few bytes, makes
     * the caller's strict checks fail — never a partial list).
     */
    internal fun isoTpMessage(lines: List<String>): String? {
        if (lines.size < 2 || !BYTE_COUNT.matches(lines.first())) return null
        val frames = lines.drop(1)
        if (frames.any { !FRAME.matches(it) }) return null
        val indices = frames.map { it.substringBefore(':').toInt(16) }
        if (indices != indices.indices.map { it % 16 }) return null
        val count = lines.first().toInt(16)
        val data = frames.joinToString("") { it.substringAfter(':') }
        if (data.length < count * 2) return null
        return data.take(count * 2)
    }

    private val BYTE_COUNT = Regex("[0-9A-F]{3}")
    private val FRAME = Regex("[0-9A-F]:[0-9A-F]+")

    /** Two bytes → `[PCBU][0-3][0-F]{3}` (SAE J2012 bit layout). */
    fun decodePair(a: Int, b: Int): TroubleCode {
        val system = "PCBU"[(a shr 6) and 0x3]
        val digit = (a shr 4) and 0x3
        val third = (a and 0x0F).toString(16).uppercase()
        return TroubleCode("$system$digit$third${"%02X".format(b)}")
    }

    private const val HEX = "0123456789ABCDEF"
}

/**
 * ACR-O1: stored trouble codes from an OBD-II adapter, READ-ONLY. [readDiagnostics] never touches
 * the adapter — the analytics UI state reads it synchronously — it serves the last reading;
 * [refresh] does the Bluetooth I/O and must be called off the main thread. With no adapter
 * configured it answers exactly what [fallback] (the platform source) answers, so a build without
 * an adapter behaves as it always did.
 */
class Obd2DiagnosticsSource(
    private val adapters: ObdTransportFactory,
    private val fallback: DiagnosticsSource,
    private val clock: () -> Instant = { Instant.now() },
) : DiagnosticsSource {

    @Volatile private var last: DiagnosticsReading? = null

    override fun readDiagnostics(): DiagnosticsReading = last ?: fallback.readDiagnostics()

    /** Reads the stored codes now (blocking I/O). Returns and keeps the new reading. */
    fun refresh(): DiagnosticsReading {
        val reading = readNow()
        last = reading
        return reading
    }

    /** Forget the last reading (the driver removed the adapter); the fallback answers again. */
    fun forget() {
        last = null
    }

    private fun readNow(): DiagnosticsReading {
        val transport = try {
            adapters.open() ?: return fallback.readDiagnostics()
        } catch (e: SecurityException) {
            return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED)
        } catch (e: Exception) {
            return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE)
        }
        return try {
            PolicedObdTransport(transport).use { obd ->
                for (command in ObdCommandPolicy.SETUP) {
                    if (obd.send(command).contains('?')) {
                        return DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_UNREADABLE_RESPONSE)
                    }
                }
                when (val decoded = Mode03Decoder.decode(obd.send(ObdCommandPolicy.READ_STORED_CODES))) {
                    is Mode03Result.Codes -> DiagnosticsReading.Codes(
                        decoded.codes,
                        VehicleDataOrigin.OBD_ADAPTER,
                        clock(),
                        // ACR-D2 (ADR-119): read in the same session. Either failing costs only itself:
                        // pending stays null ("not read", never "none") and the VIN stays unknown.
                        pendingCodes = readExtra { (Mode03Decoder.decode(obd.send(ObdCommandPolicy.READ_PENDING_CODES), "47") as? Mode03Result.Codes)?.codes },
                        vin = readExtra { VinDecoder.decode(obd.send(ObdCommandPolicy.READ_VIN)) },
                    )
                    is Mode03Result.Unreadable -> DiagnosticsReading.NotAvailable(decoded.reason)
                }
            }
        } catch (e: SecurityException) {
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_PERMISSION_NEEDED)
        } catch (e: com.aurocopilot.domain.analytics.ObdCommandRefusedException) {
            // A POLICY refusal is a structural defect in this source's own command list, not an
            // unreachable adapter — it must be loud, never relabelled as a connection problem.
            throw e
        } catch (e: Exception) {
            DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.OBD_ADAPTER_UNREACHABLE)
        }
    }

    /** An ACR-D2 extra read: its own failure is null, never the stored codes' failure. A policy refusal stays loud. */
    private fun <T> readExtra(read: () -> T?): T? = try {
        read()
    } catch (e: com.aurocopilot.domain.analytics.ObdCommandRefusedException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/**
 * ACR-D2 (ADR-119): the VIN from a mode 09 PID 02 reply, in either form an ELM327 prints with headers
 * off — CAN ISO-TP (a byte count, then `0:` `1:` … frames of `49 02 01` + 17 ASCII bytes) or the pre-CAN
 * five lines `49 02 <seq> <4 bytes>`. Anything else — NO DATA, a missing frame, a wrong length, a
 * character outside the VIN alphabet or a failed check digit — is null, never a partial VIN.
 */
object VinDecoder {
    fun decode(reply: String): String? {
        val lines = ObdReply.lines(reply)
        if (lines.isEmpty() || lines.any { it == "NODATA" || '?' in it }) return null
        val hex = Mode03Decoder.isoTpMessage(lines)?.let(::canPayload) ?: legacyPayload(lines) ?: return null
        if (hex.length % 2 != 0 || hex.any { it !in "0123456789ABCDEF" }) return null
        val text = hex.chunked(2).map { it.toInt(16) }.dropWhile { it == 0 }.map { it.toChar() }.joinToString("")
        return com.aurocopilot.domain.analytics.Vin.validated(text)
    }

    /** `4902` + number-of-items byte + the VIN bytes. */
    private fun canPayload(message: String): String? =
        if (message.startsWith("4902") && message.length >= 6) message.substring(6) else null

    /** Five `4902 <seq> <4 bytes>` lines in sequence order 1..5. */
    private fun legacyPayload(lines: List<String>): String? {
        val frames = lines.map { it.substringAfter(':') }
        if (frames.isEmpty() || frames.any { !it.startsWith("4902") || it.length != 14 }) return null
        val bySeq = frames.associateBy { it.substring(4, 6).toInt(16) }
        if (bySeq.keys != (1..frames.size).toSet()) return null
        return (1..frames.size).joinToString("") { bySeq.getValue(it).substring(6) }
    }
}
