package android.media;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041). Same mechanism, same rationale, and the same
 * throw-instead-of-return contract as {@link AudioRecord} — see that file's header for why.
 */
public class AudioTrack {

    public static final int STATE_UNINITIALIZED = 0;
    public static final int STATE_INITIALIZED = 1;

    public static final int PLAYSTATE_STOPPED = 1;
    public static final int PLAYSTATE_PAUSED = 2;
    public static final int PLAYSTATE_PLAYING = 3;

    public static final int MODE_STATIC = 0;
    public static final int MODE_STREAM = 1;

    public static final int SUCCESS = 0;
    public static final int ERROR = -1;
    public static final int ERROR_BAD_VALUE = -2;
    public static final int ERROR_INVALID_OPERATION = -3;

    /** Blocking write. */
    public static final int WRITE_BLOCKING = 0;
    public static final int WRITE_NON_BLOCKING = 1;

    public AudioTrack(
            int streamType,
            int sampleRateInHz,
            int channelConfig,
            int audioFormat,
            int bufferSizeInBytes,
            int mode) {
        throw new UnsupportedOperationException(
                "android.media.AudioTrack stub executed — the real platform class is not on this "
                        + "runtime classpath. The mediaStubs source set is build-time only (rung 25, "
                        + "ADR-041).");
    }

    public static int getMinBufferSize(int sampleRateInHz, int channelConfig, int audioFormat) {
        throw new UnsupportedOperationException(
                "android.media.AudioTrack stub executed — see AudioTrack's constructor note (ADR-041).");
    }

    public int getState() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public int getPlayState() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public int getSampleRate() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public void play() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public void stop() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public void flush() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public void release() {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public int write(short[] audioData, int offsetInShorts, int sizeInShorts) {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }

    public int write(short[] audioData, int offsetInShorts, int sizeInShorts, int writeMode) {
        throw new UnsupportedOperationException("android.media.AudioTrack stub executed (ADR-041).");
    }
}
