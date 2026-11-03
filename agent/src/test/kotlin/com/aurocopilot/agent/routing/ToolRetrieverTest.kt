package com.aurocopilot.agent.routing

import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.tooling.MvpToolCatalog
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** ADR-129: retrieval through the normalizer, as the turn spine runs it. */
class ToolRetrieverTest {

    private val retriever = ToolRetriever(ToolRegistry())
    private val normalizer = TextNormalizer()

    private fun retrieve(said: String) = retriever.retrieve(normalizer.normalize(said).text)

    @Test
    fun `every catalog tool has a description and terms`() {
        for (tool in MvpToolCatalog.ALL) {
            val descriptor = assertNotNull(ToolDescriptors.of(tool.name), tool.name)
            assertTrue(descriptor.description.isNotBlank(), tool.name)
            assertTrue(descriptor.terms.isNotEmpty(), tool.name)
        }
        assertEquals(MvpToolCatalog.ALL.map { it.name }.toSet(), ToolDescriptors.ALL.map { it.tool }.toSet())
    }

    @Test
    fun `the right tool is retrieved in each register`() {
        for ((said, tool) in listOf(
            "make the fan a bit faster" to "set_fan_speed",
            "pankha tez kar do" to "set_fan_speed",
            "پنکھا تیز کر دو" to "set_fan_speed",
            "fan کی speed کم کر دو" to "set_fan_speed",
            "bring the volume down to 30" to "set_audio_volume",
            "awaz thori kam kar do" to "set_audio_volume",
            "آواز تھوڑی کم کر دو" to "set_audio_volume",
            "drop the temp to 18" to "set_hvac_temperature",
            "darja hararat 24 kar do" to "set_hvac_temperature",
            "درجہ حرارت 22 ڈگری کر دو" to "set_hvac_temperature",
            "AC band kar do" to "set_hvac_power",
            "اے سی بند کرو" to "set_hvac_power",
            "what is the hvac state" to "get_hvac_state",
            "hvac ka state batao" to "get_hvac_state",
            "hvac کی حالت بتاؤ" to "get_hvac_state",
            "audio volume check karo" to "get_audio_state",
            "آڈیو کی حالت بتاؤ" to "get_audio_state",
            "how much fuel is left" to "get_vehicle_state",
            "گاڑی کی حالت بتاؤ" to "get_vehicle_state",
            "what can you control" to "get_vehicle_capabilities",
            "gari kya kar sakti hai" to "get_vehicle_capabilities",
            "یہ گاڑی کیا کر سکتی ہے" to "get_vehicle_capabilities",
            "pichle safar ka average speed kya tha" to "query_vehicle_analytics",
            "پچھلے سفر کا اسکور کیا تھا" to "query_vehicle_analytics",
        )) {
            val found = retrieve(said)
            assertTrue(tool in found.toolNames, "$said: expected $tool in ${found.toolNames}")
        }
    }

    @Test
    fun `a device keeps both its read and its write, so the critic can tell them apart`() {
        for (said in listOf("fan speed", "pankha")) {
            val names = retrieve(said).toolNames
            assertTrue("set_fan_speed" in names && "get_hvac_state" in names, "$said: $names")
            assertFalse("set_audio_volume" in names, "$said: $names")
        }
        val volume = retrieve("volume").toolNames
        assertTrue("set_audio_volume" in volume && "get_audio_state" in volume, "$volume")
        assertFalse("set_fan_speed" in volume, "$volume")
    }

    @Test
    fun `something the car cannot do retrieves nothing, in each register`() {
        for (said in listOf(
            "turn on the interior lights",
            "roll down the windows",
            "open the sunroof",
            "turn the steering wheel left",
            "apply the brakes",
            "navigate to the airport",
            "windows neeche kar do",
            "khirki khol do",
            "dikki khol do",
            "کھڑکی کھول دو",
            "بتی جلا دو",
        )) {
            assertTrue(retrieve(said).noMatch, "$said: ${retrieve(said).toolNames}")
        }
    }

    @Test
    fun `a bare number keeps the numeric writes and nothing else`() {
        val names = retrieve("make it 24").toolNames.toSet()
        assertEquals(setOf("set_hvac_temperature", "set_fan_speed", "set_audio_volume"), names)
    }

    @Test
    fun `an underspecified complaint still reaches the model, so the validator can ask`() {
        for (said in listOf("کچھ ٹھنڈا کر دو", "thora kam kar do", "it is too cold")) {
            assertFalse(retrieve(said).noMatch, said)
        }
    }

    @Test
    fun `a switch with no target still reaches the question, and one with a foreign target does not`() {
        for (said in listOf("turn it off", "turn it on", "on kar do", "off kar do", "on karo", "turn that off", "ise on karo")) {
            assertEquals(listOf("set_hvac_power"), retrieve(said).toolNames, said)
        }
        for (said in listOf("turn off the lights", "turn on the interior lights")) {
            assertTrue(retrieve(said).noMatch, said)
        }
    }

    @Test
    fun `an AC spelled with dots or a space is still the climate`() {
        for (said in listOf("turn on the a.c.", "turn off the a c", "turn off the A.C")) {
            assertTrue("set_hvac_power" in retrieve(said).toolNames, "$said: ${retrieve(said).toolNames}")
        }
        assertTrue(retrieve("a car").toolNames.none { it == "set_hvac_power" }, "the a in a car is not an AC")
    }

    @Test
    fun `the result is deterministic and never longer than topK`() {
        val small = ToolRetriever(ToolRegistry(), topK = 2)
        val first = small.retrieve("what is the state of the car and the fan")
        assertTrue(first.candidates.size <= 2)
        assertEquals(first, small.retrieve("what is the state of the car and the fan"))
        val scores = first.candidates.map { it.score }
        assertEquals(scores.sortedDescending(), scores, "best first")
    }

    @Test
    fun `Urdu diacritics do not split a word`() {
        assertTrue("set_fan_speed" in retriever.retrieve("پَنکھا").toolNames)
    }
}
