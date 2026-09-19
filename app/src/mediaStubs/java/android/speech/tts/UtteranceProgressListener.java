package android.speech.tts;

/**
 * BUILD-TIME-ONLY stub (rung 25, ADR-041). Unlike the other stubs this one is ABSTRACT and its
 * bodies are empty rather than throwing: it is a listener the binding SUBCLASSES, and the whole
 * point of the subclass is to answer the platform's callbacks. A throwing superclass would make
 * the binding's own overrides unreachable in any test that takes the stub path.
 *
 * CORRECTED ABSTRACTNESS (rung 27, ADR-046 D7): the first draft declared every method
 * concrete. The real platform declares {@code onStart}, {@code onDone} and the deprecated
 * {@code onError(String)} ABSTRACT, so a Kotlin subclass that omitted one compiled here and
 * died on the emulator with {@code AbstractMethodError} the moment the platform delivered that
 * callback. The three are now abstract; only the METHOD SET and its abstractness must mirror
 * the platform, because that is what the compiler bakes into the generated subclass. The
 * concrete bodies stay empty — they never run on a device (the real class is loaded there),
 * and this source set exists to answer the compiler, not to emulate the framework.
 *
 * See {@code android/media/AudioRecord.java} for the mechanism and rationale.
 */
public abstract class UtteranceProgressListener {

    public abstract void onStart(String utteranceId);

    public abstract void onDone(String utteranceId);

    @Deprecated
    public abstract void onError(String utteranceId);

    @Deprecated
    public void onError(String utteranceId, int errorCode) {
        onError(utteranceId);
    }

    public void onStop(String utteranceId, boolean interrupted) {
    }
}
