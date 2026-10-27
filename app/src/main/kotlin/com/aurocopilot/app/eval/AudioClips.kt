package com.aurocopilot.app.eval

import com.aurocopilot.voice.AudioChunk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * ADR-107: the spoken test corpus (`eval/audio/`, built by `tools/audio/build_audio_corpus.py`) as the
 * voice pipeline receives it: 16 kHz mono PCM in 100 ms [AudioChunk]s, with the silence a real tap
 * has around speech and, optionally, seeded road noise at a stated signal-to-noise ratio.
 */
object AudioClips {

    @Serializable
    data class Expected(val kind: String, val property: String? = null, val value: Double? = null, val concept: String? = null)

    @Serializable
    data class Entry(
        val id: String,
        val file: String,
        val register: String,
        val asrLanguage: String,
        val voice: String,
        val text: String,
        val expected: Expected,
        val durationMs: Int,
    )

    @Serializable
    data class Manifest(val version: String, val sampleRateHz: Int, val source: String, val clips: List<Entry>)

    /** One clip: its manifest entry and its samples. */
    class Clip(val entry: Entry, val pcm: ShortArray, val sampleRateHz: Int)

    const val CHUNK_SAMPLES = 1_600

    private val json = Json { ignoreUnknownKeys = true }

    fun load(dir: Path): Pair<Manifest, List<Clip>> =
        parse(dir.resolve("manifest.json").readText(Charsets.UTF_8)) { file -> dir.resolve(file).readBytes() }

    /** The corpus from its manifest text and a reader for its files (a directory, or a test APK's assets). */
    fun parse(manifestJson: String, read: (String) -> ByteArray): Pair<Manifest, List<Clip>> {
        val manifest = json.decodeFromString<Manifest>(manifestJson)
        return manifest to manifest.clips.map { e -> Clip(e, readWav(read(e.file)), manifest.sampleRateHz) }
    }

    /** 16-bit mono PCM samples of a canonical WAV (the corpus writes exactly that format). */
    fun readWav(bytes: ByteArray): ShortArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "not a WAV file" }
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            if (id == "fmt ") {
                require(buffer.getShort(offset + 8).toInt() == 1 && buffer.getShort(offset + 10).toInt() == 1 && buffer.getShort(offset + 22).toInt() == 16) {
                    "the corpus is 16-bit mono PCM"
                }
            }
            if (id == "data") {
                val samples = ShortArray(size / 2)
                for (i in samples.indices) samples[i] = buffer.getShort(offset + 8 + i * 2)
                return samples
            }
            offset += 8 + size + (size and 1)
        }
        error("WAV has no data chunk")
    }

    /**
     * The clip as a tap would capture it: [leadMs] of silence, the speech, [trailMs] of silence, all
     * in 100 ms chunks. With [snrDb], brown (road-like) noise is added over the WHOLE capture at that
     * ratio to the speech's RMS, from [seed], so a run is reproducible.
     */
    fun captured(clip: Clip, leadMs: Int = 500, trailMs: Int = 2_500, snrDb: Double? = null, seed: Long = 7): List<AudioChunk> {
        val rate = clip.sampleRateHz
        val lead = rate * leadMs / 1000
        val total = lead + clip.pcm.size + rate * trailMs / 1000
        val signal = DoubleArray(total)
        for (i in clip.pcm.indices) signal[lead + i] = clip.pcm[i].toDouble()
        if (snrDb != null) {
            val speechRms = sqrt(clip.pcm.sumOf { it.toDouble() * it } / clip.pcm.size.coerceAtLeast(1))
            val noise = brownNoise(total, seed)
            val noiseRms = sqrt(noise.sumOf { it * it } / total)
            val scale = speechRms / Math.pow(10.0, snrDb / 20.0) / noiseRms
            for (i in 0 until total) signal[i] += noise[i] * scale
        }
        val chunks = ArrayList<AudioChunk>()
        var start = 0
        while (start < total) {
            val end = minOf(start + CHUNK_SAMPLES, total)
            val bytes = ByteArray((end - start) * 2)
            for (i in start until end) {
                val v = signal[i].coerceIn(-32768.0, 32767.0).toInt()
                bytes[(i - start) * 2] = (v and 0xFF).toByte()
                bytes[(i - start) * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            chunks += AudioChunk(bytes, rate)
            start = end
        }
        return chunks
    }

    /** Index of the chunk where the clip's speech ends inside [captured] (lead + duration). */
    fun speechEndChunk(clip: Clip, leadMs: Int = 500): Int =
        (clip.sampleRateHz * leadMs / 1000 + clip.pcm.size) / CHUNK_SAMPLES

    /** Integrated white noise with a leak: low-frequency rumble, like a cabin at speed. */
    private fun brownNoise(n: Int, seed: Long): DoubleArray {
        val random = java.util.Random(seed)
        val out = DoubleArray(n)
        var level = 0.0
        for (i in 0 until n) {
            level = level * 0.98 + random.nextGaussian()
            out[i] = level
        }
        return out
    }
}
