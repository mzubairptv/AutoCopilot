package com.aurocopilot.app

import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.SlmBinding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * P13/P14 (ADR-060, ADR-061): the config seams' closed-enum contract.
 *
 * The shell passes the STRING its build produced, because the shell's production sources may
 * not name a transport (two member names contain a token the release-shell boundary guard
 * forbids — ADR-046 D8). That makes this parser the boundary between a build fact and a
 * runtime transport, so it is tested for the one property that matters: a name that is not a
 * member is REJECTED, never coerced to a working default (spec §0's closed-enum rule, and the
 * fail-open shape this platform bans everywhere else).
 */
class TransportBindingParseTest {

    @Test
    fun `every slm transport name round-trips`() {
        SlmBinding.entries.forEach { binding ->
            assertEquals(binding, SlmBinding.parseWire(binding.name), "round trip for ${binding.name}")
        }
    }

    @Test
    fun `every asr transport name round-trips`() {
        AsrBinding.entries.forEach { binding ->
            assertEquals(binding, AsrBinding.parseWire(binding.name), "round trip for ${binding.name}")
        }
    }

    @Test
    fun `an unknown transport is rejected rather than aliased to a default`() {
        // The seductive failure these pin against: `parseWire("FAKEISH") ?: FAKE` reads as
        // defensive and is actually a misconfigured release artifact quietly running the
        // deterministic fake. Every one of these must throw instead.
        assertFailsWith<IllegalArgumentException> { SlmBinding.parseWire("FAKEISH") }
        assertFailsWith<IllegalArgumentException> { SlmBinding.parseWire("llama-server") }
        assertFailsWith<IllegalArgumentException> { SlmBinding.parseWire("") }
        assertFailsWith<IllegalArgumentException> { AsrBinding.parseWire("LOCAL") }
        assertFailsWith<IllegalArgumentException> { AsrBinding.parseWire("fake") }
        assertFailsWith<IllegalArgumentException> { AsrBinding.parseWire("") }
    }

    @Test
    fun `the failure names the value it rejected`() {
        val failure = assertFailsWith<IllegalArgumentException> { SlmBinding.parseWire("NOPE") }
        assertEquals(true, failure.message!!.contains("NOPE"), "the message names the bad value: ${failure.message}")
    }
}
