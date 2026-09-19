package android.media;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041) — only the {@link AudioSource} values the capture
 * binding chooses between. See {@code AudioRecord.java} for the mechanism.
 *
 * {@code AudioSource} is a nested class on the real platform class, and these are
 * {@code static final int}s, so call sites inline the values and the stub class is never
 * loaded. The nested shape is kept so a call site compiles to the same thing it would against
 * the real SDK.
 */
public class MediaRecorder {

    public static class AudioSource {
        /** The raw microphone, with any platform AGC/NS the device applies. */
        public static final int MIC = 1;
        /** Tuned for speech recognition — the right default for ASR-grade capture. */
        public static final int VOICE_RECOGNITION = 6;
        /** Tuned for two-way calls (echo-cancelled); wrong for a single-speaker turn. */
        public static final int VOICE_COMMUNICATION = 7;
    }
}
