# ADR-132 — ACR-G1 accepted: the privileged permission answer comes from the platform

**Date:** 2026-11-04
**Status:** ACCEPTED by the owner ("ACR-G1 IS APPROVED"). Implemented. Gates: `./gradlew test --rerun-tasks` 2392/0, 3 opt-in skips; demo 16/16; `lintDebug` 0 errors; APKs assemble (2026-11-05). JVM and test doubles only: no device run; **no write has reached a real CarService**. Proposal: [ACR-G1](ACR-G1-privileged-grant-derivation-PROPOSED.md).
**Amends:** ADR-052 D4, ADR-066 F3, ADR-067's note on `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`, ADR-095 D3.
**Does not amend:** spec §4, the frozen catalog, any wire type, any module edge.
**Accepted alongside:** [ADR-133](ADR-133-a-write-must-be-shown-to-have-applied.md), as ACR-G1 recommended.

## The ACR (freeze §15)

- **Change.** `PlatformShellPermissionState.systemSignedOrOemAllowlisted` answers `holdsFor(capabilityId)` instead
  of `null`. `AuroCopilotGraph` refuses `GrantAllPermissions` on a PLATFORM graph.
- **Reason.** Every climate capability discovery listed on a PLATFORM build was denied at policy on any install,
  even one the image had granted, so the real write path could not be tested.
- **Problem with the recorded reasoning.** ADR-066 F3 said allowlisting "is a provisioning fact a runtime query
  cannot answer". True of HOW a permission was granted. Policy asks WHETHER this install may use the capability,
  and `checkPermission` answers that from the platform's own record.
- **Impact.**
  - Stock install: still refused. CarService hides the property, so policy denies at its capability step.
  - A capability listed but not held: `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` instead of
    `PERMISSION_STATE_UNKNOWN`.
  - Provisioned image: policy allows the write. It reaches `setProperty` only if the image exposes the catalog's
    area (ADR-131 D4).
  - SIMULATED, OBD and mock rungs: unchanged.
  - Audio: unchanged. No binding exists.
- **Migration.** One expression, one test pin, one graph guard. Tests declaring a PLATFORM graph name a permission
  state (`platformWiringPermissions`). Rolling back is restoring the `null`.
- **Risk.** It makes a real vehicle write reachable on a provisioned image, which is why ADR-133 lands with it.
- **Validation.** See below. The JVM gates have run; the privileged-image steps have not.

## What this does not do

It requests nothing, grants nothing and changes no permission. A stock install still does not hold the permission.
CarService remains the enforcement point on every call. Nothing inspects signatures or allowlists.

## Validation owed

- **JVM:** `CarPermissionManifestTest` (all three answers, the classifier, the dev-image allowlist),
  `VehicleOriginGuardTest`.
- **Stock image:** a climate command is refused and the adapter's write is never called.
- **Provisioned image** (`docs/PRIVILEGED_DEV_IMAGE.md`): `dumpsys` shows `granted=true`; once the area matches, a
  write reaches the VHAL and a separate `cmd car_service` read agrees with the reply.
- **Not validated by any of this:** a real vehicle.
