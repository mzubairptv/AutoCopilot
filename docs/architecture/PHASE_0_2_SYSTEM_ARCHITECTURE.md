# Phase 0.2 — System Architecture & Domain Modeling
## Generic, AI-First, Fully Local Android Automotive Platform

**Status:** System design only. No application code, no Kotlin classes, no Android project. This document extends Phase 0 (feasibility) into a precise, implementation-ready architecture.

**How this document uses Phase 0:** Every grounded fact from `AAOS_AI_PLATFORM_FEASIBILITY_REPORT.md` (protection levels, `CarService`/VHAL chokepoints, adapter progression, VIA path, licensing constraints) is treated as load-bearing here, not re-derived. Where Phase 0 already settled something, it is marked **DECIDED** and referenced, not re-argued. Where Phase 0 flagged uncertainty, it is carried forward as **OPEN**.

---

## PART 1 — Canonical System Architecture

The proposed 11-layer chain from the brief is directionally right but conflates two different kinds of "context" and hides where safety enforcement actually lives relative to tool execution. The revised architecture keeps the same spine but makes two structural changes: (1) **Context Layer** is split conceptually into context *sources* (Part 11) that feed a single *Context Assembly* stage inside the Agent Layer, rather than being a standalone layer everything routes through; (2) **Policy & Safety** is pulled so it sits *between* Tool/Action and Vehicle Domain on the write path, but is also consulted earlier (read-time) by Capability Resolution — it is a cross-cutting concern with one canonical enforcement point, not a single pass-through layer.

```
┌────────────────────────────────────────────────────────────────┐
│ L1  Presentation Layer                                          │
├────────────────────────────────────────────────────────────────┤
│ L2  Interaction Layer            (voice I/O, turn-taking)       │
├────────────────────────────────────────────────────────────────┤
│ L3  Agent / Conversation Layer   (SLM, planner, tool selection) │
├────────────────────────────────────────────────────────────────┤
│ L4  Knowledge & Memory Layer     (RAG, preferences, sessions)   │
├────────────────────────────────────────────────────────────────┤
│ L5  Tool / Action Layer          (typed ToolCall → Intent)      │
├────────────────────────────────────────────────────────────────┤
│ L6  Policy & Safety Layer        (validation, authorization)    │  ◄─ single enforcement chokepoint
├────────────────────────────────────────────────────────────────┤
│ L7  Vehicle Domain Layer         (capabilities, state, commands)│
├────────────────────────────────────────────────────────────────┤
│ L8  Vehicle Integration Layer    (VehicleAdapter implementations)│
├────────────────────────────────────────────────────────────────┤
│ L9  AAOS / VHAL / OEM            (CarService, VHAL, FakeVehicleHardware / real HW) │
└────────────────────────────────────────────────────────────────┘
```

Note what was removed from the brief's version: a standalone "Context Layer" and a standalone "AI Inference Layer" as separate boxes in the spine. Context assembly and model inference are both *internal responsibilities of L3*, not layers other layers route through — nothing above or below L3 ever talks to "the LLM" directly, so promoting inference to a peer layer overstates its architectural weight and invites other layers to bypass the agent's own context/safety logic. **DECIDED.**

### Layer definitions

| Layer | Responsibility | Owns | Can access | Must NOT access | Inputs | Outputs | Key failure modes |
|---|---|---|---|---|---|---|---|
| **L1 Presentation** | Render UI surfaces (voice HUD, status, settings, diagnostics) | View state, UI components | L2 events, L3 responses (read-only) | Vehicle APIs, model internals, raw VHAL | User taps/gestures, `AIResponse`, `VehicleStateSnapshot` (display subset) | UI render, user-initiated events | Render lag, stale state display, accessibility failures |
| **L2 Interaction** | Turn-taking, VAD, ASR/TTS orchestration, barge-in | Audio session state, `VoiceInput`/`SpeechOutput` | Microphone/speaker HW, L3 turn API | Vehicle domain, policy engine | Raw audio, TTS text | `Transcription`, played audio | ASR mis-transcription, TTS interruption race, noisy-cabin dropout |
| **L3 Agent/Conversation** | NLU, intent inference, context assembly, tool selection, response generation | `ConversationSession`, planner state, prompt construction | L4 (memory/RAG), L5 (tool catalog) | Vehicle Adapter directly, raw VHAL, execution result before Policy clears it | `Transcription`/text, assembled `Context` | `ToolCall` (structured, unvalidated) | Hallucinated tool args, wrong intent, context overflow, ambiguity |
| **L4 Knowledge & Memory** | Serve conversation memory, user preferences, vehicle memory, RAG retrieval | Structured stores + vector index | L3 requests | Vehicle live-state bus (memory ≠ live state, see Part 6.5/L6) | Retrieval queries | `RetrievalResult`, `Memory` records | Stale preference, retrieval miss, embedding drift |
| **L5 Tool/Action** | Translate agent's `ToolCall` into a typed, capability-scoped `Intent`; own the tool catalog/schema | Tool registry, argument schemas | L3 output, L7 capability registry (read-only, for schema validation) | Execute anything itself | `ToolCall` | Validated-shape `Intent` | Schema mismatch, unknown tool, missing required slot |
| **L6 Policy & Safety** | Single authorization chokepoint: schema re-check, safety classification, permission check, confirmation flow, rate limiting | Policy rules, `SafetyClassification` table, authorization decisions | L5 `Intent`, L7 capability/permission state | Nothing below it without a decision recorded | `Intent` | `PolicyDecision` (allow/deny/needs-confirmation) | Fail-open bugs, stale permission cache, confirmation bypass — **must fail closed (Phase 0 §19)** |
| **L7 Vehicle Domain** | Domain model: capabilities, properties, state, commands, events — technology-agnostic | `VehicleCapability`, `VehicleState`, `VehicleCommand` domain objects | L8 adapter interface | Android/AAOS types directly | `PolicyDecision` (allow) → `VehicleCommand` | `VehicleCommandResult`, `VehicleEvent` | Stale capability cache, state drift, unknown property |
| **L8 Vehicle Integration** | Concrete adapters (`MockVehicleAdapter`, `AAOSVehicleAdapter`, future `OEMVehicleAdapter`/`OBD2VehicleAdapter`) implementing the `VehicleAdapter` contract | Adapter instances, VHAL/CarPropertyManager calls | AAOS `android.car` APIs or in-memory mock | Business logic, policy decisions | `VehicleCommand` | Raw property read/write results | Adapter-specific bugs, protection-level denial, VHAL timeout |
| **L9 AAOS/VHAL/OEM** | Platform substrate: `CarService`, VHAL AIDL, `FakeVehicleHardware` (dev) or real vendor `IVehicleHardware` (prod) | Nothing at app layer — external system | N/A | N/A | Adapter calls | Property values, permission grants/denials | Permission denial (by design), CAN latency, vendor property gaps — **out of app's control (Phase 0 §4–6)** |

This table format is used for every layer in this document going forward where layers/components are introduced.

---

## PART 2 — Component Architecture

Components are grouped by layer. Boundaries are chosen so that **no component owns two responsibilities that fail independently** (e.g., ASR and Language ID are separate because ASR failure and language-misclassification failure require different recovery paths).

### L1 Presentation
- **Automotive Shell UI** — top-level AAOS-appropriate scaffold (status bar, nav)
- **Voice Interaction UI** — waveform/listening indicator, transcript display, barge-in affordance
- **Vehicle Status UI** — read-only capability/state dashboard (debug + user-facing subset)
- **Assistant Feedback UI** — confirmation prompts, `UNSUPPORTED_CAPABILITY` messaging (Phase 0 §21: this is a demoed feature, not a hidden edge case)
- **Settings** — language preference, confirmation policy, privacy controls
- **Diagnostics Panel** — dev-only: capability registry dump, event log, latency counters

### L2 Interaction (Voice)
- **VAD** (voice activity detection)
- **Wake Word Detector** (optional, config-gated)
- **Streaming ASR**
- **Language Identification** — separate from ASR; classifies EN / UR-script / Roman-UR / mixed on the *ASR output*, not the audio (Part 15 rationale)
- **TTS Engine**
- **Barge-in Controller** — owns interrupt/resume state machine for TTS vs. new speech

### L3 Agent/Conversation
- **Conversation Manager** — session lifecycle, turn sequencing
- **Context Assembler** — pulls from Part 11 sources, applies the Part 10 minimization pipeline
- **Local Model Runtime** — wraps the SLM inference call (provider-agnostic, Part 24)
- **Intent Parser** — maps raw model output → structured `Intent` candidate
- **Planner** — for multi-step requests only (e.g., "cool the car down and lower the windows" if windows are ever in scope); trivial/no-op for single-tool turns
- **Tool Selector** — matches parsed intent to an entry in L5's tool catalog
- **Response Generator** — turns `VehicleCommandResult`/`RetrievalResult` back into natural language, per-language

### L4 Knowledge & Memory
- **Document Store** (ingested knowledge corpus)
- **Embedding Provider**
- **Vector Index**
- **Lexical Index** (BM25, for exact command/property-name matches — Phase 0 §11 hybrid retrieval)
- **Retriever** (hybrid: dense + lexical)
- **Reranker**
- **RAG Orchestrator** — owns the "RAG vs. live state vs. memory" routing rule (Phase 0 §11)
- **Conversation Memory Store** (short-term, session-scoped)
- **User Preference Store** (long-term, structured)
- **Vehicle Memory Store** (per-vehicle-identity structured facts, distinct from live state)

### L5 Tool/Action
- **Tool Catalog** — versioned list of callable tools with JSON-schema arguments
- **Argument Extractor/Binder** — binds parsed entities to schema slots
- **Intent Validator** — shape/type validation only (semantic/authorization is L6)

### L6 Policy & Safety
- **Safety Classifier** — assigns `SafetyClassification` (Part 16) to each `Intent`
- **Policy Engine** — rule evaluation (allow/deny/confirm)
- **Confirmation Flow Manager** — owns the "ask the user to confirm" state machine
- **Rate Limiter / Abuse Guard**
- **Capability Checker** — computes `grantableToThisApp` (Phase 0 §6) at decision time, fail-closed

### L7 Vehicle Domain
- **Capability Registry** — canonical, in-memory + persisted `VehicleCapability` set for the currently connected vehicle
- **Property Model** — typed property definitions (Part 6)
- **State Manager** — owns `VehicleState` (desired/current/reported/verified — Part 19)
- **Command Executor** — sequences command → adapter call → result
- **Event Manager** — subscribes to and republishes `VehicleEvent`s (Part 20)

### L8 Vehicle Integration
- **VehicleAdapter interface** (contract, Phase 0 §6 — carried forward as **DECIDED**)
- **MockVehicleAdapter** — pure Kotlin, zero `android.car` dependency
- **AAOSVehicleAdapter** — real `CarPropertyManager` calls against real or fake VHAL
- **OEMVehicleAdapter** (interface designed now, implemented only with OEM access — **OPEN — OEM DEPENDENT**)
- **OBD2VehicleAdapter** (future, lower-ceiling, read-mostly — **OPEN — OEM DEPENDENT / research track**)

---

## PART 3 — Domain Model

Every entity below is included only if it has a distinct lifecycle, a distinct owner, or is referenced by a distinct failure mode. Entities considered and *rejected* are noted explicitly.

### Vehicle domain

| Entity | Why it exists |
|---|---|
| `Vehicle` | Identity anchor for a connected vehicle instance (VIN or mock ID, make/model if known). Everything else is scoped to a `Vehicle`. |
| `VehicleCapability` | The core abstraction (Phase 0 §6): what this specific vehicle exposes, with `protectionLevel`, `grantableToThisApp`, `source`. Without this, OEM differences leak into every other layer. |
| `VehicleProperty` | A typed, addressable data point (`HVAC_TEMPERATURE`) — distinct from `VehicleCapability` because a capability can bundle multiple properties (e.g., "climate control" capability owning temperature + fan speed + AC-on properties). |
| `VehicleState` | Point-in-time snapshot across properties, with the desired/current/reported/verified distinction (Part 19) — needed because a single "current value" is insufficient once verification is modeled. |
| `VehicleZone` | Spatial scoping for zone-aware properties (driver seat vs. front-row HVAC) — exists because AAOS itself models zones (`areaId`) at the property level; without a domain-level zone concept the AI cannot disambiguate "make it cooler" vs. "make it cooler on my side." |
| `VehicleCommand` | The executable unit sent to L8 — distinct from `Intent` because a command is post-policy, fully authorized, and adapter-addressable; an `Intent` is not. |
| `VehicleCommandResult` | Outcome of a command, including partial failure — kept separate from `VehicleEvent` because a result is a direct response to a specific command, while an event is unsolicited. |
| `VehicleEvent` | Asynchronous, unsolicited state change — separate from `VehicleCommandResult` because event consumers (UI, memory, context) don't need to know if a change was user-initiated. |
| `VehicleError` | Structured error carried through the error taxonomy (Part 21) — kept as its own type rather than overloading `VehicleCommandResult` so read-path failures (e.g., property unavailable) have the same shape as write-path failures. |
| `VehiclePermission` | Runtime-computed grant state — distinct from `protectionLevel` (which is static/declared) because grant state changes at runtime (user revokes a `dangerous` permission, OEM allowlist changes on update). |
| `SafetyClassification` | The category (Part 16) attached to a capability/command — exists as its own enum-backed type because it is consulted by both L6 policy logic and UI copy ("this action needs confirmation"). |

**Rejected:** a separate `VehicleModel` entity distinct from `Vehicle` — make/model is metadata on `Vehicle`, not a first-class relationship, because nothing in this system currently needs to reason about *other* vehicles of the same model.

### AI-side domain

| Entity | Why it exists |
|---|---|
| `UserRequest` | Raw input (text or ASR transcript) before any interpretation — kept distinct from `Transcription` because a `UserRequest` may originate as typed text (no ASR involved). |
| `Intent` | Structured, typed output of NLU — the contract the brief insists the LLM must never bypass (Phase 0 §7). One `UserRequest` → one primary `Intent` (plus optional sub-intents from the Planner). |
| `Entity` (extracted) | A slot value bound during argument extraction (e.g., `temperature=22`, `zone=driver`) — kept separate from `Intent` itself so partial/ambiguous extraction can be represented and re-prompted for. |
| `Tool` | Catalog definition (schema, safety default, capability mapping) — static/versioned, distinct from `ToolCall` (an invocation). |
| `ToolCall` | A specific, argument-bound invocation of a `Tool` — this is what L3 emits to L5. |
| `ToolResult` | Outcome returned to the agent after L6→L7→L8 round-trip — feeds `Response Generator`. |
| `ConversationTurn` | One user↔assistant exchange — the atomic unit stored in conversation memory. |
| `ConversationSession` | A bounded sequence of turns (drive session, or configurable timeout) — exists because context validity (Part 11) is often session-scoped, not turn-scoped. |
| `Context` | The assembled bundle passed to the SLM (Part 10) — a value object, not persisted beyond the turn that used it. |
| `AIResponse` | Final natural-language (+ optional structured) output surfaced to L1/L2. |

**Rejected:** a standalone `Plan` entity distinct from a list of `ToolCall`s — for the current scope (mostly single-tool turns), a `Plan` is just an ordered `ToolCall[]` on `ConversationTurn`; promoting it to its own entity is premature until true multi-step planning is implemented.

### Voice domain
`VoiceInput` (raw audio segment), `Transcription` (ASR output + confidence + detected `Language`), `Language` (enum: EN / UR-script / Roman-UR / MIXED), `SpeechOutput` (TTS-ready text + target voice/language). Kept minimal — voice domain objects are transport, not reasoning, entities.

### RAG domain
`Document`, `Chunk`, `Embedding`, `RetrievalResult`, `KnowledgeContext` (the assembled, ranked bundle handed to Context Assembler). Standard hybrid-RAG shape per Phase 0 §11 — no deviation needed.

### Memory domain
`Memory` (abstract base — has a scope: conversation/user/vehicle), `UserPreference` (structured key-value with provenance and confidence), `ConversationMemory` (session-scoped turn history/summary), `VehicleMemory` (per-vehicle structured facts, e.g., "this vehicle has no seat ventilation" cached from capability discovery — **not** the same as live state, see Part 6.5 in Part 13).

---

## PART 4 — Domain Relationships

```
Vehicle
 ├── has many VehicleCapability        (1:N, capability set is per-Vehicle instance)
 ├── has many VehicleProperty           (N:M via VehicleCapability — a capability may bundle several properties)
 ├── has one  VehicleState (current snapshot; historical snapshots retained separately for verification/debug)
 ├── has many VehicleZone               (0:N — not all vehicles expose zones)
 ├── emits    VehicleEvent[]            (1:N, unbounded stream)
 └── accepts  VehicleCommand[]          (1:N, unbounded stream)

VehicleCapability
 ├── references 1..N VehicleProperty
 ├── has one    SafetyClassification
 ├── has one    VehiclePermission (runtime-computed, not stored long-term — recomputed each policy check)
 └── scoped to  0..N VehicleZone

VehicleCommand
 ├── targets    exactly 1 VehicleCapability (and, transitively, 1..N VehicleProperty)
 ├── produces   exactly 1 VehicleCommandResult
 └── carries    correlation ID (used to match async VehicleEvent confirmations, Part 8)
```

### Request-to-command pipeline (ownership handoff)

```
UserRequest                (owned by L2/L3 — ephemeral)
      ↓
Intent                     (owned by L3 output / L5 input — ephemeral, per-turn)
      ↓
ToolCall                   (owned by L5 — ephemeral, per-turn)
      ↓
PolicyDecision             (owned by L6 — logged, not just ephemeral: audit trail)
      ↓
VehicleCommand              (owned by L7 — logged, correlation-ID tracked)
      ↓
VehicleCommandResult        (owned by L7 — logged; triggers Response Generator + memory update)
```

Cardinality note: one `UserRequest` → **zero or one** `Intent` (zero if unparseable/ambiguous → Scenario F, Part 18) → **zero or one** `ToolCall` (zero if no matching tool → capability-unsupported path) → **exactly one** `PolicyDecision` (allow/deny/confirm — deny and confirm both terminate without producing a `VehicleCommand`) → **zero or one** `VehicleCommand`. Ownership shifts at each arrow: nothing upstream may mutate a downstream object once created (immutable handoff), which is what makes the audit trail (Part 17) meaningful.

---

## PART 5 — Vehicle Capability Model

The Phase 0 capability schema (§6) is adopted as-is and extended here with discovery/lifecycle behavior. **DECIDED** (schema shape), discovery mechanics below are new.

### Capability Registry
Single source of truth per connected `Vehicle`. Populated by querying the active `VehicleAdapter.getCapabilities()` at connection time, and re-queried on a defined refresh policy (connection change, explicit refresh command, or TTL expiry — **OPEN — REQUIRES BENCHMARK** for TTL value; too short thrashes, too long risks stale `grantableToThisApp`).

### Capability Metadata
Carried forward verbatim from Phase 0 §6: `id`, `category`, `readable`, `writable`, `supported`, `protectionLevel`, `safetyLevel`, `grantableToThisApp`, `dataType`, `unit`, `source`.

### Capability Discovery
```
Adapter Connect
      ↓
getCapabilities() → union of "exists on this vehicle" + "grantable to us" (Phase 0 §6)
      ↓
Registry populated (per-Vehicle instance, not global)
      ↓
Registry diffed against previous snapshot (if reconnecting) → emits capability-changed events for UI/memory
```

### Capability Availability
Two independent booleans, never conflated: `supported` (does this vehicle have it at all) and `grantableToThisApp` (can *this build, this permission state* use it right now). A capability can be `supported: true, grantableToThisApp: false` (e.g., HVAC write on a non-allowlisted build) — this is the normal case for the MVP's write-capable categories per Phase 0 §2.

### Capability Permissions
Mirrors Android's three-tier model exactly (Phase 0 §2–3): `normal` → always grantable; `dangerous` → runtime-consent grantable; `signature|privileged` → requires OEM allowlisting/system signing, not app-side solvable. This mapping is **DECIDED** — it is not a design choice, it is how AAOS actually works.
> **Amended 2026-10-22 (ACR accepted by the user, ADR-095):** `normal` is grantable iff the install holds it — i.e. the manifest declares it (contract spec §4). "Always grantable" reported two never-declared permissions as grantable.

### Capability Safety Classification
Cross-referenced against Part 16's taxonomy — every capability carries exactly one `SafetyClassification`, assigned at registry population time from static metadata (not inferred per-request).

### Capability State
Live value(s) tracked in `VehicleState`, keyed by property, not duplicated in the registry — the registry is capability *shape*, not capability *value*.

### How this prevents OEM-specific logic from spreading
Nothing above L7 ever branches on vehicle make/model or on "is this AAOS vs. mock." All conditional behavior is expressed as capability presence/absence checks (`if capability X is grantable, offer it; else UNSUPPORTED_CAPABILITY`). OEM-specific behavior is confined to L8 adapter implementations and to the *data* in the registry (which properties exist, which protection level), never to *code paths* in L1–L7. This is the direct architectural consequence of Phase 0 §6's closing line: "The AI layer only ever talks to `VehicleCapability` + `VehicleAdapter`. It never sees 'AAOS' or 'Mock.'" **DECIDED.**

---

## PART 6 — Vehicle Property Model

Properties are represented as **internal domain identifiers** (a closed, versioned enum-like set owned by L7), each carrying an optional mapping to a standardized AAOS `VehiclePropertyIds` constant when `source: system`, or an opaque OEM token when `source: vendor`.

Rationale for this choice over alternatives:
- **Not raw AAOS `VehiclePropertyIds` integers directly** — this would leak Android/AAOS types into the domain layer (L7), violating the layering rule in Part 27 that domain must not depend on Android-specific implementations unnecessarily, and would break entirely for `source: vendor` properties which have no standardized ID.
- **Not URIs** — unnecessary indirection for a closed, internally-versioned set; URIs suit externally-extensible/federated identifier spaces, which this is not (the app, not third parties, defines the property set).
- **Typed domain objects wrapping the identifier** — yes, in addition to the identifier itself: `VehicleProperty { id: PropertyId, dataType, unit, zone? }`. The identifier alone is insufficient for validation (Part 7 needs `dataType`/`unit` at command-construction time).

```
Internal domain identifier (e.g. HVAC_TEMPERATURE)
      │
      ├── source: system  → mapped to android.car.VehiclePropertyIds constant (e.g. HVAC_TEMPERATURE_SET)
      └── source: vendor   → mapped to OEM-opaque token, resolved only inside OEMVehicleAdapter (OPEN — OEM DEPENDENT)
```

Example property set (illustrative, not exhaustive — the canonical list is a living registry, not fixed in this document): `HVAC_TEMPERATURE`, `HVAC_POWER`, `HVAC_FAN_SPEED`, `AUDIO_VOLUME`, `LIGHT_INTERIOR`, `WIPER_SPEED`, `BATTERY_LEVEL`, `FUEL_LEVEL`. Each maps to AAOS's real, protection-level-tagged property (per Phase 0 §2–3) where `source: system`; ambient-lighting-scene-style properties are flagged `source: vendor` by default until proven otherwise per vehicle (Phase 0 §Q4).

**DECIDED:** identifier scheme and typed-object wrapper. **OPEN — OEM DEPENDENT:** the concrete vendor-token mapping table, which cannot be populated without OEM access.

---

## PART 7 — Command Model

`SET_PROPERTY` / `GET_PROPERTY` / `EXECUTE_ACTION` / `SUBSCRIBE` from the brief are necessary but not sufficient — two additions are required: an `UNSUBSCRIBE` counterpart (subscriptions must be revocable, or the Event Manager leaks), and a `VERIFY` pseudo-command used internally by the State Manager to reconcile desired vs. reported state (Part 19) — not user-invocable, but part of the same model so it shares the correlation/timeout machinery.

```
VehicleCommand {
  commandId          : UUID
  type                : SET_PROPERTY | GET_PROPERTY | EXECUTE_ACTION | SUBSCRIBE | UNSUBSCRIBE | VERIFY
  capability          : VehicleCapability reference
  property            : VehicleProperty reference (nullable for EXECUTE_ACTION-only commands)
  arguments           : typed, schema-validated payload
  expectedResult      : shape descriptor (used for verification, Part 19)
  safetyLevel         : SafetyClassification (copied from capability at command-creation time, immutable thereafter)
  timeout             : duration
  correlationId       : UUID (links command → result → any resulting VehicleEvent)
  timestamp           : creation time
  source              : USER_VOICE | USER_TEXT | SYSTEM_INTERNAL (e.g. VERIFY commands)
  authorization       : reference to the PolicyDecision that permitted this command
  validationState     : PENDING | VALIDATED | REJECTED
}
```

Two design notes:
- `safetyLevel` is **copied**, not referenced live, at command-creation time — if the registry's classification changes between authorization and execution (rare, but possible on capability refresh), the command still carries the classification it was authorized under, so audit trails stay internally consistent even across a mid-flight registry update.
- `authorization` is a hard link to a `PolicyDecision` record — a `VehicleCommand` with no valid `authorization` reference cannot be constructed; this is what makes L6 a true chokepoint rather than a convention.

### Command flow
```
PolicyDecision(allow)
      ↓
Command Creation (L7)  — validationState: PENDING
      ↓
Schema/range re-validation against current VehicleProperty definition — validationState: VALIDATED | REJECTED
      ↓
Command Execution (L8 adapter call)
      ↓
VehicleCommandResult  (correlationId matches)
      ↓
(if write) VERIFY command auto-issued  →  reconciled against next VehicleEvent or timeout
```

---

## PART 8 — Command Lifecycle

```
User Request
      ↓  [failure: ASR_ERROR → re-prompt]
Interpretation (ASR + Language ID)
      ↓  [failure: unintelligible → clarify]
Intent (SLM output)
      ↓  [failure: AI_ERROR / no confident intent → Scenario F, clarifying question]
Context Resolution (Context Assembler pulls Part 11 sources)
      ↓  [failure: context source unavailable → degrade to reduced context, log]
Tool Selection
      ↓  [failure: no matching tool → "I can't do that" response, not silent drop]
Argument Extraction
      ↓  [failure: missing required slot → targeted re-prompt, not generic error]
Validation (L5 schema check)
      ↓  [failure: VALIDATION_ERROR → rejected before Policy is even consulted]
Policy Evaluation (L6)
      ↓  [outcomes: ALLOW | DENY (PERMISSION_ERROR/POLICY_ERROR) | NEEDS_CONFIRMATION]
Capability Resolution (grantableToThisApp check, fail-closed)
      ↓  [failure: CAPABILITY_ERROR → UNSUPPORTED_CAPABILITY response]
Command Creation
      ↓
Execution (L8 adapter call)
      ↓  [failure: VEHICLE_ERROR / TIMEOUT]
Vehicle Event/Property Update
      ↓
Verification (desired vs. reported, Part 19)
      ↓  [failure: STATE_VERIFICATION_ERROR → Scenario H, Part 18]
Result
      ↓
Natural Language Response (always produced, even on failure — Part 21: no silent failures)
```

Every failure branch terminates in a user-facing response, never a silent drop — this is a hard invariant, not a per-stage decision. **DECIDED.**

---

## PART 9 — AI Agent Architecture

### AI (non-deterministic) responsibilities
- Natural language understanding (across EN/UR/Roman-UR/mixed)
- Intent inference from ambiguous or colloquial phrasing
- Entity/slot extraction
- Contextual reasoning (resolving "make it cooler" using assembled context)
- Tool selection among the catalog's offered tools
- Natural-language response generation

### Deterministic responsibilities (never delegated to the LLM)
- JSON-schema/argument validation (L5)
- Capability discovery and `grantableToThisApp` computation (L7)
- Permission/authorization decisions (L6)
- Safety classification lookup and confirmation-flow triggering (L6)
- Range/type checking of command arguments (L5/L7 boundary)
- Command execution (L8)
- State verification (L7 State Manager)

### Where the boundary lies, precisely
The boundary is **the `Intent`/`ToolCall` object itself**. Everything the model produces is data, never a command. The model's output is *never* trusted to be well-formed, in-range, authorized, or safe — it is validated exactly as external/untrusted input would be (this mirrors Phase 0 §18's security framing: "treat every LLM-generated `Intent` as untrusted input"). Concretely: the LLM cannot call `setProperty()`; it can only produce a `ToolCall` object that L5–L7 independently re-derive authorization for. Even a compromised or adversarially-prompted model cannot skip L6, because L6 does not trust that validation already happened upstream — it re-checks from the `Intent`'s declared capability/argument, not from any "already validated" flag the model could forge. **DECIDED**, and structurally enforced rather than convention-enforced.

---

## PART 10 — Model Context Protocol (Context Assembly Pipeline)

Goal: minimize what reaches the SLM to exactly what a given turn's intent classification needs, both for latency (Part 25) and for reducing prompt-injection surface (Part 17 — a smaller context window is a smaller attack surface).

```
Turn Start
      ↓
Coarse Intent Sketch  (cheap, rule-based or tiny-classifier pre-pass: which context *domains* does this turn plausibly touch?
                        e.g. "AC 22 pe kar do" → HVAC domain only, not battery/GPS/tire)
      ↓
Selective Source Query  (Context Assembler queries only the relevant Part-11 sources for that domain)
      ↓
Relevance Filter  (drop stale/expired context per source TTL, Part 11)
      ↓
Budget Trim  (token-budget-aware truncation, lowest-relevance-first)
      ↓
Assembled Context → SLM
```

For the worked example ("AC 22 pe kar do"): the coarse sketch resolves to `HVAC` domain, so the assembler pulls current HVAC status + temperature, HVAC capability entry, allowed temperature range, and the user's HVAC preference — and explicitly does *not* query battery, GPS, door, or tire-pressure sources for this turn, matching the brief's own example. The coarse-sketch step itself is intentionally cheap/deterministic (rule-based keyword-to-domain mapping is sufficient at MVP scope) rather than another LLM call, to avoid a latency-costly model call just to decide what to feed the real model. **OPEN — REQUIRES BENCHMARK**: whether a rule-based sketch is accurate enough, or a tiny classifier is needed, is an empirical question once real query variety is observed.

---

## PART 11 — Context Sources

| Source | Owner | Retrieval | Validity window | Structured or semantic | Passed to SLM? |
|---|---|---|---|---|---|
| **Conversation Context** | L3 Conversation Manager | In-memory, session-scoped | Current session (or last N turns) | Structured (turn list) + semantic (summary once long) | Yes, trimmed |
| **Vehicle Context** | L7 State Manager | Live query to Capability Registry / State Manager | Seconds (TTL tied to property staleness, Part 19) | Structured | Yes, only relevant-domain subset (Part 10) |
| **User Context** | L4 User Preference Store | Structured lookup | Long-lived, until explicitly changed | Structured | Yes, relevant preferences only |
| **Knowledge Context** | L4 RAG Orchestrator | Retrieval (hybrid) | Effectively static (corpus-versioned) | Semantic | Only when RAG router (Part 12) determines the turn is knowledge-seeking |
| **Temporal Context** | L3 (derived, not stored) | Device clock | Instantaneous | Structured | Yes, minimal (time of day, if relevant to phrasing like "good morning") |
| **Driving Context** | L7 (where available — speed/gear via `dangerous`-tier read, Phase 0 §2) | Live query | Seconds | Structured | Only when safety-relevant (e.g., suppressing certain confirmations or interactions while in motion, per Part 16) |

Ownership and validity windows are deliberately heterogeneous — this is why context assembly cannot be a single flat "fetch everything" call; each source has different freshness semantics, and conflating them (e.g., treating a user preference as if it needed the same TTL as live HVAC state) would either stale-cache live data or over-query static data.

---

## PART 12 — RAG Architecture

The Phase 0 §11 rule is adopted as the governing principle and restated as a hard architectural boundary: **RAG answers questions about knowledge; the VehicleAdapter (via L7) answers questions about state; the Memory stores answer questions about the user's own history/preferences.** These three are never merged into one retrieval path. **DECIDED.**

```
Ingestion → Document Parsing → Chunking → Metadata Tagging (capability-category, source)
      ↓
Embedding (dense) + Lexical Indexing (BM25)
      ↓
[at query time]
Router  ─── knowledge question? ──yes──→ Hybrid Retrieval (dense + lexical) → Reranker → KnowledgeContext
   │
   └── state/preference question? ──→ bypass RAG entirely → L7 direct query / L4 preference lookup
```

The Router is a **rule-based classifier at MVP** (Phase 0 §11: "rule-based is fine initially; classifier only if needed") sitting in front of the SLM's context assembly, making the RAG-vs-state-vs-memory decision explicit rather than letting the model guess per-turn — guessing per-turn would mean a hallucinated "current temperature" is indistinguishable in kind from a retrieved knowledge snippet, which is unacceptable for a system with a deterministic-control mandate (Part 9).

### When RAG should NOT be used
- Any live vehicle state question ("what's the current temperature") — always L7, never retrieval.
- Any user-specific preference/history question ("what do I usually set it to") — always L4 structured/preference store, never retrieval (Part 13).
- Any command-execution turn where no knowledge grounding is needed — RAG is skipped entirely, not queried-and-ignored, to save latency.

---

## PART 13 — Memory Architecture

| Memory type | Storage class | Rationale |
|---|---|---|
| **Short-term (conversation)** | In-memory / lightweight key-value, session-scoped | Needs fast read/write within a session, no long-term persistence guarantee required; vector storage would be overkill and would risk semantic-similarity retrieval returning the *wrong* recent turn instead of the *actual* recent turn. |
| **Long-term (user preferences)** | Relational/structured (key-value or small relational store) | Preferences are exact facts ("preferred HVAC temp = 22°C"), not fuzzy documents — Part 13's governing rule below applies directly. |
| **Vehicle memory** | Structured, keyed by vehicle identity | Facts like "this vehicle has no seat ventilation" are exact and binary — same rationale as user preferences. |
| **Knowledge** | Vector store + lexical index (Part 12) | Only this category is genuinely semantic/document-like, hence the only one that benefits from embeddings. |

**Governing rule (explicit, per the brief's instruction): do not use vectors for data that should be exact.** A user's preferred temperature, a vehicle's capability support flag, or a permission grant state must never be represented as "the nearest semantic match" — they are looked up by exact key. Vector storage is reserved exclusively for the Knowledge domain (Part 12), where fuzzy/semantic matching is the actual requirement (matching a user's phrasing to a relevant knowledge chunk). **DECIDED.**

---

## PART 14 — Voice Architecture

```
Microphone
      ↓
VAD                         — segments speech from silence/noise
      ↓
Wake Word (if enabled)      — config-gated; not required if voice UI is push-to-talk
      ↓
Streaming ASR                — partial transcripts emitted continuously
      ↓
Language Identification      — runs on ASR output text, not audio (Part 15 rationale)
      ↓
Conversation Engine (L3)
      ↓
SLM
      ↓
Response text
      ↓
TTS                          — streaming synthesis where supported
      ↓
Speaker
```

### Latency targets (Part 25 detail, summarized here)
Wake-to-first-partial-transcript and first-token latency are the two numbers users actually perceive as "responsiveness" — both are **OPEN — REQUIRES BENCHMARK** against real hardware, but development-time budgets should be set now so regressions are caught early (Part 25).

### Streaming, interruption, and barge-in
- **Partial transcription** is surfaced to L1 UI continuously (so the user sees they're being heard) but is **not** sent to the SLM until ASR emits a final transcript or a configurable pause threshold is hit — sending partials to the SLM risks premature/wrong intent parsing on an incomplete utterance.
- **Barge-in**: if VAD detects new speech while TTS is playing, the Barge-in Controller immediately stops TTS playback and begins a new ASR session — this is owned by L2, not L3, because it must react faster than a round-trip to the agent layer.
- **Noisy cabin**: VAD and ASR confidence thresholds are tuned conservatively (favor asking for repetition over guessing) given in-cabin road/engine/AC noise — this is a tuning parameter, **OPEN — REQUIRES BENCHMARK**, not an architectural decision.

---

## PART 15 — Urdu AI Architecture

Directly adopts and extends Phase 0 §10's grounded analysis.

### Normalization placement: ASR → normalization → SLM (chosen over ASR → SLM directly)

**Analysis of the tradeoff:**
- *ASR → SLM directly* would require the SLM itself to handle Roman Urdu transliteration ambiguity and code-switch semantic mapping in a single step, conflating two different problems (transliteration is a mostly-mechanical text problem; intent extraction is a reasoning problem) into one model call — harder to debug, harder to improve independently, and wastes the SLM's limited capacity (Phase 0 §9: target models are 1–4B parameters) on a sub-task that doesn't need reasoning.
- *ASR → normalization → SLM* (the chosen path) treats Roman Urdu normalization as a **text-layer transliteration problem**, consistent with Phase 0 §10's framing that "ASR only needs to transcribe the sounds... it's the downstream text that needs normalization/mapping logic." This isolates the genuinely hard, genuinely under-solved problem (Roman Urdu → canonical form) into its own component that can be iterated on independently of both ASR and the SLM.
- Code-switching itself ("AC 22 pe kar do") is **not** resolved at the normalization stage — per Phase 0 §10 point 3, code-switch semantic mapping is handled at SLM intent-extraction time, because it requires reasoning about which fragments are commands vs. carrier language, which is exactly the kind of contextual reasoning the SLM (not a mechanical normalizer) is suited for. Normalization only handles the Roman-script-to-canonical-form transliteration piece.

```
ASR (raw mixed-script/code-switched text output)
      ↓
Language Identification (per-segment or per-utterance: EN / UR-script / Roman-UR / MIXED)
      ↓
Normalization  (Roman-UR fragments → canonical Urdu-script or canonical-romanization form;
                EN and UR-script fragments pass through unchanged)
      ↓
SLM (intent extraction + code-switch semantic mapping, operating on normalized text)
```

**DECIDED**: placement of normalization before the SLM, and code-switch resolution at the SLM stage. **OPEN — research track**: the normalization component itself has no off-the-shelf model (Phase 0 §10.2 — "no dedicated public checkpoint exists"); this is one of the genuine research gaps carried into Part 29.

---

## PART 16 — Safety Architecture

### Operation classification
`READ_ONLY` · `COMFORT` · `INFOTAINMENT` · `CONVENIENCE` · `SAFETY_RESTRICTED` · `SAFETY_CRITICAL`

### Which categories the initial platform allows

| Category | Allowed at MVP? | Basis |
|---|---|---|
| `READ_ONLY` | Yes | `normal`/`dangerous`-tier reads, Phase 0 §2 |
| `COMFORT` | Yes, simulated in dev; real-vehicle write gated by `grantableToThisApp` | HVAC-class, `signature|privileged` in production (Phase 0 §2) |
| `INFOTAINMENT` | Yes | Media/nav via Android for Cars App Library, Phase 0 §15 path 1 |
| `CONVENIENCE` | Yes, same gating as COMFORT | e.g. interior lighting |
| `SAFETY_RESTRICTED` | Not in MVP scope | Requires explicit product decision + likely OEM cooperation |
| `SAFETY_CRITICAL` | **Never**, by architectural mandate | Steering, brakes, accelerator, gear selection, autonomous driving, emergency systems, immobilization — excluded categorically, matching Android's own ADAS permission group gating (Phase 0 §19) |

The `SAFETY_CRITICAL` exclusion is not a policy-engine rule that could theoretically be changed — it is a category that **has no corresponding `Tool` entry in the L5 catalog at all**. There is no code path by which an `Intent` targeting steering/brakes/ADAS could even be constructed, let alone authorized. This is stronger than "the policy engine will deny it" — the capability doesn't exist in the system's vocabulary. **DECIDED.**

### Enforcement chain
```
Policy Engine → Authorization → Capability Check → Validation → Execution → Verification
```
Matches L6→L7 flow already defined in Part 1/8. The one addition from Phase 0 §19, carried forward as a hard invariant: **the Capability Checker fails closed** — if `grantableToThisApp` or `supported` is unknown/unavailable for any reason (stale cache, mid-registration, adapter glitch), the default is `UNSUPPORTED_CAPABILITY`, never "try anyway." **DECIDED.**

### Confirmation policy
**Configurable, with a safe default**, not "never required" or "always required" universally:
- `READ_ONLY` — never requires confirmation.
- `COMFORT`/`CONVENIENCE`/`INFOTAINMENT` — no confirmation by default (these are the low-stakes, reversible-action bulk of expected usage); user-configurable to require confirmation if desired.
- `SAFETY_RESTRICTED` (if ever enabled beyond MVP) — confirmation required by default, not configurable to "never."
- `SAFETY_CRITICAL` — moot; no such tool exists to confirm.

This keeps the common case frictionless while making the friction non-optional exactly where risk is highest. **DECIDED** as a policy shape; the exact default-vs-configurable boundary per category is a product decision that can be revisited without touching architecture.

---

## PART 17 — Security Architecture

### Threat model

| Threat | Trust boundary crossed | Mitigation |
|---|---|---|
| Malicious voice input (adversarial phrasing attempting to elicit unsafe actions) | UNTRUSTED → TRUSTED (L2→L3) | L6 re-validates every `Intent` regardless of how "confident" L3 was; `SAFETY_CRITICAL` tools don't exist (Part 16) |
| Prompt injection (via voice, or via RAG-retrieved documents instructing the model to ignore prior instructions) | UNTRUSTED content → L3 reasoning | `Intent`/`ToolCall` treated as untrusted output regardless of input source (Phase 0 §18); RAG content is never given tool-invocation authority — retrieved text can inform a response, it cannot itself constitute or authorize a `ToolCall` |
| Malicious RAG documents (poisoned corpus) | UNTRUSTED (ingested content) → Knowledge Context | Ingestion pipeline (Part 12) is a controlled, app-managed corpus at MVP (no arbitrary user-supplied documents); if user-supplied documents are ever allowed, they must be scoped to a separate, lower-trust retrieval namespace |
| Malicious tool arguments (LLM emits out-of-range or type-mismatched arguments, adversarially or by hallucination) | L3 output → L5/L6 | Schema validation (L5) + range checking (L7) — both independent of what the model "intended" |
| Unauthorized commands | L5/L6 boundary | Every `VehicleCommand` requires a linked `PolicyDecision`; none can be constructed otherwise (Part 7) |
| Privilege escalation | L8/L9 boundary | Not app-solvable by design (Phase 0 §2–3, §15) — `signature|privileged` requires OEM allowlisting; the app cannot self-grant regardless of any internal logic bug, because Android's own permission model, not this app's code, is the actual enforcement point |
| Compromised local models | L3 internals | Defense is structural (Part 9's boundary), not model-trust-based — even a fully compromised SLM cannot bypass L6, because L6 doesn't trust upstream validation claims |
| Replay attacks (resending an old, previously-valid command) | L7/L8 | `correlationId` + `timestamp` + command timeout (Part 7) — stale commands are rejected at execution time |
| Stale vehicle state (acting on outdated `VehicleState`) | L7 internal | TTL-bound state validity (Part 19), fail-closed on unknown freshness |

### Trust boundaries
- **UNTRUSTED**: raw audio/text input, RAG-retrieved document content, any `Intent`/`ToolCall` emitted by the SLM (regardless of confidence score).
- **TRUSTED**: validated (post-L5/L6) `VehicleCommand` objects, structured preference/memory records read from local storage.
- **HIGH TRUST**: `PolicyDecision` records, the Capability Registry's `grantableToThisApp` computation.
- **SYSTEM TRUST**: `CarService`/VHAL permission-grant results themselves — this app trusts the OS's own enforcement as the final backstop, consistent with Phase 0 §4's framing of `CarService` as "the OS-level equivalent of the Safety/Policy Engine."

Additional carried-forward hard requirements from Phase 0 §18: request only `dangerous`-tier permissions lazily/per-feature, not all at app start; encrypt local RAG corpus and memory at rest (sensitive: location patterns, driving habits, preferences); if/when privileged/vendor VHAL access is obtained, that L8→L9 boundary becomes the highest-value attack surface and warrants its own dedicated security review before any real adapter ships. **DECIDED.**

---

## PART 18 — Data Flow Diagrams

Format: components listed in participation order. `[STOP]` marks a scenario-specific early termination.

**Scenario A — "AC on kar do."**
L2(ASR)→L2(LangID: mixed)→L3(Normalization pass-through, Context Assembler pulls HVAC domain)→L3(SLM: Intent=SET_HVAC_POWER{on})→L5(validate)→L6(policy: COMFORT, no confirm needed by default)→L7(capability check: grantableToThisApp?)→ **if false**: `[STOP]` → UNSUPPORTED_CAPABILITY response (Scenario G below) → **if true**: L7(command creation)→L8(adapter call)→L9(VHAL)→L7(VehicleCommandResult)→L7(VERIFY)→L3(Response Generator)→L2(TTS).

**Scenario B — "AC 22 pe kar do."**
As Scenario A, plus: L5(Argument Extraction: temperature=22)→L7(range check against `VehicleProperty` bounds)→**if out of range**: `[STOP]` → clarifying/rejection response → else continue as Scenario A from command creation, targeting `HVAC_TEMPERATURE`.

**Scenario C — "Is gaari mein seat ventilation hai?"**
L2→L3(Context Assembler: this is a capability-query, not a command — routed by Tool Selector to a read-only "describe capability" tool, not RAG)→L7(Capability Registry lookup, no VHAL round-trip needed if already cached)→L3(Response Generator: yes/no + category framing)→L2(TTS). **No L6 policy gate needed** — pure `READ_ONLY` capability metadata query, not a command.

**Scenario D — "Main usually AC kitne temperature pe rakhta hoon?"**
L2→L3(Router, Part 12: this is a preference question, not knowledge, not live state)→L4(User Preference Store lookup)→L3(Response Generator)→L2(TTS). RAG and L7 both bypassed entirely, per Part 12's governing rule.

**Scenario E — "Ye warning ka kya matlab hai?"**
L2→L3(Router: knowledge question)→L4(RAG Orchestrator: hybrid retrieval + reranking over knowledge corpus)→L3(Response Generator, paraphrased from `KnowledgeContext`, not verbatim corpus text)→L2(TTS). L7/L6 not involved — no command being issued.

**Scenario F — Ambiguous user request.**
L2→L3(SLM produces low-confidence or multiple candidate `Intent`s)→L3(Planner/Intent Parser detects ambiguity, does **not** guess)→`[STOP before Tool Selection]`→L3(Response Generator: targeted clarifying question)→L2(TTS)→ awaits next turn, which is treated as a continuation of the same `ConversationTurn` context, not a fresh request.

**Scenario G — Vehicle capability unsupported.**
Reached from any command scenario at the L7 capability-check step: `supported: false` or `grantableToThisApp: false` → `[STOP]` → L3(Response Generator produces an honest `UNSUPPORTED_CAPABILITY` message, per Phase 0 §21's MVP requirement that this be a visible, demoed UX path, not hidden) → L1(Assistant Feedback UI surfaces this distinctly from a generic error).

**Scenario H — Command execution succeeds but verification fails.**
...→L7(command creation)→L8→L9→L7(VehicleCommandResult: reported success)→L7(VERIFY command auto-issued)→L7(State Manager compares desired vs. reported/verified state, Part 19)→**mismatch detected**→L7(State marked `Unknown` or flagged with discrepancy, error taxonomy `STATE_VERIFICATION_ERROR`)→L3(Response Generator produces a qualified response — e.g., "I set it to 22, but the car reports 24" — never a confidently wrong success message)→L2(TTS)→L1(UI reflects the discrepancy, not the originally-requested value, until reconciled).

**Scenario I — User speaks Urdu (script).**
L2(ASR, Urdu-script-capable model per Phase 0 §8/§10)→L2(LangID: UR-script)→L3(Normalization: pass-through, no Roman-UR transliteration needed)→ continues as Scenario A/B/etc. in Urdu, with Response Generator producing Urdu-script output and TTS using the corresponding voice.

**Scenario J — User mixes Urdu and English.**
L2(ASR: mixed-script raw output)→L2(LangID: MIXED, per-segment tagging)→L3(Normalization: Roman-UR fragments only are transliterated, per Part 15)→L3(SLM: code-switch semantic mapping performed here, per Phase 0 §10.3)→ continues as the relevant command/query scenario above.

---

## PART 19 — State Management

Six distinct state concepts, kept separate because each has a different producer and a different trust level:

| State | Producer | Meaning |
|---|---|---|
| **Desired State** | User request (post-policy) | What the user asked for, authorized, prior to execution |
| **Current State** | Last-known local cache (pre-command) | What L7 believed the value was *before* this command |
| **Reported State** | `VehicleCommandResult` from L8 | What the adapter/VHAL immediately claims happened |
| **Verified State** | A subsequent `VehicleEvent` or explicit `VERIFY` command confirming the property's actual value | What is independently confirmed after the fact |
| **Stale State** | Any of the above, past its TTL (Part 11) | Known-but-untrustworthy — must not be presented as current without qualification |
| **Unknown State** | No successful read yet, or verification never resolved | Explicitly distinct from "0" or any default value — never silently defaulted |

### Worked example (from the brief)
User requests 22°C. Command reports success (**Reported State: 22**). Vehicle later reports 24°C via event (**Verified State: 24**). The system represents this as a **discrepancy**, not as a silent overwrite of one value by the other: `VehicleState` retains both `reportedState` and `verifiedState` fields per property, with a `consistent: boolean` flag. UI and Response Generator always prefer `verifiedState` when both exist and disagree, and surface the disagreement rather than picking one silently (Scenario H). The discrepancy itself is logged as a `STATE_VERIFICATION_ERROR` for diagnostics, even though a user-facing response is still produced (Part 21's no-silent-failure invariant applies here too).

### State consistency model, summarized
```
VehicleState (per property) {
  desired        : value?           // present only if a command targeted this property this session
  current        : value            // last known-good, pre-command
  reported       : value?           // from most recent VehicleCommandResult
  verified       : value?           // from most recent independent VehicleEvent/VERIFY
  consistent     : boolean          // reported == verified, when both present
  freshness      : timestamp
  status         : FRESH | STALE | UNKNOWN
}
```

**DECIDED.**

---

## PART 20 — Event Architecture

**Approach chosen: reactive streams (Kotlin `Flow`), with an event bus pattern at the L7 Event Manager boundary, backed by structured subscription — not implemented yet, per the phase constraint, but the pattern is selected here because it directly matches the primitive already exposed by AAOS itself.**

Rationale: `CarPropertyManager` callbacks (Phase 0 §5, §6 — `subscribeToProperty(id): Flow<PropertyValue>` was already specified in the Phase 0 adapter interface) are inherently a push/callback model; wrapping them in Kotlin `Flow` at the `VehicleAdapter` boundary (L8) and re-publishing through an internal event bus at L7 (Event Manager) means the AAOS-native callback shape is preserved end-to-end rather than translated into a mismatched pattern (e.g., polling) partway through the stack. This avoids inventing an abstraction AAOS doesn't already provide, consistent with Phase 0 §5's guidance to "mirror their pattern rather than inventing a parallel one."

- **Event bus**: L7 Event Manager is the single internal publisher; L3 (context/response), L4 (memory updates), and L1 (UI) are subscribers — no direct L8→L1 or L8→L3 event delivery, everything passes through L7 so domain-level filtering/classification happens once.
- **Reactive streams**: `Flow` end-to-end from adapter to subscriber, matching Kotlin/Android idioms and Phase 0's own adapter interface shape.
- **Observers vs. subscriptions**: modeled as explicit `SUBSCRIBE`/`UNSUBSCRIBE` commands (Part 7) rather than implicit/automatic observation — every active subscription is a tracked, revocable resource, which matters for both battery/CPU budget (Part 25) and for avoiding subscription leaks across `ConversationSession` boundaries.
- **Event persistence**: only `VehicleEvent`s that feed memory or verification (Part 19) are persisted; high-frequency, low-significance events (e.g., rapid speed fluctuation) are transient/in-memory only, filtered at the Event Manager before reaching any persistence layer — persisting everything would conflict with the on-device storage footprint budget (Part 25).

**DECIDED** (pattern and ownership); concrete `Flow` operator choices are implementation detail deferred to the coding phase.

---

## PART 21 — Error Architecture

```
AI_ERROR                    — SLM failed to produce a usable Intent
ASR_ERROR                   — transcription failed/low-confidence
TTS_ERROR                   — synthesis/playback failure
RAG_ERROR                   — retrieval pipeline failure
VALIDATION_ERROR            — schema/shape check failed (L5)
POLICY_ERROR                — denied by policy rule (L6)
PERMISSION_ERROR            — denied due to grant state (L6/L7, maps to Android permission denial)
CAPABILITY_ERROR            — unsupported on this vehicle (L7)
VEHICLE_ERROR               — adapter/VHAL-level failure (L8/L9)
TIMEOUT                     — any stage exceeded its budget
STATE_VERIFICATION_ERROR    — reported/verified state mismatch (L7, Part 19)
```

### Propagation rule
Every error is caught at the layer boundary where it occurs, wrapped into one of the above canonical types with an internal (logged, technical) detail and a **separate** user-facing message template. The user-facing template is chosen by error *type*, not by exposing the internal detail — e.g., a `PERMISSION_ERROR` and a `CAPABILITY_ERROR` both surface to the user as some variant of "I can't do that on this vehicle," even though internally they are logged with different root causes (one is a grant-state denial, the other is a not-supported flag). This satisfies the brief's requirement to propagate without leaking technical details, while still preserving full diagnostic fidelity in logs. **DECIDED.**

No error type silently terminates a turn without producing *some* `AIResponse` — this is the same invariant stated in Part 8, restated here as an error-taxonomy-level rule: every one of the eleven types above has a defined, non-empty user-facing template.

---

## PART 22 — Offline Architecture

| Capability | Functional offline? | Basis |
|---|---|---|
| AI conversation | Yes | Local SLM runtime (Part 9, Phase 0 §9) |
| Voice (ASR/TTS) | Yes | sherpa-onnx-class local stack (Phase 0 §8) |
| RAG | Yes | Local corpus, local embeddings/index (Phase 0 §11) |
| Memory (conversation/user/vehicle) | Yes | Local structured storage (Part 13) |
| Vehicle interaction where local APIs are available | Yes | `CarService`/VHAL is local to the head unit, no network involved regardless of adapter (mock, AAOS, or real) |
| Command validation | Yes | L5/L6 logic is entirely local computation |
| State reading | Yes | L7 reads from local `VehicleState`, populated from local VHAL |

**Nothing in this system's core loop genuinely requires connectivity**, by design (Phase 0's "fully local" requirement, §Fully Local AI, is structurally satisfiable given the above). The only things that would ever need connectivity are explicitly **out of the current architecture's scope**: over-the-air model/corpus updates, telemetry/analytics upload (not currently specified as a requirement), and any future cloud-fallback path — none of which this design includes. If such features are added later, they must be additive and non-blocking (the system must remain fully functional with them absent), not load-bearing. **DECIDED.**

---

## PART 23 — Deployment Topology

```
DEVELOPMENT
Laptop → Android Studio → AAOS Emulator (x86_64 Automotive image) → FakeVehicleHardware (in-memory)
   Adapter in use: MockVehicleAdapter (pure Kotlin, no android.car) + AAOSVehicleAdapter (real android.car,
   pointed at emulator's real DefaultVehicleHal + FakeVehicleHardware)

RESEARCH
AAOS development build (locally built AOSP/emulator image, self-signed priv-app) → Mock/Simulated VHAL
   Purpose: exercising signature|privileged capabilities (e.g. HVAC write) in dev, via self-allowlisting —
   explicitly NOT representative of a locked commercial build (Phase 0 §14, §19)

FUTURE PRODUCTION
Real AAOS Vehicle → real IVehicleHardware (OEM-supplied, CAN/ECU-backed) → CarService → android.car
   Adapter in use: AAOSVehicleAdapter (same code as dev, new instance) for the non-privileged slice;
   OEMVehicleAdapter (OPEN — OEM DEPENDENT) only if/when a VIA/allowlisting relationship exists
```

### What changes between environments vs. what stays identical

**Stays identical:** L1–L7 entirely (Presentation through Vehicle Domain) — none of these layers know or care which environment they're running in. `AAOSVehicleAdapter`'s code is identical across Development, Research, and (for the non-privileged slice of) Production — Phase 0 §6 and §14 both establish this explicitly: "it will need zero rewriting for a real car, only new adapter instances." The `VehicleCapability`/`VehicleAdapter` contract (L8 interface) is identical everywhere.

**Changes between environments:** which `IVehicleHardware` backs the VHAL (fake in-memory vs. real CAN-connected); whether the app is self-signed/allowlisted (Research only, explicitly non-production) vs. normally distributed (Development/Production non-privileged slice) vs. formally OEM-allowlisted/VIA-designated (Production privileged slice, `OEMVehicleAdapter`); and, only in Production, whether the privileged capability slice is available at all — everything else in the capability registry degrades gracefully to `UNSUPPORTED_CAPABILITY` rather than the app behaving differently in kind.

**DECIDED** (topology and adapter reuse strategy); **OPEN — OEM DEPENDENT** (whether/when the Production privileged path is ever reachable, per Phase 0 §15).

---

## PART 24 — Plugin / Adapter Architecture

Replaceable providers, each behind a narrow interface owned by the layer that consumes it:

| Provider | Interface owner | Contract shape (illustrative, not final signatures) |
|---|---|---|
| **SLM** | L3 Local Model Runtime | `generate(prompt/context) → structured output`; framework-agnostic (llama.cpp / LiteRT-LM / future — Phase 0 §9, **OPEN — REQUIRES BENCHMARK**) |
| **ASR** | L2 Streaming ASR component | `audio stream → Transcription stream`; sherpa-onnx-class candidate (Phase 0 §8) |
| **TTS** | L2 TTS Engine component | `text + language → audio`; MMS-TTS candidate flagged CC-BY-NC (Phase 0 §17 — licensing caveat carried forward as a **hard constraint on provider choice for commercial deployment**, not just a footnote) |
| **Embeddings** | L4 Embedding Provider | `text → vector`; on-device model, **OPEN — REQUIRES BENCHMARK** |
| **Vector store** | L4 Vector Index | `insert/query(vector) → RetrievalResult`; local, embedded (no server) |
| **Retriever** | L4 Retriever | Composed of embedding provider + vector store + lexical index — itself swappable as a strategy (dense-only vs. hybrid) |
| **Vehicle adapter** | L8 (already specified, Phase 0 §6) | `VehicleAdapter` interface — `MockVehicleAdapter` / `AAOSVehicleAdapter` / future `OEMVehicleAdapter` / `OBD2VehicleAdapter` |

No implementation technology is selected here beyond what Phase 0 already established as a *candidate* — this document does not lock any of these; it only fixes the **interface boundary** each provider must satisfy, so provider swaps never require changes above their owning layer. **DECIDED** (interface ownership pattern); **OPEN — REQUIRES BENCHMARK** for every concrete provider choice, per Phase 0 §9/§20's explicit instruction to benchmark rather than assume.

---

## PART 25 — Performance Architecture

Budgets are stated as targets to design against, not as claims about current numbers — every concrete figure here is a placeholder to be replaced by real measurement, and is marked accordingly.

| Metric | Development-emulator budget (target, not measured) | Future automotive-hardware budget | Status |
|---|---|---|---|
| Wake-to-text (first partial) | Sub-second, perceived-responsive | Unknown until target SoC is known | **OPEN — REQUIRES BENCHMARK** |
| ASR latency (final transcript) | Near-real-time streaming | Same | **OPEN — REQUIRES BENCHMARK** |
| SLM first-token latency | Perceived-responsive on emulator CPU | Unknown — depends entirely on target NPU/CPU (Phase 0 §9 explicitly separates "emulator-compatible" from "production-performant") | **OPEN — REQUIRES BENCHMARK** |
| Complete response latency | Sum of above + TTS startup, kept low enough to avoid a dead-air feel | Same | **OPEN — REQUIRES BENCHMARK** |
| TTS startup latency | Streaming synthesis preferred over full-utterance generation | Same | **OPEN — REQUIRES BENCHMARK** |
| Tool execution latency (L5→L8 round trip) | Should be near-instant for reads; writes bounded by adapter/VHAL round trip | Real CAN-bus latency not observable on emulator at all (Phase 0 §13's explicit gap) | **OPEN — PLATFORM/OEM DEPENDENT** for the real-hardware number |
| Memory footprint | Bounded by dev-machine RAM, not representative | Bounded by actual head-unit RAM — unknown | **OPEN — REQUIRES BENCHMARK** |
| Storage footprint | Model + corpus + indices, dev-machine disk | Head-unit storage allocation — unknown | **OPEN — REQUIRES BENCHMARK** |
| CPU / GPU / NPU usage | Emulator CPU-only (Phase 0 §9 table) | Real target may have NPU acceleration unavailable in emulator | **OPEN — PLATFORM/OEM DEPENDENT** |
| Thermal behavior | Not observable on emulator at all | Real cabin thermal envelope — unknown | **OPEN — PLATFORM/OEM DEPENDENT** |

The explicit separation of "development benchmark" from "future automotive hardware benchmark" columns is itself the architectural decision here: no single number is treated as if it transfers from emulator to real hardware, because Phase 0 §13 already flags CAN-bus timing and real-hardware performance as genuinely unobservable in the current dev environment. **DECIDED** (the separation); all concrete values **OPEN.**

---

## PART 26 — Test Architecture

```
Unit Tests                — pure functions/classes, no Android dependency (domain model, validators, policy rules)
      ↓
Domain Tests               — L7 domain logic against MockVehicleAdapter (pure Kotlin, fast, no emulator needed)
      ↓
Agent Tests                 — L3 logic with the SLM mocked/stubbed to fixed outputs (deterministic Intent fixtures)
      ↓
Vehicle Adapter Tests       — AAOSVehicleAdapter against the emulator's FakeVehicleHardware, driven via the
                               Vhal-properties panel or programmatic property injection
      ↓
Mock VHAL Tests             — scripted property-value scenarios (capability present/absent, permission
                               denied, stale state) exercised through the real VHAL code path
      ↓
AAOS Emulator Tests          — full-stack integration on the emulator, including voice pipeline where feasible
      ↓
Future Real Vehicle Tests    — OPEN — OEM DEPENDENT; cannot be designed in detail without vehicle access
```

### What is testable without an LLM
Everything except the AI reasoning step itself: schema validation (L5), policy rules (L6), capability resolution (L7), command lifecycle (Part 8), state reconciliation (Part 19), event handling (Part 20), and error propagation (Part 21) are all deterministic and fully unit-testable with **fixed `Intent`/`ToolCall` fixtures standing in for whatever the SLM would have produced**. This is the core strategy for deterministic testing of an AI-powered system: the non-deterministic component (the SLM) is isolated to a single, narrow boundary (Part 9), and everything on either side of that boundary is tested independently of it — agent-quality testing (does the SLM produce the *right* `Intent` for a given utterance) is a separate evaluation track (Part 29's eval-dataset work) from system-correctness testing (does the system behave correctly *given* an `Intent`), and the two should never be conflated in a single test suite. **DECIDED.**

---

## PART 27 — Project Module / Package Architecture

The brief's proposed flat module list (`app/ core/ domain/ vehicle/ ai/ voice/ rag/ memory/ security/ safety/ ui/ testing/`) is close but under-specifies dependency direction, which is the actual risk (circular dependencies, domain leaking Android types). Revised structure, organized to make the Part 1 layer boundaries physically enforceable at the build-graph level:

```
:app                — thin entry point, DI wiring, nothing else
:ui                 — L1, depends on :agent (read-only surfaces) — never depends on :vehicle-integration directly
:voice              — L2, depends on :agent's turn API only
:agent              — L3 (conversation manager, context assembler, model runtime, planner, tool selector,
                       response generator) — depends on :tooling, :memory, :rag; never depends on :vehicle-integration
:rag                — L4 knowledge half — depends on :domain (for capability-category metadata tagging) only
:memory             — L4 memory half — depends on :domain (for VehicleMemory shape) only
:tooling             — L5 — depends on :domain (capability registry, for schema validation) only
:safety             — L6 — depends on :domain only; nothing depends on :safety except :tooling/:domain callers
                       and :vehicle-domain's command-creation path
:domain             — L7 canonical domain model (Vehicle, VehicleCapability, VehicleCommand, etc.) —
                       pure Kotlin, zero Android dependency, zero dependency on any layer above it
:vehicle-integration — L8 (VehicleAdapter + Mock/AAOS/OEM implementations) — depends on :domain (implements
                       its adapter interface); this is the ONLY module allowed to depend on android.car
:testing            — test fixtures/utilities shared across modules — depends on :domain, nothing else
                       production-facing
```

### Dependency direction rule (enforced structurally, not by convention)
`:domain` depends on nothing else in this project. Every other module depends on `:domain`, directly or transitively, but `:domain` never depends back. `:vehicle-integration` is the sole holder of any `android.car`/AAOS import — this physically enforces the Part 5 claim that "nothing above L7 ever branches on vehicle make/model": if `:agent` or `:ui` tried to import an AAOS type, it would be a build-graph violation, not just a code-review catch. This is a stronger form of the brief's own requirement ("the domain layer should not depend on Android-specific implementations unnecessarily") — here it's not "unnecessarily," it's "at all." **DECIDED.**

No circular dependencies exist in the above graph — every arrow points toward `:domain`, never away from it, and `:agent`/`:ui`/`:voice` never depend on `:vehicle-integration`.

---

## PART 28 — Architectural Decision Records

ADRs to formally create, each corresponding to a decision already justified above:

- **ADR-001** — Why AAOS is the primary target (Phase 0 §1, §4)
- **ADR-002** — Why the Vehicle Abstraction Layer exists, and why capabilities (not raw properties) are the primary unit (Part 5)
- **ADR-003** — Why the LLM never directly executes vehicle commands; the `Intent`/`ToolCall` boundary (Part 9, Part 17)
- **ADR-004** — Why live vehicle state is separated from RAG, and the Router pattern (Part 12)
- **ADR-005** — Why local/on-device inference is a hard requirement, not a preference (Part 22)
- **ADR-006** — Why provider interfaces are used for SLM/ASR/TTS/embeddings/vector store/vehicle adapter (Part 24)
- **ADR-007** — Why the system is designed for OEM-specific adapters rather than a single universal integration (Part 5, Part 23)
- **ADR-008** *(new)* — Why `SAFETY_CRITICAL` operations have no corresponding tool entry at all, rather than being policy-denied (Part 16)
- **ADR-009** *(new)* — Why Roman Urdu normalization is a separate pipeline stage from both ASR and SLM intent extraction (Part 15)
- **ADR-010** *(new)* — Why the domain module (`:domain`) has zero Android dependency and why `:vehicle-integration` is the sole AAOS-dependent module (Part 27)
- **ADR-011** *(new)* — Why state is modeled as desired/current/reported/verified rather than a single "current value" (Part 19)

---

## PART 29 — Research Questions

Genuine open research directions, distinguished from generic software features that merely need engineering:

- **Roman Urdu normalization / code-switch ASR-to-text mapping** — no dedicated public checkpoint exists (Phase 0 §8, §10); this is real, unsolved, and potentially open-source-worthy in its own right, independent of this project.
- **Compact SLM tool-calling accuracy under code-switched, terse, in-car phrasing** — general chat-quality benchmarks (Phase 0 §9) don't measure the thing that actually matters here; a dedicated eval set (Phase 0 §10.4, §20) is a prerequisite research artifact, not a nice-to-have.
- **Vehicle-context-aware RAG** — whether/how injecting live vehicle state as retrieval-time metadata filtering (e.g., only surface knowledge-base entries relevant to capabilities this vehicle actually has) measurably improves answer relevance, versus a flat corpus.
- **Command verification under partial/ambiguous VHAL feedback** — how the State Manager (Part 19) should behave when `VERIFY` times out versus explicitly fails versus returns a value close-but-not-equal to `reported` (float precision, unit mismatch) — a genuine open design/empirical question, not just an engineering task.
- **Local automotive voice AI latency under real cabin acoustic conditions** — the gap between emulator-measured and real-hardware-measured latency (Part 25) is itself worth characterizing, not just working around.
- **Privacy-preserving automotive assistants** — what, if anything, beyond local-only inference and at-rest encryption (Part 17, Phase 0 §18) is needed for a defensible privacy posture, given the sensitivity of driving-pattern data.
- **Capability-aware agents** — whether/how exposing the capability registry's shape (not just presence/absence) to the SLM's context (Part 10) measurably improves the agent's ability to proactively explain `UNSUPPORTED_CAPABILITY` situations, versus a flat allow/deny signal.

**Not** treated as research questions (these are engineering, already resolved in shape above): event bus implementation choice (Part 20), module boundary enforcement (Part 27), error taxonomy propagation (Part 21) — these have a determined answer already, they just need building.

---

## PART 30 — Final System Design Summary

**A. Canonical architecture** — Part 1 (9-layer spine, context/inference folded into L3, single L6 policy chokepoint).
**B. Component architecture** — Part 2.
**C. Domain model** — Part 3 (with explicit rejected-entity rationale).
**D. Vehicle capability model** — Part 5 (registry, discovery, availability vs. grantability distinction).
**E. AI agent architecture** — Part 9 (`Intent`/`ToolCall` as the hard, structurally-enforced boundary).
**F. Voice architecture** — Part 14 + Part 15 (Urdu/Roman-Urdu/code-switch handling).
**G. RAG architecture** — Part 12 (Router pattern; RAG-vs-state-vs-memory separation as a hard rule).
**H. Memory architecture** — Part 13 (no vectors for exact data).
**I. Safety architecture** — Part 16 (`SAFETY_CRITICAL` has no tool entry; fail-closed capability check).
**J. Security architecture** — Part 17 (trust boundaries; every `Intent` treated as untrusted).
**K. Deployment architecture** — Part 23 (adapter code reuse across Dev/Research/Production).
**L. Data flow diagrams** — Part 18 (ten scenarios, A–J).
**M. State model** — Part 19 (desired/current/reported/verified/stale/unknown).
**N. Error model** — Part 21 (eleven canonical types, user-facing template separation).
**O. Test architecture** — Part 26 (deterministic-vs-agent-quality test isolation).
**P. Module/package architecture** — Part 27 (`:domain` as the zero-dependency core; `:vehicle-integration` as sole AAOS-dependent module).
**Q. ADR list** — Part 28 (eleven ADRs, seven carried from Phase 0, four new).
**R. Research questions** — Part 29.

---

## SYSTEM DESIGN STATUS

### DECIDED
- 9-layer canonical architecture with L3-internal context/inference and a single L6 policy chokepoint (Part 1)
- `VehicleCapability` schema (`protectionLevel`, `grantableToThisApp`, `source`) and `VehicleAdapter` contract, carried from Phase 0 (Part 2, 5, 24)
- Capability discovery/availability model and the fail-closed rule for unknown grant state (Part 5, 16)
- Internal domain identifier scheme for properties, independent of AAOS/vendor IDs (Part 6)
- Command model fields and immutable `authorization` linkage (Part 7)
- No-silent-failure invariant across the command lifecycle and error taxonomy (Part 8, 21)
- Strict LLM/deterministic boundary: `Intent`/`ToolCall` as untrusted, structurally-validated data (Part 9, 17)
- Context Assembly pipeline shape (coarse sketch → selective query → relevance filter → budget trim) (Part 10)
- RAG-vs-live-state-vs-memory separation via a Router (Part 12)
- No-vectors-for-exact-data rule (Part 13)
- Roman Urdu normalization placed before the SLM; code-switch resolution placed inside the SLM (Part 15)
- `SAFETY_CRITICAL` operations excluded at the tool-catalog level, not the policy-decision level (Part 16)
- Security trust-boundary model and threat mitigations (Part 17)
- State model with desired/current/reported/verified/stale/unknown (Part 19)
- Reactive-streams/event-bus pattern for vehicle events, matching `CarPropertyManager`'s native shape (Part 20)
- Fully-local functional scope for the core loop; connectivity is non-load-bearing if ever added (Part 22)
- Adapter code reuse strategy across Development/Research/Production (Part 23)
- Deterministic-vs-agent-quality test isolation strategy (Part 26)
- `:domain`-as-zero-Android-dependency module graph, `:vehicle-integration` as sole AAOS-dependent module (Part 27)

### OPEN — REQUIRES BENCHMARK
- Capability registry refresh/TTL policy (Part 5)
- Coarse-intent-sketch accuracy: rule-based vs. tiny classifier (Part 10)
- All concrete latency/footprint/thermal figures (Part 25)
- SLM framework choice among llama.cpp/LiteRT-LM/others (Phase 0 §9, Part 24)
- Embedding provider and hybrid-retrieval tuning (Part 12, 24)
- VAD/ASR confidence thresholds for noisy-cabin conditions (Part 14)

### OEM DEPENDENT
- Vendor property mapping table for `source: vendor` capabilities (Part 6)
- `OEMVehicleAdapter` implementation, and whether/when it's ever reachable (Part 5, 8, 23)
- Real-vehicle performance figures (latency, thermal) — unobservable pre-hardware (Part 25)
- Future Real Vehicle test phase design (Part 26)
- Whether the `signature|privileged`/VIA production path is ever pursued (Phase 0 §15, Part 16, 23)

### RESEARCH
- Roman Urdu normalization modeling (no existing checkpoint) (Part 15, 29)
- Code-switch tool-calling accuracy evaluation methodology (Part 29)
- Vehicle-context-aware RAG relevance impact (Part 29)
- Command-verification behavior under ambiguous VHAL feedback (Part 19, 29)
- Real-cabin acoustic latency characterization (Part 25, 29)
- Privacy posture beyond local-inference-plus-encryption baseline (Part 17, 29)
- Capability-registry-shape-in-context impact on proactive `UNSUPPORTED_CAPABILITY` explanation quality (Part 10, 29)

### NEXT DESIGN PHASE

**Recommendation: Phase 0.3 — Interface & Schema Specification**, still system design, not implementation. This phase should:
1. Write out the actual Kotlin-agnostic interface signatures (method names, parameter shapes, return types as pseudocode/IDL, not real code) for every provider boundary fixed in Part 24 and every cross-layer contract fixed in Part 1's table — this is the step that makes Phase 1 implementation mechanical rather than another design exercise.
2. Finalize the JSON schema for every `Tool` in the initial L5 catalog (the concrete MVP tool set: HVAC temperature read/write-simulated, speed/gear read, media playback control — per Phase 0 §21's MVP scope), since Part 7's `VehicleCommand` shape depends on these being concrete.
3. Produce the initial `REPOSITORY_RESEARCH.md` and begin the Urdu/Roman-Urdu/code-switch evaluation dataset (Phase 0 §20's flagged prerequisite, and this document's Part 29) — both are non-blocking to run in parallel with Phase 0.3's interface work, not sequenced after it.

Implementation (Phase 1) is **not** recommended to start until Phase 0.3's interface specifications exist — the architecture here defines boundaries and responsibilities precisely, but not yet the exact call shapes across them, and starting Kotlin classes before that would re-introduce exactly the ambiguity this phase was meant to eliminate.
