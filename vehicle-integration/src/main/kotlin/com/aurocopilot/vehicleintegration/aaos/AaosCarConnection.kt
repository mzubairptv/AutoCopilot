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
class AaosCarConnection(private val context: Context) : AutoCloseable {

    /**
     * Plan I-20: ONE `Car` for every operation of this connection, reused while it reports
     * connected and replaced (after a disconnect of the dead one) when it does not — the
     * "never a stale handle" contract, without the old shape's `Car.createCar` per read/write/
     * subscription and no `disconnect()` anywhere. A `createCar` that throws or returns null
     * caches nothing, so the next operation retries (the cold-boot window ADR-068 A3 met).
     */
    private val car = ReusableHandle(
        open = { Car.createCar(context) ?: throw IllegalStateException("Car.createCar returned null") },
        isAlive = { it.isConnected() },
        release = { it.disconnect() },
    )

    /** ADR-063's lifecycle connection, held so [close] can release it. */
    @Volatile
    private var lifecycleCar: Car? = null

    @Volatile
    private var closed = false

    /**
     * Releases both CarService connections. Idempotent; operations after it fail with the
     * adapter's structured error rather than silently reconnecting.
     */
    override fun close() {
        closed = true
        car.close()
        lifecycleCar?.let { runCatching { it.disconnect() } }
        lifecycleCar = null
    }

    /**
     * Opens the CarService property connection. Throws [VehicleAdapterException] with a
     * structured [VehicleError] on any failure — never a null manager, never a retry loop.
     */
    fun open(): CarPropertyManager {
        val car = try {
            car.get()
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
        car.get().getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager
    } catch (error: Exception) {
        null
    }

    /**
     * ADR-063: the persistent, lifecycle-aware UX-restrictions source behind the
     * `drivingStateUpdates` stream — the connection shape ADR-062 D3 named owed.
     *
     * DO_NOT_WAIT + a connection-lifecycle listener (the source app's own §3 discipline,
     * and never a blocking call): [onReady] delivers the manager for read-then-register,
     * and `ready=false` (teardown / CarService death) invokes [onLost] so the stream drops
     * to UNKNOWN instead of freezing a stale mode. Every other failure path — a refusing
     * `createCar`, a null `Car`, a missing manager at ready — also invokes [onLost]:
     * absence is the restrictive member, never a parked car and never silence.
     *
     * Signatures are dexdump-verified against the API-35 image's own `android.car.jar`
     * (see `Car.java`'s KDoc for the exact descriptors); `ready=true` may arrive more than
     * once across a CarService restart, and each arrival re-does read-then-register — the
     * earlier registration died with the service it lived in.
     */
    fun openUxRestrictionsManagerWithLifecycle(
        onReady: (CarUxRestrictionsManager) -> Unit,
        onLost: () -> Unit,
    ) {
        // Guardian A3: a closed connection opens nothing — it answers the restrictive member.
        if (closed) {
            onLost()
            return
        }
        val car = try {
            Car.createCar(
                context,
                /* handler = */ null,
                Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT,
                Car.CarServiceLifecycleListener { liveCar, ready ->
                    if (!ready) {
                        onLost()
                    } else {
                        val manager = try {
                            liveCar.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE)
                                as? CarUxRestrictionsManager
                        } catch (error: Exception) {
                            null
                        }
                        if (manager == null) onLost() else onReady(manager)
                    }
                },
            )
        } catch (error: Exception) {
            null
        }
        if (car == null) {
            // DO_NOT_WAIT can decline outright when the service is not up; a connection we
            // never got is a source we never had — restrictive, not silent.
            onLost()
        } else {
            // Plan I-20: remembered so close() releases it — the listener registered on its
            // manager dies with it, which is the teardown ADR-063 D5 named owed.
            lifecycleCar?.let { runCatching { it.disconnect() } }
            lifecycleCar = car
            // A close() that raced this attach must not leave the new connection behind.
            if (closed) {
                runCatching { car.disconnect() }
                lifecycleCar = null
            }
        }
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
