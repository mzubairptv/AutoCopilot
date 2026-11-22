package com.aurocopilot.aaos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** ADR-150: the wake-word card always says what the microphone is doing, and the most important fact wins. */
class WakeWordStatusTest {

    private fun status(
        enabled: Boolean = true,
        micGranted: Boolean = true,
        missing: String? = null,
        failure: String? = null,
        busy: Boolean = false,
        justWoke: Boolean = false,
    ) = wakeWordStatus(enabled, micGranted, missing, failure, busy, justWoke)

    @Test
    fun `off says nothing is listening, whatever else is true`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_off), status(enabled = false, missing = "kws/tokens.txt", failure = "x"))
    }

    @Test
    fun `a missing model is named, before any other state`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_no_model, listOf("kws/tokens.txt")), status(missing = "kws/tokens.txt", micGranted = false))
    }

    @Test
    fun `a failure is stated, never shown as listening`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_failed, listOf("mic error -3")), status(failure = "mic error -3"))
    }

    @Test
    fun `a device that cannot hear the driver says so in its own sentence`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_voice_unavailable), status(failure = WAKE_WORD_VOICE_UNAVAILABLE))
    }

    @Test
    fun `without the microphone permission it asks for it`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_needs_mic), status(micGranted = false))
    }

    @Test
    fun `busy pauses it, a wake says it heard, and otherwise it is listening`() {
        assertEquals(LabelSpec(R.string.shell_wake_word_paused), status(busy = true))
        assertEquals(LabelSpec(R.string.shell_wake_word_heard), status(busy = true, justWoke = true))
        assertEquals(LabelSpec(R.string.shell_wake_word_listening), status())
    }

    @Test
    fun `the factory matches the build - the default build carries no engine`() {
        // Nothing listens unless a build asks for SHERPA_KWS; that build carries the engine and needs the side-loaded model.
        assertEquals(BuildConfig.WAKE_WORD == "SHERPA_KWS", WakeWordEngines.AVAILABLE)
        if (BuildConfig.WAKE_WORD == "OFF") {
            assertFalse(WakeWordEngines.AVAILABLE)
            assertEquals(WakeEngineResult.Missing("this build has no wake-word engine"), WakeWordEngines.create(java.nio.file.Paths.get(".")))
        }
    }
}
