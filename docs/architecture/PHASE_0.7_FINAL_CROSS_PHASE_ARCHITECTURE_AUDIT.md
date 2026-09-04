# PHASE 0.7 — FINAL CROSS-PHASE ARCHITECTURE AUDIT

## Status
System design only. No implementation.

# 1. Objective

Audit Phases 0.0 through 0.6 as one architecture.

The audit must identify:

- contradictions
- duplicated responsibilities
- missing interfaces
- safety gaps
- unrealistic assumptions
- unnecessary components
- unbounded agentic behavior
- model/runtime lock-in
- data ownership conflicts
- AAOS boundary violations
- unresolved deployment assumptions

No architecture is frozen until the audit is complete.

---

# 2. Phase Map

```text
0.0 Feasibility / Product Vision
        ↓
0.1 Critical Architecture Refinement
        ↓
0.2 System Architecture & Domain Model
        ↓
0.3 AI + AAOS/VHAL + Voice
        ↓
0.4 RAG + Knowledge + Memory + Data
        ↓
0.5 Safety + Security + Privacy
        ↓
0.6 Evaluation + Benchmarking + Research
        ↓
0.7 THIS AUDIT
        ↓
0.8 Architecture Freeze
```

---

# 3. Canonical Architecture Audit

## L1 Presentation

Must not know:

```text
VHAL
CarPropertyManager
SLM internals
RAG indexes
OEM properties
```

## L2 Interaction

Must not:

```text
choose vehicle commands
invoke policy
access VHAL directly
```

## L3 Agent

May:

```text
interpret language
assemble context
plan
select tools
generate responses
run bounded LangGraph workflows
```

Must not:

```text
authorize
execute vehicle commands
verify vehicle state directly
```

## L4 Knowledge & Memory

Must not become a second vehicle-truth authority.

## L5 Tool

Owns tool schemas and validation, not execution.

## L6 Policy

Owns authorization and safety.

## L7 Vehicle Domain

Owns domain truth and state.

## L8 Integration

Owns AAOS/VHAL/OEM knowledge.

## L9 Platform

External Android/AAOS/OEM substrate.

---

# 4. Agentic Architecture Audit

LangGraph is included for agentic and RAG orchestration.

Audit rules:

```text
LangGraph must remain replaceable.
LangGraph must not own safety.
LangGraph must not own vehicle truth.
LangGraph must not directly call CarPropertyManager.
Graph loops must be bounded.
Graph state must not replace domain state.
```

Any violation is an architecture blocker.

---

# 5. RAG Audit

Verify:

```text
RAG ≠ vehicle state
RAG ≠ memory
RAG ≠ permissions
RAG ≠ capability authority
```

Every RAG retrieval must be traceable to:

```text
query
filters
retrieved chunks
ranking
final evidence
```

---

# 6. Memory Audit

Verify each store's ownership:

```text
Conversation
Preference
Vehicle Memory
Knowledge
Agent checkpoints
```

No duplicated truth.

Current capability must always outrank cached vehicle memory.

---

# 7. Model Audit

Verify that no layer above the provider interface depends on:

```text
specific SLM
specific ASR
specific TTS
specific embedding framework
specific inference runtime
```

Provider swaps must not alter domain architecture.

---

# 8. Voice Audit

Verify:

```text
ASR → language metadata → normalization → SLM
```

Do not move semantic normalization into AAOS integration.

Ensure barge-in does not imply command cancellation.

---

# 9. AAOS Audit

Only the integration layer may know:

```text
android.car
CarPropertyManager
VHAL IDs
OEM properties
Android permission implementation
```

No leakage above L8.

---

# 10. Safety Audit

Mandatory invariants:

```text
No safety-critical tools
No fail-open policy
No command without authorization
No stale state for critical decisions
No success without verification
No graph bypass
```

---

# 11. Offline Audit

Confirm the core path requires no network:

```text
ASR
SLM
RAG
Memory
Tool execution
Vehicle interaction
Verification
TTS
LangGraph workflows
```

If any core function secretly requires remote infrastructure, architecture is not frozen.

---

# 12. Privacy Audit

Verify:

```text
raw audio not persistent by default
logs minimized
memory deletable
sensitive data encrypted at rest
network not required
user transparency exists
```

---

# 13. Data Flow Audit

Every user turn must have a traceable path:

```text
input
 → normalized input
 → intent
 → context
 → tool proposal
 → validation
 → policy
 → capability
 → command
 → execution
 → observation
 → verification
 → response
```

Every stage must have defined failure behavior.

---

# 14. State Authority Audit

Authority order:

```text
verified live state
> current live state
> current capability registry
> current permission state
> structured preference
> vehicle memory
> RAG knowledge
> SLM inference
```

No subsystem may silently invert this hierarchy.

---

# 15. Error Taxonomy Audit

Verify canonical mappings exist for:

```text
ASR_ERROR
AI_ERROR / MODEL_FAILURE
VALIDATION_ERROR
POLICY_ERROR
PERMISSION_ERROR
CAPABILITY_ERROR
VEHICLE_ERROR
TIMEOUT
STATE_VERIFICATION_ERROR
RAG_ERROR
TTS_ERROR
AMBIGUOUS_REQUEST
```

Every failure must produce a user-facing response or explicit recovery state.

---

# 16. Performance Audit

Ensure all performance claims are labeled:

```text
TARGET — NOT MEASURED
```

until benchmark evidence exists.

Do not transfer:

```text
emulator CPU numbers
→ automotive SoC claims
```

---

# 17. Real-Vehicle Audit

Explicitly mark what remains unverifiable without hardware:

```text
CAN latency
ECU behavior
thermal behavior
real cabin acoustics
production permissions
OEM vendor properties
production safety validation
```

---

# 18. Scope Audit

MVP must remain small.

Required MVP:

```text
AAOS Emulator
Fake VHAL
MockVehicleAdapter
AAOSVehicleAdapter
local SLM
English/Urdu voice
Roman Urdu text
small tool catalog
RAG
structured memory
verification
policy
observability
```

Excluded from MVP:

```text
ADAS
steering
braking
accelerator
vendor-specific features
full production OEM integration
unvalidated full Roman-Urdu speech robustness
```

---

# 19. Architecture Smell Detection

The following are freeze blockers:

```text
LLM directly calling a vehicle API
RAG used as live-state source
vector memory used for fixed-schema preferences without justification
LangGraph inside :domain
AAOS imports inside :domain
permission logic inside the SLM
success response before verification
unbounded agent loops
network-required core runtime
one generic error for every failure
```

---

# 20. Cross-Phase Decision Ledger

Each major decision should have:

```text
Decision ID
Phase introduced
Current owner
Status
Evidence
Affected modules
Open dependencies
```

Suggested IDs:

```text
ADR-001 AAOS target
ADR-002 Vehicle abstraction
ADR-003 SLM/deterministic boundary
ADR-004 State/RAG/memory separation
ADR-005 Fully local runtime
ADR-006 Provider abstraction
ADR-007 OEM adapter strategy
ADR-008 Safety-critical exclusion
ADR-009 Roman Urdu normalization
ADR-010 Android-free domain
ADR-011 Desired/current/reported/verified state
ADR-012 LangGraph orchestration boundary
ADR-013 Agentic loop limits
ADR-014 Structured memory separation
```

---

# 21. Audit Outcomes

Every finding must be classified:

```text
NO ISSUE
MINOR DOCUMENTATION FIX
DESIGN CLARIFICATION
EXPERIMENT REQUIRED
MODEL BENCHMARK REQUIRED
DATA REQUIRED
AAOS DEPENDENT
OEM DEPENDENT
HARDWARE DEPENDENT
ARCHITECTURE BLOCKER
```

---

# 22. Architecture Audit Gate

The project may proceed to 0.8 only when:

```text
No unresolved architecture blockers
No silent contradictions
All external dependencies classified
All critical interfaces identified
All safety invariants testable
All research claims measurable
All model choices still replaceable
LangGraph boundary explicitly documented
```

---

# 23. Decision

**PHASE 0.7 does not redesign the system.**

It validates that the architecture accumulated across 0.0–0.6 is internally coherent.

Any proposed structural change must be entered as:

```text
REQUIRES ARCHITECTURE REVIEW
```

with:

```text
problem
reason
impact
migration requirement
```

---

# 24. Next Phase

**PHASE 0.8 — ARCHITECTURE FREEZE**
