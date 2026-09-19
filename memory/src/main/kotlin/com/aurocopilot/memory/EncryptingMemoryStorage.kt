package com.aurocopilot.memory

/**
 * The storage-level "make the bytes at rest unreadable" seam (Sprint 24, ADR-040).
 *
 * ## Why `:memory` declares this instead of naming `:safety`'s port
 *
 * The real cipher already has a pinned contract in `:safety`
 * (`AtRestEncryptionProvider`, Phase 0.5 §21 / ADR-021 D1) — and Part 27 makes the two
 * modules mutually invisible: `:memory` may depend on `:domain` alone, and nothing depends on
 * `:safety` except the `:tooling`/`:domain` callers and the vehicle-domain
 * command-creation path. Neither module can name the other's type, and neither needs to:
 * this seam is the *storage-framing* view of the same operation (one payload in, one payload
 * out), and the composition root — the one place that sees both — adapts one to the other.
 *
 * The alternative, widening a module edge so `:memory` could import `:safety`, is a frozen
 * topology change and therefore an ACR, not a rung decision. ADR-040 records that judgement
 * and names the migration if the adapter ever becomes the more expensive of the two options.
 *
 * ## Contract
 *
 * Deterministic-inverse — `open(seal(x)) == x` — and `open` on anything this codec did not
 * produce throws. A codec MAY be a pass-through in tests; **no production binding may be**,
 * and `AtRestEncryptionBindingTest` (in `:testing`) enforces that mechanically rather than by
 * review.
 *
 * Implementations gate freshness themselves where it applies: sealing the same payload twice
 * must produce different bytes once the codec is a real cipher, because at-rest storage is
 * exactly where a reused nonce/still-ciphertext is most observable.
 */
interface MemoryPayloadCodec {
    /** Transforms a plaintext payload into the bytes that land on the medium. */
    fun seal(plaintext: ByteArray): ByteArray

    /** Recovers the plaintext payload. Throws when [sealed] is not something [seal] produced. */
    fun open(sealed: ByteArray): ByteArray
}

/**
 * Thrown when a stored payload cannot be recovered from disk: it was written before
 * encryption was enabled, it was truncated, it was modified, or the key changed.
 *
 * Like [MemorySnapshotFormatException] this is a FAIL-CLOSED signal, and deliberately not a
 * softer one. Every cause above has the same read-side consequence — the bytes on disk are
 * not the record the store believes it is holding — and a store that recovered by starting
 * empty would present a wiped history as a fresh install.
 *
 * The message names the store and the underlying failure's **class name only**. An exception
 * message is a place where ciphertext-adjacent data, or in the worst case plaintext, can leak
 * into a log (§22); the class name is enough to tell tamper from wrong-key from truncation in
 * a diagnostic, and carries nothing.
 */
class MemoryPayloadDecryptionException(store: MemoryStoreId, cause: Throwable? = null) :
    IllegalStateException(
        "stored payload for '${store.logicalName}' could not be recovered " +
            "(${cause?.let { it::class.simpleName } ?: "no cause reported"}) — the store refuses to start " +
            "rather than present unreadable data as an empty history. Erase the memory directory to " +
            "continue (ADR-040).",
        cause,
    )

/**
 * Makes everything the wrapped [MemoryStorage] writes unreadable at rest, and everything it
 * reads readable again (Sprint 24, ADR-040).
 *
 * ## The shape of the guarantee
 *
 * Decoration, not a new engine: the four durable stores ([DurableConversationMemoryStore] and
 * siblings) are unchanged and cannot tell the difference, because [MemoryStorage] is a
 * byte-oriented medium seam by construction. Sealing therefore applies to **every** payload
 * that reaches the medium — all four logical stores, and any future one — instead of to the
 * stores someone remembered to wrap. That is the same argument [ConsentGatedMemoryStorage]
 * makes for the persistence control, and the two compose for the same reason: a policy that
 * has to be applied by hand at each call site is a policy that will eventually be missed at
 * one.
 *
 * ## Why it wraps the medium and not the policy gate
 *
 * See `:app`'s wiring for the order; this class only assumes it sits closest to the medium.
 * The two decorators answer different questions — "may this be written at all" (policy) and
 * "what lands on disk" (medium) — so the medium's transform belongs underneath the policy,
 * and neither needs to know the other exists.
 *
 * ## Fail-closed on read
 *
 * A payload that will not [MemoryPayloadCodec.open] throws [MemoryPayloadDecryptionException].
 * It never falls back to interpreting the bytes as plaintext: a fallback like that would read
 * *through* tamper and wrong-key alike, turning this decorator from protection into a
 * suggestion. The cost is real and stated in ADR-040 — enabling encryption makes payloads
 * written before it undecodable, and the recovery is the deliberate erase path
 * (`AuroCopilotGraph.clearMemoryDirectory`, ADR-037 D10), not a silent migration.
 *
 * ## What is NOT transformed
 *
 * [delete] and [stores] pass through untouched. Deletion stays a delete — never a write —
 * for the reason [DurableConversationMemoryStore] documents at length (§20: erasure is never
 * gated), and nothing has to be decrypted to erase bytes.
 */
class EncryptingMemoryStorage(
    private val delegate: MemoryStorage,
    private val codec: MemoryPayloadCodec,
) : MemoryStorage {

    override fun read(store: MemoryStoreId): ByteArray? {
        val sealed = delegate.read(store) ?: return null
        return try {
            codec.open(sealed)
        } catch (t: Throwable) {
            // Re-thrown, never swallowed: the store's own fail-closed constructor turns this
            // into a refusal to start, which is the only outcome that keeps the payload
            // recoverable and the problem visible.
            throw MemoryPayloadDecryptionException(store, t)
        }
    }

    override fun write(store: MemoryStoreId, payload: ByteArray) {
        delegate.write(store, codec.seal(payload))
    }

    override fun delete(store: MemoryStoreId) {
        delegate.delete(store)
    }

    override fun stores(): Set<MemoryStoreId> = delegate.stores()
}
