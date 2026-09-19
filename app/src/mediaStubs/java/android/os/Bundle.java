package android.os;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041) — the synthesis-parameter bag `synthesizeToFile`
 * takes. See {@code android/media/AudioRecord.java} for the mechanism and rationale.
 *
 * CORRECTED SIGNATURES (rung 27, ADR-046 D7): the first draft declared the mutators as
 * returning {@code Bundle} (a fluent style that compiled and read nicely). The real
 * {@code android.os.BaseBundle.putString/putInt/putFloat} return {@code void}, so the fluent
 * call site died on the emulator with {@code NoSuchMethodError} — the stub was faithful to its
 * own fiction, and the device was the only thing that could say so. The mutators now mirror
 * the platform: void. A stub that invents a signature is worse than no stub, because it turns
 * a compile-time question into a runtime crash on the one rung that cannot be re-run casually.
 */
public class Bundle {

    public Bundle() {
        throw new UnsupportedOperationException(
                "android.os.Bundle stub executed — the real platform class is not on this runtime classpath "
                        + "(rung 25, ADR-041).");
    }

    public void putInt(String key, int value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }

    public void putString(String key, String value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }

    public void putFloat(String key, float value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }
}
