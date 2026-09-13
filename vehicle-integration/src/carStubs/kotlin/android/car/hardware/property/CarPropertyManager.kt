package android.car.hardware.property

import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.hardware.property.CarPropertyManager` —
 * NOT a real implementation (see the android.content.Context stub KDoc for rationale).
 *
 * Method surface = the subset of the real manager :vehicle-integration actually calls,
 * with real signatures (dexdump-verified against the API 35-ext15 automotive image's
 * android.car, 2026-09):
 *  - getPropertyList(): the discovery source for "does this vehicle expose property X".
 *    Real erasure is `()Ljava/util/List;` — so the stub returns [List], not MutableList
 *    (a `MutableList` return would compile call sites against a different descriptor).
 *  - getProperty(Class, propertyId, areaId): typed read; the real method is generic and
 *    erases to `(Ljava/lang/Class;II)Landroid/car/hardware/CarPropertyValue;` — matching
 *    the stub's `CarPropertyValue<*>` return.
 *  - setProperty(Class, propertyId, areaId, value): typed write — `(Ljava/lang/Class;II)`.
 *  - registerCallback / unregisterCallback: change-event subscriptions; the real callback
 *    parameter is the NESTED [CarPropertyEventCallback] type, so the stub nests it too —
 *    a top-level stub interface would produce a different descriptor
 *    (`Landroid/car/hardware/property/CarPropertyEventCallback;` vs the real
 *    `Landroid/car/hardware/property/CarPropertyManager$CarPropertyEventCallback;`)
 *    and every subscription would NoSuchMethodError on-device.
 *  - isPropertyAvailable: availability probe.
 *
 * STUB BODIES ALWAYS THROW (fail-closed): a CarPropertyManager cannot exist off an AAOS
 * image; JVM tests drive this path through a subclass backed by the Fake VHAL
 * (FakeVehicleHardware), which is exactly how the AOSP reference design swaps the hardware
 * backend (feasibility §5).
 */
open class CarPropertyManager {

    /**
     * BUILD-TIME-ONLY STUB of the real `CarPropertyManager.CarPropertyEventCallback`
     * (a nested interface in the real API — nesting IS the binary contract, see the
     * class KDoc). Method signatures mirror the real interface:
     * onChangeEvent(CarPropertyValue)V and onErrorEvent(propertyId, areaId)V are the two
     * PUBLIC ABSTRACT methods on the real API 35 interface; the real class additionally
     * carries a concrete three-arg onErrorEvent(propertyId, areaId, errorCode) default
     * that the stub omits as unused.
     */
    interface CarPropertyEventCallback {
        fun onChangeEvent(value: CarPropertyValue<*>)
        fun onErrorEvent(propertyId: Int, areaId: Int)
    }

    open fun getPropertyList(): List<CarPropertyConfig<*>> =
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
