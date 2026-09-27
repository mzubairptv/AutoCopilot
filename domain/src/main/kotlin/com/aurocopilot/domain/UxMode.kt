package com.aurocopilot.domain

/**
 * Driving-state awareness (contract spec §12; ADR-062, ACR accepted 2026-09-27) — the
 * platform's answer to "is distraction optimization required right now", read from
 * `CarUxRestrictionsManager` on the AAOS rung and NEVER inferred from gear or speed: the
 * platform's own `CarDrivingStateService` already owns that derivation, and a second
 * source of truth would silently disagree with it.
 *
 * Three-valued and fail-closed:
 *  - [DRIVING] — the platform requires distraction optimization (the car is not parked);
 *  - [PARKED]  — the platform says it does not;
 *  - [UNKNOWN] — the source is absent, has not answered, or failed. UNKNOWN is the
 *    RESTRICTIVE member: a consumer gating behaviour treats it like [DRIVING], never
 *    collapses it to [PARKED]. Absence is not a parked car.
 *
 * Wire strings equal the member names; [fromWire] REJECTS an unrecognized value rather
 * than coercing it (spec §0 closed-set rule).
 */
enum class UxMode {
    DRIVING,
    PARKED,
    UNKNOWN,
    ;

    companion object {
        /** Closed-enum parse (spec §0): an unrecognized value throws, never coerces. */
        fun fromWire(raw: String): UxMode = parseClosedEnum(raw, "UxMode")
    }
}
