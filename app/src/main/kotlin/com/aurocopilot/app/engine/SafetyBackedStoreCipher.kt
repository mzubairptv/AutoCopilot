package com.aurocopilot.app.engine

import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.safety.AtRestEncryptionProvider

/**
 * ADR-092: adapts `:safety`'s [AtRestEncryptionProvider] to `:domain-analytics`'s [StoreCipher] —
 * the [SafetyBackedMemoryPayloadCodec] join, for the activity log. `:vehicle-integration-analytics`
 * may not name `:safety` (that would be a new module edge, an ACR), and the composition root is the
 * only module that sees both, so the join is here. One call each, so the contracts cannot drift.
 */
internal class SafetyBackedStoreCipher(
    private val provider: AtRestEncryptionProvider,
) : StoreCipher {

    override fun seal(plaintext: ByteArray): ByteArray = provider.encrypt(plaintext)

    override fun open(sealed: ByteArray): ByteArray = provider.decrypt(sealed)
}
