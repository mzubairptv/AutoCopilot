package com.aurocopilot.aaos

import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.VehicleDataOrigin

/**
 * ADR-136 (ACR-H4, accepted by the owner 2026-11-06): the INFO_ONLY BENCH TEST MODE.
 *
 * An INFO_ONLY unit has no driving-state source, so its observed mode is UNKNOWN for good, and UNKNOWN
 * locks text input and navigation (ADR-062/063/064). For CONTROLLED STATIONARY TESTING only, a debug
 * build may open the shell's UI gates while every observed fact stays as it is.
 *
 * What it changes: ONLY the mode the shell's UI gates are computed from (text field, rail, memory
 * control), and only from UNKNOWN. What it never changes:
 * - the observed driving state — the adapter, the graph, the agent's context, the analytics state, the
 *   badge and the System status keep UNKNOWN;
 * - DRIVING — an observed DRIVING is never relaxed, bench or not;
 * - capabilities, permissions, policy or execution — INFO_ONLY still has no vehicle to command.
 *
 * It needs three things at once: the build-time opt-in (`-Paaos.benchMode=true`, which the build refuses
 * for any source but INFO_ONLY and for any release task), a DEBUG build, and an INFO_ONLY origin.
 * Pure, so the JVM tests pin the whole table.
 */
internal fun benchModeActive(buildFlag: Boolean, debugBuild: Boolean, origin: VehicleDataOrigin): Boolean =
    buildFlag && debugBuild && origin == VehicleDataOrigin.INFO_ONLY

/**
 * The mode the shell's UI gates use. Without bench mode it IS the observed mode. With it, an observed
 * UNKNOWN gates as PARKED — a gate decision, never shown or reported as the vehicle's state — and every
 * other observed mode, DRIVING above all, is returned unchanged.
 */
internal fun uiGateMode(observed: UxMode, benchMode: Boolean): UxMode =
    if (benchMode && observed == UxMode.UNKNOWN) UxMode.PARKED else observed

/** ADR-136: the bench banner's tag — a proof can tell it is up without matching bilingual text. */
internal const val BENCH_MODE_BANNER_TEST_TAG = "bench-mode-banner"
