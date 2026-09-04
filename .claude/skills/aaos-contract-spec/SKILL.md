---
name: aaos-contract-spec
description: Pinned wire-contract cheat sheet for the AAOS AI platform, from INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md. Use when creating or changing ANY cross-boundary type - Intent, ToolCall, Tool/ToolSchema, VehicleCapability, VehicleState, VehicleCommand/Result/Event/Error, PolicyDecision, VerificationRecord, Context, ConversationTurn, VoiceEvent, EvalRecord - or when writing test fixtures, naming fields, checking schemas, or implementing anything that crosses a module boundary. Triggers on schema, contract, field name, schemaVersion, VerificationState, verification, fixture, EvalRecord, or DTO/wire type - even when the user just says "add a field" or "make the fixture".
---

# AAOS Pinned Contract Cheat Sheet

The contract spec (`docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`) is PINNED
(§17). Field names and types in it are exact - implement them verbatim, never an approximation.
"Close enough and it would still work" is precisely the drift this document exists to prevent.

## The prime rule

Never invent a field name, method signature, or enum value the spec already pins. If you need a
shape the spec doesn't have, that's a spec gap: flag it, propose the addition, and only proceed
once resolved (updating the spec when asked is fine; silently inventing in code is not).

## Notation and conventions (spec §0)

```text
T?              nullable T
List<T>         ordered collection
Map<K, V>       key/value collection
Flow<T>         async/reactive stream (matches Phase 0.2 Part 20's chosen event model)
UUID            RFC 4122 identifier - used for EVERY *Id field, no String ids, no Long ids
Instant         UTC timestamp, millisecond precision - for EVERY timestamp field
enum X { ... }  a CLOSED set
```

**`enum X { ... }` being closed is a fail-closed requirement, not a typing detail:** receivers must
**reject** an unknown value, never silently coerce it to a default or an `OTHER` bucket. A parser
that maps an unrecognized `VerificationState` onto `UNKNOWN` "to be safe" is a violation — it
manufactures a state the sender never asserted. Reject and surface the parse failure instead.

## schemaVersion (ADR-015)

Every object crossing a wire boundary — L3→L5, L5→L6, L6→L7, L7→L8 — carries `schemaVersion: Int`,
starting at `1`. Bump it on any breaking field change; adding an optional field does not require a
bump. The point is that `:domain`-consuming modules can detect a breaking shape change at parse
time rather than failing silently deep in a pipeline.

## Arguments are generic maps (ADR-016)

`Intent.arguments` and `ToolCall.boundArguments` use `Map<String, Value>` (tagged-union value
type), NOT per-tool generated classes. The Tool Catalog (`ToolSchema`, spec §3) is the single
source of truth for each tool's shape; L5's schema-validation step is what shape-checks the
generic map against the catalog. Duplicating shapes as typed classes would let them drift.

## MVP Tool Catalog (spec §3.1 — eight frozen instances)

These are the tools that exist in the MVP. Implement these names and shapes; do not invent tool
names, and do not "round out" the catalog with something that seems obviously missing.

```text
get_vehicle_capabilities  params {}                                    cap "*"    READ_ONLY     GET_PROPERTY  verify NONE
get_vehicle_state         params {}                                    cap "*"    READ_ONLY     GET_PROPERTY  verify NONE
get_hvac_state            params {}                                    cap HVAC   READ_ONLY     GET_PROPERTY  verify NONE
get_audio_state           params {}                                    cap AUDIO  READ_ONLY     GET_PROPERTY  verify NONE

set_hvac_temperature      params { temperature: number(required, min=16, max=30),
                                   zone: enum(VehicleZone, optional) }
                          cap HVAC_TEMPERATURE_CONTROL   COMFORT       SET_PROPERTY
                          verify { EVENT_DRIVEN, NUMERIC_TOLERANCE }

set_hvac_power            params { power: boolean(required),
                                   zone: enum(VehicleZone, optional) }
                          cap HVAC_POWER_CONTROL         COMFORT       SET_PROPERTY
                          verify { EVENT_DRIVEN, EXACT_MATCH }

set_fan_speed             params { speed: number(required, min=0, max=7),
                                   zone: enum(VehicleZone, optional) }
                          cap HVAC_FAN_CONTROL           COMFORT       SET_PROPERTY
                          verify { EVENT_DRIVEN, EXACT_MATCH }

set_audio_volume          params { level: number(required, min=0, max=100) }
                          cap AUDIO_VOLUME_CONTROL       INFOTAINMENT  SET_PROPERTY
                          verify { BOUNDED_POLLING, EXACT_MATCH }
```

Three things about this table are easy to get wrong:

- **`min`/`max` are argument-range sanity bounds, not physics.** The spec marks them
  `NEW — NAMED HERE`: they are a Part-8 argument-validation concern, adjustable constants. They are
  **not** the Phase 0.3 §15.3 physical tolerances, which remain `OPEN — EXPERIMENT REQUIRED`. Don't
  conflate the two, and don't treat `16..30` as a frozen thermodynamic fact.
- **There is no lighting entry.** `get_lighting_state` / `set_interior_light` are deliberately
  outside the smallest MVP (§8.1). Adding one is a scope decision for a human, not a natural
  extension you make while implementing.
- **There is no safety-critical entry, and there never will be** — see ADR-008 below.

## Verification contract (spec §8, ADR-017)

```text
enum VerificationState { PENDING, OBSERVING, MATCHED, CLOSE_MATCH, TIMEOUT, MISMATCH, STALE, UNKNOWN }

VerificationRecord {
  schemaVersion  : Int
  commandId      : UUID
  propertyId     : String
  strategy       : "EVENT_DRIVEN" | "BOUNDED_POLLING"
  state          : VerificationState
  targetValue    : Value
  observedValue  : Value?
  toleranceClass : "EXACT_MATCH" | "NUMERIC_TOLERANCE" | "ENUM_MATCH"
  startedAt      : Instant
  resolvedAt     : Instant?
}

verify(target: Value, observed: Value, toleranceClass) : VerificationState
  EXACT_MATCH       -> observed == target ? MATCHED : MISMATCH
  ENUM_MATCH        -> observed == target ? MATCHED : MISMATCH
  NUMERIC_TOLERANCE -> abs(observed - target) <= property.tolerance       ? MATCHED
                       : abs(observed - target) <= property.closeMatchBand ? CLOSE_MATCH
                       : MISMATCH
```

**The signature is frozen; the constants feeding it are not.** `property.tolerance` and
`property.closeMatchBand` are `OPEN — EXPERIMENT REQUIRED` per Phase 0.3 §15.3. Read them from
configuration. Hardcoding a number here as though it were frozen is one of the easiest ways to
quietly break this contract — the value would look authoritative while being invented.

The success-wording rule, as the spec states it: no success language may be emitted for a property
whose `VerificationRecord.state` is `PENDING`, `OBSERVING`, `TIMEOUT`, `STALE`, or `UNKNOWN`. Put
positively — and this is the form to reason from — **only `MATCHED` and `CLOSE_MATCH` license a
success statement. Every other state, `MISMATCH` included, does not.**

`CLOSE_MATCH` exists as a distinct state so that "on, but couldn't confirm the exact value" (Phase
0.3 §15.5's worked example) has a typed home. It must be phrased as a caveat that surfaces the
discrepancy, never as plain success.

## State machines (spec §13)

**§13.1 Command lifecycle**

```text
CREATED → VALIDATED → POLICY_CHECKED → AUTHORIZED → EXECUTING → REPORTED → VERIFYING → VERIFIED
                    ↘ DENIED (terminal)              ↘ EXECUTION_FAILED (terminal)
```

Any transition not drawn above is illegal. In particular a command may not move from `CREATED`
directly to `EXECUTING` under any circumstance — that shortcut is the structural form of Part 9's
"no bypass" rule, and it is what a demo-driven implementation reaches for first.

**§13.3 Verification transitions**

```text
PENDING → OBSERVING → { MATCHED | CLOSE_MATCH | MISMATCH | TIMEOUT }
PENDING → STALE       (the underlying property went stale before observation started)
any     → UNKNOWN     (the adapter cannot determine state at all)
```

**§13.2 Confirmation correlation**

```text
INTENT_A_PENDING_CONFIRMATION → USER_CONFIRMS(correlationId) → matches? → EXECUTE(A) : DISCARD
```

A confirmation whose `correlationId` doesn't match the currently pending intent is **discarded** —
not applied to whatever is pending now. This is what stops "yes" from confirming the wrong action.

**§13.4 Barge-in**

```text
TTS_PLAYING → USER_SPEECH_DETECTED → TTS_CANCELLED → NEW_ASR_SESSION
```

## Spec section index

| Section | Contents |
|---|---|
| §0 | Notation & conventions; `schemaVersion`; closed enums |
| §1 | `Intent` schema |
| §2 | `ToolCall` schema |
| §3 | `Tool` / `ToolSchema` (Tool Catalog source of truth); **§3.1 = the 8 MVP tools** |
| §4 | Capability & Property model |
| §5 | Vehicle State model |
| §6 | `VehicleCommand` / `VehicleCommandResult` / `VehicleEvent` / `VehicleError` |
| §7 | `PolicyDecision` schema |
| §8 | Verification contract — states, `VerificationRecord`, `verify()`, tolerance classes |
| §9 | `Context` schema |
| §10 | Conversation Turn contract |
| §11 | Voice Event contract |
| §12 | Provider contracts (SLM/ASR/TTS) |
| §13 | State machines — §13.1 command lifecycle, §13.2 confirmation, §13.3 verification, §13.4 barge-in |
| §14 | `EvalRecord` dataset format |
| §15 | ADR-015 / 016 / 017 |
| §17 | The pinning statement itself |

## Test fixtures

Every fixture uses the exact `Intent`/`ToolCall`/`VehicleCommand`/`PolicyDecision`/
`VerificationRecord` shapes from this spec - never a hand-rolled simplified stand-in. The
`EvalRecord` (§14) shape applies to the Urdu/Roman-Urdu/code-switch eval dataset, which is a
separate track from deterministic correctness tests (train/dev/test split rules live in Phase 0.3
§35.3/§36, not a generic 80/20 split).

## Safety-critical exclusion (ADR-008)

No tool catalog entry may ever exist for steering, braking, accelerator, ADAS, airbags,
autonomous driving, emergency systems, or immobilizer. Treat a proposed entry in any of these
categories as an automatic blocker, not a judgment call.

Before writing code against any of these shapes, read the actual spec section - this cheat sheet
is the map, the spec is the contract.
