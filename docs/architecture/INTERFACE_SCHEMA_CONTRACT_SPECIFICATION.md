# INTERFACE, SCHEMA & CONTRACT SPECIFICATION
## Post-Freeze Contract Pinning for Phase 1 Implementation

**Status:** System design only. No Kotlin, no application code. Pseudocode/IDL shapes only.

**Why this document exists:** Phase 0.2 (§"Next Design Phase") and Phase 0.3 (§62) both named this
document — "Interface, Schema & Contract Specification" — as a hard prerequisite before Phase 1
implementation begins, and Phase 0.3 §7 explicitly left Intent's field names "conceptual at this
stage." The pipeline moved on to 0.4 (RAG/Memory), 0.5 (Safety), 0.6 (Eval), 0.7 (Audit), 0.8
(Freeze) without that document ever being produced as its own artifact. This fills that gap. It
also satisfies the content obligation of three deliverables the Freeze document (§16) already
requires (`TOOL_PROTOCOL.md`, `CAPABILITY_MODEL.md`, `CONTEXT_MODEL.md`) by consolidating their
concrete shapes here rather than splitting them into separate files.

**Authority rule:** This document does not redesign anything. Every type below is a direct,
literal pinning of a shape that Phase 0 / 0.2 / 0.3 / 0.5 already described conceptually. Where a
source doc left a field name unstated, that choice is marked `NEW — NAMED HERE`. Where a source
doc gave a worked example (e.g. Phase 0.3 §7's JSON sketch), that example is treated as
load-bearing and reproduced with types, not reinvented. If anything here appears to conflict with
a frozen boundary in `PHASE_0.8_ARCHITECTURE_FREEZE.md`, that is a bug in this document, not a
silent architecture change — file it as an ACR per Phase 0.8 §15 rather than resolving it here.

---

## 0. Conventions

```text
T?              nullable T
List<T>         ordered collection
Map<K, V>       key/value collection
Flow<T>         async/reactive stream (matches Phase 0.2 Part 20's chosen event model)
UUID            RFC 4122 identifier, used for every *Id field
Instant         UTC timestamp, millisecond precision
enum X { ... }  closed set — receivers must reject unknown values, never silently coerce
```

Every wire-boundary object (anything crossing L3→L5, L5→L6, L6→L7, L7→L8) carries a
`schemaVersion: Int` field, starting at `1`. This is **NEW — NAMED HERE**: no prior phase
specified versioning, and without it a later field addition has no way to signal itself across a
module boundary that's supposed to stay decoupled (Part 27). Bump on any breaking field change;
additive optional fields do not require a bump.

All identifiers referenced below (`Intent`, `ToolCall`, `VehicleCommand`, etc.) are the exact
entities enumerated in Phase 0.2 Part 3 — no new domain entities are introduced here, only their
shapes.

---

## 1. Intent Schema

Pins Phase 0.3 §7's conceptual JSON sketch. Field names below are that sketch's field names,
typed; nothing renamed.

```text
Intent {
  schemaVersion       : Int
  intentId            : UUID
  turnId              : UUID                          // FK to ConversationTurn, Part 12
  userRequestId        : UUID                          // FK to UserRequest (Phase 0.2 Part 3)
  intent               : String                         // e.g. "SET_HVAC_TEMPERATURE" — matches a Tool's declared intent name, Part 4
  target               : String                         // capability-category hint, e.g. "HVAC" — used by Part 8's coarse sketch, not authoritative
  entities             : Map<String, EntityValue>       // raw slot extraction, pre-binding
  arguments            : Map<String, Value>              // slot values coerced toward the requested tool's schema — still untrusted
  contextRequirements  : List<String>                    // capability/context keys the SLM says it used — advisory, L6 does not trust this list for authorization
  requestedTool        : String?                         // null if no tool matched — see state REJECTED below
  confidence           : Float                           // [0.0, 1.0], model self-reported — advisory only, never a policy input (Phase 0.2 Part 9: model output is never trusted). ADR-129: L3 may read a CALIBRATED form of it, only to stop a call; L5 and L6 still never read it
  ambiguityState       : AmbiguityState
  responseMode         : ResponseMode
  rawUtterance         : String                          // for audit/debug (Phase 0.5 §23 security logging)
  language             : Language                        // Part 15's Language enum
  state                : IntentState
  timestamp            : Instant
}

enum AmbiguityState { UNRESOLVED, RESOLVED, NEEDS_CLARIFICATION }

enum ResponseMode { CONFIRM_RESULT, SILENT, ASK_CLARIFICATION }

enum IntentState {                                        // Phase 0.3 §7.2, pinned in order
  UNPARSED, PARSED, AMBIGUOUS, RESOLVED, VALID, INVALID, REJECTED
}

EntityValue = String | Number | Boolean                    // pre-coercion, whatever ASR/normalization produced
Value       = String | Number | Boolean | null              // post-coercion, ready for schema validation
```

**Boundary rule (restated from Part 9, not new):** an `Intent` in any state other than `VALID` may
not be handed to L5 Tool/Action. `REJECTED` and `INVALID` terminate the turn via the Response
Generator, never via a silent drop (Part 21's no-silent-failure invariant).

**IntentState transition graph (ADR-018 D6):** forward-only through the pinned order —
`UNPARSED → PARSED`, `PARSED → { AMBIGUOUS | RESOLVED | VALID | INVALID | REJECTED }`,
`AMBIGUOUS → RESOLVED`, `RESOLVED → { VALID | INVALID | REJECTED }`; `VALID`, `INVALID`, and
`REJECTED` are terminal. Any transition outside this graph is rejected, never coerced (§0
discipline applied to the lifecycle).

---

## 2. ToolCall Schema

The L5-owned, argument-bound invocation. Distinct from `Intent` per Phase 0.3 §7.1 — this is what
crosses into L6.

```text
ToolCall {
  schemaVersion   : Int
  toolCallId       : UUID
  intentId         : UUID                // FK — traceability back to the Intent that produced it
  toolName         : String               // must exist in the Tool Catalog, Part 4
  boundArguments   : Map<String, Value>    // fully schema-validated against the Tool's ToolSchema (Part 4) — this is what makes it a ToolCall and not just a restated Intent
  requiredCapability : String              // single capability id this call maps to, from Part 4's CapabilityRequirement
  safetyClassification : SafetyClassification  // copied from the Tool Catalog entry at call time, not re-derived later
  timestamp        : Instant
}
```

A `ToolCall` is only ever constructed after L5's schema validation succeeds (Part 8's failure
ownership: "schema validation | bad type | reject" happens *before* a `ToolCall` object exists —
there is no such thing as an invalid `ToolCall`, only a rejected `Intent`).

---

## 3. Tool / ToolSchema Definitions

Pins Phase 0.3 §8's structure and §8.1's catalog into exact per-tool records.

```text
Tool {
  schemaVersion       : Int
  name                 : String                    // e.g. "set_hvac_temperature"
  schema               : ToolSchema
  capability           : String                     // maps to one VehicleCapability.id (Part 5)
  safetyClassification : SafetyClassification
  execution            : ExecutionSemantics
  verification         : VerificationSemantics
}

ToolSchema {
  parameters : Map<String, ParameterSpec>
}

ParameterSpec {
  type      : "number" | "boolean" | "string" | "enum"
  required  : Boolean
  enumValues: List<String>?              // present only when type == "enum"
  min       : Number?                     // present only when type == "number"
  max       : Number?
}

enum ExecutionSemantics { SET_PROPERTY, GET_PROPERTY, EXECUTE_COMMAND }

VerificationSemantics {
  strategy   : "EVENT_DRIVEN" | "BOUNDED_POLLING" | "NONE"   // NONE only valid for GET_PROPERTY tools
  toleranceClass : "EXACT_MATCH" | "NUMERIC_TOLERANCE" | "ENUM_MATCH"   // Part 15.3's classes, pinned as an enum
}
```

### 3.1 MVP Tool Catalog — frozen instances (Phase 0.3 §8.1)

```text
get_vehicle_capabilities  { params: {}, capability: "*", safety: READ_ONLY, exec: GET_PROPERTY, verify: NONE }
get_vehicle_state         { params: {}, capability: "*", safety: READ_ONLY, exec: GET_PROPERTY, verify: NONE }
get_hvac_state             { params: {}, capability: "HVAC",  safety: READ_ONLY, exec: GET_PROPERTY, verify: NONE }
get_audio_state            { params: {}, capability: "AUDIO", safety: READ_ONLY, exec: GET_PROPERTY, verify: NONE }

set_hvac_temperature       { params: { temperature: number(required, min=16, max=30), zone: enum(VehicleZone, optional) },
                              capability: "HVAC_TEMPERATURE_CONTROL", safety: COMFORT,
                              exec: SET_PROPERTY, verify: { strategy: EVENT_DRIVEN, tolerance: NUMERIC_TOLERANCE } }

set_hvac_power              { params: { power: boolean(required), zone: enum(VehicleZone, optional) },
                              capability: "HVAC_POWER_CONTROL", safety: COMFORT,
                              exec: SET_PROPERTY, verify: { strategy: EVENT_DRIVEN, tolerance: EXACT_MATCH } }

set_fan_speed                { params: { speed: number(required, min=0, max=7), zone: enum(VehicleZone, optional) },
                              capability: "HVAC_FAN_CONTROL", safety: COMFORT,
                              exec: SET_PROPERTY, verify: { strategy: EVENT_DRIVEN, tolerance: EXACT_MATCH } }

set_audio_volume             { params: { level: number(required, min=0, max=100) },
                              capability: "AUDIO_VOLUME_CONTROL", safety: INFOTAINMENT,
                              exec: SET_PROPERTY, verify: { strategy: BOUNDED_POLLING, tolerance: EXACT_MATCH } }

query_vehicle_analytics     { params: { kind: enum(required, closed set of 12 analytics kinds
                                              — VEHICLE_STATUS | CURRENT_SPEED | CURRENT_RPM |
                                              LAST_TRIP | AVERAGE_SPEED | EFFICIENCY | DRIVING_SCORE |
                                              SCORE_EXPLANATION | TRIP_COMPARISON |
                                              DISTANCE_OVER_PERIOD | TREND | VEHICLE_HEALTH) },
                              capability: "*", safety: READ_ONLY,
                              exec: GET_PROPERTY, verify: { strategy: NONE, tolerance: EXACT_MATCH } }
```

`min`/`max` values shown for `temperature`/`fan speed`/`volume` are **NEW — NAMED HERE**, placeholder
bounds for schema validation to have *something* to check against pre-benchmark. They are not the
Phase 0.3 §15.3 physical tolerance values (those stay `OPEN — EXPERIMENT REQUIRED`, unchanged by
this document) — they are argument-range sanity bounds, a Part-8 concern, not a Part-15 concern.
Treat them as adjustable constants, not frozen physics.

`VehicleZone` is pinned as the closed set `{ DRIVER, FRONT_PASSENGER, ALL }` (ADR-018 D1). Unknown
zone values are rejected at parse time, never coerced (§0). Extending the set (e.g. rear rows) is a
spec revision requiring a new ACR, never a silent enum extension.

Catalog convention (ADR-018 D7): a tool whose `verify` strategy is `NONE` still carries a
`toleranceClass` (`EXACT_MATCH`) so the pinned shape stays total; the field is semantically inert
when no verification runs.

No entry exists for lighting (`get_lighting_state`/`set_interior_light`) — per §8.1, that stays
outside the smallest MVP and must not be added to the live catalog without an explicit scope
decision. No entry exists, and none may ever be added, for steering/braking/accelerator/ADAS/airbag/
autonomous-driving/emergency-system/immobilizer control (§8.1 exclusion list, ADR-008).

**Post-freeze amendment (ACR-N1, accepted by the user 2026-10-14):** the catalog above grew from
its original eight entries to NINE with one additive READ-ONLY entry, `query_vehicle_analytics` —
one tool whose `kind` argument carries the twelve already-closed analytics query kinds, not twelve
new tools. The ADR-008 exclusion is untouched: every kind is a read-only roll-up over signals,
history, or derived stats; none sets, turns, unlocks, or clears anything, and the entry is legal
iff the kinds stay closed and read-only forever — a member that ever carries control semantics
needs its own ACR. The twelve wire ids are test-pinned equal to `AnalyticsQueryKind` (whose
`when(kind)` narration is exhaustive), so a member added on one side only fails the gate. The decode
grammar's `requestedTool` enum widened with the id (`GRAMMAR_ITERATION` 2 → 3; mechanism per
ADR-033, refusal still expressible through the untouched null branch).

---

## 4. Capability & Property Model

Pins Phase 0 §6 / Phase 0.2 Part 5 exactly — no field renaming.

```text
VehicleCapability {
  schemaVersion       : Int
  id                   : String            // e.g. "hvac.temperature" — internal domain id, independent of AAOS/vendor ids (Part 6)
  category              : String            // "HVAC" | "AUDIO" | "LIGHTING" | ...
  readable              : Boolean
  writable              : Boolean
  supported             : Boolean           // exists on this vehicle
  protectionLevel       : ProtectionLevel
  safetyLevel           : String            // "NON_CRITICAL" | "SAFETY_RESTRICTED" — mirrors SafetyClassification at the capability level
  grantableToThisApp    : Boolean           // computed at runtime, fail-closed on unknown (Phase 0.5 §4)
  dataType              : "float" | "int" | "boolean" | "enum"
  unit                  : String?
  source                : "system" | "vendor"
}

enum ProtectionLevel { NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED }
```

`grantableToThisApp` computation contract (Part 5, restated as a pure function signature so an
implementer knows exactly what to build):

```text
computeGrantability(capability: VehicleCapability, runtimePermissionState: PermissionState) : Boolean

Rule (fail-closed, Phase 0.5 §4):
  NORMAL              → true iff runtimePermissionState.granted(capability.id) == true; unknown → false
                        (amended 2026-10-22 by an ACR the user accepted, recorded in ADR-095: an
                        install-time permission is held iff the manifest declares it — "always true"
                        reported two never-declared permissions as grantable)
  DANGEROUS           → true iff runtimePermissionState.granted(capability.id) == true; unknown → false
  SIGNATURE_PRIVILEGED → true iff build is OEM-allowlisted/system-signed for capability.id; unknown → false
```

---

## 5. Vehicle State Model

Pins Phase 0.2 Part 19 exactly.

```text
VehicleState {                              // per-property record
  schemaVersion : Int
  propertyId     : String
  desired        : Value?
  current        : Value
  reported       : Value?
  verified       : Value?
  consistent     : Boolean
  freshness      : Instant
  status         : "FRESH" | "STALE" | "UNKNOWN"
}

VehicleStateSnapshot = Map<String, VehicleState>   // keyed by propertyId — return type of VehicleAdapter.getVehicleState()
```

---

## 6. VehicleCommand / VehicleCommandResult / VehicleEvent / VehicleError

Pins Phase 0.5 §5 (`VehicleCommand`) and Phase 0.2 Part 3/21 (result/event/error).

```text
VehicleCommand {
  schemaVersion       : Int
  commandId            : UUID
  correlationId         : UUID              // links to VehicleEvent confirmations, Part 4/20
  capability            : String             // VehicleCapability.id
  action                : "GET" | "SET" | "EXECUTE"
  arguments             : Map<String, Value>
  safetyClassification  : SafetyClassification
  authorizationRef       : UUID              // FK to the PolicyDecision that allowed this — no ref, no execution (Phase 0.5 §5)
  timestamp             : Instant
  timeout                : Int               // milliseconds
}

VehicleCommandResult {
  schemaVersion : Int
  commandId      : UUID
  correlationId   : UUID
  outcome         : "REPORTED_SUCCESS" | "REPORTED_FAILURE" | "TIMEOUT"
  reportedValue   : Value?
  errorRef        : UUID?                    // FK to VehicleError, present iff outcome != REPORTED_SUCCESS
  timestamp       : Instant
}

VehicleEvent {
  schemaVersion : Int
  eventId        : UUID
  propertyId      : String
  value           : Value
  correlationId   : UUID?                    // present when the event is a verification signal for a known command; absent for unsolicited events
  timestamp       : Instant
}

VehicleError {
  schemaVersion : Int
  errorId        : UUID
  type            : ErrorType                 // Part 21's 11 canonical types, pinned below
  internalDetail  : String                    // logged only, never shown to user (Part 21 propagation rule)
  userTemplateKey : String                    // key into the localized template table, not the message itself
  correlationId   : UUID?
  layer           : String                    // "L5" | "L6" | "L7" | "L8" | "L9" | "L2" | "L3" | "L4" — where it was caught
  timestamp       : Instant
}

enum ErrorType {
  AI_ERROR, ASR_ERROR, TTS_ERROR, RAG_ERROR, VALIDATION_ERROR,
  POLICY_ERROR, PERMISSION_ERROR, CAPABILITY_ERROR, VEHICLE_ERROR,
  TIMEOUT, STATE_VERIFICATION_ERROR
}
```

---

## 7. PolicyDecision Schema

Pins Phase 0.2 Part 4/6 (L6 output) and Phase 0.5 §5–7 (authorization, confirmation).

```text
PolicyDecision {
  schemaVersion       : Int
  decisionId           : UUID
  toolCallId            : UUID
  outcome               : "ALLOW" | "DENY" | "NEEDS_CONFIRMATION"
  denyReason            : ErrorType?          // present iff outcome == DENY — one of POLICY_ERROR | PERMISSION_ERROR | CAPABILITY_ERROR | VALIDATION_ERROR
  confirmationCorrelationId : UUID?           // present iff outcome == NEEDS_CONFIRMATION — Phase 0.5 §7's binding token; a later unrelated request must never reuse this id
  authorizationRef       : UUID?              // present iff outcome == ALLOW — becomes VehicleCommand.authorizationRef
  timestamp              : Instant
}
```

Confirmation-classification table (Phase 0.5 §6, pinned as the enum L6 switches on):

```text
enum SafetyClassification { READ_ONLY, COMFORT, INFOTAINMENT, CONVENIENCE, SAFETY_RESTRICTED, SAFETY_CRITICAL }

confirmationRequired(c: SafetyClassification) : Boolean
  READ_ONLY, COMFORT, INFOTAINMENT, CONVENIENCE → false (COMFORT/INFOTAINMENT/CONVENIENCE are user-configurable to true)
  SAFETY_RESTRICTED                              → true, always
  SAFETY_CRITICAL                                → not applicable — no Tool Catalog entry can carry this value (ADR-008); its presence anywhere at runtime is itself a defect
```

---

## 8. Verification Contract

Pins Phase 0.3 §15 exactly — states, strategies, and the partial-success rule.

```text
enum VerificationState { PENDING, OBSERVING, MATCHED, CLOSE_MATCH, TIMEOUT, MISMATCH, STALE, UNKNOWN }

VerificationRecord {
  schemaVersion : Int
  commandId      : UUID
  propertyId      : String
  strategy        : "EVENT_DRIVEN" | "BOUNDED_POLLING"
  state           : VerificationState
  targetValue     : Value
  observedValue   : Value?
  toleranceClass  : "EXACT_MATCH" | "NUMERIC_TOLERANCE" | "ENUM_MATCH"
  startedAt       : Instant
  resolvedAt      : Instant?
}

verify(target: Value, observed: Value, toleranceClass) : VerificationState
  EXACT_MATCH        → observed == target ? MATCHED : MISMATCH
  ENUM_MATCH          → observed == target ? MATCHED : MISMATCH
  NUMERIC_TOLERANCE   → abs(observed - target) <= property.tolerance ? MATCHED
                         : abs(observed - target) <= property.closeMatchBand ? CLOSE_MATCH   // NEW — NAMED HERE: a second, wider band so "24 vs requested 22" reports as CLOSE_MATCH, not a bare MISMATCH, matching §15.5's example tone
                         : MISMATCH
```

`property.tolerance` and `property.closeMatchBand` remain `OPEN — EXPERIMENT REQUIRED` per §15.3;
this function signature is frozen, the constants feeding it are not.

**No-success-claim rule (Phase 0.5 §4, amended by ADR-133):** the Response Generator may not emit
`ResponseMode: CONFIRM_RESULT`-style success language for any property whose `VerificationRecord`
is `PENDING`, `OBSERVING`, `CLOSE_MATCH`, `MISMATCH`, `TIMEOUT`, `STALE`, or `UNKNOWN`. Only
`MATCHED` licenses a success statement. `CLOSE_MATCH` stays a distinct state, so a reply can state
what the car reports against what was asked, as §15.5's worked example requires, but it is not a
success. (The earlier text let `CLOSE_MATCH` license a caveated claim, which produced "Done" for
§15.5's own example of what must not say "Done".)

**Applied-write rule (ADR-133):** a write is verified against a baseline read taken before it, by
bounded polling inside a per-property window (§15.1, §15.4), with the tolerance class coming from
the tool's catalog entry (§3.1). `MATCHED` means the value moved toward and reached the target, or
was already exactly the target and still reads exactly it, in which case the reply must say nothing changed. A value inside the
tolerance that came no closer proves nothing and resolves to `MISMATCH`. The window values remain
`OPEN — EXPERIMENT REQUIRED`. Polling is §15.1's fallback: §3.1 names `EVENT_DRIVEN` for three tools,
that path is not implemented, and `VerificationRecord.strategy` states the one that ran.

**Observation seam (ADR-018 D4):** an observation is attached to a `VerificationRecord` and the
record driven to a terminal state only through the dedicated guarded operation
(`withObservation`-style); resolving a record via bare structural copy is not sanctioned — it
bypasses the transition guard and can produce a terminal record with no observed value.

---

## 9. Context Schema

Pins Phase 0.2 Part 10–11 into the `ContextPack` handed to the SLM.

```text
ContextPack {
  schemaVersion       : Int
  turnId               : UUID
  coarseDomains         : List<String>          // output of the coarse intent sketch, Part 10
  conversationContext    : ConversationContext?
  vehicleContext          : VehicleContext?       // present only for domains the coarse sketch selected
  userContext             : UserContext?
  knowledgeContext         : KnowledgeContext?     // present only when the RAG router (Part 12) fires
  temporalContext           : TemporalContext?
  drivingContext             : DrivingContext?     // present only when safety-relevant, Part 11
  tokenBudget                : Int
  assembledAt                : Instant
  candidateTools             : List<String>?       // ADDITIVE (ADR-129): the tools retrieval offered this turn; an engine narrows its requestedTool grammar to them. null = no retrieval, full catalog. Never rendered into the prompt, never authority: L5 validates what comes back
}

ConversationContext { turns: List<ConversationTurnSummary>, sessionId: UUID }
VehicleContext      { properties: Map<String, VehicleState>, capabilities: List<VehicleCapability> }   // relevant-domain subset only, never the full registry
UserContext          { preferences: Map<String, PreferenceRecord> }
KnowledgeContext      { chunks: List<RetrievedChunk> }
TemporalContext        { timeOfDay: String, dayOfWeek: String }
DrivingContext          { speed: Value?, gear: Value?, uxMode: UxMode? }   // uxMode ADDITIVE (ADR-062, ACR accepted 2026-09-27): null = no restrictions source was consulted; UNKNOWN = source consulted, no answer — the RESTRICTIVE member (a consumer gating on it treats UNKNOWN like DRIVING, never collapses it to PARKED)

PreferenceRecord { key: String, value: Value, confidence: Float, source: "explicit" | "inferred" }
RetrievedChunk    { chunkId: UUID, text: String, sourceDocId: String, score: Float }
```

Every optional field above being `null` is a valid, expected state (Part 10's whole point is that
most turns populate only 1–2 of these) — a `ContextPack` with five nulls is not a partial failure.

---

## 10. Conversation Turn Contract

```text
ConversationTurn {
  schemaVersion : Int
  turnId         : UUID
  sessionId      : UUID
  userRequestId   : UUID
  intentId        : UUID?
  toolCallId      : UUID?
  aiResponseId    : UUID?
  detectedLanguage: Language?          // ADDITIVE (ADR-020 D1): register carried from the input channel (voice LangID); null = no voice metadata (text input) — never coerced to EN
  startedAt       : Instant
  completedAt     : Instant?
}

ConversationSession {
  schemaVersion : Int
  sessionId      : UUID
  startedAt      : Instant
  lastActivityAt  : Instant
  turnIds         : List<UUID>
}

ConversationTurnSummary { turnId: UUID, utteranceSummary: String, outcome: String, utteranceLanguage: Language? }   // the trimmed form that actually enters ContextPack.conversationContext; utteranceLanguage is ADDITIVE (ADR-020 D1) — register carried from the input channel so normalization/intent-language can default from it

GroupReadOutcome { capabilityId: String, observed: Value? }   // ADR-025 D5 (ACR accepted 2026-09-09): the PINNED L3 group read-out member. Carried as `groupRead: List<GroupReadOutcome>?` on the L3 turn outcome; null = the turn ran no group read. observed != null: the member was read through the executor's gated read branch (policy first; no write lifecycle). observed == null: the member was policy-denied or refused — carried honestly, NEVER a synthesized value (ADR-023 D1 posture). A group specifier that is unknown or resolves to zero members is denied fail-closed (CAPABILITY_ERROR) and surfaces as the unsupported reply family with groupRead = null — no member list is fabricated for a group that never resolved. This is an in-process L2→L3 turn-outcome channel, NOT a §15 wire boundary (no schemaVersion per ADR-015's scope); if it ever leaves the process it gains schemaVersion: Int at that point. Consumers outside :tooling receive THIS shape, never the :tooling-internal GroupReadResult/GroupEntry vocabulary — this supersedes that clause of ADR-023 D1. Member-level deny/refuse reasons (GroupEntry arms) stay :tooling-internal execution detail; adding them to this shape later is additive (no schemaVersion bump).
```

---

## 11. Voice Event Contract

Pins Phase 0.2 Part 3 "Voice domain" + Phase 0.3 §22 barge-in model.

```text
VoiceInput   { schemaVersion: Int, segmentId: UUID, audioRef: String, capturedAt: Instant }
Transcription { schemaVersion: Int, segmentId: UUID, text: String, confidence: Float?, language: Language,
                calibratedWriteGate: Float? }
                // ACR-S1 (accepted 2026-10-30, ADR-117): confidence null = the recognizer reported none
                // (never 1.0); calibratedWriteGate = the recognizer's MEASURED spoken-write gate for
                // this language, null = uncalibrated. Both null or in [0, 1]. Made at schemaVersion 1:
                // Transcription is an in-process L2→L3 value, never serialized; a per-type version is
                // the prerequisite before it is ever persisted (ADR-117).
SpeechOutput  { schemaVersion: Int, turnId: UUID, text: String, targetLanguage: Language }

enum Language { EN, UR_SCRIPT, ROMAN_UR, MIXED }

BargeInEvent {
  schemaVersion : Int
  turnId         : UUID
  type            : "USER_INTERRUPT" | "TTS_CANCELLED" | "TTS_RESUMED"
  timestamp       : Instant
}
```

---

## 12. Provider Contracts

Pins Phase 0.2 Part 24 (provider abstraction, ADR-006) into exact interface shapes.

```text
interface LocalModelProvider {
  generate(prompt: ContextPack) : Intent
  generateStructured(prompt: ContextPack, schema: ToolSchema) : Intent    // grammar/JSON-schema-constrained variant, Phase 0 §12 step 2
  streamGenerate(prompt: ContextPack) : Flow<PartialToken>
}

interface StreamingAsrProvider {
  startSession() : AsrSessionHandle
  pushAudio(handle: AsrSessionHandle, chunk: AudioChunk) : Unit
  transcriptions(handle: AsrSessionHandle) : Flow<Transcription>
  endSession(handle: AsrSessionHandle) : Unit
}

interface TtsProvider {
  synthesize(input: SpeechOutput) : Flow<AudioChunk>
  cancel(turnId: UUID) : Unit          // must resolve synchronously enough to satisfy the barge-in cancellation race, Phase 0.3 §22.1
}

interface EmbeddingProvider {
  embed(text: String) : List<Float>
}

interface VehicleAdapter {                              // pinned verbatim from Phase 0 §6, plus ADR-019 D1's additive member
  getCapabilities() : List<VehicleCapability>
  getProperty(id: String) : Value
  setProperty(id: String, value: Value) : VehicleCommandResult
  subscribeToProperty(id: String) : Flow<Value>
  subscriptionErrors : SharedFlow<VehicleError>        // ADR-019 D1: subscription-lifecycle and delivery errors ride a dedicated error stream; an error NEVER fabricates a Value (last-known-good retained)
  executeCommand(cmd: VehicleCommand) : VehicleCommandResult
  getVehicleState() : VehicleStateSnapshot             // ADR-019 D2: whole-snapshot fail-closed — any per-property read failure fails the entire call, never a partial snapshot
  drivingState() : UxMode                              // ADR-062 (ACR accepted 2026-09-27): additive driving-state read — CarUxRestrictionsManager-backed on the AAOS rung, never inferred from gear/speed; implementations that bind no source report UNKNOWN (fail-closed)
  drivingStateUpdates : StateFlow<UxMode>              // ADR-063 (ACR accepted 2026-09-27): additive transition stream with a DEFAULT body (constant UNKNOWN) so every pre-rung implementer compiles and stays fail-closed; AAOS reads-then-registers (each CarService re-ready re-does both), and listener/connection loss is UNKNOWN — never a frozen stale mode, never PARKED by absence
}

UxMode { DRIVING | PARKED | UNKNOWN }                    // ADR-062: closed set (spec §0 — an unrecognized value is REJECTED, never coerced); UNKNOWN = source absent/failed and is the RESTRICTIVE member — never collapsed to PARKED

interface AgentGraphPort {                               // Phase 0.8 §4–5's frozen LangGraph boundary
  route(pack: ContextPack) : RouteDecision
  runBoundedWorkflow(pack: ContextPack, route: RouteDecision) : WorkflowResult
}

RouteDecision  { target: "RAG" | "STATE" | "MEMORY" | "DIRECT", reason: String }
WorkflowResult { intent: Intent, trace: List<String> }    // trace is diagnostic only, never authorizing (§4: LangGraph does not own authorization)
```

`AgentGraphPort` is the only frozen contract in this section — its `LangGraphAgentGraphAdapter`
implementation is explicitly not frozen (Phase 0.8 §5) and may be swapped for an equivalent
executor without touching this interface.

---

## 13. State Machines

### 13.1 Command lifecycle (Phase 0.3 §14, as states; amended by ADR-018 D2/D3)

```text
CREATED → VALIDATED → POLICY_CHECKED → AUTHORIZED → EXECUTING → REPORTED → VERIFYING → VERIFIED
            ↘ DENIED (terminal)              ↘ EXECUTION_FAILED (terminal)
                                    VERIFYING ↘ EXECUTION_FAILED (terminal, failed
                                                   VerificationRecord attached)
```

Any transition not shown is illegal. A command may not move from `CREATED` directly to
`EXECUTING` under any circumstance — this is the structural form of Part 9's "no shortcut" rule.

`DENIED` is legal only from `VALIDATED`, `POLICY_CHECKED`, and `AUTHORIZED` (ADR-018 D2): a
fail-closed denial can originate at any pre-execution gate, but never from `CREATED` (expiry
denial of a still-`CREATED` command goes through the dedicated `denyForExpiry` operation, which
attaches the expiry reason, not a graph edge) and never post-execution — those are
`EXECUTION_FAILED`. A verification failure (`CLOSE_MATCH`, `MISMATCH`, `TIMEOUT`, `STALE`, or
`UNKNOWN`, ADR-133) escapes `VERIFYING` into `EXECUTION_FAILED` with the failed `VerificationRecord`
attached (ADR-018 D3); `VERIFIED` is the only success terminal, and the only transition after the
write that still needs a live deadline (ADR-133).

### 13.2 Confirmation correlation (Phase 0.5 §7)

```text
INTENT_A_PENDING_CONFIRMATION → USER_CONFIRMS(correlationId) → matches? → EXECUTE(A) : DISCARD
```

A confirmation whose `correlationId` doesn't match the currently pending one is discarded, not
applied to whatever request the id string happens to resemble.

### 13.3 Verification (Phase 0.3 §15.2, transitions pinned)

```text
PENDING → OBSERVING → { MATCHED | CLOSE_MATCH | MISMATCH | TIMEOUT }
PENDING → STALE       (if the underlying property goes stale before observation starts)
any      → UNKNOWN    (if the adapter cannot determine state at all)
```

### 13.4 Barge-in (Phase 0.3 §22)

```text
TTS_PLAYING → USER_SPEECH_DETECTED → TTS_CANCELLED → NEW_ASR_SESSION
```

---

## 14. Initial Evaluation Dataset Format

Pins Phase 0.3 §35 / §36 (dataset architecture) into a concrete record shape, so eval-dataset
construction (already flagged as non-blocking-but-urgent since Phase 0 §20) has a schema to
target immediately.

```text
EvalRecord {
  recordId         : UUID
  utterance         : String
  language           : Language
  expectedIntent      : String              // matches Tool Catalog "intent" naming, Part 4
  expectedTool         : String?
  expectedArguments     : Map<String, Value>?
  category               : "clean" | "code_switch" | "roman_urdu" | "ambiguous" | "unsupported_capability" | "multi_turn"
  notes                   : String?
  split                     : "train" | "dev" | "test"
}
```

Split/leakage rules already specified in Phase 0.3 §35.3/§36 govern how records are assigned;
this only pins the record's own shape.

---

## 15. New ADRs (numbering continues from Phase 0.2's eleven / Phase 0.7's fourteen)

- **ADR-015** — Every cross-boundary object carries `schemaVersion`, additive-only for non-breaking
  change, so `:domain`-consuming modules can detect a breaking shape change at parse time rather
  than failing silently deep in a pipeline.
- **ADR-016** — `Intent.arguments` and `ToolCall.boundArguments` use `Map<String, Value>` (a
  tagged-union value type) rather than per-tool generated classes at the wire boundary. Rationale:
  the Tool Catalog (Part 4) is already the single source of truth for each tool's shape via
  `ToolSchema`; generating a distinct typed class per tool would duplicate that source of truth in
  two places that could drift, and the whole point of L5's schema validation step is to be the
  place that shape-checks a generic map against the catalog — a strongly-typed argument class
  would make that validation step redundant with the compiler in a way that hides drift instead of
  catching it.
- **ADR-017** — `VerificationState` gets a `CLOSE_MATCH` distinct from `MISMATCH` (§8 above) so the
  Response Generator has a state that maps to Phase 0.3 §15.5's "on, but couldn't confirm the exact
  value" phrasing, rather than forcing that nuance to live only in prose logic downstream of a
  binary matched/mismatched signal. ADR-133 keeps the state and removes its license to claim success.
- **ADR-018** — Sprint 2 contract clarifications, introduced and accepted via ACR
  (`docs/adr/ADR-018-sprint-2-contract-clarifications.md`, not extracted from this document):
  `VehicleZone` pinned as the closed set `{ DRIVER, FRONT_PASSENGER, ALL }`; §13.1 `DENIED`
  attachment pinned to the three pre-execution gates; §13.1 gains a `VERIFYING → EXECUTION_FAILED`
  escape for verification failures; the `VerificationRecord` observation seam is a guarded
  operation, not bare structural copy; `:tooling` may hold a test-classpath-only edge to
  `:vehicle-integration`; the `IntentState` graph is forward-only through the pinned order;
  `verify: NONE` tools carry an inert `toleranceClass`.
- **ADR-019** — Sprint 3 surfaced gaps, introduced and accepted via ACR
  (`docs/adr/ADR-019-sprint-3-surfaced-gaps.md`): the `VehicleAdapter` port gains an additive
  `subscriptionErrors: SharedFlow<VehicleError>` member — subscription errors ride a dedicated
  stream and never fabricate a `Value` (last-known-good retained); `getVehicleState()` is pinned
  whole-snapshot fail-closed (any per-property read failure fails the entire call, never a partial
  snapshot); test-classpath-only edges between `:tooling` and `:vehicle-integration` are legal in
  both directions (production arrows unchanged).
- **ADR-020** — Sprint 6 voice-loop clarifications, introduced and accepted via ACR
  (`docs/adr/ADR-020-sprint-6-voice-loop-clarifications.md`): the L3 turn API is Sprint 6's
  L2→L3 boundary and gains an additive optional language channel (`startTurn(…, language)`,
  `ConversationTurn.detectedLanguage`, `ConversationTurnSummary.utteranceLanguage` — null never
  coerced to EN); Sprint 6's reply leg is a deterministic register-adaptive L3 responder
  (Option A) that verbalizes only verified-safe outcomes and never command success without
  verification; spec §11 voice shapes are realized in `:voice` (not `:domain`) until a second
  consumer exists.
- **ADR-025 D5** — Group-label reads bind at the L3 seam: Sprint 12's composed rung required
  `CommandTurnProcessor`'s read branch to consume the Sprint 11 `GroupReadExecutor`, crossing
  the clause of ADR-023 D1 that pinned the group-read vocabulary internal to `:tooling`.
  Introduced and accepted via ACR (ADR-025 D5, human decision recorded 2026-09-09, "accept the
  crossing as scoped"): the L3 turn outcome carries the pinned read-out shape
  `GroupReadOutcome { capabilityId: String, observed: Value? }` (§10 above) with fail-closed
  semantics — a denied/refused member reports `observed = null` (never synthesized); an unknown
  or zero-member group denies into the unsupported reply family with no member list. The
  `:tooling` `GroupReadResult`/`GroupEntry` vocabulary stays internal to `:tooling`; consumers
  outside `:tooling` receive only the §10 shape. `:domain` gains no type and no wire boundary
  changes — the channel is the in-process L2→L3 turn outcome (ADR-020 §11 posture: pinned here,
  realized outside `:domain`); it gains `schemaVersion` only if it ever leaves the process
  (ADR-015).

---

## 16. What Remains Open (unchanged by this document)

```text
OPEN — REQUIRES BENCHMARK / EXPERIMENT
  property.tolerance / property.closeMatchBand numeric values      (§8, Phase 0.3 §15.3)
  verification settle timeouts per property class                  (Phase 0.3 §15.4)
  coarse-intent-sketch accuracy: rule-based vs. tiny classifier     (Phase 0.2 Part 10)
  SLM framework choice among llama.cpp/LiteRT-LM/others             (Phase 0 §9)

OEM DEPENDENT
  vendor property mapping table (source: vendor capabilities)       (Part 6)
  OEMVehicleAdapter internals                                       (Part 5, 8, 23)
```

Nothing in this document resolves these; it only gives them a typed home to land in once measured.

---

## 17. Status

```text
INTERFACE/SCHEMA LAYER: PINNED
```

Phase 1 (`IMPLEMENTATION_ROADMAP.md`, Sprint 1 — pure domain models, `VehicleAdapter` interface,
`MockVehicleAdapter`, capability registry, `VehicleState`, `VehicleCommand`, `VehicleError`,
verification engine, policy engine) may now proceed against the shapes in §1–§8 without inventing
field names mid-sprint. Sprints touching L3/L4 (agent, RAG, memory) should treat §9–§12 as their
contract. Nothing here authorizes skipping the roadmap's own sequencing (`IMPLEMENTATION_ROADMAP.md`
§18: do not implement UI/SLM/RAG/voice/AAOS/LangGraph/memory in parallel too early).
