package com.aurocopilot.domain

/**
 * Why this app was denied a capability — the closed denial taxonomy. IN-PROCESS and never on the
 * wire: it is named by `:domain`, `:tooling`, `:ui` and `:aaos-shell` (ADR-067), which is exactly
 * the "internal" the accepted decision meant (see the scope section below).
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
 * Because it never leaves the process, it carries no `schemaVersion` (ADR-015's scope: that is for
 * cross-boundary objects).
 *
 * ## What is deliberately NOT here yet
 *
 * The adapter-side reasons — the ones only `:vehicle-integration` can know, because they come from
 * the car API's own exceptions rather than from permission state — are **absent on purpose**, and
 * named so the gap is visible rather than discovered:
 *
 * - `PERMISSION_NOT_DECLARED` (the platform's `permission is null`): needs the manifest-declaration
 *   fact, which [PermissionState] does not carry — its `null` means "unknown", not "not declared".
 * - `CAPABILITY_ABSENT_ON_IMAGE` and `VALUE_OUT_OF_RANGE`: produced by classifying the car API's
 *   exception text at the `:vehicle-integration` boundary, where that text exists.
 *
 * Adding a member with no producer is the speculative-surface smell; they land with the boundary
 * classification pass that can actually produce them.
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
    // problem, never a runtime refusal (Phase 0.5 §4).
    ProtectionLevel.NORMAL -> null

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
