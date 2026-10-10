package com.aurocopilot.aaos

import kotlin.test.Test
import kotlin.test.assertEquals

/** Plan Phase 6: the citation line's resource and argument. */
class SourcesLabelTest {
    @Test
    fun `sources travel in order to the citation resource`() {
        val label = sourcesLabel(listOf("Trip metrics › Idle time", "Driving score › Components"))
        assertEquals(R.string.shell_reply_sources, label.id)
        // Joined at render time with the locale's separator resource (Urdu uses ؛), never here.
        assertEquals(listOf("Trip metrics › Idle time", "Driving score › Components"), label.args)
    }
}
