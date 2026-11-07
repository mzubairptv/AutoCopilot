package com.aurocopilot.aaos

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * Plan Phase 1: waits until the shell's (now asynchronous) graph bind has landed, then for the
 * composition to settle. `waitForIdle` alone does not track work on `Dispatchers.Default`, so a
 * proof that measures the BOUND surface — the store's count, restored history, a layout floor —
 * would otherwise be measuring the pre-bind frame and pass for the wrong reason.
 */
internal fun AndroidComposeTestRule<ActivityScenarioRule<AuroCopilotActivity>, AuroCopilotActivity>.awaitBindSettled(
    timeoutMillis: Long = BIND_SETTLE_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis) {
        var settled = false
        activityRule.scenario.onActivity { settled = it.isBindSettled }
        settled
    }
    waitForIdle()
}

/** The bind's own bound: 3 handshake attempts × 1.5 s plus construction, with headroom. */
internal const val BIND_SETTLE_TIMEOUT_MS = 30_000L
