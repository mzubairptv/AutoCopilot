package android.media;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041). See {@code app/build.gradle.kts} and
 * {@code AudioRecord.java} for the mechanism and why it mirrors
 * {@code :vehicle-integration}'s {@code carStubs}.
 *
 * The constants carry their REAL platform values. They are {@code static final int}s, so the
 * compiler inlines them at every call site and no stub class is ever loaded for them — but a
 * wrong value here would still be wrong the moment one is read reflectively, and there is no
 * reason for a stub to be approximately right.
 */
public class AudioFormat {

    public static final int ENCODING_PCM_16BIT = 2;
    public static final int ENCODING_INVALID = 0;

    public static final int CHANNEL_IN_MONO = 16;
    public static final int CHANNEL_IN_STEREO = 12;
    public static final int CHANNEL_INVALID = 0;

    public static final int CHANNEL_OUT_MONO = 4;
    public static final int CHANNEL_OUT_STEREO = 12;
}
