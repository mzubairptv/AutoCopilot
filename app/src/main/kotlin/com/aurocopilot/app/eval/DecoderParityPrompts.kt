package com.aurocopilot.app.eval

import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.LlamaServerInference
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Writes what `tools/native/decoder_parity.cpp` replays: the in-app engine's system text, schema, warm-up requests and
 * drafts, and the rendered prompt of every row of set 5 and of a rows file. The prompts come from [RealSlmEvalMain]
 * itself, with an engine that records them and answers nothing, so they are the prompts the scored runs send.
 */
object DecoderParityPrompts {

    fun write(directory: Path, rowsFile: Path?): Int {
        val prompts = LinkedHashSet<String>()
        val recorder = OnDeviceLlmInference { prompt ->
            prompts += prompt
            LlamaServerInference.envelopeDrafts().last()
        }
        val reports = Files.createTempDirectory("decoder-parity")
        for (rows in listOf(null, rowsFile?.let { RealSlmEvalMain.loadRows(it) })) {
            if (rows == null && prompts.isNotEmpty()) continue
            RealSlmEvalMain().run(
                reportsDir = reports,
                baseUrl = "none (prompts only)",
                limit = null,
                rowsOverride = rows,
                rowSetTag = rows?.let { "prompts" },
                engineOverride = recorder,
                engineLabel = "none (prompts only)",
            )
        }
        val promptDirectory = Files.createDirectories(directory.resolve("prompts"))
        fun put(name: String, text: String) = Files.write(directory.resolve(name), text.toByteArray(Charsets.UTF_8))
        put("system.txt", LlamaServerInference.ENVELOPE_PREAMBLE)
        put("schema.json", LlamaServerInference.RESPONSE_JSON_SCHEMA)
        put("warm_a.txt", InProcessGgufInference.WARM_UP_REQUESTS.first)
        put("warm_b.txt", InProcessGgufInference.WARM_UP_REQUESTS.second)
        put("drafts.txt", LlamaServerInference.envelopeDrafts().joinToString("\n"))
        put("max_tokens.txt", LlamaServerInference.DEFAULT_MAX_TOKENS.toString())
        put("context_tokens.txt", InProcessGgufInference.DEFAULT_CONTEXT_TOKENS.toString())
        prompts.forEachIndexed { i, prompt ->
            Files.write(promptDirectory.resolve("%04d.txt".format(i)), prompt.toByteArray(Charsets.UTF_8))
        }
        return prompts.size
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val count = write(Paths.get(args[0]), args.getOrNull(1)?.let { Paths.get(it) })
        println("$count prompts written to ${args[0]}")
    }
}
