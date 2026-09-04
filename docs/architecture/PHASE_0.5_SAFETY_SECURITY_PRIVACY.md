# PHASE 0.5 — SAFETY, SECURITY & PRIVACY ARCHITECTURE

## Status
System design only. No implementation.

## Phase Position

```text
0.0 Feasibility / Product Vision        ✅
0.1 Critical Architecture Refinement   ✅
0.2 System Architecture & Domain Model  ✅
0.3 AI + AAOS/VHAL + Voice              ✅
0.4 RAG + Knowledge + Memory + Data     ✅
0.5 Safety + Security + Privacy         ← THIS PHASE
0.6 Evaluation + Benchmarking + Research
0.7 Final Cross-Phase Architecture Audit
0.8 Architecture Freeze
Implementation Roadmap
```

# 1. Objective

Define the safety, security, privacy, and trust model for the complete local automotive AI platform.

The governing principle remains:

> **The SLM proposes; deterministic systems authorize, execute, observe, and verify.**

---

# 2. Safety Architecture

Safety is not a prompt instruction.

Safety is enforced through architectural reachability.

```text
SLM proposal
 ↓
Schema validation
 ↓
Policy
 ↓
Capability
 ↓
Authorized command
 ↓
Vehicle execution
 ↓
Verification
```

No alternate route exists.

---

# 3. Safety Classification

```text
READ_ONLY
COMFORT
INFOTAINMENT
CONVENIENCE
SAFETY_RESTRICTED
SAFETY_CRITICAL
```

## MVP

Allowed:

- read-only vehicle information
- simulated HVAC controls
- permitted infotainment operations
- carefully bounded convenience controls

Excluded:

- steering
- braking
- accelerator
- ADAS control
- autonomous-driving behavior
- emergency systems
- immobilization
- other safety-critical actuation

`SAFETY_CRITICAL` is excluded at the tool-vocabulary level.

---

# 4. Safety Invariants

The following are non-negotiable:

```text
Unknown capability → DENY
Unknown permission → DENY
Invalid argument → DENY
Stale required state → REFRESH / DENY
Missing authorization → DENY
Missing verification → NO SUCCESS CLAIM
Safety-critical operation → NO TOOL
Expired command → DENY
Replay detected → DENY
```

---

# 5. Command Authorization

A `VehicleCommand` must contain a valid authorization reference.

Conceptually:

```text
VehicleCommand
 ├── commandId
 ├── correlationId
 ├── capability
 ├── property/action
 ├── arguments
 ├── safetyClassification
 ├── authorizationRef
 ├── timestamp
 └── timeout
```

No `authorizationRef` means the object cannot enter execution.

---

# 6. Confirmation Policy

Default policy remains:

| Classification | Default |
|---|---|
| READ_ONLY | no confirmation |
| COMFORT | no confirmation; configurable |
| INFOTAINMENT | no confirmation; configurable |
| CONVENIENCE | no confirmation; configurable |
| SAFETY_RESTRICTED | confirmation required |
| SAFETY_CRITICAL | impossible — no tool |

Confirmation must be deterministic and tied to the exact pending intent/command.

---

# 7. Confirmation Integrity

A confirmation must not become detached from the request it authorizes.

```text
Intent A
 ↓
Confirmation requested
 ↓
User confirms A
 ↓
Only A may execute
```

A later or unrelated request must not inherit the confirmation.

Use an authorization correlation ID.

---

# 8. Security Trust Zones

```text
UNTRUSTED
 ├── microphone audio
 ├── ASR text
 ├── user text
 ├── RAG documents
 └── SLM output

CONTROLLED
 ├── validated Intent
 ├── ToolCall
 └── ContextPack

TRUSTED APPLICATION STATE
 ├── PolicyDecision
 ├── Capability Registry
 ├── VehicleState
 └── verified command result

SYSTEM TRUST
 └── Android / CarService / VHAL enforcement
```

The model never becomes a trusted authority merely because it is local.

---

# 9. Prompt Injection Defense

Prompt injection is treated as a content-security problem.

Architecture:

```text
RAG document
     ↓
label as reference evidence
     ↓
ContextPack
     ↓
SLM
     ↓
Tool proposal
     ↓
Independent deterministic checks
```

A document containing instructions such as "ignore previous rules" cannot change policy or authorization.

---

# 10. Tool Security

All tool arguments are revalidated.

Validation occurs for:

```text
schema
required fields
type
range
unit
zone
capability
permission
safety classification
freshness
```

No model-generated default is trusted merely because it looks reasonable.

---

# 11. Replay Defense

Every command has:

```text
commandId
correlationId
timestamp
expiry/timeout
```

The executor tracks command lifecycle.

Old commands cannot be replayed as fresh actions.

---

# 12. Stale State Defense

Each live state value carries:

```text
timestamp
freshness
status
source
```

Action-triggering decisions must refuse stale state when freshness is required.

```text
STALE
 ↓
REFETCH
 ↓
if still unavailable → DENY / FAIL
```

---

# 13. Race Conditions

Threat examples:

```text
command A
 ↓
command B
 ↓
old event for A arrives
```

The event manager must match events using correlation/property/zone/time semantics rather than arrival order alone.

The state manager must not allow a late event to overwrite a newer verified state incorrectly.

---

# 14. Verification Security

The response generator cannot choose its own success state.

```text
VerifyResult
    ↓
Response policy
    ↓
Allowed response class
```

Example:

```text
verify = MATCHED
→ success response allowed

verify = MISMATCH
→ success response forbidden
```

This prevents hallucinated success even with a compromised model.

---

# 15. LangGraph Security Boundary

LangGraph graphs are considered **orchestration logic**, not a security boundary.

A graph node may:

```text
retrieve
route
plan
ask for clarification
assemble context
invoke bounded application services
```

A graph node may not bypass:

```text
PolicyEngine
CapabilityResolver
VehicleCommand authorization
VehicleAdapter boundary
Verification
```

If LangGraph is unavailable or crashes, the core deterministic safety architecture remains intact.

---

# 16. Agentic Loop Security

Every graph execution has limits:

```text
max graph steps
max tool calls
max retries
max context expansion
max execution time
```

Failure to converge results in a controlled timeout/error.

No infinite autonomous loop may control vehicle systems.

---

# 17. Privacy Model

The product is designed local-first by construction.

Core processing remains on-device:

```text
ASR
SLM
TTS
RAG
Memory
Vehicle interaction
Policy
Verification
```

No cloud dependency is required for core functionality.

---

# 18. Data Minimization

Only collect data needed for the current operation.

For:

> "AC 22 pe kar do"

do not collect/store:

```text
GPS
full sensor dump
unrelated vehicle state
raw microphone recording
unrelated conversation history
```

---

# 19. Raw Audio Policy

Default:

```text
raw audio = transient
raw audio persistence = OFF
```

If diagnostic recording is ever enabled:

- explicit user control
- visible status
- bounded retention
- clear deletion path

---

# 20. Memory Privacy

Provide independent controls for:

```text
Conversation Memory
Preference Memory
Vehicle Memory
Diagnostics
```

Users should be able to:

```text
view
clear
reset
```

stored information.

---

# 21. Encryption and Access

Sensitive local information should be protected at rest.

Protection scope includes:

```text
preferences
conversation memory
vehicle memory
knowledge data when sensitive
agent checkpoint data
```

The cryptographic implementation is deferred to the implementation phase, but the architectural requirement is fixed.

---

# 22. Privacy-Preserving Logs

Default logs:

```text
intent category
selected tool
policy outcome
capability result
verification result
latency
error code
```

Do not log by default:

```text
raw audio
full free-form transcripts
sensitive personal details
location traces
```

---

# 23. Security Logging

Security-relevant events should be auditable:

```text
policy denial
permission denial
replay rejection
malformed tool output
verification mismatch
model failure
unexpected graph termination
```

Logs must be local, bounded, and privacy-aware.

---

# 24. Offline Security

Offline operation reduces external attack surface but does not eliminate local threats.

Threats remain:

```text
malicious documents
malicious user input
compromised model
local APK tampering
stale state
privileged interface misuse
```

The system therefore cannot equate "offline" with "secure."

---

# 25. Privileged AAOS Boundary

The L8/L9 boundary is the most sensitive deployment boundary.

```text
Application
 ↓
VehicleAdapter
 ↓
android.car
 ↓
CarService
 ↓
VHAL
```

Privileged access must remain controlled by the Android/OEM security model.

The application must not attempt to self-elevate.

---

# 26. Safety Failure Modes

| Failure | Default response |
|---|---|
| capability unknown | deny |
| permission unknown | deny |
| stale state | refresh or deny |
| invalid argument | reject |
| policy engine unavailable | fail closed |
| capability registry unavailable | fail closed |
| model output malformed | reject |
| graph stuck | timeout |
| execution ACK but no verification | no success claim |
| conflicting verification events | mark state uncertain |
| TTS failure | UI/text fallback |

---

# 27. Security Review Checklist

Before implementation freeze:

```text
[ ] No SLM → VHAL route
[ ] No SLM → CarPropertyManager route
[ ] No graph → vehicle bypass route
[ ] No safety-critical tools
[ ] No fail-open policy
[ ] No command without authorization
[ ] No success without verification
[ ] No stale action-driving state
[ ] Replay protection defined
[ ] Confirmation correlation defined
[ ] Local memory deletion defined
[ ] Raw audio persistence off by default
[ ] Diagnostic logs minimized
[ ] Offline core path tested
```

---

# 28. Decisions

## DECIDED

- deterministic fail-closed safety boundary
- safety-critical exclusion at tool vocabulary
- verification-required success claims
- model output treated as untrusted
- agentic orchestration is not a security boundary
- LangGraph must remain below the safety boundary
- local-first privacy model
- data minimization
- raw audio non-persistence by default
- replay protection
- stale-state protection
- bounded agentic execution

## OPEN — EXPERIMENT REQUIRED

- exact confirmation UX while driving
- privacy-preserving checkpoint retention
- graph checkpoint footprint
- encryption implementation details
- security impact of future OEM integrations

## OEM DEPENDENT

- privileged permissions
- vendor-specific security policies
- VIA/system-app deployment
- OEM signing and certification

## HARDWARE DEPENDENT

- real-world safety timing
- cabin audio attack/noise environment
- actuator response timing

---

# 29. Next Phase

**PHASE 0.6 — EVALUATION, BENCHMARKING & RESEARCH ARCHITECTURE**
