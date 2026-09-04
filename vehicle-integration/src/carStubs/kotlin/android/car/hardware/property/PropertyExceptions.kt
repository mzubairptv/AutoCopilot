package android.car.hardware.property

/**
 * BUILD-TIME-ONLY STUBS of the real CarPropertyManager exception types. Class names,
 * packages, and PARENT classes are transcribed from AOSP car-lib sources (verified
 * 2026-09):
 *
 *  - CarInternalErrorException extends RuntimeException
 *  - PropertyAccessDeniedSecurityException extends SecurityException
 *  - PropertyNotAvailableException extends IllegalStateException
 *  - PropertyNotAvailableAndRetryException extends IllegalStateException
 *    (a sibling of PropertyNotAvailableException, NOT its subclass)
 *
 * The inheritance hierarchy IS load-bearing locally: AaosVehicleAdapter catches these by
 * type to map failures onto the pinned VehicleError taxonomy, so the stubs must catch
 * exactly what the real CarService throws on an AAOS image.
 */
open class CarInternalErrorException(message: String) : RuntimeException(message)

open class PropertyAccessDeniedSecurityException(message: String) : SecurityException(message)

open class PropertyNotAvailableException(message: String) : IllegalStateException(message)

open class PropertyNotAvailableAndRetryException(message: String) : IllegalStateException(message)
