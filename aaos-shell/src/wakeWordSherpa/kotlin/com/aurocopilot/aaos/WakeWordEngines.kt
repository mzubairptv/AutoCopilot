package com.aurocopilot.aaos

import com.aurocopilot.app.engine.KeywordSpotterEngine
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.nio.file.Files
import java.nio.file.Path

/**
 * ADR-150: the sherpa-onnx keyword spotter (Apache-2.0, v2.0.1, offline), built only with -Paaos.wakeWord=SHERPA_KWS.
 * The English model (sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile) is side-loaded into
 * files/models/kws/, like the speech and language models; it is never in the APK and never downloaded by the app.
 */
internal object WakeWordEngines {
    const val AVAILABLE: Boolean = true

    const val DIRECTORY = "kws"
    const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
    const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS = "tokens.txt"

    /** "Hey Copilot" in the model's own BPE pieces (computed with its bpe.model; "HEY SIRI" matches its shipped list). */
    const val KEYWORDS = "▁HE Y ▁CO P IL O T @HEY_COPILOT"

    fun create(modelDirectory: Path): WakeEngineResult {
        val dir = modelDirectory.resolve(DIRECTORY)
        val absent = listOf(ENCODER, DECODER, JOINER, TOKENS).filterNot { Files.isRegularFile(dir.resolve(it)) }
        if (absent.isNotEmpty()) return WakeEngineResult.Missing("$DIRECTORY/${absent.first()}")
        val keywordsFile = dir.resolve("keywords.txt")
        return try {
            Files.writeString(keywordsFile, KEYWORDS + "\n")
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = dir.resolve(ENCODER).toString(),
                        decoder = dir.resolve(DECODER).toString(),
                        joiner = dir.resolve(JOINER).toString(),
                    ),
                    tokens = dir.resolve(TOKENS).toString(),
                    numThreads = 1,
                    modelType = "zipformer2",
                ),
                keywordsFile = keywordsFile.toString(),
            )
            WakeEngineResult.Ready(SherpaKeywordEngine(KeywordSpotter(null, config)))
        } catch (e: Exception) {
            WakeEngineResult.Missing("the model could not be loaded (${e.javaClass.simpleName})")
        } catch (e: LinkageError) {
            WakeEngineResult.Missing("the engine library does not match this build")
        }
    }
}

private class SherpaKeywordEngine(private val spotter: KeywordSpotter) : KeywordSpotterEngine {
    private var stream: OnlineStream = spotter.createStream()

    override fun accept(samples: FloatArray): String? {
        stream.acceptWaveform(samples, 16_000)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val keyword = spotter.getResult(stream).keyword
            if (keyword.isNotBlank()) {
                spotter.reset(stream)
                return keyword
            }
        }
        return null
    }

    override fun reset() {
        stream.release()
        stream = spotter.createStream()
    }

    override fun close() {
        stream.release()
        spotter.release()
    }
}
