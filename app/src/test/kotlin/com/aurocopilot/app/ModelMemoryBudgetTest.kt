package com.aurocopilot.app

import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.app.engine.DeviceMemory
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.InProcessGgufInference.Availability
import com.aurocopilot.app.engine.ModelMemoryBudget
import com.aurocopilot.app.engine.NativeGgufEngine
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.Language
import com.aurocopilot.tooling.CommandResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ADR-134: a model that does not fit is refused before it can cost the app, the refusal says so, it is not sticky, and
 * nothing that needs no model is affected. The engine itself runs only on a device: these drive its fail-closed logic.
 */
class ModelMemoryBudgetTest {

    private val mb = 1024L * 1024L

    private class FakeNative : NativeGgufEngine {
        var loads = 0
        override fun isAvailable() = true
        override fun load(modelPath: String, contextTokens: Int, threads: Int): Long { loads++; return 7 }
        override fun complete(handle: Long, system: String, user: String, jsonSchema: String, maxTokens: Int): String? = "{}"
        override fun free(handle: Long) = Unit
    }

    private fun modelFile(bytes: Int = 1024): Path = Files.createTempFile("model", ".gguf").also { Files.write(it, ByteArray(bytes)) }

    @Test
    fun `the file and the engine must both fit above Android's reclaim level`() {
        val memory = DeviceMemory(availableBytes = 2000 * mb, lowMemoryThresholdBytes = 200 * mb)
        assertTrue(ModelMemoryBudget.fits(1500 * mb, memory, overheadBytes = 300 * mb), "exactly fits")
        assertFalse(ModelMemoryBudget.fits(1500 * mb + 1, memory, overheadBytes = 300 * mb), "one byte over")
        assertFalse(ModelMemoryBudget.fits(1500 * mb, memory.copy(lowMemoryThresholdBytes = 201 * mb), overheadBytes = 300 * mb))
        assertFalse(ModelMemoryBudget.fits(1500 * mb, memory, overheadBytes = 301 * mb))
    }

    @Test
    fun `an impossible reading never admits, and no large value overflows into an admission`() {
        val memory = DeviceMemory(4000 * mb, 200 * mb)
        assertFalse(ModelMemoryBudget.fits(-1, memory))
        assertFalse(ModelMemoryBudget.fits(1, DeviceMemory(-1, 0)))
        assertFalse(ModelMemoryBudget.fits(1, DeviceMemory(4000 * mb, -1)))
        assertFalse(ModelMemoryBudget.fits(Long.MAX_VALUE, memory))
        assertFalse(ModelMemoryBudget.fits(Long.MAX_VALUE, DeviceMemory(Long.MAX_VALUE, Long.MAX_VALUE)))
    }

    @Test
    fun `refused for now, with nothing loaded, and the next turn asks again`() {
        val native = FakeNative()
        var free = 100 * mb
        val engine = InProcessGgufInference(modelFile(), native = native, memoryProbe = { DeviceMemory(free, 0) })
        assertEquals(Availability.NOT_ENOUGH_MEMORY, engine.availability())
        val refused = assertFailsWith<IllegalStateException> { engine.run("x") }
        assertTrue("not enough free memory" in refused.message.orEmpty(), refused.message)
        assertEquals(0, native.loads)
        assertEquals(Availability.NOT_ENOUGH_MEMORY, engine.availability(), "a refusal is not recorded as a failed load")

        free = 4000 * mb
        assertEquals(Availability.NOT_LOADED, engine.availability())
        assertEquals("{}", engine.run("x"))
        assertEquals(1, native.loads)
        assertEquals(Availability.READY, engine.availability())
    }

    @Test
    fun `once loaded the probe is not asked again, because the memory is already spent`() {
        var asked = 0
        val engine = InProcessGgufInference(modelFile(), native = FakeNative(), memoryProbe = { asked++; DeviceMemory(4000 * mb, 0) })
        engine.run("x")
        val after = asked
        engine.run("y")
        assertEquals(Availability.READY, engine.availability())
        assertEquals(after, asked)
    }

    @Test
    fun `a probe that cannot answer has not shown the model fits`() {
        val native = FakeNative()
        val engine = InProcessGgufInference(modelFile(), native = native, memoryProbe = { error("no answer") })
        assertEquals(Availability.NOT_ENOUGH_MEMORY, engine.availability())
        assertFailsWith<IllegalStateException> { engine.run("x") }
        assertEquals(0, native.loads)
    }

    @Test
    fun `an absent file is still reported as absent, not as a memory problem`() {
        val engine = InProcessGgufInference(
            Files.createTempDirectory("m").resolve("none.gguf"),
            native = FakeNative(),
            memoryProbe = { DeviceMemory(0, 0) },
        )
        assertEquals(Availability.MODEL_FILE_ABSENT, engine.availability())
    }

    @Test
    fun `with no probe it loads without asking, as the measurements must`() {
        val native = FakeNative()
        assertEquals("{}", InProcessGgufInference(modelFile(), native = native).run("x"))
        assertEquals(1, native.loads)
    }

    @Test
    fun `the status names the memory problem, apart from every other absence`() {
        assertEquals(ModelStatus.ON_DEVICE_NOT_ENOUGH_MEMORY, modelStatusFor(Availability.NOT_ENOUGH_MEMORY))
        assertEquals(ModelStatus.ON_DEVICE_UNAVAILABLE, modelStatusFor(Availability.LOAD_FAILED))
        val distinct = listOf(Availability.READY, Availability.NOT_LOADED, Availability.MODEL_FILE_ABSENT, Availability.NATIVE_ENGINE_ABSENT, Availability.NOT_ENOUGH_MEMORY)
        assertEquals(distinct.size, distinct.map(::modelStatusFor).toSet().size)
    }

    /** The point of the rung: the driver keeps what needs no model. A turn that needs it is a stated turn, not a crash. */
    @Test
    fun `on a device too small for the model closed turns still work`() {
        val dir = Files.createTempDirectory("models")
        Files.write(dir.resolve("big.gguf"), ByteArray(1024))
        val g = AuroCopilotGraph(
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = dir,
            slmModelFile = "big.gguf",
            modelMemoryProbe = { DeviceMemory(1 * mb, 0) },
            modelScript = emptyMap(),
        )
        try {
            val command = g.textTurns.process(g.textTurns.openSession(), "fan 3", Language.EN)
            assertIs<CommandResult.Verified>(command.result, command.response.text)
            assertEquals(TurnDecider.RULE_PARSER, command.decidedBy)
            val question = g.textTurns.process(g.textTurns.openSession(), "what is the volume", Language.EN)
            assertEquals(TurnDecider.RULE_PARSER, question.decidedBy)
            // A turn that does need the model fails as a stated turn, never a crash.
            val open = g.textTurns.process(g.textTurns.openSession(), "make it comfortable", Language.EN)
            assertTrue(open.response.text.isNotBlank())
            assertEquals(null, open.result)
        } finally {
            g.close()
        }
    }
}
