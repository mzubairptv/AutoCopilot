package android.car.drivingstate

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.drivingstate.CarUxRestrictions` — NOT a
 * real implementation. See the android/content/Context.kt stub KDoc for the stubbing
 * rationale (feasibility §13-14).
 *
 * Only the member this repo calls is modeled: `isRequiresDistractionOptimization()`.
 * The real class's method descriptor is
 * `isRequiresDistractionOptimization()Z`; a Kotlin call site compiled against this stub
 * emits exactly that invocation, which the real class answers on an AAOS image.
 *
 * Unlike the real class (which the framework constructs), this stub is publicly
 * constructible and `open` so JVM tests can build restrictions objects directly.
 */
open class CarUxRestrictions(
    private val requiresDistractionOptimization: Boolean,
) {

    /** Real semantics: whether the platform requires distraction optimization right now. */
    open fun isRequiresDistractionOptimization(): Boolean = requiresDistractionOptimization
}
