package com.aurocopilot.aaos

import com.aurocopilot.domain.analytics.VehicleDataOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR-131: the launch card names only what this build's vehicle binding can do. */
class FirstRunLinesTest {

    @Test
    fun `a platform build does not promise audio and does not promise climate outright`() {
        val lines = firstRunLines(VehicleDataOrigin.PLATFORM)
        assertFalse(R.string.shell_first_run_audio in lines, "no audio binding exists on AAOS")
        assertFalse(R.string.shell_first_run_climate in lines)
        assertTrue(R.string.shell_first_run_climate_where_allowed in lines)
    }

    @Test
    fun `a head-unit build promises no control`() {
        assertEquals(
            listOf(R.string.shell_first_run_vehicle, R.string.shell_first_run_ask),
            firstRunLines(VehicleDataOrigin.OBD_ADAPTER),
        )
    }

    @Test
    fun `the simulator keeps the whole card and every build answers questions`() {
        val simulated = firstRunLines(VehicleDataOrigin.SIMULATED)
        assertTrue(R.string.shell_first_run_climate in simulated && R.string.shell_first_run_audio in simulated)
        VehicleDataOrigin.entries.forEach { assertTrue(R.string.shell_first_run_ask in firstRunLines(it), "$it") }
    }
}
