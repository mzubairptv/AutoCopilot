package android.speech.tts;

import android.content.Context;
import android.os.Bundle;
import java.io.File;
import java.util.Locale;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041). Same mechanism and same throw-instead-of-return
 * contract as {@code android/media/AudioRecord.java} — see that file's header for why.
 *
 * The constants carry their real platform values: `ERROR` is -1 on the platform, and
 * `LANG_MISSING_DATA`/`LANG_NOT_SUPPORTED` are -1/-2 — which is why a caller must compare
 * `setLanguage`'s result against `LANG_NOT_SUPPORTED` rather than testing for a generic failure.
 * Getting that wrong would turn "this car has no Urdu voice" into "synthesis worked".
 */
public class TextToSpeech {

    public static final int SUCCESS = 0;
    public static final int ERROR = -1;

    public static final int LANG_MISSING_DATA = -1;
    public static final int LANG_NOT_SUPPORTED = -2;

    /**
     * The real platform nests these under `TextToSpeech.Engine`, and so does this stub: a call
     * site written against a flattened copy would not compile against the SDK, and the point of
     * a stub is to make correct code compile.
     */
    public static class Engine {
        /**
         * Synthesis writes the whole utterance, as a RIFF/WAVE container, before onDone fires.
         * A `static final String` constant, so call sites inline the literal and this class is
         * never loaded for it.
         */
        public static final String KEY_PARAM_UTTERANCE_ID = "utteranceId";
    }

    public interface OnInitListener {
        void onInit(int status);
    }

    public TextToSpeech(Context context, OnInitListener listener) {
        throw new UnsupportedOperationException(
                "android.speech.tts.TextToSpeech stub executed — the real platform class is not on this "
                        + "runtime classpath. The mediaStubs source set is build-time only (rung 25, "
                        + "ADR-041).");
    }

    public int setLanguage(Locale locale) {
        throw new UnsupportedOperationException("android.speech.tts.TextToSpeech stub executed (ADR-041).");
    }

    public int setOnUtteranceProgressListener(UtteranceProgressListener listener) {
        throw new UnsupportedOperationException("android.speech.tts.TextToSpeech stub executed (ADR-041).");
    }

    public int synthesizeToFile(CharSequence text, Bundle params, File file, String utteranceId) {
        throw new UnsupportedOperationException("android.speech.tts.TextToSpeech stub executed (ADR-041).");
    }

    public int stop() {
        throw new UnsupportedOperationException("android.speech.tts.TextToSpeech stub executed (ADR-041).");
    }

    public void shutdown() {
        throw new UnsupportedOperationException("android.speech.tts.TextToSpeech stub executed (ADR-041).");
    }
}
