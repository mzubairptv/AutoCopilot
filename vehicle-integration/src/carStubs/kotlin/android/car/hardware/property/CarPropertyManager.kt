package android.car.hardware.property

import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.property.CarPropertyEventCallback`
 * callback interface. Signatures mirror the real interface (onChangeEvent(CarPropertyValue),
 * onErrorEvent(propertyId, areaId)); the newer three-arg onErrorEvent overload is omitted
 * as unused (flagged in the Sprint 3 report's emulator-verification list).
 */
interface CarPropertyEventCallback {
    fun onChangeEvent(value: CarPropertyValue<*>)
    fun onErrorEvent(propertyId: Int, areaId: Int)
}

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.property.CarPropertyManager` —
 * NOT a real implementation (see the android.content.Context stub KDoc for rationale).
 *
 * Method surface = the subset of the real manager :vehicle-integration actually calls,
 * with real signatures:
 *  - getPropertyList(): the discovery source for "does this vehicle expose property X".
 *  - getProperty(Class, propertyId, areaId): typed read.
 *  - setProperty(Class, propertyId, areaId, value): typed write.
 *  - registerCallback / unregisterCallback: change-event subscriptions.
 *  - isPropertyAvailable: availability probe.
 *
 * STUB BODIES ALWAYS THROW (fail-closed): a CarPropertyManager cannot exist off an AAOS
 * image; JVM tests drive this path through a subclass backed by the Fake VHAL
 * (FakeVehicleHardware), which is exactly how the AOSP reference design swaps the hardware
 * backend (feasibility §5).
 */
open class CarPropertyManager {

    open fun getPropertyList(): MutableList<CarPropertyConfig<*>> =
        throw stubOnly("getPropertyList")

    open fun isPropertyAvailable(propertyId: Int, areaId: Int): Boolean = throw stubOnly("isPropertyAvailable")

    open fun getProperty(valueClass: Class<*>, propertyId: Int, areaId: Int): CarPropertyValue<*> =
        throw stubOnly("getProperty")

    open fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) {
        throw stubOnly("setProperty")
    }

    open fun registerCallback(
        callback: CarPropertyEventCallback,
        propertyId: Int,
        updateRateHz: Float,
    ): Boolean = throw stubOnly("registerCallback")

    open fun unregisterCallback(callback: CarPropertyEventCallback) {
        throw stubOnly("unregisterCallback")
    }

    private fun stubOnly(method: String): UnsupportedOperationException =
        UnsupportedOperationException(
            "android.car stub: CarPropertyManager.$method has no implementation off an " +
                "AAOS image (feasibility §13-14); subclass it with a Fake-VHAL-backed " +
                "double for JVM tests"
        )
}
