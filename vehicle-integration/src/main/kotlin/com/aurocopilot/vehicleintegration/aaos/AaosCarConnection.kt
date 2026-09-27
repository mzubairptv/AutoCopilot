package com.aurocopilot.vehicleintegration.aaos

import android.car.Car
import android.car.drivingstate.CarUxRestrictionsManager
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleError
import java.time.Instant
import java.util.UUID

/**
 * The on-device wiring seam for [AaosVehicleAdapter] (Sprint 3, roadmap §21): performs the
 * real `Car.createCar(context)` -> `getCarManager(Car.PROPERTY_SERVICE)` handshake and hands
 * the resulting [CarPropertyManager] to the adapter.
 *
 * RUNTIME-ONLY ON AN AAOS IMAGE: on the JVM both calls hit the build-time-only android.car
 * stubs, which deliberately throw (fail-closed — a CarService connection cannot exist off
 * an AAOS image, feasibility §13-14). JVM tests therefore never use this class; they inject
 * the Fake-VHAL-backed CarPropertyManager test double directly, exercising the identical
 * adapter code path (Phase 0.2 Part 26).
 *
 * Emulator/dev-loop notes (feasibility §13-14, for the Sprint 3 emulator-verification pass):
 *  - the AAOS emulator image provides the real android.car at runtime — no extra Gradle
 *    dependency is needed once this runs inside an Android application module (`:app`);
 *  - `dangerous`-tier reads (e.g. vehicle speed) need a runtime-permission grant;
 *  - `signature|privileged` HVAC writes need the dev priv-app allowlist, which exists ONLY
 *    on a locally-built emulator/AOSP image and must never be mistaken for a production
 *    deployment path (a locked commercial vehicle will deny these writes).
 */
class AaosCarConnection(private val context: Context) {

    /**
     * Opens the CarService property connection. Throws [VehicleAdapterException] with a
     * structured [VehicleError] on any failure — never a null manager, never a retry loop.
     */
    fun open(): CarPropertyManager {
        val car = try {
            Car.createCar(context)
        } catch (error: Exception) {
            throw VehicleAdapterException(
                errorAtL8(
                    detail = "AaosCarConnection: Car.createCar failed: " +
                        "${error::class.simpleName}: ${error.message}",
                    correlationId = null,
                ),
            )
        }
        val manager = try {
            car.getCarManager(Car.PROPERTY_SERVICE)
        } catch (error: Exception) {
            throw VehicleAdapterException(
                errorAtL8(
                    detail = "AaosCarConnection: getCarManager(PROPERTY_SERVICE) failed: " +
                        "${error::class.simpleName}: ${error.message}",
                    correlationId = null,
                ),
            )
        }
        return manager as? CarPropertyManager
            ?: throw VehicleAdapterException(
                errorAtL8(
                    detail = "AaosCarConnection: CarService returned an unexpected manager " +
                        "type for PROPERTY_SERVICE: ${manager?.let { it::class.qualifiedName }}",
                    correlationId = null,
                ),
            )
    }

    /**
     * ADR-062: the CarService UX-restrictions manager for the driving-state binding.
     *
     * Deliberately NON-throwing and nullable: an absent manager maps to
     * [com.aurocopilot.domain.UxMode.UNKNOWN] upstream — fail-closed, because driving-state
     * awareness degrades to the restrictive member and must never break a read. On the JVM
     * both calls hit the build-time-only stubs and this returns null.
     */
    fun openUxRestrictionsManager(): CarUxRestrictionsManager? = try {
        val car = Car.createCar(context)
        car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager
    } catch (error: Exception) {
        null
    }

    private fun errorAtL8(detail: String, correlationId: UUID?): VehicleError = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = UUID.randomUUID(),
        type = ErrorType.VEHICLE_ERROR,
        internalDetail = detail,
        userTemplateKey = "error.vehicle_error",
        correlationId = correlationId,
        layer = ErrorLayer.L8,
        timestamp = Instant.now(),
    )
}
