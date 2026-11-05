package com.aurocopilot.domain

/**
 * Why this app was denied a capability — the closed denial taxonomy. IN-PROCESS and never on the
 * wire: it is named by `:domain`, `:tooling`, `:ui` and `:aaos-shell` (ADR-067) and `:agent`'s reply
 * wording (ADR-131), which is exactly the "internal" the accepted decision meant (see the scope
 * section below).
 *
 * ## Why this exists at all
 *
 * The frozen chain collapses every permission denial into one `ErrorType.PERMISSION_ERROR` with one
 * generic sentence, and that loses the single distinction a human debugging at 2 a.m. needs:
 *
 * | Situation | Who can fix it |
 * |---|---|
 * | the driver refused the runtime grant | the driver, in Settings |
 * | the build is not platform-signed / OEM-allowlisted for this capability | packaging — **nothing the driver can do** |
 * | the permission state could not be determined | nobody yet — the state is absent, not negative |
 *
 * The ported reference material (car-api-hello-world's two failure signatures, `permission is null`
 * vs `requires android.car.permission.X`) is the same lesson from the platform's own logs: these are
 * different bugs with different fixes, and a denial that cannot tell them apart is worthless.
 *
 * ## Scope: this is NOT a wire type, and it does NOT widen the contract
 *
 * The accepted decision on the parked taxonomy question (2026-09-29, §ACR-C in
 * `docs/adr/PORT_ACR_DRAFTS.md`; implemented by **ADR-066**) keeps this internal — and "internal"
 * means **process-local**, not module-local, which is why the members cross module seams inside
 * this process while never reaching a wire object: "never declared"
 * vs "declared-but-denied" is an **environment fact** — a property of the image, package
 * and OEM grants — which is exactly what the adapter layer exists to absorb. Spec §7's
 * `PolicyDecision.denyReason` stays its frozen four (`POLICY_ERROR | PERMISSION_ERROR |
 * CAPABILITY_ERROR | VALIDATION_ERROR`); every member here maps onto ONE of them through [errorType],
 * so the two vocabularies meet in exactly one place and the mapping gets a test per member. Promotion
 * of a member onto the wire stays cheap later — it would be a small additive ACR with evidence in
 * hand — while retracting a closed-enum member nothing consumes is the speculative-surface mistake
 * this repository has recorded twice (ADR-035 D7, ADR-042 D3).
 *
 *Because it never leaves the process, it carries no `schemaVersion` (ADR-015's scope: that is for
 * cross-boundary objects).
 *
 * ## Two families, one rule
 *
 * The members fall into two families with different `errorType` semantics, and the split is a
 * decision, not an accident:
 *
 * 1. **Permission-state reasons** (`PERMISSION_NOT_GRANTED`, `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`,
 *    `PERMISSION_STATE_UNKNOWN`) — produced by [classifyPermissionDenial] from the [PermissionState]
 *    answers. They all map onto `ErrorType.PERMISSION_ERROR`, because they are exactly what spec
 *    §7's wire reason collapses into that one value; the taxonomy is MORE granular than the wire
 *    here, never wider.
 * 2. **Adapter-side reasons** (`PERMISSION_NOT_DECLARED`, `CAPABILITY_ABSENT_ON_IMAGE`,
 *    `VALUE_OUT_OF_RANGE`, R4(b) of `FEATURE_PLAN_2026-10-14`, implemented per **ADR-066 D2**) —
 *    the ones only `:vehicle-integration` can know, produced by classifying the car API's own
 *    exception text at the boundary where that text exists, never by [classifyPermissionDenial] —
 *    with ONE exception (ADR-095): a NORMAL permission the install does not hold is provably
 *    undeclared, so the classifier names PERMISSION_NOT_DECLARED for that tier.
 *    They name facts that are NOT permission states (an absent manifest declaration, an image
 *    that exposes no such property, an out-of-range read), so they map onto their honest wire
 *    counterpart (`CAPABILITY_ERROR` / `VALIDATION_ERROR`) instead of borrowing
 *    `PERMISSION_ERROR` — misclassifying an absent property as a permission denial would send
 *    the driver to Settings for something no grant can fix.
 *
 * Adding a member without a named producer is the speculative-surface smell the repository has
 * recorded twice (ADR-035 D7, ADR-042 D3); every member above names the pass that produces it.
 *
 * ## Implementation notes (ADR-066 D2)
 * These three members are declared here so the mapping is exhaustive by construction.
 * They are produced at the `:vehicle-integration` boundary when classifying car API exceptions.
 * Each maps onto one of spec §7's four frozen `ErrorType` values, and each gets a test.
 * Adding a member without a producer is the speculative-surface smell — they land with the
 * boundary classification pass that can actually produce them.
 */
enum class DenyReason(
    /**
     * The frozen spec §7 deny reason this maps onto. Supplied by the member itself, so a new
     * addition cannot arrive without one — the mapping is exhaustive by construction rather than by
     * a `when` whose `else` branch quietly absorbs a member nobody classified.
     */
    val errorType: ErrorType,
) {
    /**
     * A `DANGEROUS` permission the app declares and the platform reports as **explicitly not
     * granted**. The driver can fix this — and only the driver can, which is what makes it worth
     * saying rather than collapsing into the same sentence as the two below.
     */
    PERMISSION_NOT_GRANTED(ErrorType.PERMISSION_ERROR),

    /**
     * A `SIGNATURE_PRIVILEGED` capability whose grant needs a platform-signed or OEM-allowlisted
     * install. A regular debug install lands here **by design** — this is packaging, not a defect,
     * and no driver action changes it.
     */
    PERMISSION_REQUIRES_PRIVILEGED_INSTALL(ErrorType.PERMISSION_ERROR),

    /**
     * The permission state could not be determined (absent, or the platform answered "unknown").
     *
     * This member is the load-bearing one for a fail-closed core: **absence is not a denial anyone
     * can act on**, and it is emphatically not a grant. It exists so that "we don't know" has its own
     * name instead of being reported as either of the two above.
     */
    PERMISSION_STATE_UNKNOWN(ErrorType.PERMISSION_ERROR),

    /**
     * The platform reports `permission is null` — the capability's permission is not
     * even DECLARED in the manifest for this install, so there is no runtime grant to
     * refuse. This is different from `PERMISSION_NOT_GRANTED` (a declared permission the
     * driver revoked) and it is the ADAPTER's environment fact, not a [PermissionState]
     * answer — [PermissionState] carries no manifest-declaration fact. It still maps onto
     * `PERMISSION_ERROR` because spec §7 collapses this state into that wire reason.
     * Producer: the boundary classification pass in `:vehicle-integration` (no JVM producer).
     */
    PERMISSION_NOT_DECLARED(ErrorType.PERMISSION_ERROR),

    /**
     * The capability is absent from the image entirely — the vehicle does not expose
     * this property or capability. This is a platform-level absence, not a denial the
     * driver can act on, and it is a CAPABILITY fact, not a permission state — so it
     * maps onto `CAPABILITY_ERROR`, never `PERMISSION_ERROR`. Producer: classifying the
     * car API's exception text at the `:vehicle-integration` boundary.
     */
    CAPABILITY_ABSENT_ON_IMAGE(ErrorType.CAPABILITY_ERROR),

    /**
     * The value read from the vehicle is outside the expected valid range — a stale or
     * corrupted sensor read the fail-closed core must refuse rather than display. This
     * is a VALIDATION fact, so it maps onto `VALIDATION_ERROR`. Producer: classifying
     * the car API's exception text at the `:vehicle-integration` boundary.
     */
    VALUE_OUT_OF_RANGE(ErrorType.VALIDATION_ERROR),
}

/**
 * The classified reason this app cannot be granted [capability], or `null` when it CAN be — the
 * fail-closed grantability rule of spec §4 with its information preserved.
 *
 * This agrees with [computeGrantability] **across the whole product of protection levels and
 * `true`/`false`/`null` permission states**: `null` here is exactly the `true` there. The two are
 * deliberately left as two `when`s cross-checked by a matrix test rather than by one delegating to
 * the other — a differential check fails on a wrong edit in EITHER, whereas delegation would only
 * propagate it — and the agreement is asserted rather than commented because two functions that
 * answer one question are free to drift the moment someone edits one of them.
 *
 * Exhaustive over [ProtectionLevel] with no `else`, so a new protection level is a compile error here
 * rather than a silently unclassified denial.
 */
fun classifyPermissionDenial(
    capability: VehicleCapability,
    permissionState: PermissionState,
): DenyReason? = when (capability.protectionLevel) {
    // Granted at install if declared: a failure at this level is a declaration or packaging
    // problem, never a runtime refusal (Phase 0.5 §4). ADR-095: before, NORMAL was never denied, so
    // an undeclared permission read as allowed. An install-time permission is held iff it is
    // declared, so "not held" IS "not declared" — the one adapter-side fact this classifier can
    // know (ADR-066 D2 amended narrowly by ADR-095). PERMISSION_NOT_GRANTED would tell the driver to
    // grant it in Settings, which is impossible for a NORMAL permission.
    ProtectionLevel.NORMAL -> when (permissionState.granted(capability.id)) {
        true -> null
        false -> DenyReason.PERMISSION_NOT_DECLARED
        null -> DenyReason.PERMISSION_STATE_UNKNOWN
    }

    ProtectionLevel.DANGEROUS -> when (permissionState.granted(capability.id)) {
        true -> null
        false -> DenyReason.PERMISSION_NOT_GRANTED
        null -> DenyReason.PERMISSION_STATE_UNKNOWN
    }

    ProtectionLevel.SIGNATURE_PRIVILEGED ->
        when (permissionState.systemSignedOrOemAllowlisted(capability.id)) {
            true -> null
            false -> DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL
            null -> DenyReason.PERMISSION_STATE_UNKNOWN
        }
}
