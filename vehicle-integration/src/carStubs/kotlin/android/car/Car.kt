package android.car

import android.content.Context

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.Car` entry point — NOT a real
 * implementation. See [Context] stub KDoc for the stubbing rationale (feasibility §13-14).
 *
 * Method/signature parity with the real class matters only for source compatibility:
 * on an AAOS emulator image the real android.car classes resolve the same symbols, so
 * AaosCarConnection's code compiles unchanged. The stub's own bodies deliberately throw —
 * a CarService connection cannot exist on the JVM, and failing loudly is the fail-closed
 * behaviour (never a silent fake success).
 */
class Car private constructor() {

    /**
     * STUB semantics: always throws. Real semantics: connects to CarService on an AAOS
     * image (emulator or vehicle) and returns a bound [Car] instance.
     */
    fun getCarManager(serviceName: String): Any? =
        throw UnsupportedOperationException(
            "android.car stub: Car.getCarManager has no implementation off an AAOS image " +
                "(feasibility §13-14); drive :vehicle-integration tests via the Fake VHAL path"
        )

    companion object {

        /**
         * Service lookup key used with [getCarManager] for the CarPropertyManager. The
         * literal is NOT load-bearing in local builds (the stub throws before it is
         * compared against anything); on an AAOS image the real `Car.PROPERTY_SERVICE`
         * constant provides the real value.
         */
        const val PROPERTY_SERVICE: String = "car_property_service"

        /**
         * STUB semantics: always throws. Real semantics: creates the CarService connection
         * for [context] on an AAOS image (real android.car must be present at runtime).
         */
        fun createCar(context: Context): Car =
            throw UnsupportedOperationException(
                "android.car stub: Car.createCar requires a real AAOS image (emulator or " +
                    "vehicle); it can never succeed on the JVM (feasibility §13-14)"
            )
    }
}
