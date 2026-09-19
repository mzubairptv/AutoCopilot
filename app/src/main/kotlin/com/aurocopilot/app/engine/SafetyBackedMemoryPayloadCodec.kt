package com.aurocopilot.app.engine

import com.aurocopilot.memory.MemoryPayloadCodec
import com.aurocopilot.safety.AtRestEncryptionProvider

/**
 * Adapts `:safety`'s [AtRestEncryptionProvider] to `:memory`'s [MemoryPayloadCodec] (Sprint
 * 24, ADR-040).
 *
 * ## Why this class exists at all
 *
 * The two interfaces describe the same operation, and Part 27 forbids `:memory` from naming
 * `:safety` (and vice versa). The composition root is the only module that sees both, so the
 * join has to happen here — this is the "wire providers" half of `:app`'s job (freeze
 * principle 10), not a second crypto implementation. The bodies are one call each on purpose:
 * anything more than a rename would be a place for the two contracts to drift apart.
 *
 * Widening a module edge instead would be a frozen-topology change and therefore an ACR; ADR-040
 * records that this three-line adapter was the cheaper option, and names the migration if it
 * ever stops being.
 *
 * Internal: nothing outside `:app` (and its tests) has any business naming the join, and
 * `:aaos-shell` reaches the durable path through `AuroCopilotGraph`'s parameters alone.
 */
internal class SafetyBackedMemoryPayloadCodec(
    private val provider: AtRestEncryptionProvider,
) : MemoryPayloadCodec {

    override fun seal(plaintext: ByteArray): ByteArray = provider.encrypt(plaintext)

    override fun open(sealed: ByteArray): ByteArray = provider.decrypt(sealed)
}
