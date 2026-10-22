package com.aurocopilot.tooling

/**
 * ADR-092 (closes ADR-087's open question): which vehicle sensors each analytics answer reads —
 * the ONE map both analytics paths authorize against. The ninth tool used to be authorized when
 * ANY readable signal was permitted, and the rule leg was not authorized at all; now:
 *
 *  - the executor's analytics arm checks, on top of ADR-087 D2's group precondition, that every
 *    sensor in the kind's [AnalyticsSensors.AllOf] set that this vehicle exposes is permitted
 *    (each denial audited) — a sensor the car does not expose is never read, so it needs no grant;
 *  - the narrator asks the same policy (through an [AnalyticsSensorGate]) about what it actually
 *    reads, on BOTH paths: a roll-up shows only permitted signals, any other answer is refused,
 *    stated, when one of its sensors is denied.
 *
 * Ids are capability ids (`MetricIds` in `:domain-analytics` equals them; `:tooling` may not name
 * that module, so a test pins the literals). Trip figures — distance, duration, average and
 * maximum speed, idle time, the acceleration/braking/consistency score components — are all
 * integrated from [VEHICLE_SPEED]. Consumption, and the score's efficiency component, also read
 * [ENGINE_FUEL_RATE] or [HV_BATTERY_POWER_KW] (the engine's defaults).
 */
object AnalyticsSensorRequirements {
    const val VEHICLE_SPEED: String = "VEHICLE_SPEED"
    const val ENGINE_RPM: String = "ENGINE_RPM"
    const val ENGINE_FUEL_RATE: String = "ENGINE_FUEL_RATE"
    const val HV_BATTERY_POWER_KW: String = "HV_BATTERY_POWER_KW"

    /** A trip's own figures. */
    private val TRIP: Set<String> = setOf(VEHICLE_SPEED)

    /** A trip's figures plus anything consumption feeds (efficiency, the score, comparisons). */
    private val TRIP_WITH_CONSUMPTION: Set<String> = setOf(VEHICLE_SPEED, ENGINE_FUEL_RATE, HV_BATTERY_POWER_KW)

    private val BY_KIND: Map<String, AnalyticsSensors> = mapOf(
        "VEHICLE_STATUS" to AnalyticsSensors.EachPermitted,
        "CURRENT_SPEED" to AnalyticsSensors.AllOf(setOf(VEHICLE_SPEED)),
        "CURRENT_RPM" to AnalyticsSensors.AllOf(setOf(ENGINE_RPM)),
        "LAST_TRIP" to AnalyticsSensors.AllOf(TRIP_WITH_CONSUMPTION),
        "AVERAGE_SPEED" to AnalyticsSensors.AllOf(TRIP),
        "EFFICIENCY" to AnalyticsSensors.AllOf(TRIP_WITH_CONSUMPTION),
        "DRIVING_SCORE" to AnalyticsSensors.AllOf(TRIP_WITH_CONSUMPTION),
        "SCORE_EXPLANATION" to AnalyticsSensors.AllOf(TRIP_WITH_CONSUMPTION),
        "TRIP_COMPARISON" to AnalyticsSensors.AllOf(TRIP_WITH_CONSUMPTION),
        "DISTANCE_OVER_PERIOD" to AnalyticsSensors.AllOf(TRIP),
        // The tool path carries no utterance, so a trend is the speed trend; the rule leg's narrator
        // gates the metric the utterance actually names (speed or RPM).
        "TREND" to AnalyticsSensors.AllOf(setOf(VEHICLE_SPEED)),
        "VEHICLE_HEALTH" to AnalyticsSensors.EachPermitted,
    )

    /** The kind's sensors; null for an id outside the closed twelve (never a guessed sibling). */
    fun forKind(kind: String): AnalyticsSensors? = BY_KIND[kind]
}

/** What an analytics answer may read. */
sealed interface AnalyticsSensors {
    /** Every one of these that the vehicle exposes must be permitted, or the answer is refused. */
    data class AllOf(val ids: Set<String>) : AnalyticsSensors

    /** A roll-up over every discovered signal: each appears only if it is itself permitted. */
    data object EachPermitted : AnalyticsSensors
}

/** One sensor's standing for an analytics read. */
enum class SensorAccess {
    /** The vehicle exposes it and the policy engine allows reading it. */
    PERMITTED,

    /** The vehicle exposes it and the policy engine denies reading it (audited). */
    DENIED,

    /** The vehicle does not expose it (or not readably) — nothing to read, nothing to grant. */
    NOT_PRESENT,
}

/**
 * The narrator's question to the policy engine: may this one sensor be read for an analytics
 * answer? The composition root binds [CommandExecutor.analyticsSensorAccess] — the SAME policy
 * evaluation and audit as the executor's own reads, so the two paths cannot disagree.
 *
 * [correlationId] is the id a denial is audited under: the turn's on the rule leg, the tool
 * call's on the tool path (ADR-094; before it every check got a fresh id, so a denial could not
 * be tied to the turn that caused it). Null only when no turn is in flight (a unit test).
 */
fun interface AnalyticsSensorGate {
    fun access(sensorId: String, correlationId: java.util.UUID?): SensorAccess

    companion object {
        /**
         * Every sensor permitted — for narrator unit tests ONLY. The composition root always binds
         * the policy-backed gate (pinned by the graph's wiring test).
         */
        val UNGATED: AnalyticsSensorGate = AnalyticsSensorGate { _, _ -> SensorAccess.PERMITTED }
    }
}
