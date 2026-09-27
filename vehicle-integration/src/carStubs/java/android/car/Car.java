package android.car;

import android.content.Context;

/**
 * BUILD-TIME-ONLY STUB of the real {@code android.car.Car} entry point — NOT a real
 * implementation. See the android/content/Context.kt stub KDoc for the stubbing rationale
 * (feasibility §13-14).
 *
 * <p>This stub is JAVA SOURCE ON PURPOSE. Binary parity with the real class is load-bearing:
 * on an AAOS image the REAL android.car classes are linked, so Kotlin call sites compiled
 * against this stub must dispatch exactly as they would against the real Java class.
 * Sprint 16 learned this the hard way, twice:
 * <ul>
 *   <li>A Kotlin {@code companion object} {@code createCar} compiled call sites to
 *       {@code GETSTATIC Car.Companion} + {@code invokevirtual Companion.createCar} —
 *       symbols the real Java class does not have → {@code NoSuchFieldError} at every
 *       on-device launch.</li>
 *   <li>Adding {@code @JvmStatic} did NOT fix it: it only adds a static bridge for Java
 *       callers; Kotlin call sites keep Companion dispatch.</li>
 * </ul>
 * As a Java class with a true {@code static} method, Kotlin call sites emit
 * {@code invoke-static Landroid/car/Car;.createCar} — the exact instruction the real
 * API serves (dexdump-verified against the API 35-ext15 automotive image, 2026-09).
 *
 * <p>The stub body deliberately throws — a CarService connection cannot exist on the JVM,
 * and failing loudly is the fail-closed behaviour (never a silent fake success).
 */
public class Car {

    /**
     * Service lookup key used with {@link #getCarManager} for the CarPropertyManager.
     * LOAD-BEARING ON AN AAOS IMAGE: Kotlin inlines {@code static final} primitives and
     * Strings at call sites, so this value must equal the real class's constant —
     * dexdump of the API 35-ext15 image's android.car confirms the real value is
     * {@code "property"} (the earlier stub's invented name returned a null manager).
     */
    public static final String PROPERTY_SERVICE = "property";

    /**
     * Service lookup key used with {@link #getCarManager} for the UX restrictions manager
     * (driving-state awareness, ADR-062). Same load-bearing rule as PROPERTY_SERVICE:
     * Kotlin inlines {@code static final} Strings at call sites, so this must equal the
     * real class's value — AOSP {@code android.car.Car} declares {@code "uxrestriction"}.
     *
     * VERIFIED AGAINST THE IMAGE (2026-09-27), by the rung's own device proof: the FIRST
     * on-device run of this binding came back UNKNOWN for every observation, and the string
     * table of {@code /system/framework/android.car.jar} pulled from the API-35 automotive
     * emulator answers why — it contains {@code "uxrestriction"} and does NOT contain the
     * {@code "car_ux_restriction_service"} this stub originally carried. The original value
     * was an AOSP-recollection error whose provenance comment claimed it was verified; it
     * was not, and no JVM test could have found it (an inlined wrong constant resolves to a
     * null manager, which every path maps to UNKNOWN — the correct fail-closed answer and
     * the exact symptom). This is why ADR-062 names the on-image proof as the gate.
     */
    public static final String CAR_UX_RESTRICTION_SERVICE = "uxrestriction";

    private Car() {
        // The real class is instantiated only by createCar; match that surface.
    }

    /**
     * STUB semantics: always throws. Real semantics: creates the CarService connection for
     * {@code context} on an AAOS image (real android.car must be present at runtime).
     * Real descriptor (dexdump-verified): {@code (Landroid/content/Context;)Landroid/car/Car;},
     * PUBLIC STATIC.
     */
    public static Car createCar(Context context) {
        throw new UnsupportedOperationException(
                "android.car stub: Car.createCar requires a real AAOS image (emulator or "
                        + "vehicle); it can never succeed on the JVM (feasibility §13-14)");
    }

    /**
     * STUB semantics: always throws. Real semantics: returns the requested car service
     * manager. Real descriptor (dexdump-verified):
     * {@code (Ljava/lang/String;)Ljava/lang/Object;}.
     */
    public Object getCarManager(String serviceName) {
        throw new UnsupportedOperationException(
                "android.car stub: Car.getCarManager has no implementation off an AAOS image "
                        + "(feasibility §13-14); drive :vehicle-integration tests via the Fake "
                        + "VHAL path");
    }
}
