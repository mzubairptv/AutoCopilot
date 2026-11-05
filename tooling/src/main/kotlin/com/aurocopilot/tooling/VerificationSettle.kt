package com.aurocopilot.tooling

/**
 * ADR-133, Phase 0.3 §15.1 / §15.4: how long a write's read-back may keep polling, per property class.
 * The first read happens at once and each later one [pollMillis] after the last, so a slow vehicle gets
 * [windowMillis] to settle and a fast one costs no wait at all.
 *
 * The strategy is §15.1's bounded-polling fallback. The catalog names EVENT_DRIVEN for three tools, and
 * that path is not implemented, so records state BOUNDED_POLLING: the record says what actually happened.
 */
data class SettleProfile(val windowMillis: Long, val pollMillis: Long) {
    init {
        require(windowMillis >= 0) { "windowMillis must be >= 0, was $windowMillis" }
        require(pollMillis > 0) { "pollMillis must be > 0, was $pollMillis" }
    }

    /** Bounded by count rather than by clock, so it ends whatever the clock does. */
    val maxReads: Int get() = (windowMillis / pollMillis).toInt() + 1
}

/**
 * The per-tool windows. **OPEN — EXPERIMENT REQUIRED** (Phase 0.3 §15.3, §15.4): no real actuator has been
 * measured, so these are placeholders, named as such, and injected through [CommandExecutor] so a
 * measurement can replace them. Each must fit inside [CommandExecutor.DEFAULT_TIMEOUT_MILLIS].
 */
object VerificationSettleProfiles {
    val PROVISIONAL_DEFAULT: SettleProfile = SettleProfile(windowMillis = 2_000, pollMillis = 250)

    val PROVISIONAL: Map<String, SettleProfile> = mapOf(
        // A setpoint may pass through a climate ECU, so it gets the longest window.
        MvpToolCatalog.SET_HVAC_TEMPERATURE.name to SettleProfile(windowMillis = 3_000, pollMillis = 250),
        MvpToolCatalog.SET_HVAC_POWER.name to SettleProfile(windowMillis = 2_000, pollMillis = 250),
        MvpToolCatalog.SET_FAN_SPEED.name to SettleProfile(windowMillis = 2_000, pollMillis = 250),
        MvpToolCatalog.SET_AUDIO_VOLUME.name to SettleProfile(windowMillis = 1_000, pollMillis = 100),
    )

    fun forTool(toolName: String): SettleProfile = PROVISIONAL[toolName] ?: PROVISIONAL_DEFAULT
}
