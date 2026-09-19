package android.os;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041) — the synthesis-parameter bag `synthesizeToFile`
 * takes. See {@code android/media/AudioRecord.java} for the mechanism and rationale.
 */
public class Bundle {

    public Bundle() {
        throw new UnsupportedOperationException(
                "android.os.Bundle stub executed — the real platform class is not on this runtime classpath "
                        + "(rung 25, ADR-041).");
    }

    public Bundle putInt(String key, int value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }

    public Bundle putString(String key, String value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }

    public Bundle putFloat(String key, float value) {
        throw new UnsupportedOperationException("android.os.Bundle stub executed (ADR-041).");
    }
}
