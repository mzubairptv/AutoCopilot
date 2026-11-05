# ADR-111 — On a head unit, a control the car connection cannot do is refused in plain words

> **Amended by ADR-131 (2026-11-03):** the other denial paths no longer keep the generic wording. A denied write
> with a known capability now says what was refused, on the AAOS and simulated graphs and on the confirmation
> re-drive. This record's read-only sentence is unchanged.

**Status:** accepted 2026-10-28 (Phase 1, step 1d).
**Kind:** ADR, a reply wording change inside `:agent` plus one composition-root flag in `:app`. No frozen
boundary moves. The policy decision is unchanged (still DENY / CAPABILITY_ERROR), and no tool or
catalog entry changes.

## Problem

On the head-unit build (`dataOrigin = OBD_ADAPTER`), the car link is an ELM327 that reads engine data
and can control nothing. "Set the temperature to 22" was correctly denied (CAPABILITY_ERROR, nothing
executed), but the driver heard "That isn't something I can do yet." That wording suggests the feature
is coming. It does not say why, and it does not say the car was left alone.

## Decision

- `TurnResponder` gains `readOnlyConnection: Boolean = false`. `AuroCopilotGraph` sets it exactly when
  `dataOrigin == OBD_ADAPTER`.
- `respondToCommand` gains an optional `capability`, which `CommandTurnProcessor` passes as the tool's
  capability for writes.
- A **Denied CAPABILITY_ERROR** on a read-only connection with a known capability is answered with:
  - EN: "This car connection can read the engine but can't control climate — nothing was changed."
  - Roman Urdu: "Ye car connection engine ki maloomat parh sakta hai, lekin AC aur temperature
    control nahi kar sakta — kuch nahi badla."
  - Urdu: "یہ کار کنکشن انجن کی معلومات پڑھ سکتا ہے، لیکن اے سی اور درجہ حرارت کنٹرول نہیں کر سکتا —
    کچھ نہیں بدلا۔"
- The controlled area comes from a closed map: `HVAC*` → climate, `AUDIO*` → audio, and anything else
  → "that setting".
- "Nothing was changed" is licensed by the result type. A Denied result never reached the executor's
  write path.
- Every other path keeps its wording: PERMISSION_ERROR, any denial on the AAOS or simulated graph,
  and the confirmation re-drive path (which passes no capability). DemoRunner's pinned
  "That isn't something I can do yet." checks are unchanged and green.

## Tests

- New: `HeadUnitClimateRefusalTest` (4).
  - On a connected OBD graph, "set the temperature to 22" in EN, Roman Urdu and Urdu gives: Denied /
    CAPABILITY_ERROR, the exact plain reply, and no command sent over the link during the turn.
  - On the platform graph, the read-only wording does not appear.
- `:agent:test` 276 and `:app:test` 268, all green. No pinned test changed.

## Evidence level

JVM, through the real composition root with the real `ObdLiveVehicleAdapter` over a fake ELM327 link.
Not device-verified: the CI head-unit job (`headunit-obd-android13-1024x600`) runs no typed-command
device test.
