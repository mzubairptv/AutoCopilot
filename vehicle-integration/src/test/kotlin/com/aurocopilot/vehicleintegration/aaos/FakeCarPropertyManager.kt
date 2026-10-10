package com.aurocopilot.vehicleintegration.aaos

import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarInternalErrorException
import android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback
import android.car.hardware.property.CarPropertyManager
import android.car.hardware.property.PropertyAccessDeniedSecurityException
import android.car.hardware.property.PropertyNotAvailableAndRetryException
import android.car.hardware.property.PropertyNotAvailableException

/**
 * TEST-ONLY CarPropertyManager double (Phase 0.2 Part 26): subclasses the stub manager and
 * plays the CARSERVICE ROLE on top of the [FakeVehicleHardware] (the VHAL layer), so the
 * exact [AaosVehicleAdapter] code path runs hardware-free on the JVM:
 *
 * ```
 *   AaosVehicleAdapter  ->  FakeCarPropertyManager  ->  FakeVehicleHardware
 *   (real adapter code)     (CarService role:          (VHAL role: in-memory
 *                            permissions,                property store, faults)
 *                            availability, typed
 *                            access, change events)
 * ```
 *
 * This mirrors AOSP's own layering (feasibility §4-§5): CarService enforces permission
 * checks BEFORE anything reaches the VHAL, and translates VHAL outcomes into the manager's
 * typed exception surface. Faithfully reproducing that split is what makes the JVM tests
 * meaningful as architectural proof.
 *
 * Exception behaviour mirrors the documented real CarPropertyManager contract:
 *  - unpermitted read/write       -> PropertyAccessDeniedSecurityException
 *  - property not configured      -> IllegalArgumentException ("not supported")
 *  - no value / scripted fault    -> PropertyNotAvailableException /
 *                                    PropertyNotAvailableAndRetryException
 *  - scripted internal error      -> CarInternalErrorException
 *  - wrong value class / type     -> IllegalArgumentException ("class does not match type")
 *
 * @param hardware the fake VHAL backing this manager
 * @param readPermissions per-propertyId read grants; an absent entry defaults to
 *   [defaultReadGranted] (granted) — set entries to `false` to script PERMISSION_ERROR
 *   scenarios (Part 26 "permission denied")
 * @param writePermissions per-propertyId write grants, same convention
 * @param defaultReadGranted / defaultWriteGranted baseline grants for unlisted properties
 */
class FakeCarPropertyManager(
    private val hardware: FakeVehicleHardware,
    /** Mutable test surface: flip entries mid-test to script PERMISSION_ERROR scenarios. */
    val readPermissions: MutableMap<Int, Boolean> = mutableMapOf(),
    /** Mutable test surface: flip entries mid-test to script PERMISSION_ERROR scenarios. */
    val writePermissions: MutableMap<Int, Boolean> = mutableMapOf(),
    private val defaultReadGranted: Boolean = true,
    private val defaultWriteGranted: Boolean = true,
) : CarPropertyManager() {

    private val lock = Any()

    private data class Registration(val callback: CarPropertyEventCallback, val propertyId: Int)

    private val registrations: MutableList<Registration> = mutableListOf()

    /** Plan I-07/I-20: how many callbacks are registered right now — the teardown proof reads it. */
    val registrationCount: Int get() = synchronized(lock) { registrations.size }

    private val hardwareListener: (propertyId: Int, areaId: Int, value: Any, timestampNanos: Long) -> Unit =
        { propertyId, areaId, value, timestampNanos ->
            val targets = synchronized(lock) {
                registrations.filter { it.propertyId == propertyId }.map { it.callback }
            }
            for (callback in targets) {
                callback.onChangeEvent(
                    CarPropertyValue(
                        propertyId = propertyId,
                        areaId = areaId,
                        status = CarPropertyValue.STATUS_AVAILABLE,
                        timestampNanos = timestampNanos,
                        backingValue = value,
                    ),
                )
            }
        }

    init {
        hardware.subscribe(hardwareListener)
    }

    override fun getPropertyList(): MutableList<CarPropertyConfig<*>> =
        hardware.configs.map { config ->
            CarPropertyConfig<Any>(
                propertyId = config.propertyId,
                areaIds = intArrayOf(config.areaId),
                access = when (config.access) {
                    FakeVhalAccess.READ -> CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ
                    FakeVhalAccess.WRITE -> CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_WRITE
                    FakeVhalAccess.READ_WRITE -> CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ_WRITE
                },
            )
        }.toMutableList()

    override fun isPropertyAvailable(propertyId: Int, areaId: Int): Boolean =
        hardware.configFor(propertyId, areaId) != null

    override fun getProperty(valueClass: Class<*>, propertyId: Int, areaId: Int): CarPropertyValue<*> {
        val config = requireConfig(propertyId, areaId, operation = "getProperty")
        if (readPermissions[propertyId] ?: defaultReadGranted != true) {
            throw PropertyAccessDeniedSecurityException(
                "FakeCarPropertyManager: read of property $propertyId/$areaId denied by " +
                    "scripted permission state"
            )
        }
        requireValueClassMatches(config, valueClass, operation = "getProperty")
        val result = try {
            hardware.read(propertyId, areaId)
        } catch (error: FakeVhalException) {
            throw translate(error, propertyId, areaId)
        }
        return CarPropertyValue(
            propertyId = propertyId,
            areaId = areaId,
            status = CarPropertyValue.STATUS_AVAILABLE,
            timestampNanos = result.timestampNanos,
            backingValue = result.value,
        )
    }

    override fun setProperty(valueClass: Class<*>, propertyId: Int, areaId: Int, value: Any) {
        val config = requireConfig(propertyId, areaId, operation = "setProperty")
        if (writePermissions[propertyId] ?: defaultWriteGranted != true) {
            throw PropertyAccessDeniedSecurityException(
                "FakeCarPropertyManager: write of property $propertyId/$areaId denied by " +
                    "scripted permission state"
            )
        }
        requireValueClassMatches(config, valueClass, operation = "setProperty")
        try {
            hardware.write(propertyId, areaId, value)
        } catch (error: FakeVhalException) {
            throw translate(error, propertyId, areaId)
        }
    }

    override fun registerCallback(
        callback: CarPropertyEventCallback,
        propertyId: Int,
        updateRateHz: Float,
    ): Boolean {
        if (!hardware.isSupported(propertyId)) return false
        synchronized(lock) { registrations.add(Registration(callback, propertyId)) }
        return true
    }

    override fun unregisterCallback(callback: CarPropertyEventCallback) {
        synchronized(lock) { registrations.removeAll { it.callback === callback } }
    }

    // ---- ADR-019 D1 test scripting (subscription-error scenarios) ----

    /**
     * Delivers [CarPropertyEventCallback.onErrorEvent] for [propertyId]/[areaId] to every
     * registered callback — the CarService path when the VHAL reports a subscription-level
     * error. Test scripting only; the real manager invokes this from its binder thread.
     */
    fun deliverOnErrorEvent(propertyId: Int, areaId: Int) {
        val targets = synchronized(lock) { registrations.map { it.callback } }
        for (callback in targets) {
            callback.onErrorEvent(propertyId, areaId)
        }
    }

    /**
     * Delivers an arbitrary [CarPropertyValue] through the change-callback path — used to
     * script non-AVAILABLE statuses (STATUS_UNAVAILABLE / STATUS_ERROR) and mistyped
     * payloads (ADR-019 D1 scenarios). Test scripting only.
     */
    fun deliverRawChangeEvent(value: CarPropertyValue<*>) {
        val targets = synchronized(lock) { registrations.map { it.callback } }
        for (callback in targets) {
            callback.onChangeEvent(value)
        }
    }

    // ---- internals ----

    private fun requireConfig(
        propertyId: Int,
        areaId: Int,
        operation: String,
    ): FakeVhalProperty =
        hardware.configFor(propertyId, areaId)
            ?: throw IllegalArgumentException(
                "FakeCarPropertyManager: $operation on unsupported property " +
                    "$propertyId/$areaId (not in the vehicle's property list)"
            )

    private fun requireValueClassMatches(
        config: FakeVhalProperty,
        valueClass: Class<*>,
        operation: String,
    ) {
        // Mirrors the REAL platform check, measured on the API-35 automotive image
        // (AAI5.260516.001.A1): CarPropertyManager.getProperty(Class,II) does an identity
        // check against the BOXED runtime class of the value (`value.getClass() != clazz`),
        // so the expected class per type is the javaObjectType (boxed) one. Kotlin's
        // `Float::class.java` is the PRIMITIVE (`Float.TYPE`) and does NOT match.
        val expected: Class<*> = when (config.valueType) {
            FakeVhalValueType.FLOAT -> Float::class.javaObjectType
            FakeVhalValueType.INT -> Integer::class.java
            FakeVhalValueType.BOOLEAN -> Boolean::class.javaObjectType
            FakeVhalValueType.STRING -> String::class.java
        }
        if (valueClass != expected) {
            throw IllegalArgumentException(
                "FakeCarPropertyManager: $operation requested $valueClass for property " +
                    "${config.propertyId}/${config.areaId}, which is typed $expected"
            )
        }
    }

    /** VHAL-layer error -> CarService-layer exception, mirroring the real translation. */
    private fun translate(error: FakeVhalException, propertyId: Int, areaId: Int): Exception =
        when (error.code) {
            FakeVhalErrorCode.NOT_SUPPORTED -> IllegalArgumentException(error.message)
            FakeVhalErrorCode.NOT_AVAILABLE ->
                PropertyNotAvailableException(
                    "property $propertyId/$areaId is not available: ${error.message}"
                )
            FakeVhalErrorCode.INTERNAL_ERROR ->
                CarInternalErrorException(
                    "property $propertyId/$areaId raised an internal error: ${error.message}"
                )
            FakeVhalErrorCode.INVALID_ARGUMENT -> IllegalArgumentException(error.message)
        }
}

/**
 * TEST-ONLY retry-flavoured unavailability scenario: the fake VHAL models "temporarily
 * unavailable" via [FakeVhalFault.NOT_AVAILABLE]; the manager translation distinguishes the
 * two CarService exceptions only through this dedicated fault in [FakeVehicleHardware].
 * (Kept here so scenario scripting stays one abstraction above the adapter.)
 */
object FakeVhalScenarios {
    /** Scripts "temporarily unavailable, retry later" on [propertyId] (Part 26 scenario). */
    fun notAvailable(hardware: FakeVehicleHardware, propertyId: Int) {
        hardware.setFault(propertyId, FakeVhalFault.NOT_AVAILABLE)
    }

    /** Scripts a CarService-internal error on [propertyId] (Part 26 scenario). */
    fun internalError(hardware: FakeVehicleHardware, propertyId: Int) {
        hardware.setFault(propertyId, FakeVhalFault.INTERNAL_ERROR)
    }

    /** Clears any scripted fault on [propertyId]. */
    fun clear(hardware: FakeVehicleHardware, propertyId: Int) {
        hardware.setFault(propertyId, null)
    }
}
