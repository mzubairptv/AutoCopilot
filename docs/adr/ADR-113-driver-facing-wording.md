# ADR-113 — Driver-facing wording: capabilities named, units stated, on/off in words (U1)

> **Amended by ADR-133 (2026-11-04):** the close-match caveat ("close to your requested …") is gone. A close match now
> states what the car reads against what was asked, with no "Done". The rest of this wording stands.

**Status:** accepted 2026-10-28 (Phase 1, step 3; review-pack UX finding U1).
**Kind:** ADR, a wording change in `:agent`, `:ui` and `:aaos-shell` resources. No frozen boundary
moves:
- success wording is still produced only from a licensing verification record;
- CLOSE_MATCH is still a caveat;
- no wire type changes, apart from two additive, defaulted fields on the `:ui` presentation type
  `UiCommandOutcome`.

## Problem

Replies and the badge were built from capability ids and `Value.toString()`:
- "Done — hvac power control set to true"
- "Currently — hvac temperature control 22.0, hvac fan control 0.0"
- the badge "VERIFIED — target 22.0 · observed 22.0"
- a failed badge "MISMATCH/FAILED — MISMATCH", whose raw enum name also appeared in the Urdu chrome.

The CLOSE_MATCH caveat was English ("— close to your requested 24.0") in all three registers.

## Decisions

- **D1 — One closed wording table, `CapabilityWording` (`:agent/respond`).** It holds names in EN /
  Roman Urdu / Urdu, a unit per capability, on/off words, and whole numbers without ".0".
  - Examples: "the temperature" / "temperature" / "درجہ حرارت" (°C); "climate" / "AC" / "اے سی";
    "fan speed" / "fan speed" / "پنکھے کی رفتار"; "volume" / "volume" / "آواز".
  - A capability outside the table is "ye setting" / "یہ سیٹنگ" in the Urdu registers, never its id.
    In English it keeps the id in words, the historical form.
  - A capability's own unit (`VehicleCapability.unit`) wins over the table. This keeps ADR-109's
    promise: FUEL_LEVEL is read as "32000 mL" on AAOS and "45.5 %" over OBD.
- **D2 — Verified replies** keep their register prefix, which the device tests wait on:
  - "Done — climate is on" / "Ho gaya — AC on hai" / "ہو گیا — اے سی آن ہے"
  - "Done — the temperature is set to 22 °C" / "… temperature 22 °C par set hai" /
    "… درجہ حرارت 22 °C پر ہے"
  - The CLOSE_MATCH caveat is in the register.
- **D3 — Read-outs** use the same names and units: "Currently — the temperature 22 °C, climate off, …".
- **D4 — Badge.**
  - MATCHED reads "Confirmed by the car: 22 °C" / "گاڑی نے تصدیق کی: 22 °C". It shows one value,
    because MATCHED means the car reported exactly what was asked.
  - On/off capabilities use their own resources ("Confirmed by the car: on" / "…: آن"), so there is
    no true/false in any chrome.
  - CLOSE_MATCH keeps both values and the caveat: "Close, not exact — the car reports 21.5 °C, you
    asked for 22 °C".
  - Each non-licensing state has its own resource instead of the raw enum name: MISMATCH "The car
    reports a different value", TIMEOUT "The car did not confirm in time", STALE "The car's reading is
    out of date", and the rest "Not confirmed by the car".
  - `shell_verify_matched_observed` is retired.

## Pinned tests changed, and why

| Test | Was | Now |
|---|---|---|
| `TurnResponderTest` success | "Done — hvac temperature control set to 24.0" | "Done — the temperature is set to 24 °C" |
| `TurnResponderTest`, `TurnResponderCommandOutcomeTest` caveat | contains "close to your requested 24.0" | contains "close to your requested 24 °C" |
| `CommandTurnProcessorTest` (2) read-outs | contains "hvac temperature control" | contains "the temperature 22 °C" |
| `FullAgentTurnIntegrationTest` (2) | contains "22.0" | contains "22 °C" |
| `UiStateMapperTest` (2) | badge values "24.0" / "22.0" | "24" / "22"; the fixture's lower-case id is not in the table, so no unit is guessed |
| `VerificationBadgeLabelTest` MATCHED | `shell_verify_matched_observed` ("22.0", "22.0") | `shell_verify_matched` ("22 °C") — one value for an exact match |
| `VerificationBadgeLabelTest` failure | `shell_verify_failed` with arg "MISMATCH" ("named verbatim") | one resource per state — still distinct, still never folded together, never the raw id |
| `ConfirmationPressDeviceTest` (device) | waits on "VERIFIED —" | waits on "Confirmed by the car:" |

What did not change: the caveat rule (CLOSE_MATCH never resolves from the MATCHED resource, asserted
structurally), "distinct states resolve from distinct resources", and success only from a licensing
record.

## Tests added

- `CapabilityWordingTest` (3):
  - the sentences in all three registers;
  - across every register and write, no raw id, no true/false and no ".0";
  - the caveat stays in the register, and a source unit wins.
- `VerificationBadgeLabelTest`: "an on-off capability is confirmed in words, never true or false".

## Results

- JVM: `:tooling` 140, `:agent` 279, `:ui` 30, `:app` 276, `:aaos-shell` 152, 0 failures.
- `lintDebug` and `compileDebugAndroidTestKotlin` pass.

## Evidence level

JVM and resource-level. The Urdu text is not native-reviewed (the standing caveat of `values-ur`).
The rendered badge is not emulator-verified in this rung.

## Guardian audit (2026-10-28): CLEAR TO PROCEED. Corrections recorded

- **Shared failure resource.** PENDING, OBSERVING and UNKNOWN share `shell_verify_failed` ("Not
  confirmed by the car"), which claims nothing. Before, the raw state name told them apart. MISMATCH,
  TIMEOUT and STALE each have their own resource. The "each state its own resource" wording above
  holds only for those three.
- **Units.** Verified replies and the badge take units from the `CapabilityWording` table (°C for
  the VHAL HVAC set-point). Only read-outs take the capability's own unit (ADR-109). If a source ever
  reports a different unit for a written capability, `verifiedBody` must take `sourceUnit` too.
- **String keys.** `CONFIRMATION_PROMPTS` is keyed by tool-name strings, not `MvpToolCatalog`
  constants. A rename would drift silently; that is a candidate cleanup.
