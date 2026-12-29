package com.aurocopilot.app

import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.command.CommandPatternParser.Decision
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.domain.Value
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Whisper round 5 learns to write the transcripts of `sentences.tsv`. A transcript the app's command rules cannot read would
 * train the recognizer away from the app, so every number command in the list is read here by the real normalizer and rules.
 */
class WhisperRound5LabelsTest {

    private val rows = File("../tools/notebooks/whisper_round5/sentences.tsv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }

    @Test
    fun `the command rules read the right number in every transcript that names one`() {
        assertEquals(105, rows.size)
        val wrong = rows.filter { it[3] != "-" }.mapNotNull { (id, _, transcript, expected) ->
            val decision = CommandPatternParser().decide(TextNormalizer().normalize(transcript).text)
            val read = (decision as? Decision.Claim)?.let { "${it.argument}=${number(it.value)}" } ?: decision.toString()
            if (read == expected) null else "$id $transcript: $read, not $expected"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `no other transcript is read as a number command`() {
        val claimed = rows.filter { it[3] == "-" }.mapNotNull { (id, _, transcript, _) ->
            val claim = CommandPatternParser().decide(TextNormalizer().normalize(transcript).text) as? Decision.Claim
            claim?.takeIf { it.argument != "power" }?.let { "$id $transcript: $it" }
        }
        assertEquals(emptyList(), claimed)
    }

    private fun number(value: Value): String = Regex("""\d+""").find(value.toString())?.value ?: value.toString()
}
