package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aurocopilot.agent.conversation.TurnDecider
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ACR-R1 on Android, with no model. The relative parser tokenizes with `\p{M}` / `\p{Cf}` and joins Urdu phrases, and
 * Android's regex engine has differed from the JVM's before (ADR-124's guardian 3E). So the three registers run here
 * in the APK, on the mock vehicle: volume 20, fan 0, temperature 22.
 */
@RunWith(AndroidJUnit4::class)
class RelativeCommandDeviceTest {

    private val adapter = MockVehicleAdapter()
    private val graph = AuroCopilotGraph(adapter = adapter, modelScript = DemoSlmScripts.standard())

    @Test(timeout = 120_000)
    fun aTypedRelativeCommandMovesOneStepInEachRegister() {
        for ((said, property, expected) in listOf(
            Triple("awaz thori kam kar do", "AUDIO_VOLUME_CONTROL", 10.0),
            Triple("make the music louder", "AUDIO_VOLUME_CONTROL", 20.0),
            Triple("پنکھا تیز کر دو", "HVAC_FAN_CONTROL", 1.0),
            Triple("اے سی ٹھنڈا کر دو", "HVAC_TEMPERATURE_CONTROL", 21.0),
            Triple("درجہ حرارت بڑھا دو", "HVAC_TEMPERATURE_CONTROL", 22.0),
        )) {
            val outcome = graph.textTurns.process(graph.textTurns.openSession(), said)
            assertEquals(said, TurnDecider.RULE_PARSER, outcome.decidedBy)
            assertTrue("$said: ${outcome.response.text}", outcome.result is CommandResult.Verified)
            assertEquals(said, Value.NumberValue(expected), adapter.getProperty(property))
        }
    }

    @Test(timeout = 120_000)
    fun aSpokenRelativeCommandAsksWithTheComputedNumberFirst() {
        val session = graph.voiceTurns.openSession()
        val asked = graph.voiceTurns.process(session, "آواز تھوڑی کم کر دو", confidence = 0.95f, language = Language.UR_SCRIPT)
        assertTrue(asked.response.text, asked.result is CommandResult.ConfirmationRequired)
        assertTrue(asked.response.text, "10" in asked.response.text)
        assertEquals(Value.NumberValue(20.0), adapter.getProperty("AUDIO_VOLUME_CONTROL"))
        val answered = graph.voiceTurns.processConfirmation(session, "ہاں", confidence = 0.95f, pending = asked.pendingConfirmation!!, language = Language.UR_SCRIPT)
        assertTrue(answered.response.text, answered.result is CommandResult.Verified)
        assertEquals(Value.NumberValue(10.0), adapter.getProperty("AUDIO_VOLUME_CONTROL"))
    }
}
