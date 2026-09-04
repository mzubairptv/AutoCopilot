package android.car.hardware

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.CarPropertyConfig` — minimal
 * subset (propertyId / areaIds / access) used for capability discovery. See the Context
 * stub KDoc for rationale. Kotlin `val`s compile to get-propertyId()/get-areaIds()/
 * get-access() style accessors matching the real getter surface.
 */
open class CarPropertyConfig<E>(
    val propertyId: Int,
    val areaIds: IntArray,
    val access: Int,
) {
    companion object {
        /** Real CarPropertyConfig access constants (AOSP CarPropertyConfig.java). */
        const val VEHICLE_PROPERTY_ACCESS_NONE: Int = 0
        const val VEHICLE_PROPERTY_ACCESS_READ: Int = 1
        const val VEHICLE_PROPERTY_ACCESS_WRITE: Int = 2
        const val VEHICLE_PROPERTY_ACCESS_READ_WRITE: Int = 3
    }
}
