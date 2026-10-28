package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ADR-106: the closed Urdu glossary, its two coverage views, and normalisation. */
class UrduQueryBridgeTest {

    @Test
    fun `English text is unchanged unless a Roman-Urdu glossary word is in it`() {
        assertEquals("how is idle time calculated", UrduQueryBridge.bridge("how is idle time calculated"))
        assertTrue(UrduQueryBridge.bridge("safar ka faasla").endsWith("trip distance"))
    }

    @Test
    fun `Urdu car words carry their English terms, phrases before single words`() {
        val bridged = UrduQueryBridge.bridge("درجہ حرارت اور اے سی")
        assertTrue("temperature" in bridged && "climate" in bridged, bridged)
        assertEquals(listOf("idle", "time", "calculated"), UrduQueryBridge.englishTerms("آئیڈل ٹائم کا حساب کیسے ہوتا ہے"))
    }

    @Test
    fun `an unknown Urdu content word stays, uncovered, in the English view`() {
        // "موسم" (weather) is not in the glossary: it must not vanish and make the question look covered.
        assertEquals(listOf("موسم"), UrduQueryBridge.englishTerms("کل موسم کیسا ہوگا").filter { it != "کل" })
    }

    @Test
    fun `retrieval drops Urdu function words, keeps content and glosses`() {
        val text = UrduQueryBridge.retrievalText("ڈرائیونگ اسکور کیا ہے")
        assertTrue("کیا" !in text.split(' ') && "ہے" !in text.split(' '), text)
        assertTrue(text.startsWith("ڈرائیونگ اسکور") && "driving" in text && "score" in text, text)
    }

    @Test
    fun `coverage counts the better view - Urdu section as written, English section through the glossary`() {
        val q = "آئیڈل ٹائم کا حساب کیسے ہوتا ہے"
        assertEquals(1.0, UrduQueryBridge.coverage(q, UrduQueryBridge.tokensOf("آئیڈل ٹائم کا حساب: سفر کے دوران وہ سیکنڈ")))
        assertEquals(1.0, UrduQueryBridge.coverage(q, UrduQueryBridge.tokensOf("Idle time is calculated from the seconds")))
        assertEquals(0.0, UrduQueryBridge.coverage(q, UrduQueryBridge.tokensOf("Tyre pressure is on the door frame")))
    }

    @Test
    fun `the sections searched follow what the driver wrote, not the glossary terms`() {
        assertEquals("EN", UrduQueryBridge.sectionLanguage("how is idle time calculated"))
        assertEquals("EN", UrduQueryBridge.sectionLanguage("idle time kaise calculate hota hai"))
        assertEquals("UR", UrduQueryBridge.sectionLanguage("آئیڈل ٹائم کا حساب کیسے ہوتا ہے"))
        // A code or a number is not an English word: still an Urdu question.
        assertEquals("UR", UrduQueryBridge.sectionLanguage("کوڈ P0301 کا کیا مطلب ہے؟"))
        // Urdu script mixed with English words searches both bundles (null).
        assertEquals(null, UrduQueryBridge.sectionLanguage("idle time کا حساب کیسے ہوتا ہے؟"))
        assertEquals(null, UrduQueryBridge.sectionLanguage("driving score کیسے calculate ہوتا ہے؟"))
    }

    @Test
    fun `normalisation folds Arabic letter variants and Urdu digits`() {
        assertEquals("ٹمپریچر 22 کیجیے", UrduQueryBridge.normalise("ٹمپریچر ۲۲ كيجيے"))
        assertEquals("ہے", UrduQueryBridge.normalise("هے"))
        assertTrue(UrduQueryBridge.hasUrduScript("ٹائر") && !UrduQueryBridge.hasUrduScript("tyre"))
    }
}
