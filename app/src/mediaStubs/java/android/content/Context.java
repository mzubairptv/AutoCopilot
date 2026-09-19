package android.content;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041) — the application context, which is all the platform
 * TTS binding needs and all the shell ever passes. See {@code android/media/AudioRecord.java}
 * for the mechanism, the rationale, and why every method here throws.
 *
 * This is the one stub whose class the CALLER supplies an instance of: `:aaos-shell` passes a
 * real `Activity`, compiled against the real SDK, and at runtime it is the platform's own
 * Context. The stub exists so `:app` can name the type in a signature without an Android
 * classpath — the same trick `:vehicle-integration` plays with `android.car`.
 */
public class Context {

    public Context() {
        throw new UnsupportedOperationException(
                "android.content.Context stub executed — the real platform class is not on this runtime "
                        + "classpath. The mediaStubs source set is build-time only (rung 25, ADR-041).");
    }

    public Context getApplicationContext() {
        throw new UnsupportedOperationException("android.content.Context stub executed (ADR-041).");
    }
}
