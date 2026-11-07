package com.aurocopilot.app

import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.InfoOnlyVehicleAdapter
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-135 (ACR-H3): the INFO_ONLY graph — an aftermarket Android 10 infotainment unit with NO vehicle
 * (no android.car, no CarService, no VHAL, no CAN bus, no OBD-II adapter), composed exactly as the
 * shell composes it: [InfoOnlyVehicleAdapter], [DenyAllPermissions], `dataOrigin = INFO_ONLY`.
 *
 * What it must prove: the graph builds and answers with no vehicle and no model; no vehicle command can
 * execute and none is ever worded as done; no simulated value or label leaks in; and the pairing of the
 * origin and the binding cannot be faked in either direction.
 */
class InfoOnlyWiringTest {

    private val now = Instant.parse("2026-11-06T08:00:00Z")

    private fun infoOnly(
        slmBinding: SlmBinding = SlmBinding.FAKE,
        slmModelDirectory: Path? = null,
        modelScript: Map<String, String> = DemoSlmScripts.standard(),
        okfBundleJson: String? = null,
    ) = AuroCopilotGraph(
        adapter = InfoOnlyVehicleAdapter(clock = { now }),
        permissions = DenyAllPermissions,
        modelScript = modelScript,
        clock = { now },
        enableAnalytics = true,
        dataOrigin = VehicleDataOrigin.INFO_ONLY,
        slmBinding = slmBinding,
        slmModelDirectory = slmModelDirectory,
        okfBundleJson = okfBundleJson,
    )

    private fun ask(g: AuroCopilotGraph, utterance: String, language: Language? = null) =
        if (language == null) g.textTurns.process(g.textTurns.openSession(), utterance)
        else g.textTurns.process(g.textTurns.openSession(), utterance, language)

    // ---- composition -----------------------------------------------------------------------------

    @Test
    fun `an INFO_ONLY graph composes with no vehicle - empty capabilities, no diagnostics, no metrics`() {
        val g = infoOnly()
        assertEquals(VehicleDataOrigin.INFO_ONLY, g.dataOrigin)
        assertTrue(g.adapter.getCapabilities().isEmpty())
        assertNull(g.diagnosticsSource, "no vehicle, so no stored codes and no diagnostics surface")
        assertTrue(assertNotNull(g.vehicleDataProvider).getAvailableMetrics().isEmpty(), "no metric may be discovered")
        assertTrue(g.adapter.getVehicleState().isEmpty())
    }

    @Test
    fun `the driving state is UNKNOWN - restrictive, never a parked car nobody observed`() {
        val g = infoOnly()
        assertEquals(UxMode.UNKNOWN, g.adapter.drivingState())
        assertEquals(UxMode.UNKNOWN, g.adapter.drivingStateUpdates.value)
    }

    // ---- the origin and the binding cannot disagree ------------------------------------------------

    @Test
    fun `INFO_ONLY must be bound to the vehicle-less adapter, and that adapter must be declared INFO_ONLY`() {
        // A real or simulated vehicle can never hide under the "no vehicle data" label...
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), permissions = DenyAllPermissions, dataOrigin = VehicleDataOrigin.INFO_ONLY)
        }
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                adapter = ScriptedDriveVehicleAdapter(),
                permissions = DenyAllPermissions,
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.INFO_ONLY,
            )
        }
        // ...and the no-vehicle adapter can never be presented as a car, a simulation, or undeclared.
        for (origin in listOf(null, VehicleDataOrigin.PLATFORM, VehicleDataOrigin.SIMULATED, VehicleDataOrigin.OBD_ADAPTER)) {
            assertFailsWith<IllegalArgumentException>("origin=$origin") {
                AuroCopilotGraph(
                    adapter = InfoOnlyVehicleAdapter(),
                    permissions = DenyAllPermissions,
                    modelScript = DemoSlmScripts.standard(),
                    dataOrigin = origin,
                )
            }
        }
    }

    @Test
    fun `INFO_ONLY refuses grant-all permissions and any OBD-II adapter path`() {
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                adapter = InfoOnlyVehicleAdapter(),
                permissions = GrantAllPermissions,
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.INFO_ONLY,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AuroCopilotGraph(
                adapter = InfoOnlyVehicleAdapter(),
                permissions = DenyAllPermissions,
                modelScript = DemoSlmScripts.standard(),
                dataOrigin = VehicleDataOrigin.INFO_ONLY,
                obdAdapters = com.aurocopilot.domain.analytics.ObdTransportFactory { null },
            )
        }
    }

    // ---- no vehicle write, in any register, from the parser or a model ------------------------------

    private fun assertRefusedPlainly(utterance: String, language: Language, expected: String) {
        val g = infoOnly()
        val outcome = ask(g, utterance, language)
        val denied = assertIs<CommandResult.Denied>(outcome.result, outcome.response.text)
        assertEquals(ErrorType.CAPABILITY_ERROR, denied.decision.denyReason)
        assertEquals(expected, outcome.response.text)
    }

    @Test
    fun `English - a climate command says the device has no car data and changed nothing`() =
        assertRefusedPlainly(
            "set the temperature to 22",
            Language.EN,
            "This device isn't connected to the car's data, so I can't read or control climate — nothing was changed.",
        )

    @Test
    fun `Roman Urdu - the same, in Roman Urdu`() =
        assertRefusedPlainly(
            "temperature 22 kar do",
            Language.ROMAN_UR,
            "Ye device gaari ke data se connected nahi, is liye main AC aur temperature parh ya control nahi kar sakta — kuch nahi badla.",
        )

    @Test
    fun `Urdu - the same, in Urdu script`() =
        assertRefusedPlainly(
            "درجہ حرارت 22 کر دو",
            Language.UR_SCRIPT,
            "یہ ڈیوائس گاڑی کے ڈیٹا سے منسلک نہیں، اس لیے میں اے سی اور درجہ حرارت پڑھ یا کنٹرول نہیں کر سکتا — کچھ نہیں بدلا۔",
        )

    /** Past the parser: a model naming each write tool directly is still denied, and never worded as done. */
    @Test
    fun `no write tool a model can name executes on an INFO_ONLY graph`() {
        val writes = listOf(
            Triple("set_hvac_temperature", "set the temperature to 24", """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"temperature":24.0}"""),
            Triple("set_hvac_power", "turn on the ac", """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"power":true}"""),
            Triple("set_fan_speed", "set fan speed to 3", """"target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":3.0}"""),
            Triple("set_audio_volume", "set the volume to 50", """"target":"AUDIO","confidence":0.9,"language":"EN","arguments":{"level":50.0}"""),
        )
        for ((tool, said, rest) in writes) {
            val envelope = """{"intent":"$tool","requestedTool":"$tool",$rest}"""
            val g = AuroCopilotGraph(
                adapter = InfoOnlyVehicleAdapter(clock = { now }),
                permissions = DenyAllPermissions,
                modelScript = emptyMap(),
                slmOverride = OnDeviceLlmInference { _ -> envelope },
                deterministicCommands = false,
                clock = { now },
                dataOrigin = VehicleDataOrigin.INFO_ONLY,
            )
            val outcome = ask(g, said, Language.EN)
            val denied = assertIs<CommandResult.Denied>(outcome.result, "$tool: ${outcome.response.text}")
            assertEquals(ErrorType.CAPABILITY_ERROR, denied.decision.denyReason, tool)
            assertFalse(outcome.response.text.startsWith("Done"), outcome.response.text)
            assertTrue("nothing was changed" in outcome.response.text, "$tool: ${outcome.response.text}")
        }
    }

    @Test
    fun `a vehicle state question is answered with no value and no success wording`() {
        val g = infoOnly()
        for (question in listOf("what is the hvac state", "what is my current speed", "what is the fuel level")) {
            val outcome = ask(g, question, Language.EN)
            assertFalse(outcome.result is CommandResult.Verified, "$question: ${outcome.response.text}")
            assertFalse(outcome.response.text.startsWith("Done"), "$question: ${outcome.response.text}")
            assertFalse(outcome.analytics?.grounded == true, "$question: an analytics answer with no vehicle cannot be grounded")
        }
    }

    // ---- no simulated leakage -----------------------------------------------------------------------

    @Test
    fun `nothing on an INFO_ONLY graph is labelled or produced as simulated`() {
        val g = infoOnly()
        for (said in listOf("set the temperature to 22", "what is the hvac state", "what is my current speed", "what was my driving score")) {
            val text = ask(g, said, Language.EN).response.text
            assertFalse("Simulated" in text || "simulated" in text, "$said: $text")
        }
    }

    // ---- the model is optional ----------------------------------------------------------------------

    /** The shipped INFO_ONLY build on the TS7 has no model file: it must construct and answer anyway. */
    @Test
    fun `with IN_PROCESS_GGUF and no model file the graph still builds, answers, and never asks the model`() {
        val g = infoOnly(
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = Files.createTempDirectory("no-models"),
            modelScript = emptyMap(),
        )
        assertEquals(InProcessGgufInference.Availability.MODEL_FILE_ABSENT, g.inProcessEngine?.availability())
        val outcome = ask(g, "set the temperature to 22", Language.EN)
        assertIs<CommandResult.Denied>(outcome.result, outcome.response.text)
        assertEquals(
            "This device isn't connected to the car's data, so I can't read or control climate — nothing was changed.",
            outcome.response.text,
        )
        // Still absent: answering the turn did not try to load anything.
        assertEquals(InProcessGgufInference.Availability.MODEL_FILE_ABSENT, g.inProcessEngine?.availability())
    }

    @Test
    fun `a free-text turn with a missing model fails closed without throwing`() {
        val g = infoOnly(
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = Files.createTempDirectory("no-models"),
            modelScript = emptyMap(),
        )
        // Whatever the reply is, it is a reply: a missing model never escapes the turn as an exception.
        val outcome = ask(g, "tell me something interesting", Language.EN)
        assertTrue(outcome.response.text.isNotBlank())
        assertFalse(outcome.result is CommandResult.Verified)
    }

    // ---- local knowledge is unaffected by having no vehicle -----------------------------------------

    @Test
    fun `knowledge answers on INFO_ONLY are the same as on an undeclared graph`() {
        val bundle = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))
        val questions = listOf("how is the driving score calculated", "what does P0301 mean", "does it work offline without internet")
        // Which sections answer, not the exact sentence: the citation is what having no vehicle could change.
        fun answers(g: AuroCopilotGraph) = questions.map { q -> ask(g, q).knowledge?.sources?.map { it.conceptId } }

        val info = answers(infoOnly(okfBundleJson = bundle))
        val undeclared = answers(
            AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), clock = { now }, enableAnalytics = true, okfBundleJson = bundle),
        )
        assertEquals(undeclared, info, "having no vehicle must not change what the manual answers")
        assertTrue(info.any { it?.isNotEmpty() == true }, "at least one question must be answered from the bundle: $info")
    }

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }
}
