package com.aurocopilot.voice

/**
 * Audio-focus spine (Phase 0.3 §31): the assistant coexists with music, navigation, phone
 * calls and notifications under this conceptual priority —
 *
 * ```text
 * Emergency / phone-call state
 *         ↓
 * Navigation-critical audio
 *         ↓
 * Assistant
 *         ↓
 * Media
 * ```
 *
 * and the assistant-speech lifecycle is: request focus → duck or pause media where
 * appropriate → speak → release focus → restore prior media state (§31). §31 is explicit
 * that "the exact AAOS audio-focus implementation is platform-specific and therefore
 * remains below L2" — so this file carries the DETERMINISTIC L2 policy (pure decision
 * logic + a focus-lease seam); the platform binding (android.media / CarAudio) is a later
 * app/AAOS-phase provider behind the seam, exactly like capture and the engines.
 */
class AudioFocusPolicy(
    private val currentHolders: () -> Set<AudioSource> = { emptySet() },
) {

    /**
     * Whether the assistant may speak right now. Deferral (not silence-without-trace) is
     * the §30 recovery for an audio-focus conflict: a higher-priority holder (emergency,
     * active phone call, navigation-critical audio) wins, and assistant speech waits.
     */
    fun maySpeak(): Boolean {
        val holders = currentHolders()
        return holders.none { it.priority > AudioSource.ASSISTANT.priority }
    }

    /** The media the assistant speech should duck or pause while speaking (§31). */
    fun mediaToDuck(): Set<AudioSource> {
        val holders = currentHolders()
        return holders.filter { it == AudioSource.MEDIA }.toSet()
    }
}

/** Audio sources the assistant must coexist with (Phase 0.3 §31 list). */
enum class AudioSource(val priority: Int) {
    EMERGENCY(5),
    PHONE_CALL(4),
    NAVIGATION(3),
    ASSISTANT(2),
    MEDIA(1),
}

/**
 * The focus lifecycle a speech turn holds (§31): acquired before speaking (the owning
 * implementation ducks/pauses [AudioFocusPolicy.mediaToDuck] holders), closed when the
 * speech ends or is interrupted (restoring prior state). Deterministic fixtures record the
 * acquire/close sequence; the platform manager arrives with the app/AAOS phase.
 */
interface AudioFocusLease {
    /** Ends the assistant's focus: restore prior media state (§31 "release → restore"). */
    fun close()
}

/**
 * Source of [AudioFocusLease]s for assistant speech (§31 lifecycle: request focus → duck /
 * pause media → speak → release → restore). The AAOS platform implementation stays below
 * L2; the deterministic tests drive a recording fixture.
 */
fun interface AudioFocusManager {
    fun acquireForAssistantSpeech(): AudioFocusLease
}

/** Default: no external media to manage (no app/audio context exists yet in the JVM runtime). */
object PassthroughAudioFocusManager : AudioFocusManager {
    override fun acquireForAssistantSpeech(): AudioFocusLease = object : AudioFocusLease {
        override fun close() = Unit
    }
}
