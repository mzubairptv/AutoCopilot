package com.aurocopilot.agent.analytics

import com.aurocopilot.agent.conversation.AnalyticsFact
import com.aurocopilot.agent.conversation.AnalyticsFactProvenance
import com.aurocopilot.agent.conversation.AnalyticsTurnAnswer
import com.aurocopilot.agent.conversation.AnalyticsTurnLeg
import com.aurocopilot.agent.conversation.AnalyticsValue
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.tooling.AnalyticsSensorGate
import com.aurocopilot.tooling.AnalyticsSensorRequirements
import com.aurocopilot.tooling.AnalyticsSensors
import com.aurocopilot.tooling.SensorAccess
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The analytics answer leg: **match → retrieve → narrate**.
 *
 * The "calculate" step is not here and that is the point. It already happened, in
 * [com.aurocopilot.domain.analytics.AnalyticsEngine] over recorded samples, before this class
 * was reached. This class reads typed results through [AnalyticsQueries] and decides what to
 * SAY about them.
 *
 * ## The one rule
 *
 * **No number printed by this class was computed by it.** Every magnitude comes from a
 * `TripSummary`, a `DrivingScore`, a `MetricValue` or a [SeriesSummary] — the analytics
 * layer's own output. The three things this class may do to a number are: convert its unit
 * (via [Units], deterministically), round it for display (via [Units.formatNumber]), and
 * choose whether to mention it at all. If a figure is absent, the answer says so with the
 * reason; it never substitutes a zero, an estimate, or a plausible round number.
 *
 * That constraint is what makes "the assistant must never calculate authoritative analytics
 * numbers itself" a property of the code rather than an instruction in a prompt.
 */
class AnalyticsNarrator(
    private val queries: AnalyticsQueries,
    private val units: Units = Units.METRIC,
    private val matcher: AnalyticsIntentMatcher = AnalyticsIntentMatcher(),
    private val texts: AnalyticsRegisterTexts = AnalyticsRegisterTexts(),
    private val clock: () -> Instant = { Instant.now() },
    /**
     * Plan Phase 5: true when the bound vehicle is the simulator. Every grounded answer then carries
     * the register's [RegisterTexts.simulatedSuffix]; false (the default) changes nothing.
     */
    private val simulatedData: Boolean = false,
    /**
     * ADR-092: the policy engine's answer for each sensor an answer reads — asked on BOTH paths (the
     * rule leg and the ninth tool), so neither can speak from a signal the driver has not permitted.
     * The composition root binds the executor's gate; [AnalyticsSensorGate.UNGATED] is for unit tests.
     */
    private val sensorGate: AnalyticsSensorGate = AnalyticsSensorGate.UNGATED,
) : AnalyticsTurnLeg {

    /**
     * ADR-094: the correlation id the sensor gate audits a denial under — the turn's (rule leg) or
     * the tool call's (ninth tool). Thread-confined: the gate is consulted synchronously inside the
     * answer that set it, and two sessions may answer at once on different threads.
     *
     * WARNING: this holds only while answering never SUSPENDS. If the narrator gains a suspend
     * point, a resumed coroutine may run on another thread and lose (or borrow) the id — switch to
     * `ThreadLocal.asContextElement()` at that point.
     */
    private val correlation = ThreadLocal<java.util.UUID?>()

    private fun <T> correlatedWith(id: java.util.UUID, block: () -> T): T {
        val previous = correlation.get()
        correlation.set(id)
        try {
            return block()
        } finally {
            correlation.set(previous)
        }
    }

    private fun access(sensorId: String) = sensorGate.access(sensorId, correlation.get())

    override fun answer(utterance: String, language: Language?, turnId: java.util.UUID): AnalyticsTurnAnswer? =
        correlatedWith(turnId) { answer(utterance, language) }

    /** The ninth tool's entry, correlated to its tool call (see [correlation]). */
    fun answerKind(kind: AnalyticsQueryKind, language: Language?, correlationId: java.util.UUID): AnalyticsTurnAnswer =
        correlatedWith(correlationId) { answerKind(kind, language) }

    override fun answer(utterance: String, language: Language?): AnalyticsTurnAnswer? {
        val kind = matcher.match(utterance) ?: return null
        // An explicit register wins (voice LangID / validated decode); otherwise the
        // utterance's own script decides. Never coerced from Urdu into English.
        val register = language ?: matcher.detectRegister(utterance)
        return decorate(narrate(kind, register, utterance), register)
    }

    /**
     * ACR-N1 (the ninth tool): kind-ADDRESSED narration. The tool path arrives with the kind
     * already selected — by the model through `query_vehicle_analytics`, validated closed at
     * L5 — not with an utterance to match, so the two window kinds take their deterministic
     * defaults (no invented window to parse from nothing). The register rules are the rule
     * leg's: an explicit register wins; none supplied renders in EN, because nothing was
     * detected to coerce. Same narration machinery, same one rule about numbers.
     */
    fun answerKind(kind: AnalyticsQueryKind, language: Language?): AnalyticsTurnAnswer {
        val register = language ?: Language.EN
        return decorate(narrate(kind, register, ""), register)
    }

    /** The register/simulator dressing both narration entries share (extracted, not copied). */
    private fun decorate(answer: AnalyticsTurnAnswer, register: Language): AnalyticsTurnAnswer {
        val dressed = answer.copy(language = register)
        if (!simulatedData || !dressed.grounded) return dressed
        return dressed.copy(text = dressed.text + texts.forRegister(register).simulatedSuffix)
    }

    private fun narrate(
        kind: AnalyticsQueryKind,
        register: Language,
        utterance: String,
    ): AnalyticsTurnAnswer {
        // One immutable table per narration: the register is resolved once and passed to
        // every branch as a parameter. Nothing is stored on the instance, so concurrent
        // narrations cannot observe each other's register and no cleanup is needed on throw.
        val text = texts.forRegister(register)
        // ADR-092: a fixed-sensor answer is refused, stated, when the policy denies ANY sensor it
        // reads (never answered "from the rest"); a roll-up filters per signal inside its branch.
        val sensors = sensorsFor(kind, utterance)
        if (sensors is AnalyticsSensors.AllOf && sensors.ids.sorted().any { access(it) == SensorAccess.DENIED }) {
            return unavailable(text.notPermitted, UnavailableReasons.SENSOR_NOT_PERMITTED, kind.name)
        }
        return when (kind) {
            AnalyticsQueryKind.VEHICLE_STATUS -> vehicleStatus(text)
            AnalyticsQueryKind.CURRENT_SPEED -> singleLiveMetric(MetricIds.VEHICLE_SPEED, kind, text)
            AnalyticsQueryKind.CURRENT_RPM -> singleLiveMetric(MetricIds.ENGINE_RPM, kind, text)
            AnalyticsQueryKind.LAST_TRIP -> lastTrip(text)
            AnalyticsQueryKind.AVERAGE_SPEED -> averageSpeed(text)
            AnalyticsQueryKind.EFFICIENCY -> efficiency(text)
            AnalyticsQueryKind.DRIVING_SCORE -> drivingScore(text)
            AnalyticsQueryKind.SCORE_EXPLANATION -> scoreExplanation(text)
            AnalyticsQueryKind.TRIP_COMPARISON -> tripComparison(text)
            AnalyticsQueryKind.DISTANCE_OVER_PERIOD -> distanceOverPeriod(text, utterance)
            AnalyticsQueryKind.TREND -> trend(text, utterance)
            AnalyticsQueryKind.VEHICLE_HEALTH -> vehicleHealth(text)
        }
    }

    // ------------------------------------------------------------------ kinds

    /** A live roll-up: only signals the car actually published, each named. */
    private fun vehicleStatus(text: RegisterTexts): AnalyticsTurnAnswer {
        // All discovered statuses are read ONCE; the unfiltered list is what supplies the
        // refusal reason (a metric may be present but erroring), while only the readable
        // ones become facts and prose.
        val discovered = queries.metricStatuses()
        // ADR-092: a roll-up names only signals the policy permits; when the car HAS signals and
        // none is permitted, that is said — it is not the same as "no live signals".
        val allStatuses = discovered.filter(::permitted)
        if (discovered.isNotEmpty() && allStatuses.isEmpty()) {
            return unavailable(text.notPermitted, UnavailableReasons.SENSOR_NOT_PERMITTED, "VEHICLE_STATUS")
        }
        val statuses = allStatuses.filter { it.hasValue }
        if (statuses.isEmpty()) {
            return unavailable(text.noLiveMetrics, noSignalReason(allStatuses), "VEHICLE_STATUS")
        }
        val facts = statuses.map { it.toFact(text) }
        val spoken = statuses.mapNotNull { status ->
            val rendered = renderLive(status, text) ?: return@mapNotNull null
            "${labelFor(status.id)} $rendered"
        }
        if (spoken.isEmpty()) {
            return unavailable(text.noLiveMetrics, noSignalReason(allStatuses), "VEHICLE_STATUS")
        }
        return AnalyticsTurnAnswer(
            text = text.vehicleStatus.replace("{summary}", spoken.joinToString(text.listSeparator)),
            queryKind = "VEHICLE_STATUS",
            grounded = true,
            facts = facts,
        )
    }

    /** One live metric. A signal this vehicle does not expose is named as such, never as 0. */
    private fun singleLiveMetric(
        metricId: String,
        kind: AnalyticsQueryKind,
        text: RegisterTexts,
    ): AnalyticsTurnAnswer {
        val status = queries.metricStatuses().firstOrNull { it.id == metricId }
            ?: return unavailable(
                text.noSuchMetric.replace("{label}", labelFor(metricId)),
                UnavailableReasons.NO_SUCH_METRIC,
                kind.name,
            )
        if (!status.hasValue) {
            return unavailable(
                text.noValueYet.replace("{label}", labelFor(metricId)),
                status.unavailableReason ?: "no reading recorded yet",
                kind.name,
                facts = listOf(status.toFact(text)),
            )
        }
        val rendered = renderLive(status, text) ?: return unavailable(
            text.noValueYet.replace("{label}", labelFor(metricId)),
            status.unavailableReason ?: "value could not be rendered",
            kind.name,
            facts = listOf(status.toFact(text)),
        )
        return AnalyticsTurnAnswer(
            text = text.liveValue
                .replace("{label}", labelFor(metricId))
                .replace("{value}", rendered)
                .replace(
                    "{age}",
                    status.ageSeconds?.let { text.freshnessNote.replace("{age}", ageText(it)) } ?: "",
                ),
            queryKind = kind.name,
            grounded = true,
            facts = listOf(status.toFact(text)),
        )
    }

    /** The most recent trip. Names only the figures that exist. */
    private fun lastTrip(text: RegisterTexts): AnalyticsTurnAnswer {
        val trip = queries.latestTrip()
            ?: return unavailable(text.noTrips, UnavailableReasons.TRIP_TOO_SHORT, "LAST_TRIP")

        val facts = mutableListOf<AnalyticsFact>()
        val clauses = mutableListOf<String>()

        trip.distanceKm?.let { km ->
            val shown = units.distanceKmToDisplay(km)
            facts += AnalyticsFact(
                "trip.distanceKm",
                AnalyticsValue.Number(shown),
                units.distanceUnit,
                AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += text.distance.replace("{value}", Units.formatNumber(shown))
                .replace("km", units.distanceUnit)
        }
        trip.durationSeconds?.let { seconds ->
            facts += AnalyticsFact(
                "trip.durationSeconds",
                AnalyticsValue.Number(seconds.toDouble()),
                SECONDS_UNIT,
                provenance = AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += "${text.duration} ${text.durationText(seconds)}"
        }
        trip.avgSpeedKph?.let { kph ->
            val shown = units.speedKphToDisplay(kph)
            facts += AnalyticsFact(
                "trip.avgSpeedKph",
                AnalyticsValue.Number(shown),
                units.speedUnit,
                AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += text.averageSpeed
                .replace("{value}", Units.formatNumber(shown))
                .replace("km/h", units.speedUnit)
        }
        trip.maxSpeedKph?.let { kph ->
            val shown = units.speedKphToDisplay(kph)
            facts += AnalyticsFact(
                "trip.maxSpeedKph",
                AnalyticsValue.Number(shown),
                units.speedUnit,
                AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += text.maxSpeed
                .replace("{value}", Units.formatNumber(shown))
                .replace("km/h", units.speedUnit)
        }
        trip.drivingScore?.overall?.let { overall ->
            facts += AnalyticsFact(
                "score.overall",
                AnalyticsValue.Number(overall),
                provenance = AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += text.score.replace("{value}", Units.formatNumber(overall))
        }
        if (clauses.isEmpty()) {
            return unavailable(
                text.noValueYet.replace("{label}", "trip figures"),
                "trip has no computed figures yet",
                "LAST_TRIP",
            )
        }
        return AnalyticsTurnAnswer(
            text = text.tripSummary
                .replace("{tripName}", text.lastTripNoun)
                .replace("{clauses}", clauses.joinToString(text.clauseSeparator)),
            queryKind = "LAST_TRIP",
            grounded = true,
            facts = facts,
        )
    }

    private fun averageSpeed(text: RegisterTexts): AnalyticsTurnAnswer {
        val trip = queries.latestTrip()
            ?: return unavailable(text.noTrips, UnavailableReasons.TRIP_TOO_SHORT, "AVERAGE_SPEED")
        val kph = trip.avgSpeedKph
            ?: return unavailable(text.noTrips, UnavailableReasons.INSUFFICIENT_SAMPLES, "AVERAGE_SPEED")
        val shown = units.speedKphToDisplay(kph)
        return AnalyticsTurnAnswer(
            text = text.averageSpeed
                .replace("{value}", Units.formatNumber(shown))
                .replace("km/h", units.speedUnit),
            queryKind = "AVERAGE_SPEED",
            grounded = true,
            facts = listOf(
                AnalyticsFact(
                    "trip.avgSpeedKph",
                    AnalyticsValue.Number(shown),
                    units.speedUnit,
                    AnalyticsFactProvenance.HISTORICAL,
                ),
            ),
        )
    }

    /**
     * Efficiency. The branch most vehicles cannot answer, which is why the "I don't have
     * fuel-consumption data for this trip" path is a first-class outcome here rather than an
     * afterthought — on the AAOS image it is the ONLY reachable path.
     */
    private fun efficiency(text: RegisterTexts): AnalyticsTurnAnswer {
        val trip = queries.completedTrips(limit = SCAN_TRIPS_FOR_EFFICIENCY)
            .firstOrNull { it.fuelConsumptionLPer100Km != null || it.energyConsumptionWhPerKm != null }
            ?: return unavailable(
                text.noEfficiency,
                UnavailableReasons.NO_CONSUMPTION_SOURCE,
                "EFFICIENCY",
            )
        val facts = mutableListOf<AnalyticsFact>()
        val clauses = mutableListOf<String>()
        trip.fuelConsumptionLPer100Km?.let { per100Km ->
            val shown = units.fuelPer100KmToDisplay(per100Km)
            facts += AnalyticsFact(
                "efficiency.fuelConsumption",
                AnalyticsValue.Number(shown),
                units.fuelEfficiencyUnit,
                AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += "${Units.formatNumber(shown)} ${units.fuelEfficiencyUnit}"
        }
        trip.energyConsumptionWhPerKm?.let { whPerKm ->
            facts += AnalyticsFact(
                "efficiency.energyConsumption",
                AnalyticsValue.Number(whPerKm),
                "Wh/km",
                AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += "${Units.formatNumber(whPerKm)} Wh/km"
        }
        return AnalyticsTurnAnswer(
            text = text.efficiencySummary.replace("{clauses}", clauses.joinToString(text.clauseSeparator)),
            queryKind = "EFFICIENCY",
            grounded = true,
            facts = facts,
        )
    }

    private fun drivingScore(text: RegisterTexts): AnalyticsTurnAnswer {
        val scored = queries.latestScore()
            ?: return unavailable(text.noScore, UnavailableReasons.TRIP_TOO_SHORT, "DRIVING_SCORE")
        val overall = scored.second.overall
            ?: return unavailable(
                text.noScore,
                scored.second.unavailableReason ?: UnavailableReasons.INSUFFICIENT_SAMPLES,
                "DRIVING_SCORE",
            )
        val coveragePercent = (scored.second.coverage * 100).roundToLong()
        return AnalyticsTurnAnswer(
            text = text.scoreWithCoverage
                .replace("{score}", Units.formatNumber(overall))
                .replace("{coverage}", coveragePercent.toString()),
            queryKind = "DRIVING_SCORE",
            grounded = true,
            facts = scoreFacts(scored.second),
        )
    }

    /**
     * "Why was my score lower?" — answered from the score's OWN scored components, weakest
     * first. An UNAVAILABLE component is never named: it is reported through coverage, and
     * blaming a driver for something the engine never had data for would be a fabrication.
     */
    private fun scoreExplanation(text: RegisterTexts): AnalyticsTurnAnswer {
        val scored = queries.latestScore()
            ?: return unavailable(text.noScoreToExplain, UnavailableReasons.TRIP_TOO_SHORT, "SCORE_EXPLANATION")
        val score: DrivingScore = scored.second
        val overall = score.overall
            ?: return unavailable(
                text.noScoreToExplain,
                score.unavailableReason ?: UnavailableReasons.INSUFFICIENT_SAMPLES,
                "SCORE_EXPLANATION",
            )
        val weakest = score.components
            .filter { it.available && it.score != null }
            .sortedBy { it.score }
            .take(WEAKEST_COMPONENT_COUNT)
        if (weakest.isEmpty()) {
            return unavailable(
                text.noComponentsToExplain,
                UnavailableReasons.INSUFFICIENT_SAMPLES,
                "SCORE_EXPLANATION",
                facts = scoreFacts(score),
            )
        }
        val phrases = weakest.map { component ->
            text.componentPhrase
                .replace("{component}", componentLabel(component.id))
                .replace("{score}", Units.formatNumber(component.score ?: 0.0))
        }
        return AnalyticsTurnAnswer(
            text = text.scoreExplanation
                .replace("{score}", Units.formatNumber(overall))
                .replace("{clauses}", phrases.joinToString(text.clauseSeparator)),
            queryKind = "SCORE_EXPLANATION",
            grounded = true,
            facts = scoreFacts(score) + weakest.map { component ->
                AnalyticsFact(
                    "component.${component.id}",
                    AnalyticsValue.Number(component.score ?: 0.0),
                    provenance = AnalyticsFactProvenance.HISTORICAL,
                )
            },
        )
    }

    /**
     * Trip-over-trip. Both trips' figures ride along as facts, so "compared with what?" is
     * answerable from the reply's own ledger.
     */
    private fun tripComparison(text: RegisterTexts): AnalyticsTurnAnswer {
        val trips = queries.completedTrips(limit = 2)
        if (trips.isEmpty()) return unavailable(text.noTrips, UnavailableReasons.TRIP_TOO_SHORT, "TRIP_COMPARISON")
        if (trips.size < 2) {
            return AnalyticsTurnAnswer(
                text = text.onlyOneTrip,
                queryKind = "TRIP_COMPARISON",
                grounded = true,
                facts = trips[0].toFacts("trip.0"),
            )
        }
        val result = TripComparison.compare(latest = trips[0], previous = trips[1])
        if (result.isEmpty) {
            return AnalyticsTurnAnswer(
                text = text.tripsIdentical,
                queryKind = "TRIP_COMPARISON",
                grounded = true,
                facts = trips[0].toFacts("trip.0") + trips[1].toFacts("trip.1"),
            )
        }
        val clauses = result.deltas.mapNotNull { it.narrate(text, units) }
        return AnalyticsTurnAnswer(
            text = text.tripComparison.replace(
                "{clauses}",
                clauses.joinToString(text.clauseSeparator),
            ),
            queryKind = "TRIP_COMPARISON",
            grounded = true,
            facts = trips[0].toFacts("trip.0") +
                trips[1].toFacts("trip.1") +
                result.deltas.map { delta ->
                    AnalyticsFact(
                        "delta.${delta.comparisonKey}",
                        // The same conversion the prose applies (Units.convertDelta), so the
                        // ledger and the sentence can never disagree.
                        AnalyticsValue.Number(units.convertDelta(delta.comparisonKey, delta.change)),
                        comparisonUnit(delta.comparisonKey),
                        AnalyticsFactProvenance.CALCULATED,
                    )
                },
        )
    }

    /** "How much did I drive today / this week?" — the window comes from the utterance. */
    private fun distanceOverPeriod(text: RegisterTexts, utterance: String): AnalyticsTurnAnswer {
        val window = windowFor(utterance)
        val summary = queries.periodSummary(window)
        val distance = summary.totalDistanceKm
            ?: return unavailable(text.noTripsInPeriod, UnavailableReasons.TRIP_TOO_SHORT, "DISTANCE_OVER_PERIOD")
        val shown = units.distanceKmToDisplay(distance)
        val facts = mutableListOf(
            AnalyticsFact(
                "period.distanceKm",
                AnalyticsValue.Number(shown),
                units.distanceUnit,
                AnalyticsFactProvenance.HISTORICAL,
            ),
            AnalyticsFact(
                "period.tripCount",
                AnalyticsValue.Number(summary.tripCount.toDouble()),
                provenance = AnalyticsFactProvenance.HISTORICAL,
            ),
        )
        val clauses = mutableListOf(
            text.distance.replace("{value}", Units.formatNumber(shown)).replace("km", units.distanceUnit),
        )
        summary.totalDurationSeconds?.let { seconds ->
            facts += AnalyticsFact(
                "period.durationSeconds",
                AnalyticsValue.Number(seconds.toDouble()),
                SECONDS_UNIT,
                provenance = AnalyticsFactProvenance.HISTORICAL,
            )
            clauses += "${text.duration} ${text.durationText(seconds)}"
        }
        return AnalyticsTurnAnswer(
            text = text.periodSummary.replace("{clauses}", clauses.joinToString(text.clauseSeparator)),
            queryKind = "DISTANCE_OVER_PERIOD",
            grounded = true,
            facts = facts,
        )
    }

    /**
     * A trend: the real min/max/average of a recorded window.
     *
     * Which metric the question is about is decided from the utterance's own nouns, not a
     * model guess — a trend the data cannot support is better answered with the reason than
     * with another signal's numbers.
     */
    private fun trend(text: RegisterTexts, utterance: String): AnalyticsTurnAnswer {
        val metricId = trendMetricFor(utterance)
        val summary = queries.seriesSummary(metricId, clock().minus(TREND_WINDOW), clock())
        // Every narrated figure must exist: a missing min/max/average is refused with the
        // reason, never filled in with a zero (the narrator's one rule). The count guard
        // keeps a one-sample series from being narrated as a trend.
        val rawMin = summary.min
        val rawMax = summary.max
        val rawAvg = summary.avg
        if (summary.count < MIN_TREND_SAMPLES || rawMin == null || rawMax == null || rawAvg == null) {
            return unavailable(
                text.noTrend,
                UnavailableReasons.INSUFFICIENT_SAMPLES,
                "TREND",
                facts = listOf(
                    AnalyticsFact(
                        "trend.$metricId.count",
                        AnalyticsValue.Number(summary.count.toDouble()),
                        provenance = AnalyticsFactProvenance.CALCULATED,
                    ),
                ),
            )
        }
        fun convert(raw: Double): Double = when (metricId) {
            MetricIds.VEHICLE_SPEED -> units.speedKphToDisplay(raw * Units.MPS_TO_KPH)
            MetricIds.RANGE_REMAINING -> units.distanceKmToDisplay(raw / 1000.0)
            else -> raw
        }
        val unit = units.unitFor(metricId)
        val min = convert(rawMin)
        val max = convert(rawMax)
        val avg = convert(rawAvg)
        return AnalyticsTurnAnswer(
            text = text.trendSummary
                .replace("{label}", labelFor(metricId))
                .replace("{window}", text.trendWindow)
                .replace("{min}", Units.formatNumber(min))
                .replace("{max}", Units.formatNumber(max))
                .replace("{avg}", Units.formatNumber(avg))
                .replace("{unit}", unitSuffix(unit)),
            queryKind = "TREND",
            grounded = true,
            facts = listOf(
                AnalyticsFact("trend.$metricId.min", AnalyticsValue.Number(min), unit, AnalyticsFactProvenance.CALCULATED),
                AnalyticsFact("trend.$metricId.max", AnalyticsValue.Number(max), unit, AnalyticsFactProvenance.CALCULATED),
                AnalyticsFact("trend.$metricId.avg", AnalyticsValue.Number(avg), unit, AnalyticsFactProvenance.CALCULATED),
            ),
        )
    }

    /**
     * Data health — explicitly about DATA, never about a mechanical fault. There is no DTC
     * source on this platform, so the answer says what is fresh and what is stale and stops.
     */
    private fun vehicleHealth(text: RegisterTexts): AnalyticsTurnAnswer {
        // ADR-092: counted over permitted signals only. Evaluated per signal ONCE (a denial is audited).
        val allowed = queries.metricStatuses().map { it.id }.associateWith { access(it) != SensorAccess.DENIED }
        if (allowed.isNotEmpty() && allowed.values.none { it }) {
            return unavailable(text.notPermitted, UnavailableReasons.SENSOR_NOT_PERMITTED, "VEHICLE_HEALTH")
        }
        val health = queries.healthSummary { allowed[it] == true }
        if (health.totalCount == 0) {
            return unavailable(text.noHealthData, UnavailableReasons.NO_TELEMETRY_RECORDED, "VEHICLE_HEALTH")
        }
        return AnalyticsTurnAnswer(
            text = text.healthSummary.replace(
                "{clauses}",
                listOf(
                    text.freshSignals.replace("{count}", health.freshCount.toString()),
                    text.staleSignals.replace("{count}", health.staleCount.toString()),
                ).joinToString(text.listSeparator),
            ),
            queryKind = "VEHICLE_HEALTH",
            grounded = true,
            facts = listOf(
                AnalyticsFact("health.freshCount", AnalyticsValue.Number(health.freshCount.toDouble()), provenance = AnalyticsFactProvenance.CALCULATED),
                AnalyticsFact("health.staleCount", AnalyticsValue.Number(health.staleCount.toDouble()), provenance = AnalyticsFactProvenance.CALCULATED),
                AnalyticsFact("health.noDataCount", AnalyticsValue.Number(health.noDataCount.toDouble()), provenance = AnalyticsFactProvenance.CALCULATED),
            ),
        )
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Builds an answer whose whole content is "I don't have that", carrying the reason.
     *
     * This is the branch the product brief cares most about: an absent figure must be
     * stated, and the fact ledger records WHY, so a test can assert the reason rather than
     * merely that some text came back.
     */
    private fun unavailable(
        message: String,
        reason: String,
        kind: String,
        facts: List<AnalyticsFact> = emptyList(),
    ): AnalyticsTurnAnswer = AnalyticsTurnAnswer(
        text = message,
        queryKind = kind,
        grounded = false,
        facts = facts + AnalyticsFact(
            key = "answer.reason",
            value = null,
            provenance = AnalyticsFactProvenance.UNAVAILABLE,
            unavailableReason = reason,
        ),
        unavailableReason = reason,
    )

    /** One live metric rendered in display units, or null when there is nothing to render. */
    private fun renderLive(status: MetricStatus, text: RegisterTexts): String? {
        val fact = status.toFact(text)
        val value = fact.value ?: return null
        val unit = fact.unit
        return when (value) {
            is AnalyticsValue.Number -> buildString {
                append(Units.formatNumber(value.magnitude))
                if (unit != null) append(' ').append(unit)
            }
            is AnalyticsValue.Label -> value.rendered
        }
    }

    /**
     * One live reading as a fact, in DISPLAY units.
     *
     * The conversion lives here rather than in the prose so the ledger and the sentence can
     * never disagree — a fact that says `10` with unit `m/s` beside a reply that says
     * "36 km/h" is exactly the kind of split that makes a grounded answer untrustworthy.
     */
    private fun MetricStatus.toFact(text: RegisterTexts): AnalyticsFact {
        val reading = reading
        if (reading !is MetricValue.Success) {
            return AnalyticsFact(
                key = "metric.$id",
                value = null,
                provenance = AnalyticsFactProvenance.UNAVAILABLE,
                unavailableReason = unavailableReason,
            )
        }
        val value = when (val raw = reading.value) {
            // A code-valued signal (gear, ignition, oil level) is said as a WORD from a closed table in
            // the reply's register (audit DC-1: "engine oil level 1 code" was the old reply); a code
            // the table does not know, or a non-integer, is said to be unrecognised, never guessed.
            is Value.NumberValue -> if (id in CodeWords.CODE_METRICS) {
                AnalyticsValue.Label(
                    CodeWords.wordFor(id, raw.v, text)
                        ?: text.unrecognisedCode.replace("{code}", Units.formatNumber(raw.v)),
                )
            } else {
                AnalyticsValue.Number(displayMagnitudeFor(id, raw.v))
            }
            // A boolean/enum signal reads as itself; no number is implied.
            is Value.BooleanValue -> AnalyticsValue.Label(if (raw.v) "on" else "off")
            is Value.StringValue -> AnalyticsValue.Label(raw.v)
            Value.NullValue -> return AnalyticsFact(
                key = "metric.$id",
                value = null,
                provenance = AnalyticsFactProvenance.UNAVAILABLE,
                unavailableReason = "the source reported a null reading",
            )
        }
        return AnalyticsFact(
            key = "metric.$id",
            value = value,
            unit = displayUnitFor(),
            provenance = AnalyticsFactProvenance.OBSERVED,
        )
    }

    /** SI in, display out. Only the signals that need conversion are converted. */
    private fun displayMagnitudeFor(id: String, raw: Double): Double = when (id) {
        MetricIds.VEHICLE_SPEED -> units.speedKphToDisplay(raw * Units.MPS_TO_KPH)
        MetricIds.RANGE_REMAINING -> units.distanceKmToDisplay(raw / 1000.0)
        else -> raw
    }

    /** The unit the reply shows, which is never the SI unit the source delivers. */
    private fun MetricStatus.displayUnitFor(): String? = when (id) {
        MetricIds.VEHICLE_SPEED -> units.speedUnit
        // A decoded code is a word; the descriptor's "code" unit must never be appended to it.
        in CodeWords.CODE_METRICS -> null
        else -> units.unitFor(id) ?: unit
    }

    private fun scoreFacts(score: DrivingScore): List<AnalyticsFact> = buildList {
        add(
            AnalyticsFact(
                key = "score.overall",
                value = AnalyticsValue.Number(score.overall ?: 0.0),
                provenance = AnalyticsFactProvenance.HISTORICAL,
            ),
        )
        add(
            AnalyticsFact(
                key = "score.coverage",
                value = AnalyticsValue.Number((score.coverage * 100).roundToLong().toDouble()),
                unit = "%",
                provenance = AnalyticsFactProvenance.HISTORICAL,
            ),
        )
    }

    /** Every figure a trip carries, keyed under [prefix] so two trips do not collide. */
    private fun TripSummary.toFacts(prefix: String): List<AnalyticsFact> = buildList {
        distanceKm?.let {
            add(AnalyticsFact("$prefix.distanceKm", AnalyticsValue.Number(units.distanceKmToDisplay(it)), units.distanceUnit, AnalyticsFactProvenance.HISTORICAL))
        }
        durationSeconds?.let {
            add(AnalyticsFact("$prefix.durationSeconds", AnalyticsValue.Number(it.toDouble()), SECONDS_UNIT, AnalyticsFactProvenance.HISTORICAL))
        }
        avgSpeedKph?.let {
            add(AnalyticsFact("$prefix.avgSpeedKph", AnalyticsValue.Number(units.speedKphToDisplay(it)), units.speedUnit, AnalyticsFactProvenance.HISTORICAL))
        }
        idleSeconds?.let {
            add(AnalyticsFact("$prefix.idleSeconds", AnalyticsValue.Number(it.toDouble()), SECONDS_UNIT, AnalyticsFactProvenance.HISTORICAL))
        }
        drivingScore?.overall?.let {
            add(AnalyticsFact("$prefix.drivingScore", AnalyticsValue.Number(it), provenance = AnalyticsFactProvenance.HISTORICAL))
        }
    }

    private fun TripDelta.narrate(text: RegisterTexts, units: Units): String? {
        // The magnitude is stated as a POSITIVE amount and the direction word carries the
        // sign: "idle time improved by 30 s" is what a driver reads, and
        // "improved by -30 s" is a sentence only an engineer would accept.
        val shown = Units.formatNumber(abs(units.convertDelta(comparisonKey, change)))
        val template = when (direction) {
            DeltaDirection.BETTER -> text.deltaBetter
            DeltaDirection.WORSE -> text.deltaWorse
            DeltaDirection.NEUTRAL, DeltaDirection.SAME -> text.deltaSame
        }
        return template
            .replace("{component}", comparisonLabel(comparisonKey))
            .replace("{change}", shown)
            .replace("{unit}", unitSuffix(comparisonUnit(comparisonKey)))
    }

    /** A leading space for a non-empty unit, so a dimensionless delta has no trailing gap. */
    private fun unitSuffix(unit: String?): String = if (unit.isNullOrBlank()) "" else " $unit"

    /** Applies the same conversion the fact ledger uses, so prose and facts agree. */
    private fun Units.convertDelta(key: String, change: Double): Double = when (key) {
        TripComparison.COMPARISON_DISTANCE_KM -> distanceKmToDisplay(change)
        TripComparison.COMPARISON_AVG_SPEED_KPH, TripComparison.COMPARISON_MAX_SPEED_KPH ->
            speedKphToDisplay(change)
        TripComparison.COMPARISON_EFFICIENCY_L_PER_100KM -> fuelPer100KmToDisplay(change)
        else -> change
    }

    /**
     * The unit a COMPARISON delta is stated in.
     *
     * [Units.unitFor] resolves metric ids; a comparison key is a different namespace, so
     * this is a separate mapping rather than a wider `when` over both. Getting it wrong is
     * not cosmetic: "idle time improved by 30" without a unit is a number a driver cannot
     * read.
     */
    private fun comparisonUnit(key: String): String? = when (key) {
        TripComparison.COMPARISON_DISTANCE_KM -> units.distanceUnit
        TripComparison.COMPARISON_AVG_SPEED_KPH, TripComparison.COMPARISON_MAX_SPEED_KPH ->
            units.speedUnit
        TripComparison.COMPARISON_DURATION_SECONDS, TripComparison.COMPARISON_IDLE_SECONDS -> SECONDS_UNIT
        TripComparison.COMPARISON_EFFICIENCY_L_PER_100KM -> units.fuelEfficiencyUnit
        else -> null
    }

    private fun comparisonLabel(key: String): String = when (key) {
        TripComparison.COMPARISON_DISTANCE_KM -> "distance"
        TripComparison.COMPARISON_DURATION_SECONDS -> "duration"
        TripComparison.COMPARISON_AVG_SPEED_KPH -> "average speed"
        TripComparison.COMPARISON_MAX_SPEED_KPH -> "top speed"
        TripComparison.COMPARISON_IDLE_SECONDS -> "idle time"
        TripComparison.COMPARISON_HARD_ACCELERATIONS -> "hard acceleration"
        TripComparison.COMPARISON_HARD_BRAKINGS -> "hard braking"
        TripComparison.COMPARISON_SCORE -> "driving score"
        TripComparison.COMPARISON_EFFICIENCY_L_PER_100KM -> "efficiency"
        else -> key
    }

    // An id the table does not know still renders (a future signal is not silenced), but every
    // id the provider can bind is named — MetricLabelsCoverageTest pins that.
    private fun labelFor(id: String): String = MetricLabels.forMetric(id) ?: id

    private fun componentLabel(id: String): String = when (id) {
        ScoreComponentIds.SMOOTH_ACCELERATION -> "acceleration"
        ScoreComponentIds.BRAKING_BEHAVIOR -> "braking"
        ScoreComponentIds.SPEED_CONSISTENCY -> "speed consistency"
        ScoreComponentIds.IDLE_TIME -> "idle time"
        ScoreComponentIds.EFFICIENCY -> "efficiency"
        // ACR-D3 (ADR-120, guardian): never the raw id "speeding" in a reply.
        ScoreComponentIds.SPEEDING -> "time above your speed limit"
        else -> id
    }

    /**
     * "This week" outranks "today" — a period question that names both windows means the
     * week, the wider and safer reading. No window word at all defaults to today, matching
     * the matcher's own default window.
     */
    private fun windowFor(utterance: String): Duration =
        if (matcher.matchesAny(utterance, WEEK_WORDS)) WEEK else TODAY

    /**
     * The series a trend question names. ADR-094 adds the vehicle's own range and fuel level (the
     * range conversion already existed but no words reached it — ADR-082's recorded item). Speed
     * stays the default for a trend that names nothing.
     */
    private fun trendMetricFor(utterance: String): String = when {
        matcher.matchesAny(utterance, RPM_WORDS) -> MetricIds.ENGINE_RPM
        matcher.matchesAny(utterance, RANGE_WORDS) -> MetricIds.RANGE_REMAINING
        matcher.matchesAny(utterance, FUEL_LEVEL_WORDS) -> MetricIds.FUEL_LEVEL
        else -> MetricIds.VEHICLE_SPEED
    }

    /**
     * ADR-092: the sensors THIS answer reads — the shared map, except a trend, whose metric the
     * utterance names (the tool path has none, so it is the speed trend the map lists).
     */
    internal fun sensorsFor(kind: AnalyticsQueryKind, utterance: String): AnalyticsSensors =
        if (kind == AnalyticsQueryKind.TREND) {
            AnalyticsSensors.AllOf(setOf(trendMetricFor(utterance)))
        } else {
            checkNotNull(AnalyticsSensorRequirements.forKind(kind.name)) { "no sensor set for analytics kind ${kind.name}" }
        }

    /** A roll-up member is shown unless the policy denies it (a derived or absent id has nothing to deny). */
    private fun permitted(status: MetricStatus): Boolean = access(status.id) != SensorAccess.DENIED

    private fun ageText(seconds: Long): String = when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m"
        else -> "${seconds / 3600}h"
    }

    private fun noSignalReason(statuses: List<MetricStatus>): String =
        statuses.firstOrNull()?.unavailableReason
            ?: "this vehicle exposes no analysable signals yet"

    companion object {
        const val WEAKEST_COMPONENT_COUNT: Int = 3

        /** How far back a trip scan looks for a trip that carries consumption data. */
        const val SCAN_TRIPS_FOR_EFFICIENCY: Int = 20

        /** Fewer samples than this is not a trend and is refused with a reason. */
        const val MIN_TREND_SAMPLES: Long = 3

        val TODAY: Duration = Duration.ofHours(24)
        val WEEK: Duration = Duration.ofDays(7)
        val TREND_WINDOW: Duration = Duration.ofMinutes(30)

        val WEEK_WORDS: List<String> = listOf("week", "hafte", "is hafte", "ہفتے", "هفتے")
        val RPM_WORDS: List<String> = listOf("rpm", "engine speed", "rev per minute")

        /** ADR-094: the vehicle's own range, in English, Roman Urdu and Urdu script. */
        val RANGE_WORDS: List<String> = listOf("range", "remaining distance", "baqi faasla", "baqi fasla", "رینج", "باقی فاصلہ")

        /**
         * ADR-094: the fuel LEVEL (not consumption — that is the efficiency question). Not "tel" /
         * "تیل": it also means engine oil, and an oil question must not get the fuel series.
         */
        val FUEL_LEVEL_WORDS: List<String> = listOf(
            "fuel level", "fuel", "tank", "petrol", "ٹینک", "پیٹرول", "ایندھن",
        )

        /** Durations are stored and compared in seconds; only prose converts them. */
        const val SECONDS_UNIT: String = "s"
    }
}