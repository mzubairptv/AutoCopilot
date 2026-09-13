package com.aurocopilot.aaos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.ui.UiStateMapper
import com.aurocopilot.vehicleintegration.aaos.aaosVehicleAdapterFromContext
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sprint 16 (ADR-029 D4): the AAOS shell entry — a THIN L1 surface over the portable
 * [AuroCopilotGraph] factory. This activity:
 *
 *  1. binds the REAL CarService rung through `:vehicle-integration`'s
 *     [aaosVehicleAdapterFromContext] (the `Car.createCar` -> `getCarManager(PROPERTY_SERVICE)`
 *     handshake lives INSIDE `:vehicle-integration`, the only android.car importer —
 *     freeze principle 8). This file names NO android.car type, and this module holds no
 *     android.car classpath entry: the factory returns the `:domain` `VehicleAdapter`
 *     port, so the shell never has to resolve an android.car type. At runtime the
 *     API-35 image resolves the platform's android.car classes from the BOOT classpath
 *     (the manifest declares no `<uses-library>` — see AndroidManifest.xml).
 *  2. constructs the frozen graph on that rung (SLM seam stays the deterministic fake —
 *     ADR-029 D4: a device-local engine binding is a later sprint);
 *  3. renders the `:ui` presentation state via Compose: conversation turns, reply text,
 *     verification badge of the last command;
 *  4. feeds text utterances through the production `CommandTurnProcessor` chain
 *     (policy → authorize → execute → observe → verify) — the same path the JVM demo
 *     drives, now against real CarService.
 */
class AuroCopilotActivity : ComponentActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Presentation state observed by the Compose surface (ADR-025 D1's L1 contract). */
    private var screenState by mutableStateOf<com.aurocopilot.ui.UiScreenState?>(null)

    private var graph: AuroCopilotGraph? = null
    private var session: UUID? = null
    private val visibleTurns = ArrayList<Pair<String, com.aurocopilot.agent.respond.TurnResponse>>()
    private val mapper = UiStateMapper()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The frozen graph on the REAL CarService rung. The adapter resolves the
        // CarService connection lazily per operation (no cached stale handle); the
        // android.car-free factory keeps every android.car type inside
        // :vehicle-integration (freeze principle 8).
        val g = AuroCopilotGraph(
            adapter = aaosVehicleAdapterFromContext(this, ShellPermissionState),
            permissions = ShellPermissionState,
            modelScript = DemoSlmScripts.standard(),
        )
        graph = g
        session = g.textTurns.openSession()

        setContent {
            AuroCopilotTheme {
                AuroCopilotScreen(
                    state = screenState,
                    onSend = { text -> submitUtterance(text) },
                )
            }
        }
    }

    /** One turn through the production chain; result mapped into the L1 screen state. */
    private fun submitUtterance(text: String) {
        val g = graph ?: return
        val s = session ?: return
        uiScope.launch {
            val outcome = withContext(Dispatchers.Default) { g.textTurns.process(s, text) }
            visibleTurns += text to outcome.response
            screenState = mapper.map(visibleTurns.toList(), outcome.result)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        graph = null
        session = null
    }
}

/**
 * On-device permission truth for the emulator dev rung (ADR-029 D4). Deliberately honest:
 *
 *  - DANGEROUS capabilities report granted — the manifest declares the car permissions and
 *    CarService re-enforces every property call regardless (defense in depth; a real
 *    runtime-grant flow is later-run polish).
 *  - SIGNATURE_PRIVILEGED reports UNKNOWN, which the frozen fail-closed rule resolves to
 *    NOT grantable — a stock Play-store image does not allowlist this dev shell for
 *    privileged writes (AaosCarConnection's KDoc), so any such denial must surface
 *    honestly through the chain, never be assumed away.
 */
private object ShellPermissionState : PermissionState {
    override fun granted(capabilityId: String): Boolean = true
    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
}

/** Minimal Automotive-styled theme placeholder (full shell polish is a later rung). */
@Composable
private fun AuroCopilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}
