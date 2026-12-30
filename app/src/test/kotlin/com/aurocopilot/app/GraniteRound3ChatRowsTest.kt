package com.aurocopilot.app

import com.aurocopilot.agent.chat.AnswerVerdict
import com.aurocopilot.agent.chat.ChatPromptBuilder
import com.aurocopilot.agent.chat.GroundedAnswerValidator
import com.aurocopilot.agent.chat.GroundingPassage
import com.aurocopilot.domain.Language
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-164: the grounded-answer rows of rounds 3 and 4 against the app itself. A row is worth training on only if its prompt is the one
 * the app sends and its answer is one the app would show; and none may be a question the chat eval asks.
 */
class GraniteRound3ChatRowsTest {
    private val root: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
    private val rows: List<JsonObject> = listOf("granite_round3/chat_rows.jsonl", "granite_round4/pair_rows.jsonl")
        .flatMap { Files.readAllLines(root.resolve("tools/notebooks/$it")) }
        .filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.sources() = getValue("passages").jsonArray.map { it.jsonObject.text("title") to it.jsonObject.text("text") }

    @Test
    fun `every prompt is the one the app sends`() {
        assertTrue(rows.size > 300, "${rows.size} rows")
        for (row in rows) {
            val passages = row.sources().mapIndexed { i, (title, text) -> GroundingPassage(i + 1, title, text) }
            val prompt = ChatPromptBuilder.build(row.text("question"), Language.fromWire(row.text("language")), passages, emptyList())
            assertEquals(prompt.system, row.text("system"))
            assertEquals(prompt.user, row.text("user"))
        }
    }

    @Test
    fun `every answer is one the app would show`() {
        val refused = rows.mapNotNull { row ->
            val verdict = GroundedAnswerValidator.validate(
                row.text("response"), row.sources().map { "${it.first}: ${it.second}" }, row.text("question"), Language.fromWire(row.text("language")),
            )
            val right = if (row.text("kind") == "absent") verdict == AnswerVerdict.NotInSources else verdict is AnswerVerdict.Accepted
            if (right) null else "$verdict | ${row.text("question")} | ${row.text("response").replace(Regex("""\s*\[\d]"""), "")}"
        }.distinct()
        assertEquals(emptyList(), refused, refused.joinToString("\n"))
    }

    @Test
    fun `no training passage or question comes from what the app is scored on`() {
        val bundle = Files.readString(root.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))
        val evalSource = Files.readString(root.resolve("app/src/main/kotlin/com/aurocopilot/app/eval/ChatEvalMain.kt")) +
            Files.readString(root.resolve("eval/knowledge/heldout-v1.tsv"))
        for (row in rows) {
            assertTrue(row.text("question") !in evalSource, row.text("question"))
            for ((title, text) in row.sources()) assertTrue(text !in bundle, title)
        }
    }
}
