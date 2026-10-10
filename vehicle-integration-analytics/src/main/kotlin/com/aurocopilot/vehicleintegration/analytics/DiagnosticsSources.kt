package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsSource
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant

/**
 * OBD-UI plan P4: the platform binding's diagnostics. App-level Android Automotive exposes no
 * stored-code API (`CarDiagnosticManager` is system-only), so this source always says so — it never
 * returns an empty code list, which would read as "no faults".
 */
object PlatformDiagnosticsSource : DiagnosticsSource {
    override fun readDiagnostics(): DiagnosticsReading =
        DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API)
}

/**
 * OBD-UI plan P4: the simulator's diagnostics — a fixed DEMO scenario, always reported with origin
 * SIMULATED, so the diagnostics surface is demonstrable without hardware.
 *
 * The demo codes are deliberately MANUFACTURER-SPECIFIC (second character 1): such codes have no
 * generic meaning, so a demo code cannot be looked up and mistaken for a real diagnosis of anything.
 */
class ScriptedDiagnosticsSource(
    private val clock: () -> Instant = { Instant.now() },
    private val codes: List<TroubleCode> = DEMO_CODES,
) : DiagnosticsSource {

    init {
        require(codes.all { it.isManufacturerSpecific }) { "demo codes must be manufacturer-specific" }
    }

    override fun readDiagnostics(): DiagnosticsReading =
        DiagnosticsReading.Codes(codes = codes, origin = VehicleDataOrigin.SIMULATED, timestamp = clock())

    companion object {
        val DEMO_CODES: List<TroubleCode> = listOf(TroubleCode("P1001"), TroubleCode("B1002"), TroubleCode("U1003"))
    }
}
