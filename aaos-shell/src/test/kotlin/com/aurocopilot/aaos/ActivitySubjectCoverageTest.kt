package com.aurocopilot.aaos

import com.aurocopilot.app.activity.TurnActivity
import com.aurocopilot.ui.analytics.activitySubjectRes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ADR-094 (closes ADR-089's recorded "hand-copied label table"): the Activity surface names every
 * subject the graph can record. `:ui-analytics` cannot see the tool catalog, so the guard lives
 * here, where both sides are visible — a catalog tool without a label fails this test instead of
 * shipping as an unlabelled row.
 */
class ActivitySubjectCoverageTest {

    @Test
    fun `every subject the graph records has an activity label`() {
        val missing = TurnActivity.SUBJECTS.filter { activitySubjectRes(it) == null }
        assertEquals(emptyList(), missing, "subjects with no label on the Activity surface")
    }

    @Test
    fun `an id the graph never records still has no label (fails safe, never raw)`() {
        assertTrue(activitySubjectRes("not_a_tool") == null)
        assertTrue(activitySubjectRes(null) == null)
    }
}
