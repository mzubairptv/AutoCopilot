package android.content

/**
 * BUILD-TIME-ONLY STUB — NOT A REAL ANDROID CLASS IMPLEMENTATION.
 *
 * android.car / android.* are not in the public SDK (feasibility report §13-14). This stub
 * exists only so :vehicle-integration can compile locally; the classes are never packaged
 * into any module jar and never resolve outside :vehicle-integration. On an AAOS emulator
 * image the REAL framework classes (provided by the system image, wired via the Android
 * Gradle plugin's `useLibrary("android.car")`-equivalent once :app exists) take over.
 *
 * Minimal shape: only what AaosCarConnection's signature needs.
 */
open class Context {
    /**
     * Plan I-20: declared so `:vehicle-integration` can retain the APPLICATION context instead
     * of an Activity. Compiles to the platform's `getApplicationContext()Landroid/content/Context;`,
     * which the real class satisfies at runtime; the stub body throws like every other stub.
     */
    open val applicationContext: Context?
        get() = throw UnsupportedOperationException("android.content stub: no application context off an Android image")
}
