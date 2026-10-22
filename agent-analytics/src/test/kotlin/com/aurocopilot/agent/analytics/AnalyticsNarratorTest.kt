package com.aurocopilot.agent.analytics

import com.aurocopilot.agent.conversation.AnalyticsFactProvenance
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.UnavailableReasons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Narrator tests (Phase 3/4).
 *
 * The contract these tests exist to defend is not "does the text read nicely" — it is:
 *
 *  - every number in a reply came from recorded telemetry or the deterministic engine;
 *  - a figure the analytics layer does not have is STATED AS ABSENT, never rendered as
 *    zero, a guess, or a plausible round number;
 *  - the reply declares, per fact, whether it was observed, calculated, historical, or
 *    unavailable;
 *  - all three registers render, and the unit system is applied by code.
 *
 * A narrator that passes these is safe to put in front of a driver. One that fails them is
 * a hallucination source no prompt can discipline.
 */
class AnalyticsNarratorTest {

    private val t0 get() = ANALYTICS_T0

    private fun narrator(
        repository: FakeAnalyticsRepository,
        provider: FakeAnalyticsProvider,
        units: Units = Units.METRIC,
    ): AnalyticsNarrator = AnalyticsNarrator(
        queries = analyticsQueries(repository, provider) { t0 },
        units = units,
        clock = { t0 },
    )

    // ------------------------------------------------------------------ routing

    @Test
    fun `an utterance the leg does not own returns null so the ordinary chain runs`() {
        val narrator = narrator(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList()))
        assertNull(narrator.answer("set the temperature to 22", Language.EN))
        assertNull(narrator.answer("hello", Language.EN))
        assertNull(narrator.answer("", Language.EN))
    }

    // ------------------------------------------------------------------ live metrics

    @Test
    fun `a live speed is converted from SI to display units and tagged OBSERVED`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = analyticsSuccess(10.0, t0.minusSeconds(2))
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s")))

        val answer = assertNotNull(
            narrator(repository, provider).answer("what is my current speed", Language.EN),
        )

        assertEquals("CURRENT_SPEED", answer.queryKind)
        assertTrue(answer.grounded)
        // 10 m/s is 36 km/h; the stored unit is never shown raw.
        assertEquals(36.0, answer.facts.single().value.let { (it as AnalyticsValueNumber).magnitude })
        assertEquals("km/h", answer.facts.single().unit)
        assertEquals(AnalyticsFactProvenance.OBSERVED, answer.facts.single().provenance)
        assertTrue(answer.text.contains("36"), "text must carry the converted figure: ${answer.text}")
        assertTrue(answer.text.contains("km/h"), "text must carry the display unit: ${answer.text}")
        assertFalse(answer.text.contains("m/s"))
    }

    @Test
    fun `a metric with no reading is stated as absent, never as zero`() {
        val repository = FakeAnalyticsRepository()
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.ENGINE_RPM, unit = "rpm")))

        val answer = assertNotNull(
            narrator(repository, provider).answer("what is my rpm", Language.EN),
        )

        assertFalse(answer.grounded)
        assertNotNull(answer.unavailableReason)
        assertEquals(
            AnalyticsFactProvenance.UNAVAILABLE,
            answer.facts.first { it.key == "metric.${MetricIds.ENGINE_RPM}" }.provenance,
        )
        assertFalse(answer.text.contains("0"), "an absent figure must not be printed as 0: ${answer.text}")
    }

    @Test
    fun `a metric this vehicle does not publish is named as unsupported`() {
        val repository = FakeAnalyticsRepository()
        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList())).answer("what is my rpm", Language.EN),
        )
        assertEquals(UnavailableReasons.NO_SUCH_METRIC, answer.unavailableReason)
        assertFalse(answer.grounded)
    }

    @Test
    fun `a read error is reported as an error, not as a missing value`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = MetricValue.Error(
            analyticsVehicleError(com.aurocopilot.domain.ErrorType.CAPABILITY_ERROR),
            t0.minusSeconds(3),
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED)))

        val answer = assertNotNull(
            narrator(repository, provider).answer("what is my current speed", Language.EN),
        )
        assertTrue(answer.unavailableReason!!.contains("CAPABILITY_ERROR"))
        assertFalse(answer.grounded)
    }

    @Test
    fun `the live roll-up names only the signals the car actually published`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = analyticsSuccess(10.0, t0.minusSeconds(1))
        repository.readings[MetricIds.ENGINE_RPM] = analyticsSuccess(850.0, t0.minusSeconds(1))
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s"),
                analyticsDescriptor(MetricIds.ENGINE_RPM, unit = "rpm"),
                analyticsDescriptor("HVAC_FAN_CONTROL", unit = "level"), // never recorded
            ),
        )

        val answer = assertNotNull(
            narrator(repository, provider).answer("how is my car performing", Language.EN),
        )
        assertEquals("VEHICLE_STATUS", answer.queryKind)
        assertTrue(answer.text.contains("speed"))
        assertTrue(answer.text.contains("engine speed"))
        assertFalse(answer.text.contains("fan"), "a signal with no reading must not be narrated")
    }

    @Test
    fun `the roll-up states the vehicle's range in km and the oil level as a word, never a raw code`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.RANGE_REMAINING] = analyticsSuccess(412_000.0, t0.minusSeconds(1))
        repository.readings[MetricIds.ENGINE_OIL_LEVEL] = analyticsSuccess(1.0, t0.minusSeconds(1))
        repository.readings[MetricIds.IGNITION_STATE] = analyticsSuccess(4.0, t0.minusSeconds(1))
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor(MetricIds.RANGE_REMAINING, unit = "m"),
                analyticsDescriptor(MetricIds.ENGINE_OIL_LEVEL, unit = "code"),
                analyticsDescriptor(MetricIds.IGNITION_STATE, unit = "code"),
            ),
        )
        val answer = assertNotNull(narrator(repository, provider).answer("how is my car performing", Language.EN))
        assertTrue(answer.text.contains("range remaining 412 km"), answer.text)
        assertTrue(answer.text.contains("engine oil level low"), answer.text)
        assertTrue(answer.text.contains("ignition state on"), answer.text)
        assertFalse(answer.text.contains("412000"), answer.text)
        assertFalse(answer.text.contains("code"), answer.text)
    }

    @Test
    fun `an oil code the table does not know is said to be unrecognised, never guessed`() {
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.ENGINE_OIL_LEVEL, unit = "code")))
        val unknown = FakeAnalyticsRepository().also { it.readings[MetricIds.ENGINE_OIL_LEVEL] = analyticsSuccess(7.0, t0.minusSeconds(1)) }
        val en = assertNotNull(narrator(unknown, provider).answer("how is my car performing", Language.EN))
        assertTrue(en.text.contains("an unrecognised code 7"), en.text)
        assertFalse(en.text.contains(" low"), en.text)
        val half = FakeAnalyticsRepository().also { it.readings[MetricIds.ENGINE_OIL_LEVEL] = analyticsSuccess(1.5, t0.minusSeconds(1)) }
        val answer = assertNotNull(narrator(half, provider).answer("how is my car performing", Language.EN))
        assertTrue(answer.text.contains("unrecognised"), "a non-integer code is not truncated: ${answer.text}")
    }

    // ------------------------------------------------------------------ trips

    @Test
    fun `the last trip answer carries only the figures the trip actually has`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip(
            seed = "last",
            distanceKm = 18.4,
            durationSeconds = 1860,
            avgSpeedKph = 38.0,
            maxSpeedKph = 62.0,
            overallScore = 82.0,
        )

        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList())).answer("how was my last trip", Language.EN),
        )

        assertEquals("LAST_TRIP", answer.queryKind)
        assertTrue(answer.grounded)
        assertTrue(answer.text.contains("18.4 km"), answer.text)
        assertTrue(answer.text.contains("31 min"), answer.text)
        assertTrue(answer.text.contains("38 km/h"), answer.text)
        assertTrue(answer.text.contains("driving score 82"), answer.text)
        // The ledger distinguishes what was calculated from what was read live.
        assertTrue(answer.facts.all { it.provenance == AnalyticsFactProvenance.HISTORICAL })
        assertEquals(
            setOf(
                "trip.distanceKm",
                "trip.durationSeconds",
                "trip.avgSpeedKph",
                "trip.maxSpeedKph",
                "score.overall",
            ),
            answer.facts.map { it.key }.toSet(),
        )
    }

    @Test
    fun `a trip with no computed figures says so rather than reporting zeroes`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip(
            seed = "blank",
            distanceKm = null,
            durationSeconds = null,
            avgSpeedKph = null,
            maxSpeedKph = null,
            idleSeconds = null,
            hardAccelerationEvents = null,
            hardBrakingEvents = null,
        )

        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList())).answer("how was my last trip", Language.EN),
        )
        assertFalse(answer.grounded)
        assertNotNull(answer.unavailableReason)
    }

    @Test
    fun `no recorded trip is an honest no, with a reason`() {
        val answer = assertNotNull(
            narrator(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList()))
                .answer("how was my last trip", Language.EN),
        )
        assertFalse(answer.grounded)
        assertEquals(UnavailableReasons.TRIP_TOO_SHORT, answer.unavailableReason)
        assertTrue(answer.text.contains("don't have"), answer.text)
    }

    // ------------------------------------------------------------------ efficiency

    @Test
    fun `efficiency is never invented for a vehicle with no consumption source`() {
        val answer = assertNotNull(
            narrator(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList()))
                .answer("what was my efficiency", Language.EN),
        )
        assertFalse(answer.grounded)
        assertEquals(UnavailableReasons.NO_CONSUMPTION_SOURCE, answer.unavailableReason)
        assertFalse(answer.text.contains("L/100"), "must not print a fuel figure it does not have")
        assertFalse(answer.text.contains("mpg"))
    }

    @Test
    fun `a measured consumption is reported in the driver's unit system`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("measured", fuelConsumptionLPer100Km = 7.5)

        val metric = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()))
                .answer("what was my efficiency", Language.EN),
        )
        assertTrue(metric.grounded)
        assertTrue(metric.text.contains("7.5 L/100km"), metric.text)

        // Same stored number, imperial preference: the conversion is code, not the model.
        val imperial = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()), Units.IMPERIAL)
                .answer("what was my efficiency", Language.EN),
        )
        assertTrue(imperial.text.contains("mpg"), imperial.text)
        assertTrue(
            imperial.facts.single().let { (it.value as AnalyticsValueNumber).magnitude } > 20.0,
            "7.5 L/100km is a low-thirties MPG figure",
        )
    }

    // ------------------------------------------------------------------ score

    @Test
    fun `the score answer states its coverage so a partial score cannot read as complete`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("scored", overallScore = 84.0)

        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList())).answer("what is my driving score", Language.EN),
        )
        assertTrue(answer.grounded)
        assertTrue(answer.text.contains("84"), answer.text)
        assertTrue(answer.text.contains("100%"), answer.text)
        assertEquals(
            listOf("score.overall", "score.coverage"),
            answer.facts.map { it.key },
        )
    }

    @Test
    fun `score explanation names the weakest AVAILABLE component and never an absent one`() {
        val repository = FakeAnalyticsRepository()
        val trip = analyticsTrip("scored", overallScore = 55.0).copy(
            drivingScore = analyticsScoreWithComponents(
                overall = 55.0,
                components = listOf(
                    analyticsComponent(ScoreComponentIds.BRAKING_BEHAVIOR, score = 30.0),
                    analyticsComponent(ScoreComponentIds.SMOOTH_ACCELERATION, score = 80.0),
                    // No efficiency data at all: blaming it would be a fabrication.
                    analyticsComponent(ScoreComponentIds.EFFICIENCY, score = null),
                ),
                coverage = 2.0 / 3.0,
            ),
        )
        repository.completedTrips += trip

        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()))
                .answer("why was my score lower", Language.EN),
        )

        assertEquals("SCORE_EXPLANATION", answer.queryKind)
        assertTrue(answer.text.contains("braking"), answer.text)
        assertTrue(answer.text.contains("acceleration"), answer.text)
        assertFalse(answer.text.contains("efficiency"), "an unmeasured component must not be blamed: ${answer.text}")
        assertFalse(answer.facts.any { it.key == "component.${ScoreComponentIds.EFFICIENCY}" })
    }

    @Test
    fun `an unscored history yields no score and no invented one`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("unscored")
        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList())).answer("what is my driving score", Language.EN),
        )
        assertFalse(answer.grounded)
        assertNotNull(answer.unavailableReason)
    }

    // ------------------------------------------------------------------ comparison

    @Test
    fun `a trip comparison states direction, magnitude and unit for real deltas`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += listOf(
            analyticsTrip("previous", start = t0.minusSeconds(7200), avgSpeedKph = 30.0, idleSeconds = 60),
            analyticsTrip("latest", start = t0.minusSeconds(3600), avgSpeedKph = 36.0, idleSeconds = 30),
        )

        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()))
                .answer("compare my last two trips", Language.EN),
        )

        assertEquals("TRIP_COMPARISON", answer.queryKind)
        assertTrue(answer.text.contains("average speed improved by 6 km/h"), answer.text)
        // Idle went DOWN, and less idle is the better direction: the magnitude is stated
        // as a positive amount and the direction word carries the sign.
        assertTrue(answer.text.contains("idle time improved by 30 s"), answer.text)
    }

    @Test
    fun `one recorded trip cannot be compared and the answer says so`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("only")
        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()))
                .answer("compare my last two trips", Language.EN),
        )
        assertTrue(answer.text.contains("only have one trip", ), answer.text)
        assertFalse(answer.facts.any { it.key.startsWith("delta.") })
    }

    @Test
    fun `two trips sharing no comparable figure are reported as equal, not as zeroes`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += listOf(
            analyticsTrip("a", start = t0.minusSeconds(7200), distanceKm = null, avgSpeedKph = null,
                durationSeconds = null, idleSeconds = null, hardAccelerationEvents = null,
                hardBrakingEvents = null, overallScore = null),
            analyticsTrip("b", start = t0.minusSeconds(3600), distanceKm = null, avgSpeedKph = null,
                durationSeconds = null, idleSeconds = null, hardAccelerationEvents = null,
                hardBrakingEvents = null, overallScore = null),
        )
        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(emptyList()))
                .answer("compare my last two trips", Language.EN),
        )
        assertTrue(answer.text.contains("about the same"), answer.text)
        assertFalse(answer.facts.any { it.key.startsWith("delta.") })
    }

    // ------------------------------------------------------------------ period & trend

    @Test
    fun `the period window comes from the utterance - today is a day, this week is a week`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += listOf(
            analyticsTrip("older", start = t0.minusSeconds(6 * 24 * 3600L)),
            analyticsTrip("recent", start = t0.minusSeconds(3600)),
        )

        val narrator = narrator(repository, FakeAnalyticsProvider(emptyList()))

        val today = assertNotNull(narrator.answer("how much did i drive today", Language.EN))
        assertEquals(1.0, (today.facts.first { it.key == "period.tripCount" }.value as AnalyticsValueNumber).magnitude)

        val week = assertNotNull(narrator.answer("how much did i drive this week", Language.EN))
        assertEquals(2.0, (week.facts.first { it.key == "period.tripCount" }.value as AnalyticsValueNumber).magnitude)

        val romanWeek = assertNotNull(narrator.answer("is hafte kitna chala", Language.ROMAN_UR))
        assertEquals(2.0, (romanWeek.facts.first { it.key == "period.tripCount" }.value as AnalyticsValueNumber).magnitude)
    }

    @Test
    fun `a trend reports the recorded min, max and average of the window`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.VEHICLE_SPEED] = MetricAggregates(
            metricId = MetricIds.VEHICLE_SPEED,
            windowStart = t0.minusSeconds(1800),
            windowEnd = t0,
            count = 60,
            min = 0.0,
            max = 20.0,
            avg = 8.0,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s")))

        val answer = assertNotNull(
            narrator(repository, provider).answer("show my speed trend", Language.EN),
        )

        assertEquals("TREND", answer.queryKind)
        assertTrue(answer.text.contains("min 0 km/h"), answer.text)
        assertTrue(answer.text.contains("max 72 km/h"), answer.text)
        assertTrue(answer.text.contains("average 28.8 km/h"), answer.text)
        assertTrue(answer.facts.all { it.provenance == AnalyticsFactProvenance.CALCULATED })
    }

    @Test
    fun `a trend with too few samples is refused with a reason`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.VEHICLE_SPEED] = MetricAggregates(
            metricId = MetricIds.VEHICLE_SPEED,
            windowStart = t0.minusSeconds(1800),
            windowEnd = t0,
            count = 1,
            min = 5.0,
            max = 5.0,
            avg = 5.0,
        )
        val answer = assertNotNull(
            narrator(repository, FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED))))
                .answer("show my speed trend", Language.EN),
        )
        assertFalse(answer.grounded)
        assertEquals(UnavailableReasons.INSUFFICIENT_SAMPLES, answer.unavailableReason)
    }

    @Test
    fun `an RPM trend asks for RPM, not for the speed series`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.ENGINE_RPM] = MetricAggregates(
            metricId = MetricIds.ENGINE_RPM,
            windowStart = t0.minusSeconds(1800),
            windowEnd = t0,
            count = 40,
            min = 700.0,
            max = 3200.0,
            avg = 1800.0,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.ENGINE_RPM, unit = "rpm")))

        val answer = assertNotNull(
            narrator(repository, provider).answer("show my rpm trend", Language.EN),
        )
        assertTrue(answer.text.contains("engine speed"), answer.text)
        assertTrue(answer.text.contains("700 rpm"), answer.text)
        assertTrue(answer.facts.all { it.key.contains(MetricIds.ENGINE_RPM) })
    }

    @Test
    fun `a range trend asks for the vehicle's range and states it in km`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.RANGE_REMAINING] = MetricAggregates(
            metricId = MetricIds.RANGE_REMAINING,
            windowStart = t0.minusSeconds(1800),
            windowEnd = t0,
            count = 30,
            min = 380_000.0,
            max = 412_000.0,
            avg = 396_000.0,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.RANGE_REMAINING, unit = "m")))
        for (said in listOf("show my range trend", "range ka graph dikhao", "رینج کا گراف")) {
            val answer = assertNotNull(narrator(repository, provider).answer(said, null), said)
            assertEquals("TREND", answer.queryKind, said)
            assertTrue(answer.facts.all { it.key.contains(MetricIds.RANGE_REMAINING) }, "$said: ${answer.facts}")
        }
        val en = assertNotNull(narrator(repository, provider).answer("show my range trend", Language.EN))
        assertTrue(en.text.contains("380 km"), en.text)
        assertFalse(en.text.contains("380000"), en.text)
    }

    @Test
    fun `a fuel trend asks for the fuel level, and a bare trend still means speed`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.FUEL_LEVEL] = MetricAggregates(
            metricId = MetricIds.FUEL_LEVEL, windowStart = t0.minusSeconds(1800), windowEnd = t0,
            count = 30, min = 40.0, max = 42.0, avg = 41.0,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.FUEL_LEVEL, unit = "%")))
        val fuel = assertNotNull(narrator(repository, provider).answer("show my fuel trend", Language.EN))
        assertTrue(fuel.facts.all { it.key.contains(MetricIds.FUEL_LEVEL) }, "${fuel.facts}")
        assertTrue(fuel.text.contains("40 %") || fuel.text.contains("40%"), fuel.text)
        val bare = narrator(repository, provider).answer("show my trend", Language.EN)
        val bareTrendFacts = bare?.facts.orEmpty().filter { it.key.startsWith("trend.") }
        assertTrue(bareTrendFacts.isNotEmpty() && bareTrendFacts.all { it.key.contains(MetricIds.VEHICLE_SPEED) }, "${bare?.facts}")
    }

    @Test
    fun `a trend window is worded in the answer's register, never dropped in from English`() {
        val repository = FakeAnalyticsRepository()
        repository.aggregatesByMetric[MetricIds.VEHICLE_SPEED] = MetricAggregates(
            metricId = MetricIds.VEHICLE_SPEED,
            windowStart = t0.minusSeconds(1800),
            windowEnd = t0,
            count = 60,
            min = 0.0,
            max = 20.0,
            avg = 10.0,
        )
        val provider = FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s")))

        val roman = assertNotNull(
            narrator(repository, provider).answer("show my speed trend", Language.ROMAN_UR),
        )
        assertTrue(roman.text.contains("30 minute"), roman.text)
        assertFalse(roman.text.contains("30 minutes"), "English default leaked: ${roman.text}")

        val urdu = assertNotNull(
            narrator(repository, provider).answer("show my speed trend", Language.UR_SCRIPT),
        )
        assertTrue(urdu.text.contains("30 منٹ"), urdu.text)
        assertFalse(urdu.text.contains("30 minutes"), "English default leaked: ${urdu.text}")
    }

    // ------------------------------------------------------------------ health

    @Test
    fun `health talks about DATA and never claims a diagnosis`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = analyticsSuccess(10.0, t0.minusSeconds(2))
        repository.readings["HVAC_TEMPERATURE_CONTROL"] = analyticsSuccess(22.0, t0.minusSeconds(600))
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor(MetricIds.VEHICLE_SPEED),
                analyticsDescriptor("HVAC_TEMPERATURE_CONTROL", unit = null),
                analyticsDescriptor("HVAC_FAN_CONTROL", unit = "level"),
            ),
        )

        val answer = assertNotNull(
            narrator(repository, provider).answer("is everything okay with the car", Language.EN),
        )

        assertEquals("VEHICLE_HEALTH", answer.queryKind)
        assertTrue(answer.text.contains("1 signals fresh"), answer.text)
        assertTrue(answer.text.contains("1 stale"), answer.text)
        assertTrue(answer.text.contains("data health, not a mechanical diagnosis"), answer.text)
        assertFalse(answer.text.contains("fault"), answer.text)
        assertFalse(answer.text.contains("diagnostic code"), answer.text)
    }

    @Test
    fun `health with nothing recorded at all is unavailable, not "all clear"`() {
        val answer = assertNotNull(
            narrator(FakeAnalyticsRepository(), FakeAnalyticsProvider(emptyList()))
                .answer("is everything okay with the car", Language.EN),
        )
        assertFalse(answer.grounded)
        assertEquals(UnavailableReasons.NO_TELEMETRY_RECORDED, answer.unavailableReason)
    }

    // ------------------------------------------------------------------ registers & units

    @Test
    fun `the same answer renders in all three registers from the same data`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("last", distanceKm = 18.4, durationSeconds = 1860)

        val narrator = narrator(repository, FakeAnalyticsProvider(emptyList()))

        val english = assertNotNull(narrator.answer("how was my last trip", Language.EN))
        val roman = assertNotNull(narrator.answer("meri last trip kaisi thi", Language.ROMAN_UR))
        val urdu = assertNotNull(narrator.answer("میری آخری ٹرپ کیسی تھی", Language.UR_SCRIPT))

        // Same figure, three surfaces — the register changes the prose, never the number.
        listOf(english, roman, urdu).forEach {
            assertTrue(it.text.contains("18.4"), it.text)
            assertEquals(english.facts.map { f -> f.key to f.value }, it.facts.map { f -> f.key to f.value })
        }
        assertEquals(Language.EN, english.language)
        assertEquals(Language.ROMAN_UR, roman.language)
        assertEquals(Language.UR_SCRIPT, urdu.language)
        assertTrue(urdu.text.contains("پچھلا سفر"), urdu.text)
    }

    @Test
    fun `an unlabelled register falls back to Urdu script rather than English`() {
        val repository = FakeAnalyticsRepository()
        val narrator = narrator(repository, FakeAnalyticsProvider(emptyList()))
        val answer = assertNotNull(narrator.answer("میرا ڈرائیونگ اسکور کیا ہے", null))
        assertEquals(Language.UR_SCRIPT, answer.language)
    }

    @Test
    fun `imperial preferences change every distance and speed the reply prints`() {
        val repository = FakeAnalyticsRepository()
        repository.completedTrips += analyticsTrip("last", distanceKm = 100.0, avgSpeedKph = 100.0)
        val narrator = narrator(repository, FakeAnalyticsProvider(emptyList()), Units.IMPERIAL)

        val answer = assertNotNull(narrator.answer("how was my last trip", Language.EN))

        assertTrue(answer.text.contains("62.1 mi"), answer.text)
        assertTrue(answer.text.contains("62.1 mph"), answer.text)
        assertEquals("mi", answer.facts.first { it.key == "trip.distanceKm" }.unit)
    }

    /** Local alias so the fact assertions above read as arithmetic, not casts. */
    private typealias AnalyticsValueNumber = com.aurocopilot.agent.conversation.AnalyticsValue.Number

    @Test
    fun `the narrator says gears with the platform's VehicleGear values (ADR-097)`() {
        assertEquals("N", CodeWords.GEARS[1L])
        assertEquals("R", CodeWords.GEARS[2L])
        assertEquals("P", CodeWords.GEARS[4L])
        assertEquals("D", CodeWords.GEARS[8L])
        assertEquals("1", CodeWords.GEARS[16L])
        assertEquals("9", CodeWords.GEARS[4096L])
        assertEquals(null, CodeWords.GEARS[8192L])
    }
}