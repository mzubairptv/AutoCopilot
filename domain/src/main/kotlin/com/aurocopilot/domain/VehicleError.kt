package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * Typed failure, contract spec §6 (Phase 0.2 Part 21 error architecture). Never a bare
 * exception string; never overloaded onto `VehicleCommandResult` so that read-path failures
 * have the same shape as write-path failures (Part 21).
 *
 * @property type one of the 11 canonical [ErrorType]s — closed set
 * @property internalDetail logged only, never shown to the user (Part 21 propagation rule)
 * @property userTemplateKey key into the localized template table, not the message itself;
 *   per-language conversion templates are a later-layer concern
 * @property layer where the error was caught, from the closed set in [ErrorLayer]
 */
data class VehicleError(
    val schemaVersion: Int,
    val errorId: UUID,
    val type: ErrorType,
    val internalDetail: String,
    val userTemplateKey: String,
    val correlationId: UUID?,
    val layer: String,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(ErrorLayer.isValid(layer)) {
            "Unknown error layer '$layer' — closed set per contract spec §6 " +
                "(allowed: ${ErrorLayer.ALLOWED})"
        }
        require(userTemplateKey.isNotBlank()) { "userTemplateKey must not be blank" }
    }
}

/**
 * spec §6 — the 11 canonical error types (Phase 0.2 Part 21), closed set:
 * AI_ERROR, ASR_ERROR, TTS_ERROR, RAG_ERROR, VALIDATION_ERROR, POLICY_ERROR,
 * PERMISSION_ERROR, CAPABILITY_ERROR, VEHICLE_ERROR, TIMEOUT, STATE_VERIFICATION_ERROR.
 */
enum class ErrorType {
    AI_ERROR,
    ASR_ERROR,
    TTS_ERROR,
    RAG_ERROR,
    VALIDATION_ERROR,
    POLICY_ERROR,
    PERMISSION_ERROR,
    CAPABILITY_ERROR,
    VEHICLE_ERROR,
    TIMEOUT,
    STATE_VERIFICATION_ERROR;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ErrorType = parseClosedEnum(raw, "ErrorType")
    }
}

/**
 * spec §6: `layer : String // "L5" | "L6" | "L7" | "L8" | "L9" | "L2" | "L3" | "L4"` —
 * the field is pinned as `String`; this object keeps the layer set closed.
 */
object ErrorLayer {
    const val L2: String = "L2"
    const val L3: String = "L3"
    const val L4: String = "L4"
    const val L5: String = "L5"
    const val L6: String = "L6"
    const val L7: String = "L7"
    const val L8: String = "L8"
    const val L9: String = "L9"

    val ALLOWED: Set<String> = setOf(L2, L3, L4, L5, L6, L7, L8, L9)

    fun isValid(raw: String): Boolean = raw in ALLOWED

    /** Closed-set parse per spec §0: unknown values are rejected, never coerced. */
    fun fromWire(raw: String): String =
        if (isValid(raw)) raw
        else throw IllegalArgumentException(
            "Unknown error layer '$raw' — closed set per contract spec §6"
        )
}
