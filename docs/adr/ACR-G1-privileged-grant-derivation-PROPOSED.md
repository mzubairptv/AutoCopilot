# ACR-G1 — Derive the privileged permission grant from the platform

**Date:** 2026-11-03
**Status:** ACCEPTED by the owner on 2026-11-04 and implemented by
[ADR-132](ADR-132-acr-g1-privileged-grant-from-the-platform.md), with the verification fixes in
[ADR-133](ADR-133-a-write-must-be-shown-to-have-applied.md). This file is kept as the proposal as written. The
file name still says PROPOSED because renaming it takes a command.
**Would amend:** ADR-052 D4, ADR-066 F3, ADR-067's note on `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`,
ADR-095 D3.
**Does not amend:** spec §4 (the rule stays "true iff the build is OEM-allowlisted/system-signed; unknown →
false"), the frozen catalog, any wire type, any module edge.

## Why this needs a decision

ADR-052 D4 recorded SIGNATURE_PRIVILEGED as "not runtime-derivable", ADR-066 F3 called `null` "the fail-closed
answer, not a defect", and ADR-095 D3 kept it, naming a `checkPermission` derivation as "a candidate for a
separate decision". This is that decision. ADR-052 said its own change needed no ACR, because the class is
shell-internal. This one is written as an ACR anyway, because it reverses three recorded decisions and arms a
vehicle write path.

## Change

```kotlin
// aaos-shell/.../AuroCopilotActivity.kt, PlatformShellPermissionState
// today:
override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
// proposed:
override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = holdsFor(capabilityId)
```

| Answer | Meaning | Outcome |
|---|---|---|
| `true` | Android granted this install the capability's permission | Policy continues; CarService still enforces each call |
| `false` | Android did not grant it | DENY, `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` |
| `null` | The catalog binds no permission for this capability | DENY, `PERMISSION_STATE_UNKNOWN` |

Also in this change:

- `CarPermissionManifestTest`: replace the `assertNull` pin, and cover all three answers.
- KDoc on `PlatformShellPermissionState`, plus amendment notes in the four records above.
- `AuroCopilotGraph`: refuse `GrantAllPermissions` on a PLATFORM graph, so a real binding cannot assert grants
  it does not hold (the ADR-052 finding 3 defect). The shell already binds the right one; this makes that
  structural. Tests declaring PLATFORM then bind a named test permission state.

## Reason

Every climate capability that discovery lists on a PLATFORM build is denied at policy, on any install, even one
the image really did grant. So the real write path cannot be tested, and the `null` answer is also inaccurate on
such an image.

## Problem with the recorded reasoning

ADR-066 F3 says allowlisting "is a provisioning fact a runtime query cannot answer". That is true of HOW a
permission was granted, and the app cannot learn that. But policy asks WHETHER this install may use the
capability, and `checkPermission` answers exactly that from the platform's own record. Android grants a
`signature|privileged` permission only to a platform-signed or allowlisted install, so holding it already
implies what the port's name asks.

## Why this bypasses nothing

- It reads the OS's decision and cannot grant anything. It requests nothing and changes no permission.
- A stock install still does not hold the permission and is still refused.
- CarService remains the enforcement point on every call.
- It assumes nothing about signing or allowlisting. Those are exactly what it does not inspect.

## Impact

- **Stock install:** still refused. CarService leaves climate properties out of the list for a caller without
  the permission, so they are discovered as unsupported and policy denies at its capability step, before this
  code runs. The reply stays "This app can't control climate on this car, so nothing was changed."
- **A capability listed but not held:** the reason moves from `PERMISSION_STATE_UNKNOWN` to
  `PERMISSION_REQUIRES_PRIVILEGED_INSTALL`, and the reply from "I can't confirm…" to "This app isn't permitted…".
- **Provisioned image:** policy allows a climate write for the first time. It reaches
  `CarPropertyManager.setProperty` only if that image exposes the catalog's area (`0x0001`). Otherwise ADR-131
  refuses it as a missing capability, and the area must be measured (`docs/PRIVILEGED_DEV_IMAGE.md`, Step 3) and
  the catalog corrected. `ENGINE_RPM`, `ENGINE_OIL_LEVEL` and `HVAC_TEMPERATURE_CURRENT` become readable if the
  image exposes them.
- **SIMULATED, OBD and mock rungs:** no change. They bind other permission states.
- **Audio:** no change. No binding exists, so it stays `CAPABILITY_ERROR`.

## Migration

One expression, one test pin and the `GrantAllPermissions` guard. No stored data, wire shape or interface moves.
Tests that declare a PLATFORM graph with the default permission state must name one. Rolling back is restoring
the `null`.

## Risk: this is the reason not to accept it alone

Opening this path makes the verification gaps from the 2026-11-03 audit reachable on real software:

| Gap | What a driver would hear on a provisioned image |
|---|---|
| No pre-write baseline | Write lost at 22, target 24: "Done — the temperature is set to 22 °C — close to your requested 24" |
| `toleranceClassFor` ignores the catalog | Fan 3 reading 1: "Done — fan speed is set to 1 — close to your requested 3" |
| One immediate read, no settle window | A correct write reported as failed, or an old value accepted |
| `CLOSE_MATCH` says "Done" | Contradicts Phase 0.3 §15.5 |

**Recommendation: accept this together with those fixes, and do not enable it first.** Only an image that has
been deliberately provisioned is affected, so the exposure is small, but this project's central claim is that
"Done" means verified.

Also recorded: the policy engine has no driving-state input, despite the README's diagram. Text input is locked
while moving at the UI, and spoken writes confirm first. Whether a write should also be gated in policy is a
separate question this ACR does not answer.

## Alternatives rejected

| Alternative | Why not |
|---|---|
| Keep `null` | The path stays untestable, and the answer is wrong on a provisioned image |
| Inspect signatures or `FLAG_PRIVILEGED` | Reconstructs the platform's decision, and can disagree with it |
| Attempt the write and catch `SecurityException` | Uses a vehicle write as a permission probe |
| A build flag or property saying "privileged" | An assertion, not a fact: the ADR-052 finding 3 defect again |
| `GrantAllPermissions` on a dev build | Same defect, and it blurs PLATFORM with SIMULATED |

## Validation

- **JVM:** `true` / `false` / `null` map to ALLOW-path / `PERMISSION_REQUIRES_PRIVILEGED_INSTALL` /
  `PERMISSION_STATE_UNKNOWN`, with `DenyReasonTest` unchanged.
- **Stock image:** a climate command is refused and the adapter is never called.
- **Provisioned image** (`docs/PRIVILEGED_DEV_IMAGE.md`): `dumpsys` shows `granted=true`; once the area matches,
  the write reaches the VHAL; an independent `cmd car_service` read agrees with the reply.
- **Not validated by any of this:** a real vehicle. Reference-VHAL results say nothing about an actuator.

## Decision requested

Accept, accept with the verification fixes (recommended), or reject.
