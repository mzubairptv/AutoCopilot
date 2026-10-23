package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiStateMapper
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 22 (ADR-038): the deterministic chain and the L4 durability rung ON THE DEVICE, on the
 * mock vehicle rung.
 *
 * Why the mock rung: the first device proof must have a footprint of Android plus the emulator
 * only (ADR-036 D5). The real-CarService rung is exercised by [ShellOnDeviceProofTest] through the
 * Activity, where the image's permission policy — not this test — decides the outcome; binding it
 * here as well would make every assertion below a statement about that policy. Pinning the vehicle
 * to the mock keeps these tests about the platform: does the frozen chain, the L1 mapping, and the
 * Sprint-20/21 file storage behave on a real Android runtime and a real filesystem.
 *
 * This is also where rung 21's restart claim becomes device-measured rather than JVM-measured: the
 * last test rebuilds a graph over the same directory and asserts the turn comes back.
 */
@RunWith(AndroidJUnit4::class)
class MockRungDeviceTest {

    private val clock = { Instant.parse("2026-09-22T00:00:00Z") }

    private val mapper = UiStateMapper()

    /** The §20 "view" bound, matching what the shell reads for its stored-turn count. */
    private val RECENT_TURN_LIMIT = 500

    private fun newDirectory(): Path =
        Files.createTempDirectory(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),
            "l4-memory-device",
        )

    @Test(timeout = 120_000)
    fun `a full command round-trip runs the frozen chain on the device`() {
        val graph = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = clock)
        val session = graph.textTurns.openSession()

        val outcome = graph.textTurns.process(session, "set the temperature to 24", Language.EN)

        val verified = outcome.result as CommandResult.Verified
        assertEquals(VerificationState.MATCHED, verified.record.state)
        // The mock's write is authoritative for the mock rung, so the observed value is the target.
        val observed = verified.record.observedValue as Value.NumberValue
        assertEquals(24.0, observed.v, 0.0)
    }

    @Test(timeout = 120_000)
    fun `a completed turn maps into the L1 presentation state on the device`() {
        val graph = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = clock)
        val session = graph.textTurns.openSession()

        val outcome = graph.textTurns.process(session, "set the temperature to 24", Language.EN)

        assertTrue(
            "the mock rung must not have been denied — a denial here would be a capability-truth bug",
            graph.adapter is MockVehicleAdapter,
        )
        val state = mapper.map(
            turns = listOf("set the temperature to 24" to outcome.response),
            lastResult = outcome.result,
        )
        val badge = state.lastOutcome
        assertTrue("the mapper must reach a verified outcome", badge is UiCommandOutcome.VerifiedOutcome)
        assertEquals(VerificationState.MATCHED, (badge as UiCommandOutcome.VerifiedOutcome).state)
    }

    /**
     * The fail-closed default, measured on a real filesystem: with every §20 scope revoked, a
     * completed turn must add NOTHING to the durable directory — the claim is about what reached
     * DISK, and this counts files rather than trusting a state object.
     *
     * With one correction learned by running it: the turn IS still held in memory while revoked, and
     * that is not a leak. The gate sits on persistence (ADR-037 D1 — the storage decorator), not on
     * the session's own memory, and reads are deliberately ungated so that a mid-session grant cannot
     * publish a snapshot missing history already on disk (ADR-037's risk table: *"nothing is written
     * while revoked"*). So the honest assertion is the pair below — held in the session, absent from
     * the filesystem — and an assertion that the store is empty would be asserting a design the ADR
     * explicitly rejected.
     *
     * With a second correction, from the rung-27 suite run: "the directory is empty" stopped being
     * the right question the moment ADR-040's encryption landed, because the at-rest CUSTODY
     * material is created when the graph BINDS, not when a turn runs — the old assertion failed on
     * the key file, not on a leaked snapshot. The assertion is now a before/after comparison of the
     * directory's file set, which states the claim exactly: the TURN added nothing. It also stays
     * true under either custody binding (the plain key file or the Keystore-wrapped blob), so it
     * cannot drift with ADR-040 D3's custody half.
     */
    @Test(timeout = 120_000)
    fun `a revoked scope writes nothing to the device filesystem`() {
        val directory = newDirectory()
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = clock,
            memoryDirectory = directory,
        )
        val session = graph.textTurns.openSession()

        // What the bind already put on disk (custody material, ADR-040) is the baseline.
        val before = directoryFileNames(directory)

        graph.textTurns.process(session, "set the temperature to 24", Language.EN)

        // Held in the session (both speakers), and yet:
        assertEquals(2, graph.conversationStore.recentTurns(limit = RECENT_TURN_LIMIT).size)
        assertEquals(
            "a revoked turn must not add or remove anything in the durable directory",
            before,
            directoryFileNames(directory),
        )
    }

    /** The durable directory's file set, sorted — the before/after unit of the revoked test. */
    private fun directoryFileNames(directory: Path): List<String> =
        Files.list(directory).use { stream ->
            // Collectors, not Stream.toList(): that is API 34+, and this suite also runs on the
            // Android 12+ head-unit build (ADR-101).
            stream.map { it.fileName.toString() }.sorted().collect(java.util.stream.Collectors.toList())
        }

    /**
     * The durability rung end to end on-device: grant the conversation scope, run a turn, and a
     * freshly built graph over the SAME directory must read the turn back. This is the restart the
     * shell performs, minus the process boundary.
     */
    @Test(timeout = 120_000)
    fun `a granted conversation scope persists a turn that a rebuilt graph reads back`() {
        val directory = newDirectory()
        val persistence = MemoryPersistenceSettings().apply {
            setAllowed(MemoryStoreId.CONVERSATION, true)
        }

        val first = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = clock,
            memoryDirectory = directory,
            memoryPersistence = persistence,
        )
        val session = first.textTurns.openSession()
        first.textTurns.process(session, "set the temperature to 24", Language.EN)
        // Both speakers, as §12 requires: the utterance and the reply.
        val recorded = first.conversationStore.turnsForSession(session)
        assertEquals(2, recorded.size)
        assertEquals("set the temperature to 24", recorded.first().text)

        // A brand-new graph over the same directory — the app-restart shape.
        val restarted = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = clock,
            memoryDirectory = directory,
            memoryPersistence = persistence,
        )
        // What the live graph held is what the rebuilt one reads back, text for text. Asserting a
        // hand-written expected list instead is how this test first failed: the session records
        // BOTH speakers, so the reply comes back too. Comparing against the live store cannot drift
        // from the recording rule the way a literal can.
        assertEquals(
            recorded.map { it.text },
            restarted.conversationStore.turnsForSession(session).map { it.text },
        )
    }
}
