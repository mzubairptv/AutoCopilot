package com.aurocopilot.safety

import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * At-rest-encryption seam tests (Phase 0.5 §21; ADR-021 D1). The seam's contract is
 * deterministic-inverse; the REAL cipher is Phase 0.5 §28 OPEN — EXPERIMENT REQUIRED and is
 * never claimed here. These tests pin only what the seam promises today.
 */
class AtRestEncryptionTest {

    @Test
    fun `placeholder satisfies the deterministic-inverse half of the contract`() {
        val provider = PlaintextPlaceholderEncryptionProvider()
        val plaintext = "sensitive preference".encodeToByteArray()
        assertContentEquals(plaintext, provider.decrypt(provider.encrypt(plaintext)))
    }

    @Test
    fun `placeholder is loudly non-production - the name is the warning`() {
        // A silent fail-open placeholder must never be misread as protection: the type is
        // named for what it is (plaintext), and the audit record classifies real
        // encryption as EXPERIMENT REQUIRED, not shipped. This test pins the seam's
        // placeholder identity so a future rename to something security-sounding fails CI.
        val provider: AtRestEncryptionProvider = PlaintextPlaceholderEncryptionProvider()
        kotlin.test.assertTrue(
            provider::class.simpleName!!.contains("Plaintext", ignoreCase = true),
            "the placeholder must stay named after what it is (plaintext), never 'Secure'/‘Encrypted'",
        )
    }
}
