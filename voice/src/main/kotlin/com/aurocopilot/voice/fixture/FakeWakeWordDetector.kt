package com.aurocopilot.voice.fixture

import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.WakeWordDetector

/**
 * Deterministic wake-word detector fixture (§23 seam, Sprint 7): the fixture phrase is
 * detected when the captured audio (decoded from the same high-byte transport the ASR
 * fixture uses) begins with it. The §23 posture holds: no wake-word MODEL is locked or
 * implied — this is the provider seam a real engine binds to after the Phase 0.6 /
 * Sprint 9 benchmark track, and the session keeps the feature config-gated OFF by default.
 */
class FakeWakeWordDetector(
    private val phrase: String = DEFAULT_PHRASE,
) : WakeWordDetector {

    override fun isWakePhrase(audio: List<AudioChunk>): Boolean {
        val text = audio.joinToString("") { chunk -> decodeText(chunk.bytes) }
        return text.trimStart().startsWith(phrase)
    }

    private fun decodeText(bytes: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val hi = bytes[i + 1].toInt() and 0xFF
            if (hi == 0) break
            sb.append(hi.toChar())
            i += 2
        }
        return sb.toString()
    }

    companion object {
        const val DEFAULT_PHRASE: String = "hey auro"
    }
}
