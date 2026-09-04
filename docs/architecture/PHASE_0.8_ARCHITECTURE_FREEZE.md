# PHASE 0.8 — ARCHITECTURE FREEZE

## Status
Final system-design gate before the Implementation Roadmap.

# 1. Purpose

Freeze the architecture so implementation no longer requires architectural invention.

After this phase:

> **Implementation may choose concrete technologies and write code, but it may not silently change system boundaries.**

---

# 2. Freeze Scope

Freeze:

```text
layer boundaries
component responsibilities
domain model
provider boundaries
agent boundary
tool protocol
capability model
context architecture
RAG architecture
memory architecture
LangGraph boundary
voice architecture
safety boundary
security model
privacy model
verification model
AAOS integration boundary
test/evaluation architecture
```

Do not freeze concrete model names unless 0.6 benchmarking has already justified them.

---

# 3. Frozen Canonical Architecture

```text
L1 Presentation
      ↓
L2 Interaction
      ↓
L3 Agent / Conversation
      │
      ├── LocalModelProvider
      ├── Context Assembler
      └── LangGraph Agent Orchestrator
      ↓
L4 Knowledge & Memory
      │
      ├── RAG
      ├── Conversation Memory
      ├── Preference Memory
      └── Vehicle Memory
      ↓
L5 Tool / Action
      ↓
L6 Policy & Safety
      ↓
L7 Vehicle Domain
      ↓
L8 Vehicle Integration
      ↓
L9 AAOS / VHAL / OEM
```

Observe → Verify returns results back into the agent response path.

---

# 4. Frozen LangGraph Boundary

LangGraph is part of the architecture for:

```text
agentic workflows
RAG orchestration
multi-source context planning
bounded multi-step reasoning
clarification flows
workflow state management
```

LangGraph does **not** own:

```text
vehicle truth
policy
authorization
VHAL access
Android permission enforcement
verification truth
```

The graph interacts only through application-owned interfaces.

```text
LangGraph
    ↓
AgentGraphPort
    ↓
Application Services
```

No LangGraph type crosses into `:domain`.

---

# 5. Runtime Caveat

LangGraph is architecturally selected as the agentic orchestration framework, but its direct production deployment inside the AAOS application is not frozen until measured.

Therefore the architecture freezes:

```text
AgentGraphPort
```

rather than:

```text
LangGraph implementation everywhere
```

The implementation may use:

```text
LangGraph
```

if 0.6 experiments demonstrate acceptable Android/ARM64/on-device behavior.

Otherwise an equivalent graph executor may implement the same port without altering domain, safety, RAG, or agent contracts.

---

# 6. Frozen RAG Architecture

```text
Query
 ↓
Route
 ↓
Hybrid retrieval
 ↓
Rerank
 ↓
Evidence
 ↓
ContextPack
 ↓
SLM
```

RAG never becomes vehicle truth.

---

# 7. Frozen Memory Architecture

```text
Conversation Memory
Preference Memory
Vehicle Memory
Knowledge Base
Agent Checkpoints
```

These remain logically distinct.

---

# 8. Frozen Safety Architecture

```text
SLM proposal
 ↓
Validate
 ↓
Policy
 ↓
Capability
 ↓
Authorize
 ↓
Execute
 ↓
Observe
 ↓
Verify
 ↓
Respond
```

No shortcut may be introduced during implementation.

---

# 9. Frozen Vehicle Architecture

Only L8 knows AAOS details.

```text
:domain
    ↓
VehicleAdapter
    ↓
AAOSVehicleAdapter
    ↓
android.car
```

Vendor-specific knowledge stays inside OEM adapters/integration.

---

# 10. Frozen Language Architecture

```text
ASR
 ↓
Language Identification
 ↓
Normalization
 ↓
SLM
```

Code-switch semantic interpretation remains an SLM task.

Roman Urdu normalization remains a dedicated component.

---

# 11. Frozen State Architecture

Every relevant property may expose:

```text
desired
current
reported
verified
freshness
status
```

Success is only valid after deterministic verification.

---

# 12. Frozen Error Architecture

The canonical error taxonomy remains stable.

User-facing language templates may evolve independently.

---

# 13. Frozen Offline Architecture

Core runtime remains:

```text
local ASR
local SLM
local RAG
local memory
local agentic orchestration
local vehicle interface
local verification
local TTS
```

Network use is non-load-bearing and limited to optional update mechanisms.

---

# 14. Architecture Freeze Checklist

```text
[ ] Phase 0.0 reviewed
[ ] Phase 0.1 reviewed
[ ] Phase 0.2 reviewed
[ ] Phase 0.3 reviewed
[ ] Phase 0.4 reviewed
[ ] Phase 0.5 reviewed
[ ] Phase 0.6 reviewed
[ ] Phase 0.7 audit passed
[ ] Domain model frozen
[ ] Tool schema frozen
[ ] Capability model frozen
[ ] Policy boundary frozen
[ ] Verification model frozen
[ ] RAG architecture frozen
[ ] Memory architecture frozen
[ ] LangGraph boundary frozen
[ ] Voice pipeline frozen
[ ] AAOS boundary frozen
[ ] Offline requirement frozen
[ ] Privacy baseline frozen
[ ] Evaluation plan frozen
```

---

# 15. Allowed Changes After Freeze

Changes are still possible, but only through an Architecture Change Record (ACR).

Required:

```text
change
reason
problem with frozen architecture
impact
migration
risk
validation
```

A library upgrade is not automatically an architecture change.

Changing a boundary is.

---

# 16. Architecture Freeze Deliverables

The following must exist after 0.8:

```text
ARCHITECTURE_BASELINE.md
DOMAIN_MODEL.md
TOOL_PROTOCOL.md
CAPABILITY_MODEL.md
CONTEXT_MODEL.md
RAG_ARCHITECTURE.md
MEMORY_ARCHITECTURE.md
VOICE_ARCHITECTURE.md
SAFETY_SECURITY_PRIVACY.md
EVALUATION_PLAN.md
LANGGRAPH_ORCHESTRATION.md
ADR_INDEX.md
```

---

# 17. Final Frozen Principles

1. **The SLM is not the authority.**
2. **Vehicle capability is determined by deterministic discovery.**
3. **RAG cannot override current vehicle capability/state.**
4. **Memory cannot override current vehicle truth.**
5. **LangGraph orchestrates; it does not authorize.**
6. **No safety-critical tools exist.**
7. **No vehicle success claim without verification.**
8. **AAOS details stay below the adapter boundary.**
9. **Core runtime remains local.**
10. **Every major provider remains replaceable.**

---

# 18. Freeze Decision

## ARCHITECTURE STATUS

```text
FROZEN FOR IMPLEMENTATION
```

subject only to:

```text
AAOS/OEM facts discovered later
model benchmark results
hardware benchmark results
safety validation evidence
```

Such evidence may trigger a formal Architecture Change Record but does not silently modify the baseline.

---

# 19. Next Artifact

**IMPLEMENTATION ROADMAP**
