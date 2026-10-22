package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.UnavailableReasons
import com.aurocopilot.tooling.AnalyticsSensorGate
import com.aurocopilot.tooling.AnalyticsSensorRequirements
import com.aurocopilot.tooling.AnalyticsSensors
import com.aurocopilot.tooling.SensorAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * ADR-092: every analytics answer is restricted to the sensors it reads — on the rule leg (which
 * had no authorization before) and on the ninth tool's path alike, through one gate.
 */
class AnalyticsSensorGateTest {

    private val t0 get() = ANALYTICS_T0

    /** A gate that denies exactly [denied]; everything else the fixture exposes is permitted. */
    private class Gate(vararg denied: String) : AnalyticsSensorGate {
        private val deny = denied.toSet()
        val asked = mutableListOf<String>()
        val correlations = mutableListOf<java.util.UUID?>()
        override fun access(sensorId: String, correlationId: java.util.UUID?): SensorAccess {
            asked += sensorId
            correlations += correlationId
            return if (sensorId in deny) SensorAccess.DENIED else SensorAccess.PERMITTED
        }
    }

    private fun narrator(gate: AnalyticsSensorGate): AnalyticsNarrator {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = analyticsSuccess(10.0, t0.minusSeconds(1))
        repository.readings[MetricIds.ENGINE_RPM] = analyticsSuccess(850.0, t0.minusSeconds(1))
        val provider = FakeAnalyticsProvider(
            listOf(
                analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s"),
                analyticsDescriptor(MetricIds.ENGINE_RPM, unit = "rpm"),
            ),
        )
        return AnalyticsNarrator(queries = analyticsQueries(repository, provider) { t0 }, clock = { t0 }, sensorGate = gate)
    }

    @Test
    fun `a denied speed sensor refuses the speed answer on the rule leg - stated, with no figure`() {
        val answer = assertNotNull(narrator(Gate(MetricIds.VEHICLE_SPEED)).answer("what is my current speed", Language.EN))
        assertEquals(UnavailableReasons.SENSOR_NOT_PERMITTED, answer.unavailableReason)
        assertFalse(answer.grounded)
        assertFalse(answer.text.contains("36"), "the denied reading never reaches the reply: ${answer.text}")
    }

    @Test
    fun `the tool path is refused by the same gate`() {
        val answer = narrator(Gate(MetricIds.VEHICLE_SPEED)).answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.EN)
        assertEquals(UnavailableReasons.SENSOR_NOT_PERMITTED, answer.unavailableReason)
    }

    @Test
    fun `a permitted sensor still answers - the gate is per sensor, not all-or-nothing`() {
        val answer = assertNotNull(narrator(Gate(MetricIds.ENGINE_RPM)).answer("what is my current speed", Language.EN))
        assertTrue(answer.grounded)
        assertTrue(answer.text.contains("36"), answer.text)
    }

    @Test
    fun `a roll-up names only permitted signals`() {
        val answer = assertNotNull(narrator(Gate(MetricIds.ENGINE_RPM)).answer("how is my car", Language.EN))
        assertTrue(answer.grounded)
        assertFalse(answer.text.contains("850"), "the denied RPM is left out: ${answer.text}")
        assertTrue(answer.facts.none { it.key.contains(MetricIds.ENGINE_RPM) }, "and out of the fact ledger")
        assertTrue(answer.text.contains("36"), answer.text)
    }

    @Test
    fun `a roll-up with every signal denied says so, not that the car has no signals`() {
        val gate = Gate(MetricIds.VEHICLE_SPEED, MetricIds.ENGINE_RPM)
        assertEquals(
            UnavailableReasons.SENSOR_NOT_PERMITTED,
            assertNotNull(narrator(gate).answer("how is my car", Language.EN)).unavailableReason,
        )
        assertEquals(
            UnavailableReasons.SENSOR_NOT_PERMITTED,
            narrator(gate).answerKind(AnalyticsQueryKind.VEHICLE_HEALTH, Language.EN).unavailableReason,
        )
    }

    @Test
    fun `a trend is gated on the metric the utterance names`() {
        val rpmDenied = narrator(Gate(MetricIds.ENGINE_RPM))
        assertEquals(UnavailableReasons.SENSOR_NOT_PERMITTED, assertNotNull(rpmDenied.answer("rpm trend", Language.EN)).unavailableReason)
        assertTrue(
            assertNotNull(rpmDenied.answer("speed trend", Language.EN)).unavailableReason != UnavailableReasons.SENSOR_NOT_PERMITTED,
            "a speed trend never needed the RPM grant",
        )
    }

    @Test
    fun `the refusal is worded in every register`() {
        val gate = Gate(MetricIds.VEHICLE_SPEED)
        val texts = AnalyticsRegisterTexts()
        assertEquals(texts.en.notPermitted, narrator(gate).answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.EN).text)
        assertEquals(texts.romanUr.notPermitted, narrator(gate).answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.ROMAN_UR).text)
        assertEquals(texts.urScript.notPermitted, narrator(gate).answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.UR_SCRIPT).text)
        assertTrue(setOf(texts.en.notPermitted, texts.romanUr.notPermitted, texts.urScript.notPermitted).size == 3)
    }

    @Test
    fun `the narrator reads exactly the shared map for every kind on the tool path`() {
        val n = narrator(Gate())
        AnalyticsQueryKind.entries.forEach { kind ->
            assertEquals(AnalyticsSensorRequirements.forKind(kind.name), n.sensorsFor(kind, ""), "kind $kind")
        }
        assertEquals(AnalyticsSensors.AllOf(setOf(MetricIds.ENGINE_RPM)), n.sensorsFor(AnalyticsQueryKind.TREND, "rpm trend"))
    }

    @Test
    fun `the shared map's literals are the capability and engine ids it stands for`() {
        assertEquals(MetricIds.VEHICLE_SPEED, AnalyticsSensorRequirements.VEHICLE_SPEED)
        assertEquals(MetricIds.ENGINE_RPM, AnalyticsSensorRequirements.ENGINE_RPM)
        assertEquals(MetricIds.ENGINE_FUEL_RATE, AnalyticsSensorRequirements.ENGINE_FUEL_RATE)
        assertEquals(AnalyticsEngineConfig().fuelRateMetricId, AnalyticsSensorRequirements.ENGINE_FUEL_RATE)
        assertEquals(AnalyticsEngineConfig().batteryPowerMetricId, AnalyticsSensorRequirements.HV_BATTERY_POWER_KW)
    }

    @Test
    fun `a denial is checked under the turn's id on the rule leg and the tool call's id on the tool path`() {
        val turn = java.util.UUID.nameUUIDFromBytes("turn".toByteArray())
        val gate = Gate(MetricIds.VEHICLE_SPEED)
        narrator(gate).answer("what is my current speed", Language.EN, turn)
        assertTrue(gate.correlations.isNotEmpty(), "the gate was consulted")
        assertTrue(gate.correlations.all { it == turn }, "every check under the turn's id: ${gate.correlations}")

        val call = java.util.UUID.nameUUIDFromBytes("call".toByteArray())
        val toolGate = Gate(MetricIds.VEHICLE_SPEED)
        narrator(toolGate).answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.EN, call)
        assertTrue(toolGate.correlations.isNotEmpty() && toolGate.correlations.all { it == call }, "${toolGate.correlations}")

        // Outside a correlated answer nothing leaks from an earlier turn.
        val plain = Gate(MetricIds.VEHICLE_SPEED)
        val n = narrator(plain)
        n.answer("what is my current speed", Language.EN, turn)
        plain.correlations.clear()
        n.answerKind(AnalyticsQueryKind.CURRENT_SPEED, Language.EN)
        assertTrue(plain.correlations.all { it == null }, "no stale turn id: ${plain.correlations}")
    }
}
