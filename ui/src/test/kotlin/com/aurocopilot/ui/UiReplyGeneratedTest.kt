package com.aurocopilot.ui

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR-104: a model-written reply is marked as such — and only when it carries its sources. */
class UiReplyGeneratedTest {

    private val response = TurnResponse(text = "Idle time is slow time.", language = Language.EN, mode = ResponseMode.CONFIRM_RESULT)

    @Test
    fun `a generated reply keeps its mark and its sources`() {
        val reply = UiReply.from(response, listOf("Trip metrics › Idle time"), generated = true)
        assertTrue(reply.generated)
    }

    @Test
    fun `a generated mark without sources is dropped, never shown alone`() {
        assertFalse(UiReply.from(response, emptyList(), generated = true).generated)
        assertFailsWith<IllegalArgumentException> {
            UiReply(text = "x", language = Language.EN, mode = ResponseMode.CONFIRM_RESULT, generated = true)
        }
    }
}
