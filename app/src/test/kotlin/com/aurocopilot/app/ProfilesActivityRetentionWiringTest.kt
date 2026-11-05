package com.aurocopilot.app

import com.aurocopilot.agent.conversation.CommandTurnOutcome
import com.aurocopilot.agent.conversation.TurnChannel
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.app.activity.TurnActivity
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.RecognitionCallback
import com.aurocopilot.app.engine.SpeechRecognitionEngine
import com.aurocopilot.app.engine.SpeechRecognitionEngineFactory
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.safety.AesGcmEncryptionProvider
import com.aurocopilot.safety.FileKeySource
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import com.aurocopilot.voice.AudioChunk
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * ADR-089: driver profiles, the activity log and data retention, wired through the composition
 * root — attribution, closed-values-only storage, the simulated build's separate file, the sweep,
 * and the selected driver's language reaching the speech recognizer.
 */
class ProfilesActivityRetentionWiringTest {

    private val dir: Path = Files.createTempDirectory("profiles-wiring")
    private val t0: Instant = Instant.parse("2026-10-17T08:00:00Z")
    private var now: Instant = t0

    private fun graph(
        asrBinding: AsrBinding = AsrBinding.FAKE,
        recognizer: SpeechRecognitionEngineFactory? = null,
    ) = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = { now },
        driverRosterFile = dir.resolve("drivers.json"),
        activityLogFile = dir.resolve("activity.json"),
        retentionPolicyFile = dir.resolve("retention.json"),
        asrBinding = asrBinding,
        platformAsrFactory = recognizer,
    )

    /** ACR-D4 (ADR-128), through the composition root: sealed, reloaded, and a simulated car stays separate. */
    @Test
    fun `the driver's car is sealed at rest, survives a restart, and a simulated graph keeps its own file`() {
        val file = dir.resolve("vehicle_profile.json")
        fun car(origin: VehicleDataOrigin? = null) = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = { now },
            vehicleProfileFile = file,
            dataOrigin = origin,
        )
        val book = assertNotNull(car().vehicleProfile)
        val civic = com.aurocopilot.domain.analytics.VehicleCatalog.MODELS[0]
        assertNull(book.save(com.aurocopilot.domain.analytics.VehicleProfileDraft(civic, tankLitres = "47")))

        val onDisk = String(Files.readAllBytes(file), Charsets.ISO_8859_1)
        listOf("formatVersion", "Honda", "Civic", "fuelTankLitres").forEach { assertFalse(onDisk.contains(it), it) }
        assertEquals(47.0, assertNotNull(car().vehicleProfile).profile.value?.fuelTankLitres)
        assertNull(assertNotNull(car(VehicleDataOrigin.SIMULATED).vehicleProfile).profile.value, "the simulated car is not the driver's")
        assertNull(AuroCopilotGraph(modelScript = DemoSlmScripts.standard()).vehicleProfile, "no file, no book")

        assertNotNull(car().vehicleProfile).delete()
        assertFalse(Files.exists(file), "deleting removes the sealed file")
        assertNull(assertNotNull(car().vehicleProfile).profile.value)
    }

    @Test
    fun `a typed command is recorded as the selected driver's verified request, by its tool id`() {
        val g = graph()
        val roster = assertNotNull(g.driverRoster)
        assertNull(roster.add("Sam", ProfileLanguage.EN))
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)

        val entry = assertNotNull(g.activityLog).entries.value.first()
        assertEquals(ActivityKind.TEXT_REQUEST, entry.kind)
        assertEquals(ActivityOutcome.VERIFIED, entry.outcome)
        assertEquals("set_hvac_temperature", entry.subject)
        assertEquals(roster.active?.id, entry.profileId)
    }

    /** ADR-092: the activity file opened with its own key — the plaintext a key holder would see. */
    private fun decryptedActivity(log: Path = dir.resolve("activity.json")): String = String(
        AesGcmEncryptionProvider(FileKeySource(AuroCopilotGraph.activityKeyFile(log))).decrypt(Files.readAllBytes(log)),
        Charsets.UTF_8,
    )

    @Test
    fun `the stored activity never contains what the driver said`() {
        val g = graph()
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        val file = decryptedActivity()
        assertTrue(file.contains("set_hvac_temperature"), "the closed tool id is what is kept: $file")
        assertFalse(file.contains("temperature to 22"), file)
        assertFalse(file.contains("Done"), "nor what the car replied: $file")
    }

    @Test
    fun `ADR-092 - the activity log is sealed at rest - nothing on disk reads as an entry`() {
        val g = graph()
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        val onDisk = String(Files.readAllBytes(dir.resolve("activity.json")), Charsets.ISO_8859_1)
        listOf("formatVersion", "TEXT_REQUEST", "set_hvac_temperature", "VERIFIED").forEach {
            assertFalse(onDisk.contains(it), "'$it' must never be on disk in the clear")
        }
        assertTrue(Files.exists(AuroCopilotGraph.activityKeyFile(dir.resolve("activity.json"))), "the JVM key sits beside the log")
        // and a later graph over the same files reads it back — sealed is not lost
        assertEquals(ActivityKind.TEXT_REQUEST, assertNotNull(graph().activityLog).entries.value.first().kind)
    }

    @Test
    fun `ADR-092 - a log sealed under another key is stated unreadable, never shown empty or overwritten unseen`() {
        val log = dir.resolve("activity.json")
        val first = graph()
        first.textTurns.process(first.textTurns.openSession(), "set the temperature to 22", Language.EN)
        val original = Files.readAllBytes(log)
        Files.delete(AuroCopilotGraph.activityKeyFile(log)) // custody lost: a fresh key is minted
        val book = assertNotNull(graph().activityLog)
        assertEquals(
            com.aurocopilot.domain.analytics.BookIssue.Load(com.aurocopilot.domain.analytics.StoreProblem.UNREADABLE),
            book.issue.value,
        )
        assertTrue(book.entries.value.isEmpty())
        assertTrue(original.contentEquals(Files.readAllBytes(log)), "a failed open writes nothing")
    }

    @Test
    fun `ADR-092 - activity is kept and pruned on its own period while conversation saving is revoked`() {
        val g = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = { now },
            memoryDirectory = dir.resolve("memory"), // durable store, conversation scope revoked (the default)
            activityLogFile = dir.resolve("activity.json"),
            retentionPolicyFile = dir.resolve("retention.json"),
        )
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertTrue(decryptedActivity().contains("TEXT_REQUEST"), "recorded to disk though conversations are not saved")

        assertTrue(assertNotNull(g.retentionPolicy).set(RetentionPolicy(activity = RetentionPeriod.DAYS_7, conversation = RetentionPeriod.DAYS_365)))
        now = t0.plus(Duration.ofDays(8))
        val report = assertNotNull(assertNotNull(g.retentionSweeper).sweep())
        assertEquals(1, report.activityRemoved, "the activity period applies on its own")
        assertEquals(0, report.conversationTurnsRemoved, "and does not touch conversations")
        assertFalse(decryptedActivity().contains("TEXT_REQUEST"), "the pruned entry is gone from disk too")
    }

    @Test
    fun `with no driver selected, activity is recorded unattributed`() {
        val g = graph()
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertNull(assertNotNull(g.activityLog).entries.value.first().profileId)
    }

    @Test
    fun `a spoken turn is recorded as a voice request`() = runBlocking {
        val g = graph(AsrBinding.PLATFORM_ON_DEVICE, SpeechRecognitionEngineFactory { Recognizer("set the temperature to 22") })
        g.voiceSession.interaction(speech())
        assertEquals(ActivityKind.VOICE_REQUEST, assertNotNull(g.activityLog).entries.value.first().kind)
    }

    @Test
    fun `the selected driver's language is the language the recognizer listens for`() = runBlocking {
        val recognizer = Recognizer("درجہ حرارت 22 ڈگری کر دو")
        val g = graph(AsrBinding.PLATFORM_ON_DEVICE, SpeechRecognitionEngineFactory { recognizer })
        assertNull(assertNotNull(g.driverRoster).add("Ayesha", ProfileLanguage.UR))
        g.voiceSession.interaction(speech())
        assertEquals("ur-PK", recognizer.lastTag)
    }

    @Test
    fun `the sweep prunes activity past the driver's period and records that it ran`() {
        val g = graph()
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertTrue(assertNotNull(g.retentionPolicy).set(RetentionPolicy(activity = RetentionPeriod.DAYS_7)))

        now = t0.plus(Duration.ofDays(8))
        val report = assertNotNull(assertNotNull(g.retentionSweeper).sweep())
        assertEquals(1, report.activityRemoved)
        assertEquals(listOf(ActivityKind.DATA_PRUNED), g.activityLog!!.entries.value.map { it.kind })
    }

    @Test
    fun `a simulated build keeps its activity in its own file`() {
        val simulator = ScriptedDriveVehicleAdapter(clock = { now })
        val g = AuroCopilotGraph(
            adapter = simulator,
            modelScript = DemoSlmScripts.standard(),
            clock = { now },
            dataOrigin = VehicleDataOrigin.SIMULATED,
            activityLogFile = dir.resolve("activity.json"),
        )
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertTrue(Files.exists(dir.resolve("activity.simulated.json")))
        assertFalse(Files.exists(dir.resolve("activity.json")), "simulated activity never lands in the real log")
    }

    @Test
    fun `a CLOSE_MATCH command is recorded as close, never as verified (spec 8, ADR-133)`() {
        val reply = TurnResponse("x", Language.EN, ResponseMode.CONFIRM_RESULT)
        fun outcomeOf(result: com.aurocopilot.tooling.CommandResult) =
            TurnActivity.outcomeOf(CommandTurnOutcome(UUID.randomUUID(), reply, result = result))
        val matched = record(com.aurocopilot.domain.VerificationState.MATCHED)
        val close = record(com.aurocopilot.domain.VerificationState.CLOSE_MATCH)
        assertEquals(ActivityOutcome.VERIFIED, outcomeOf(com.aurocopilot.tooling.CommandResult.Verified(command = command(), record = matched)))
        assertEquals(ActivityOutcome.VERIFIED_CLOSE, outcomeOf(com.aurocopilot.tooling.CommandResult.ExecutedUnverified(command = command(), record = close)))
        // Even wrapped as Verified, a record that licenses nothing is not recorded as verified.
        assertEquals(ActivityOutcome.UNVERIFIED, outcomeOf(com.aurocopilot.tooling.CommandResult.Verified(command = command(), record = close)))
    }

    @Test
    fun `while conversation saving is revoked on a durable store, the sweep does not claim to prune conversation`() {
        val g = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = { now },
            memoryDirectory = dir.resolve("memory"),
            retentionPolicyFile = dir.resolve("retention.json"),
        )
        assertTrue(assertNotNull(g.retentionPolicy).set(RetentionPolicy()))
        g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertTrue(g.conversationStore.countAll() > 0, "the turn is held in memory, not on disk (scope revoked)")
        now = t0.plus(Duration.ofDays(400))
        assertEquals(0, assertNotNull(assertNotNull(g.retentionSweeper).sweep()).conversationTurnsRemoved)
        assertTrue(g.conversationStore.countAll() > 0, "nothing was claimed or removed while saving is revoked")
    }

    @Test
    fun `outcome mapping - only a licensing record is verified, answers are answered, nothing handled is not`() {
        val reply = TurnResponse("x", Language.EN, ResponseMode.CONFIRM_RESULT)
        val none = CommandTurnOutcome(UUID.randomUUID(), reply, result = null)
        assertEquals(ActivityOutcome.NOT_HANDLED, TurnActivity.outcomeOf(none))
        assertNull(TurnActivity.subjectOf(none, toolName = null))
        assertNull(TurnActivity.subjectOf(none, toolName = "turn_on_lights"), "an id outside the catalog is never stored")
        assertEquals(ActivityKind.VOICE_REQUEST, TurnActivity.kindOf(TurnChannel.VOICE))
    }

    private class Recognizer(private val text: String) : SpeechRecognitionEngine {
        var lastTag: String? = null
        override fun unavailableReason(): String? = null
        override fun recognize(pcm16Mono: ByteArray, sampleRateHz: Int, languageTag: String, callback: RecognitionCallback) {
            lastTag = languageTag
            callback.onResult(text)
        }
        override fun cancel() = Unit
        override fun close() = Unit
    }

    private fun command() = com.aurocopilot.domain.VehicleCommand(
        schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
        commandId = UUID.randomUUID(),
        correlationId = UUID.randomUUID(),
        capability = "HVAC_TEMPERATURE_CONTROL",
        action = com.aurocopilot.domain.CommandAction.SET,
        arguments = emptyMap(),
        safetyClassification = com.aurocopilot.domain.SafetyClassification.COMFORT,
        authorizationRef = UUID.randomUUID(),
        timestamp = t0,
        timeout = 1000,
    )

    private fun record(state: com.aurocopilot.domain.VerificationState) = com.aurocopilot.domain.VerificationRecord(
        schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
        commandId = UUID.randomUUID(),
        propertyId = "HVAC_TEMPERATURE_CONTROL",
        strategy = com.aurocopilot.domain.VerificationStrategy.entries.first(),
        state = state,
        targetValue = com.aurocopilot.domain.Value.NumberValue(22.0),
        observedValue = com.aurocopilot.domain.Value.NumberValue(22.0),
        toleranceClass = com.aurocopilot.domain.ToleranceClass.entries.first(),
        startedAt = t0,
        resolvedAt = t0,
    )

    private fun speech(): List<AudioChunk> {
        val bytes = ByteArray(64)
        for (i in bytes.indices step 2) bytes[i + 1] = 90
        return listOf(AudioChunk(bytes))
    }
}
