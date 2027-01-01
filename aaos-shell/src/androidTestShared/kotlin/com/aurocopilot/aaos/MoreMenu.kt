package com.aurocopilot.aaos

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.rules.ActivityScenarioRule

private const val A11Y_LANGUAGE = "Switch the interface language"

/** ADR-166: opens the Copilot's "More" menu, where a parked car's language, Memory and Analytics toggles are. Open already: nothing. */
internal fun AndroidComposeTestRule<ActivityScenarioRule<AuroCopilotActivity>, AuroCopilotActivity>.openMoreControls() {
    fun open() = onAllNodesWithContentDescription(A11Y_LANGUAGE).fetchSemanticsNodes().isNotEmpty()
    waitUntil(60_000) { open() || onAllNodesWithTag(MORE_CONTROLS_TEST_TAG).fetchSemanticsNodes().isNotEmpty() }
    if (!open()) onNodeWithTag(MORE_CONTROLS_TEST_TAG).performClick()
    waitUntil(10_000) { open() }
}
