package com.aurocopilot.ui

import com.aurocopilot.domain.UxMode

/**
 * Port-ladder rung 2 (ADR-064): which of the shell's controls a driving mode OFFERS.
 *
 * The lock is the sibling-app port's reason for existing. aaos-monitor's dashboard derives a
 * compositional restriction from the platform's UX answer —
 * `val displayTab = if (isDriving) MONITOR…CAR else selectedTab`, with the tab bar rendered only
 * `if (!isDriving)` (`../other apps/aaos-monitor/.../MonitorScreen.kt:78-106`). What is ported here
 * is that discipline: the mode changes what is RENDERED and INTERACTIVE, from state the platform
 * owns, never from a screen's own guess.
 *
 * ## Display self-restriction, not policy — and why that distinction is load-bearing
 *
 * This decides nothing about authorization. It removes affordances; it never grants one, and it
 * cannot: no `PolicyDecision` is consulted, no tool catalog entry changes (spec §3.1 stays at
 * eight — ADR-008), and the frozen chain is untouched. The direction of every failure is therefore
 * safe by construction: a bug here narrows what the driver can reach, never widens it. That is why
 * the list is a pure function in the presentation layer rather than a policy in `:domain` (ADR-021
 * holds `:safety` for §22 content policy and §23 audit, which this is not).
 *
 * Advisory on the boundary: if a future rung makes a mode change what the AGENT may do — reply
 * length, allowed tools, a refusal — that IS policy and it belongs to a contract rung with its own
 * record, not to this mapping. The plan says so explicitly (`PORT_SCREEN_RUNG_PLAN.md`) and this
 * file keeps the line where it is drawn.
 *
 * ## The three-valued rule: UNKNOWN is restrictive
 *
 * [UxMode.UNKNOWN] locks exactly like [UxMode.DRIVING]. The port's own KDoc states the rule — "a
 * consumer gating behaviour treats UNKNOWN like DRIVING" (spec §12) — and it is the fail-closed
 * direction: an unmeasured mode must not present as a car that is safe to type into. A mapping that
 * grouped UNKNOWN with PARKED would be the aaos-monitor defect (`uxm?.let {}` leaving the model's
 * `PARKING` default, i.e. absence read as a parked car) reintroduced one layer up as absence read
 * as "not driving". The `when` has no `else` on purpose: a new `UxMode` member is a compile error
 * here rather than a member that silently inherits a default.
 *
 * ## What each flag means
 *
 * - [textInput] — the text field and its Send control. Locked while restricting: typing is the
 *   distraction the lock exists to remove.
 * - [memoryControl] — the §20 settings card's open control. Locked: a settings surface is not what
 *   a moving driver needs, and the card is collapsible precisely so it can be absent (ADR-050 D5).
 *   Note this hides the CONTROL, never the error surface: `MemoryErrorSurface` is not collapsible
 *   and still states a broken store while driving, which is ADR-037's requirement and must not be
 *   traded for a cleaner locked layout.
 * - [pushToTalk] — always offered. Voice is the driving-appropriate input; a lock that removed it
 *   would remove the only way to use the car while moving.
 * - [confirmationControls] — always offered. A pending §13.2 confirmation must stay answerable:
 *   stalling one strands a command the chain already gated, and the answer travels the one
 *   authority (`processConfirmation`) either way — this layer does not get to defer it.
 */
data class DrivingSurfaceLock(
    val textInput: Boolean,
    val memoryControl: Boolean,
    val pushToTalk: Boolean,
    val confirmationControls: Boolean,
    /**
     * Plan Phase 6: the cockpit's destination rail. Restrictive modes show the conversation
     * surface only — where the mic, a pending confirmation and every stated failure live — the
     * aaos-monitor discipline ADR-064 ported (its tab bar hides and the main tab is forced).
     */
    val navigation: Boolean,
)

/**
 * The mode → lock mapping. Exhaustive over the closed [UxMode] enum; see [DrivingSurfaceLock] for
 * why UNKNOWN sits with DRIVING and why voice and the §13.2 controls never lock.
 */
fun drivingSurfaceLockFor(mode: UxMode): DrivingSurfaceLock = when (mode) {
    UxMode.DRIVING -> RESTRICTED
    // Fail-closed: an unknown mode is treated as the restrictive one, never as "not driving".
    UxMode.UNKNOWN -> RESTRICTED
    UxMode.PARKED -> OPEN
}

/** The restrictive posture — a name rather than an inline literal so both modes share ONE value. */
private val RESTRICTED = DrivingSurfaceLock(
    textInput = false,
    memoryControl = false,
    pushToTalk = true,
    confirmationControls = true,
    navigation = false,
)

/** The parked posture: everything the shell has, including the two controls the lock never touches. */
private val OPEN = DrivingSurfaceLock(
    textInput = true,
    memoryControl = true,
    pushToTalk = true,
    confirmationControls = true,
    navigation = true,
)
