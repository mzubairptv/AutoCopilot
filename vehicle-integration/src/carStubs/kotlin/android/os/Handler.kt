package android.os

/**
 * BUILD-TIME-ONLY STUB of `android.os.Handler` — NOT a real implementation. See the
 * android/content/Context.kt stub KDoc for the stubbing rationale (feasibility §13-14).
 *
 * Exists for exactly one reason: ADR-063's lifecycle connection uses the dexdump-verified
 * overload
 * `Car.createCar(Context, Handler, long, Car$CarServiceLifecycleListener)`, whose second
 * parameter must be nameable at compile time. Our call site always passes `null` (the real
 * API allows a null handler — callbacks then arrive on Car's internal path), so this class
 * is never constructed; there is deliberately no member to call.
 */
class Handler {
    // Intentionally empty: the stub is a TYPE POSITION in one method signature, nothing more.
}
