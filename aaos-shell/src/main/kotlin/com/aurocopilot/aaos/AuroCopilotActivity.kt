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
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.tooling.CommandResult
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

    /**
     * Sprint 21 (ADR-037): the §20 persistence control this shell owns and the graph reads.
     * Every scope starts REVOKED (Phase 0.5 §20 + the fail-closed invariant "missing
     * authorization → DENY"): the app records nothing until the driver grants a scope here.
     */
    private val memoryPersistence = MemoryPersistenceSettings()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The frozen graph on the REAL CarService rung. The adapter resolves the
        // CarService connection lazily per operation (no cached stale handle); the
        // android.car-free factory keeps every android.car type inside
        // :vehicle-integration (freeze principle 8).
        //
        // Sprint 20 (ADR-035): the shell is the app that must REMEMBER, so it opts in to
        // durable memory by handing the graph a directory under the app's private files
        // area. It passes a java.nio Path rather than a :memory type on purpose — the shell
        // reaches :app through `implementation(project(":app"))`, so :memory is not on this
        // module's compile classpath and naming its port here would widen the dependency
        // graph for no benefit. The composition root picks the engine (freeze principle 10).
        val g = AuroCopilotGraph(
            adapter = aaosVehicleAdapterFromContext(this, ShellPermissionState),
            permissions = ShellPermissionState,
            modelScript = DemoSlmScripts.standard(),
            memoryDirectory = filesDir.resolve("l4-memory").toPath(),
            memoryPersistence = memoryPersistence,
        )
        graph = g
        session = g.textTurns.openSession()

        // Render the control surface BEFORE the first turn, so what the app may record — and
        // how much it already holds — is visible at launch. That launch render is also where
        // a RESTART shows its restored turn count.
        refreshScreen(lastResult = null)

        setContent {
            AuroCopilotTheme {
                AuroCopilotScreen(
                    state = screenState,
                    onSend = { text -> submitUtterance(text) },
                    onTogglePersistence = { store, allowed -> setPersistence(store, allowed) },
                    onClearConversation = { clearConversation() },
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
            refreshScreen(outcome.result)
        }
    }

    /** §20 grant/revoke for one scope. Takes effect on the NEXT write — the gate is live. */
    private fun setPersistence(store: MemoryStoreId, allowed: Boolean) {
        memoryPersistence.setAllowed(store, allowed)
        refreshScreen(lastResult = null)
    }

    /**
     * §20 "clear" for the conversation scope. Deletion is never gated by consent, so this
     * works in every state — including with persistence revoked, which is exactly when a
     * driver is most likely to want it.
     */
    private fun clearConversation() {
        graph?.conversationStore?.clear()
        refreshScreen(lastResult = null)
    }

    /** Re-maps the L1 state from the visible turns + the live §20 control surface. */
    private fun refreshScreen(lastResult: CommandResult?) {
        val g = graph ?: return
        screenState = mapper.map(
            turns = visibleTurns.toList(),
            lastResult = lastResult,
            persistence = memoryPersistence.snapshot().filterKeys { it in WIRED_SCOPES },
            storedTurns = g.conversationStore.recentTurns(STORED_TURN_VIEW_LIMIT).size,
            // §23's audit vocabulary is closed, so a non-fatal memory write failure has no audit
            // class to go to — the recorder exposes it and this surface is where it is disclosed.
            writeFailure = g.conversationRecorder.lastWriteFailure,
        )
    }

    private companion object {
        /**
         * The §20 scopes this shell wires. `agent_checkpoint_store` is deliberately absent:
         * nothing consumes a checkpoint yet (ADR-035 D7), so offering its toggle would be a
         * switch that governs nothing.
         */
        val WIRED_SCOPES = setOf(
            MemoryStoreId.CONVERSATION,
            MemoryStoreId.PREFERENCE,
            MemoryStoreId.VEHICLE_MEMORY,
        )

        /** Cap on the §20 "stored turns" read — the surface shows a count, not an export. */
        const val STORED_TURN_VIEW_LIMIT = 500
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
