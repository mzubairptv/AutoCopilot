package com.aurocopilot.safety

/**
 * Phase 0.5 §21 at-rest-encryption SEAM (ADR-021 D1). The architectural requirement is
 * FIXED — sensitive local information (preferences, conversation memory, vehicle memory,
 * knowledge data when sensitive, agent checkpoint data) must be protected at rest — but
 * the cryptographic implementation details are Phase 0.5 §28 `OPEN — EXPERIMENT REQUIRED`
 * (cipher choice, key management, Android Keystore binding vs. pure-JVM, OEM constraints).
 *
 * Sprint 8 delivers this port so future storage bindings compile against a pinned contract.
 * Nothing in this module claims that any data is actually encrypted today: the Sprint 8
 * audit classifies the real crypto as EXPERIMENT REQUIRED, and the placeholder below is
 * loudly non-production so a silent fail-open can never be mistaken for protection.
 *
 * Contract: implementations must be deterministic-inverse (decrypt(encrypt(x)) == x) and
 * must use fresh randomness per encryption (same plaintext -> different ciphertext) once a
 * real cipher lands; the placeholder satisfies only the first half, which is why it is not
 * for production.
 */
interface AtRestEncryptionProvider {
    /** Encrypts [plaintext]. Throws on failure — never returns weakened ciphertext. */
    fun encrypt(plaintext: ByteArray): ByteArray

    /** Decrypts [ciphertext]. Throws on failure (tamper/ wrong key) — never guesses. */
    fun decrypt(ciphertext: ByteArray): ByteArray
}

/**
 * NOT FOR PRODUCTION. Placeholder that returns its input unchanged, so consumers compile
 * against the [AtRestEncryptionProvider] contract before the Phase 0.6/implementation
 * crypto lands. Using it in production would be a silent fail-open (Phase 0.5 §21 /
 * ADR-021 D1) — the name is the warning. The Sprint 8 audit classifies real encryption as
 * EXPERIMENT REQUIRED, never as shipped.
 */
class PlaintextPlaceholderEncryptionProvider : AtRestEncryptionProvider {
    override fun encrypt(plaintext: ByteArray): ByteArray = plaintext

    override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext
}
