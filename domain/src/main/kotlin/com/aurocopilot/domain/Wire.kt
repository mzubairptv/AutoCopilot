package com.aurocopilot.domain

/**
 * Wire-contract conventions shared by every wire-boundary object in :domain.
 *
 * Contract spec §0 + ADR-015:
 *  - Every object crossing a wire boundary (L3→L5, L5→L6, L6→L7, L7→L8) carries a
 *    [SCHEMA_VERSION_FIELD]-named `schemaVersion: Int` field, starting at [CURRENT].
 *  - `UUID` (java.util.UUID, RFC 4122) is used for every `*Id` field.
 *  - `Instant` (java.time.Instant, UTC, millisecond precision) is used for every timestamp.
 *  - `enum X { ... }` is a CLOSED set — receivers must reject unknown values, never coerce.
 */
const val SCHEMA_VERSION_FIELD: String = "schemaVersion"

/** Current wire-contract schema version (ADR-015). Bump on any breaking field change. */
const val CURRENT_SCHEMA_VERSION: Int = 1

/**
 * Fail-closed guard used in the `init` block of every wire-boundary data class (ADR-015):
 * only the pinned [CURRENT_SCHEMA_VERSION] is accepted. A value from a FUTURE schema version
 * (e.g. `2` after a breaking bump) describes a shape this receiver cannot interpret, so it is
 * REJECTED at parse/construction time — never silently accepted and left to fail deep in a
 * pipeline (spec §0 fail-closed discipline).
 */
fun requireSchemaVersion(schemaVersion: Int) {
    require(schemaVersion == CURRENT_SCHEMA_VERSION) {
        "schemaVersion must be the pinned CURRENT_SCHEMA_VERSION ($CURRENT_SCHEMA_VERSION) " +
            "(ADR-015 fail-closed), was: $schemaVersion"
    }
}

/**
 * Closed-enum parse per contract spec §0: an unrecognized value is REJECTED (thrown),
 * never coerced onto a default or an `OTHER`/`UNKNOWN` bucket. Mapping an unrecognized
 * value onto an existing enum constant would manufacture a state the sender never asserted.
 */
inline fun <reified E : Enum<E>> parseClosedEnum(raw: String, enumName: String): E =
    enumValues<E>().firstOrNull { it.name == raw }
        ?: throw IllegalArgumentException(
            "Unknown $enumName value '$raw' — closed enum per contract spec §0, refusing to coerce"
        )
