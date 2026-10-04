package android.car.hardware

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.CarPropertyValue` — NOT a real
 * implementation (see the Context stub KDoc for rationale). Shape follows the real
 * `(propertyId, areaId, status, timestampNanos, value)` constructor.
 *
 * Getter surface MATCHES THE IMAGE, verified against the API-35 automotive image's own
 * `android.car.jar` (AAI5.260516.001.A1): the real class exposes `getTimestamp()` (backed
 * by its `mTimestampNanos` field), NOT `getTimestampNanos()`. A Kotlin `val
 * timestampNanos` would compile to `getTimestampNanos()` and pass every JVM test while
 * throwing `NoSuchMethodError` on the device — measured on emulator-5554, 2026-10-03.
 * So the field is private and the real getter name is declared explicitly.
 */
open class CarPropertyValue<E>(
    val propertyId: Int,
    val areaId: Int,
    val status: Int,
    private val timestampNanos: Long,
    private val backingValue: E,
) {

    /** Real getter name (the real class's `getTimestamp()` reads its `mTimestampNanos`). */
    open fun getTimestamp(): Long = timestampNanos

    /** Real getter name; STUB value storage is trivial. */
    open fun getValue(): E = backingValue

    companion object {
        /** Real CarPropertyValue status constants (AOSP CarPropertyValue.java). */
        const val STATUS_AVAILABLE: Int = 0
        const val STATUS_UNAVAILABLE: Int = 1
        const val STATUS_ERROR: Int = 2
    }
}
