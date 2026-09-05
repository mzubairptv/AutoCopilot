package com.aurocopilot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Audio-focus policy tests (Phase 0.3 §31 priority spine + §30 conflict recovery semantics). */
class AudioFocusTest {

    @Test
    fun `assistant defers to emergency phone-call and navigation-critical audio`() {
        assertFalse(AudioFocusPolicy(currentHolders = { setOf(AudioSource.EMERGENCY) }).maySpeak())
        assertFalse(AudioFocusPolicy(currentHolders = { setOf(AudioSource.PHONE_CALL) }).maySpeak())
        assertFalse(AudioFocusPolicy(currentHolders = { setOf(AudioSource.NAVIGATION) }).maySpeak())
    }

    @Test
    fun `assistant may speak over media`() {
        assertTrue(AudioFocusPolicy(currentHolders = { setOf(AudioSource.MEDIA) }).maySpeak())
        assertTrue(AudioFocusPolicy(currentHolders = { emptySet() }).maySpeak())
    }

    @Test
    fun `media holders are the ones ducked during assistant speech`() {
        val policy = AudioFocusPolicy(currentHolders = { setOf(AudioSource.MEDIA, AudioSource.NAVIGATION) })

        assertEquals(setOf(AudioSource.MEDIA), policy.mediaToDuck())
    }

    @Test
    fun `priority order is fixed emergency above phone above navigation above assistant above media`() {
        assertTrue(AudioSource.EMERGENCY.priority > AudioSource.PHONE_CALL.priority)
        assertTrue(AudioSource.PHONE_CALL.priority > AudioSource.NAVIGATION.priority)
        assertTrue(AudioSource.NAVIGATION.priority > AudioSource.ASSISTANT.priority)
        assertTrue(AudioSource.ASSISTANT.priority > AudioSource.MEDIA.priority)
    }
}
