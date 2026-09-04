package android.car.hardware

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.CarPropertyValue` — NOT a real
 * implementation (see the Context stub KDoc for rationale). Shape follows the real
 * `(propertyId, areaId, status, timestampNanos, value)` constructor.
 *
 * Kotlin `val`s compile to `getPropertyId()` / `getAreaId()` / `getStatus()` /
 * `getTimestampNanos()` accessors, matching the real class's getter surface for the
 * symbols :vehicle-integration actually uses.
 */
open class CarPropertyValue<E>(
    val propertyId: Int,
    val areaId: Int,
    val status: Int,
    val timestampNanos: Long,
    private val backingValue: E,
) {

    /** Real getter name; STUB value storage is trivial. */
    open fun getValue(): E = backingValue

    companion object {
        /** Real CarPropertyValue status constants (AOSP CarPropertyValue.java). */
        const val STATUS_AVAILABLE: Int = 0
        const val STATUS_UNAVAILABLE: Int = 1
        const val STATUS_ERROR: Int = 2
    }
}
