package com.aurocopilot.ui

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import kotlin.test.Test
import kotlin.test.assertEquals

/** Plan Phase 6: a knowledge answer's citations reach the screen state on THEIR turn, and only there. */
class UiReplySourcesTest {

    private fun reply(text: String) = TurnResponse(text = text, language = Language.EN, mode = ResponseMode.CONFIRM_RESULT)

    @Test
    fun `sources stay with the turn that cited them`() {
        val state = UiStateMapper().map(
            turns = listOf("set it to 22" to reply("Done"), "how is idle time calculated" to reply("From …")),
            lastResult = null,
            sources = listOf(emptyList(), listOf("Trip metrics › Idle time")),
        )
        assertEquals(emptyList(), state.conversation[0].reply.sources)
        assertEquals(listOf("Trip metrics › Idle time"), state.conversation[1].reply.sources)
    }

    @Test
    fun `a mapping without sources is unchanged - no turn gains a citation`() {
        val state = UiStateMapper().map(turns = listOf("a" to reply("b")), lastResult = null)
        assertEquals(emptyList(), state.conversation.single().reply.sources)
    }

    @Test
    fun `a short sources list never shifts citations onto later turns`() {
        val state = UiStateMapper().map(
            turns = listOf("q1" to reply("a1"), "q2" to reply("a2")),
            lastResult = null,
            sources = listOf(listOf("S1")),
        )
        assertEquals(listOf("S1"), state.conversation[0].reply.sources)
        assertEquals(emptyList(), state.conversation[1].reply.sources)
    }
}
