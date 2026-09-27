package android.car.drivingstate

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.drivingstate.CarUxRestrictionsManager` —
 * NOT a real implementation. See the android/content/Context.kt stub KDoc for the
 * stubbing rationale (feasibility §13-14).
 *
 * Obtained on a real image via `Car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE)`. Only
 * the members this repo calls are modeled — the current-restrictions read, listener
 * registration, and the listener interface itself. Members are `open` so JVM tests can
 * subclass with a fake manager (the Fake-VHAL pattern: `FakeCarPropertyManager` does the
 * same for the property manager); the stub bodies deliberately throw, because off an AAOS
 * image no CarService connection can exist and failing loudly is the fail-closed
 * behaviour.
 */
open class CarUxRestrictionsManager {

    /**
     * STUB semantics: always throws. Real semantics: the platform's current
     * distraction-optimization answer, or null when the car service has not (yet)
     * provided one.
     */
    open fun getCurrentCarUxRestrictions(): CarUxRestrictions? =
        throw UnsupportedOperationException(
            "android.car stub: CarUxRestrictionsManager.getCurrentCarUxRestrictions has no " +
                "implementation off an AAOS image (feasibility §13-14); drive " +
                ":vehicle-integration tests via a fake manager subclass",
        )

    /** STUB semantics: always throws. Real semantics: registers a transition listener. */
    open fun registerListener(listener: OnUxRestrictionsChangedListener) {
        throw UnsupportedOperationException(
            "android.car stub: CarUxRestrictionsManager.registerListener has no " +
                "implementation off an AAOS image (feasibility §13-14)",
        )
    }

    /** STUB semantics: always throws. Real semantics: unregisters a transition listener. */
    open fun unregisterListener(listener: OnUxRestrictionsChangedListener) {
        throw UnsupportedOperationException(
            "android.car stub: CarUxRestrictionsManager.unregisterListener has no " +
                "implementation off an AAOS image (feasibility §13-14)",
        )
    }

    /**
     * The real nested interface's shape; declared as a Kotlin `fun interface` so tests
     * can pass a lambda. A Kotlin call site produces an anonymous implementation of
     * `onUxRestrictionsChanged(CarUxRestrictions)`, which the real nested interface
     * serves on-device.
     */
    fun interface OnUxRestrictionsChangedListener {
        fun onUxRestrictionsChanged(restrictions: CarUxRestrictions)
    }
}
