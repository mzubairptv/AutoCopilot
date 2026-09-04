# IMPLEMENTATION ROADMAP

## Based on Architecture Phases 0.0–0.8

## Status
Implementation planning only. No code is defined here.

---

# 1. Purpose

This roadmap converts the frozen architecture into an implementation sequence.

The implementation must follow the phase order rather than starting with the UI or an LLM integration.

---

# 2. Recommended Implementation Order

```text
Phase 1 — Foundation / Domain
      ↓
Phase 2 — Vehicle Mock + Deterministic Core
      ↓
Phase 3 — AAOS Emulator + Fake VHAL
      ↓
Phase 4 — Agent + Tool Protocol
      ↓
Phase 5 — RAG + Memory
      ↓
Phase 6 — LangGraph Agentic Orchestration
      ↓
Phase 7 — Voice
      ↓
Phase 8 — Safety/Security/Privacy Hardening
      ↓
Phase 9 — Evaluation / Benchmarking
      ↓
Phase 10 — Integration / Demo / Documentation
```

The sequence deliberately establishes deterministic foundations before connecting the SLM.

---

# 3. Phase 1 — Domain Foundation

Implement first:

```text
Vehicle
VehicleCapability
VehicleProperty
VehicleState
VehicleZone
VehicleCommand
VehicleCommandResult
VehicleEvent
VehicleError
VehiclePermission
SafetyClassification
```

Constraints:

```text
pure Kotlin
no Android dependencies
no LangGraph dependencies
no SLM dependencies
```

Deliverables:

```text
:domain module
unit tests
state models
error models
serialization definitions where needed
```

---

# 4. Phase 2 — Deterministic Vehicle Core

Implement:

```text
Capability Registry
VehicleState Manager
Policy Engine
Intent Validator
Command Executor
Verification Engine
Event Manager
```

Then implement:

```text
MockVehicleAdapter
```

Tests should cover all major success/failure paths before any LLM is connected.

---

# 5. Phase 3 — AAOS Emulator

Add:

```text
AAOSVehicleAdapter
android.car integration
Fake VHAL
CarPropertyManager interaction
```

Validation:

```text
capability discovery
property reads
property writes in permitted development environment
events
verification
permission behavior
```

Do not let Android-specific code leak into `:domain`.

---

# 6. Phase 4 — Agent + Tool Protocol

Implement:

```text
Conversation Manager
Context Assembler
Tool Registry
Tool Schema
Intent Parser
Argument Binder
LocalModelProvider
Response Generator
```

Initially use a deterministic/mock SLM output fixture.

Prove:

```text
Intent → ToolCall → validation → policy → capability → command
```

before using a real model.

---

# 7. Phase 5 — RAG + Memory

Implement separately:

```text
RAG
Conversation Memory
Preference Memory
Vehicle Memory
```

RAG components:

```text
Document Store
Chunker
Embedding Provider
Lexical Index
Vector Index
Retriever
Reranker
RAG Orchestrator
```

Memory components:

```text
Conversation Store
Preference Store
Vehicle Memory Store
```

---

# 8. Phase 6 — LangGraph Agentic Orchestration

Introduce LangGraph after the deterministic services already work.

Use it for:

```text
query routing
context planning
RAG workflows
memory + RAG workflows
clarification loops
bounded multi-step workflows
response orchestration
```

Conceptual flow:

```text
START
 ↓
route
 ↓
retrieve context
 ↓
reason
 ↓
tool proposal
 ↓
application validation/policy
 ↓
execute if allowed
 ↓
verify
 ↓
respond
 ↓
END
```

Important:

LangGraph is **not** allowed to become the safety engine.

Vehicle execution remains outside the graph's authority.

---

# 9. Phase 6A — LangGraph Integration Strategy

Create an application-owned graph boundary:

```text
AgentGraphPort
```

Potential implementation:

```text
LangGraphAgentGraphAdapter
```

The rest of the system only knows `AgentGraphPort`.

This allows a later alternative implementation if direct LangGraph on-device performance is inadequate.

---

# 10. Phase 7 — Voice

Implement in this order:

```text
Audio capture
 ↓
VAD
 ↓
Push-to-talk
 ↓
Streaming ASR
 ↓
Language ID
 ↓
Normalization
 ↓
Agent
 ↓
TTS
```

Then add:

```text
wake word
barge-in
advanced audio focus
```

Only after baseline voice interaction is stable.

---

# 11. Phase 7A — Language Expansion

Order:

```text
English
 ↓
Urdu script
 ↓
Roman Urdu text
 ↓
Mixed/code-switched text
 ↓
Roman Urdu speech normalization
```

Do not claim full Roman Urdu speech robustness until the evaluation dataset proves it.

---

# 12. Phase 8 — Safety/Security/Privacy Hardening

Implement:

```text
fail-closed policy
command authorization references
replay protection
state freshness
bounded graph execution
confirmation correlation
memory deletion
secure local storage
diagnostic logging controls
offline network test
```

Perform adversarial testing before final demo readiness.

---

# 13. Phase 9 — Evaluation / Benchmarking

Run:

```text
SLM benchmarks
ASR benchmarks
TTS benchmarks
RAG benchmarks
memory benchmarks
LangGraph benchmarks
verification experiments
offline tests
latency profiling
RAM profiling
```

Freeze the test set before final model comparison.

---

# 14. Phase 10 — System Integration

Final integration should demonstrate:

```text
voice input
 ↓
Urdu/English understanding
 ↓
LangGraph orchestration where applicable
 ↓
capability-aware context
 ↓
structured ToolCall
 ↓
validation
 ↓
policy
 ↓
AAOS vehicle interaction
 ↓
verification
 ↓
voice response
```

---

# 15. Suggested Repository Structure

```text
project/
├── app/
├── core/
│   ├── domain/
│   ├── agent/
│   ├── tooling/
│   ├── safety/
│   ├── context/
│   ├── memory/
│   ├── rag/
│   ├── model/
│   ├── voice/
│   ├── vehicle-integration/
│   └── observability/
├── graph/
│   ├── contracts/
│   └── langgraph/
├── data/
│   ├── eval/
│   ├── knowledge/
│   └── language/
├── docs/
│   ├── architecture/
│   ├── adr/
│   └── research/
└── tests/
```

The exact Gradle module layout remains an implementation decision, but dependency direction must preserve Phase 0.2.

---

# 16. Dependency Direction

Required:

```text
:domain
   ↑
most application modules

:vehicle-integration
   → :domain

:graph/langgraph
   → application service interfaces

:domain
   ✗ LangGraph
   ✗ Android
   ✗ SLM
   ✗ RAG framework
```

---

# 17. Development Milestones

## Milestone A — Deterministic core

Definition of done:

```text
Mock vehicle works
capabilities discovered
commands validated
policy works
verification works
errors mapped
```

## Milestone B — AAOS integration

```text
AAOS emulator connected
Fake VHAL usable
AAOS reads/events work
```

## Milestone C — Agent

```text
real local model produces ToolCalls
invalid outputs rejected
```

## Milestone D — Knowledge + Memory

```text
RAG works offline
preferences work
conversation memory works
```

## Milestone E — LangGraph

```text
bounded graphs work
RAG workflow works
multi-source context works
no safety bypass exists
```

## Milestone F — Voice

```text
voice → ASR → agent → TTS
```

## Milestone G — Evaluation

```text
benchmark suite runs
metrics generated
research results reproducible
```

---

# 18. Do Not Implement in Parallel Too Early

Avoid starting all of these simultaneously:

```text
UI
SLM
RAG
voice
AAOS
LangGraph
memory
```

That makes failures impossible to localize.

The implementation should establish one trustworthy layer at a time.

---

# 19. First Implementation Sprint

The first sprint should contain only:

```text
pure domain models
VehicleAdapter interface
MockVehicleAdapter
capability registry
VehicleState
VehicleCommand
VehicleError
verification engine
policy engine
unit tests
```

No LLM.

No voice.

No RAG.

No LangGraph.

This creates a deterministic foundation.

---

# 20. Second Implementation Sprint

Add:

```text
tool schemas
tool registry
intent validator
mock SLM output
command lifecycle
integration tests
```

Still no requirement for a production model.

---

# 21. Third Implementation Sprint

Add:

```text
AAOSVehicleAdapter
AAOS Emulator
Fake VHAL
CarPropertyManager
```

Then prove that the abstract architecture really reaches AAOS without changing domain code.

---

# 22. Fourth Implementation Sprint

Add:

```text
local SLM provider
structured generation
context assembly
conversation manager
```

Benchmark before optimizing.

---

# 23. Fifth Implementation Sprint

Add:

```text
RAG
structured memory
LangGraph agentic orchestration
```

Keep all three independently testable.

---

# 24. Sixth Implementation Sprint

Add:

```text
ASR
TTS
VAD
push-to-talk
```

Then integrate language handling.

---

# 25. Seventh Implementation Sprint

Add:

```text
barge-in
wake word
advanced audio focus
```

Only after the basic voice loop is stable.

---

# 26. Eighth Implementation Sprint

Perform:

```text
security hardening
privacy controls
offline audit
performance profiling
failure injection
```

---

# 27. Ninth Implementation Sprint

Execute the full Phase 0.6 evaluation plan.

Create:

```text
benchmark reports
research tables
latency charts
failure analysis
model selection scorecard
```

---

# 28. Final Demo Scenario Set

The implementation must demonstrate at least:

```text
1. English command
2. Roman Urdu command
3. Urdu command
4. mixed command
5. relative/contextual command
6. capability query
7. unsupported feature
8. permission denial
9. verification failure
10. TTS interruption
11. ambiguous request
12. multi-turn interaction
13. RAG knowledge query
14. preference query
15. offline operation
16. LangGraph multi-source context flow
```

---

# 29. Production Readiness Is Not MVP Readiness

MVP can be:

```text
hardware-free
emulator-based
mock/fake VHAL
self-contained
research-grade
```

Production requires additional gates:

```text
OEM cooperation
privileged access
signing
certification
real vehicle testing
safety validation
real hardware benchmarking
```

---

# 30. Implementation Rules

1. Never bypass the architecture to make a demo work.
2. Never add an Android dependency to the domain module.
3. Never allow the SLM to directly execute tools.
4. Never let LangGraph bypass deterministic policy.
5. Never use RAG as a source of current vehicle truth.
6. Never claim vehicle success without verification.
7. Never select a production model without benchmarking.
8. Never add a cloud dependency to the core runtime.
9. Never expand MVP vehicle control into safety-critical domains.
10. Record architectural changes through ADR/ACR rather than silently changing the design.

---

# 31. Final Execution Sequence

```text
IMPLEMENTATION START
        ↓
Domain
        ↓
Deterministic vehicle core
        ↓
Mock adapter
        ↓
AAOS adapter + Fake VHAL
        ↓
Tool protocol
        ↓
SLM provider
        ↓
Context assembly
        ↓
RAG + memory
        ↓
LangGraph orchestration
        ↓
Voice
        ↓
Safety/security/privacy hardening
        ↓
Evaluation
        ↓
Research results
        ↓
MVP demo
        ↓
OEM/real-vehicle roadmap
```

---

# 32. Final Principle

The project should be implemented so that replacing any one of:

```text
SLM
ASR
TTS
Embedding model
Reranker
LangGraph implementation
Vehicle adapter
```

does not require redesigning the vehicle domain or safety architecture.

That is the main protection against technology lock-in.
