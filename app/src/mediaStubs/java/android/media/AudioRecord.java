package android.media;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041).
 *
 * <h2>Why this file exists</h2>
 *
 * {@code android.media} is not on a plain JVM module's classpath any more than
 * {@code android.car} is, and `:app` is a {@code kotlin.jvm} module (the placement decision is
 * ADR-041's D1). So the real capture/playback binding compiles against hand-owned stubs that
 * live in the {@code mediaStubs} source set, are attached to the module's COMPILE classpath
 * only, and are never packaged — exactly the mechanism `:vehicle-integration` uses for
 * {@code carStubs} (ADR-010), for exactly the same reason. On a device, the platform's own
 * {@code android.media} classes satisfy these symbols at runtime and no stub is loaded.
 *
 * <h2>Every method throws, and that is the point</h2>
 *
 * A stub that returned a plausible value would let a build-time class masquerade as a working
 * platform binding: the code would run, produce zero samples, and report success. Throwing
 * makes any packaging mistake that puts a stub on a runtime classpath — rather than the real
 * platform class — fail immediately and name itself, which is the same fail-closed posture the
 * rest of this platform takes toward unknown state.
 *
 * Constant parity is load-bearing in one direction only: these are {@code static final int}s,
 * so call sites inline them and the class is never loaded for them. They carry their real
 * values regardless.
 */
public class AudioRecord {

    public static final int STATE_UNINITIALIZED = 0;
    public static final int STATE_INITIALIZED = 1;

    public static final int RECORDSTATE_STOPPED = 1;
    public static final int RECORDSTATE_RECORDING = 3;

    public static final int SUCCESS = 0;
    public static final int ERROR = -1;
    public static final int ERROR_BAD_VALUE = -2;
    public static final int ERROR_INVALID_OPERATION = -3;
    public static final int ERROR_DEAD_OBJECT = -6;

    public AudioRecord(
            int audioSource,
            int sampleRateInHz,
            int channelConfig,
            int audioFormat,
            int bufferSizeInBytes) {
        throw new UnsupportedOperationException(
                "android.media.AudioRecord stub executed — the real platform class is not on this "
                        + "runtime classpath. The mediaStubs source set is build-time only (rung 25, "
                        + "ADR-041); a stub on a runtime classpath means the Android binding is being "
                        + "driven somewhere that is not a device or an emulator.");
    }

    public static int getMinBufferSize(int sampleRateInHz, int channelConfig, int audioFormat) {
        throw new UnsupportedOperationException(
                "android.media.AudioRecord stub executed — see AudioRecord's constructor note (ADR-041).");
    }

    public int getState() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public int getRecordingState() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public int getAudioSource() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public int getSampleRate() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public void startRecording() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public int read(short[] audioData, int offsetInShorts, int sizeInShorts) {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public int read(byte[] audioData, int offsetInBytes, int sizeInBytes) {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public void stop() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }

    public void release() {
        throw new UnsupportedOperationException("android.media.AudioRecord stub executed (ADR-041).");
    }
}
