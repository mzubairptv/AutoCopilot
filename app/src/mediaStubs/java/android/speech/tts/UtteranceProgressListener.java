package android.speech.tts;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041). Unlike the other stubs this one is ABSTRACT and its
 * bodies are empty rather than throwing: it is a listener the binding SUBCLASSES, and the whole
 * point of the subclass is to answer the platform's callbacks. A throwing superclass would make
 * the binding's own overrides unreachable in any test that takes the stub path.
 *
 * See {@code android/media/AudioRecord.java} for the mechanism and rationale.
 */
public abstract class UtteranceProgressListener {

    public void onStart(String utteranceId) {
    }

    public void onDone(String utteranceId) {
    }

    public void onError(String utteranceId) {
        onError(utteranceId, TextToSpeech.ERROR);
    }

    public void onError(String utteranceId, int errorCode) {
    }

    public void onStop(String utteranceId, boolean interrupted) {
    }
}
