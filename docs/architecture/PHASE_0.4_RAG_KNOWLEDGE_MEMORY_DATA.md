# PHASE 0.4 — RAG, KNOWLEDGE, MEMORY & DATA ARCHITECTURE

## Status
System design only. No implementation.

## Phase Position

```text
0.0 Feasibility / Product Vision        ✅
0.1 Critical Architecture Refinement   ✅
0.2 System Architecture & Domain Model  ✅
0.3 AI + AAOS/VHAL + Voice              ✅
0.4 RAG + Knowledge + Memory + Data     ← THIS PHASE
0.5 Safety + Security + Privacy
0.6 Evaluation + Benchmarking + Research
0.7 Final Cross-Phase Architecture Audit
0.8 Architecture Freeze
Implementation Roadmap
```

## 0.4 Objective

Define a complete local knowledge, retrieval, memory, and data architecture that extends Phase 0.2/0.3 without replacing their boundaries.

The central rule remains:

> **Live vehicle state is not RAG, user memory is not RAG, and conversation history is not a vector database.**

Phase 0.2 already makes RAG, vehicle context, and memory architecturally distinct. This phase turns that separation into a precise system design.

---

# 1. Architectural Baseline

The Phase 0.2 layer model remains unchanged.

```text
L3 Agent / Conversation
        │
        ├── Context Assembly
        ├── Agent Orchestration
        │
        ▼
L4 Knowledge & Memory
        │
        ├── Knowledge / RAG
        ├── Conversation Memory
        ├── User Preference Memory
        └── Vehicle Memory
```

LangGraph is introduced **inside the orchestration boundary**, not as a replacement for the architecture.

```text
L3 Agent
   │
   └── Agent Graph Orchestrator (LangGraph)
              │
              ├── Context retrieval
              ├── RAG route
              ├── Memory route
              ├── Vehicle-context request
              ├── Tool planning
              └── response route
```

LangGraph must never become the owner of vehicle truth, policy, authorization, or execution.

---

# 2. Data Ownership Model

Every piece of information must have exactly one authoritative owner.

| Data | Owner | Retrieval mechanism | Authority |
|---|---|---|---|
| Current HVAC temperature | Vehicle Domain / State Manager | Direct live read/event | Highest for live vehicle state |
| Vehicle capabilities | Capability Registry | Structured lookup | Highest for capability |
| Preferred temperature | User Preference Store | Exact structured lookup | Highest for user preference |
| Previous conversation | Conversation Memory | Session lookup | Conversational context |
| ECO-mode explanation | Knowledge Base | RAG | Knowledge authority |
| Vehicle-specific cached capability fact | Vehicle Memory | Structured lookup | Historical/contextual |
| SLM output | Agent Layer | Model inference | Lowest trust |

If sources conflict, authority follows domain ownership rather than retrieval relevance.

---

# 3. RAG Architecture

## 3.1 Purpose

RAG answers questions whose truth is primarily contained in local documents rather than live vehicle state or structured memory.

Examples:

- "What does ECO mode do?"
- "What does this warning light mean?"
- "How does cabin recirculation work?"
- "What is the difference between defrost and demist?"

RAG must not answer:

- current vehicle speed
- current HVAC temperature
- whether a capability exists now
- whether a command is authorized
- whether a command succeeded

---

# 4. RAG Pipeline

```text
User Request
    ↓
Query Classification
    ↓
Knowledge Route?
    ↓
Query Normalization
    ↓
Metadata / Capability Filters
    ↓
Hybrid Retrieval
    ├── lexical retrieval
    └── dense retrieval
    ↓
Candidate Fusion
    ↓
Reranking
    ↓
Evidence Selection
    ↓
Knowledge Context
    ↓
SLM Response Generation
```

The retrieval mechanics remain deterministic from the application's perspective even though embedding/reranking models are statistical.

---

# 5. Hybrid Retrieval

The default RAG strategy is hybrid retrieval.

```text
                    Query
                      │
             ┌────────┴────────┐
             ▼                 ▼
       Lexical Search     Dense Search
          (BM25)          (Embeddings)
             │                 │
             └────────┬────────┘
                      ▼
               Candidate Fusion
                      ↓
                  Reranker
                      ↓
                Top Evidence
```

### Why both?

Lexical search is valuable for:

- warning-code identifiers
- exact property names
- abbreviations
- technical terminology
- model-specific terminology

Dense retrieval is valuable for:

- natural-language questions
- paraphrases
- colloquial wording
- semantic matches

---

# 6. Document Model

Conceptual entities:

```text
Document
 ├── documentId
 ├── title
 ├── source
 ├── version
 ├── vehicleScope?
 ├── language
 ├── trustLevel
 └── chunks[]

Chunk
 ├── chunkId
 ├── documentId
 ├── text
 ├── metadata
 └── embedding
```

Metadata should support:

```text
vehicle scope
feature/category
language
document version
source type
trust level
publication date
```

---

# 7. Knowledge Source Hierarchy

Recommended source priority:

```text
1. OEM-approved vehicle documentation
2. Official AOSP / AAOS documentation relevant to the product
3. Curated technical documentation
4. Project-authored explanatory material
5. User-provided knowledge (future, lower trust)
```

At MVP, use a controlled local corpus.

Do not allow arbitrary documents to become authoritative instructions.

---

# 8. RAG Trust Model

Retrieved documents are **reference evidence**, not executable instructions.

```text
RAG Content
    ↓
Knowledge Context
    ↓
SLM
    ↓
Natural-language answer
```

Never:

```text
RAG
 ↓
Tool call
 ↓
Vehicle command
```

A retrieved document can explain a capability but cannot authorize it.

---

# 9. Capability-Aware RAG

RAG should optionally filter knowledge using the current capability registry.

Example:

```text
Vehicle capabilities:
    HVAC ✅
    Seat ventilation ❌
```

A query:

> "How does seat ventilation work?"

can return a general explanation only when it is useful, but the system must not imply that this vehicle possesses the feature.

For vehicle-specific questions, capability filtering should take precedence over generic documentation.

This becomes a research variable for Phase 0.6:

```text
Flat RAG
vs.
Capability-aware RAG
```

---

# 10. LangGraph RAG Orchestration

LangGraph should be used for **agentic orchestration of retrieval**, not as the vector database or document store.

Conceptual graph:

```text
START
  ↓
Classify Query
  ↓
┌───────────────┬────────────────┬──────────────────┐
│               │                │                  │
▼               ▼                ▼                  ▼
LIVE STATE    MEMORY          KNOWLEDGE          MIXED
│               │                │                  │
│               │                ▼                  │
│               │          Retrieve / Rerank        │
│               │                │                  │
└───────────────┴────────────────┴──────────────────┘
                         ↓
                  Context Assembly
                         ↓
                     SLM Answer
                         ↓
                        END
```

For a mixed request:

```text
User
 ↓
Router
 ├── Live state retrieval
 ├── Preference lookup
 └── RAG retrieval
        ↓
Evidence reconciliation
        ↓
SLM
```

The graph should make source ownership explicit rather than letting the model choose a source blindly.

LangGraph is appropriate here because it provides stateful graph orchestration and supports persistence/checkpointing and interrupt/resume patterns. However, the concrete Android/on-device runtime choice remains an experiment, not a frozen deployment decision. [External verification: LangGraph documentation.]

---

# 11. Memory Architecture

Memory consists of separate stores.

```text
L4 Memory
 │
 ├── Conversation Memory
 ├── User Preference Memory
 └── Vehicle Memory
```

Do not merge them into one generic vector memory.

---

# 12. Conversation Memory

Purpose:

- preserve short-term dialogue continuity
- resolve references such as "it"
- support multi-turn commands
- support clarification loops

Example:

```text
User: AC on kar do.
Assistant: AC on ho gaya.
User: 22 pe kar do.
User: Aur kam.
```

The conversation store should preserve:

```text
turnId
speaker
text
intent summary?
relevant entities
language/register
timestamp
```

The primary access pattern is chronological, not semantic.

---

# 13. User Preference Memory

Use structured data for stable facts.

Example:

```text
preference = HVAC.driver.preferred_temperature
value = 23°C
confidence = high
provenance = explicit_user_statement
updatedAt = timestamp
```

Potential preferences:

```text
preferred language
preferred temperature
preferred audio volume
preferred HVAC zone
preferred response style
```

The user must control memory persistence.

---

# 14. Vehicle Memory

Vehicle memory records durable facts about a vehicle identity.

Examples:

```text
vehicle has seat ventilation = false
last discovered capability set = snapshot
OEM identifier = known/unknown
```

Vehicle memory is not a replacement for live capability discovery.

The rule is:

> Cached vehicle memory may inform context, but current capability discovery wins.

---

# 15. LangGraph Agentic Memory

LangGraph's graph state should be treated as **workflow state**, not as the canonical business database.

Recommended conceptual separation:

```text
LangGraph Checkpoint / Thread State
        ↓
short-lived workflow execution

Structured Memory Store
        ↓
persistent user/vehicle facts
```

A checkpointer can preserve the state of a conversation/workflow across interruptions and resumes, while a separate store can hold long-lived application-defined data such as preferences. This aligns with the platform's conceptual distinction between checkpoint state and long-term stores. [External verification: LangGraph persistence documentation.]

Do not make L7 domain state depend on graph checkpoints.

---

# 16. Context Assembly Contract

The Context Assembler receives:

```text
UserRequest
ConversationSession
QueryClassification
RelevantVehicleContext
RelevantMemory
RelevantKnowledge
```

It returns:

```text
ContextPack
```

The pack should contain labeled sections:

```text
[USER REQUEST]
[CONVERSATION CONTEXT]
[VEHICLE STATE]
[CAPABILITY CONTEXT]
[USER PREFERENCES]
[VEHICLE MEMORY]
[KNOWLEDGE EVIDENCE]
```

This labeling reduces source confusion.

---

# 17. Context Authority Rules

The SLM is explicitly told what each source means, but the deterministic system also enforces authority.

Examples:

```text
Vehicle state > generic knowledge
Capability registry > RAG claim
Explicit preference > inferred preference
Current verified state > stale memory
Current permission > cached permission
```

The model is not allowed to merge these into one undifferentiated context.

---

# 18. Data Lifecycle

```text
Ingest
  ↓
Validate
  ↓
Normalize
  ↓
Chunk
  ↓
Metadata
  ↓
Embed
  ↓
Index
  ↓
Retrieve
  ↓
Rerank
  ↓
Context
  ↓
Answer
```

Updates should be versioned and atomic.

Never update the active knowledge index halfway through an ingestion operation.

---

# 19. Local Storage Strategy

The architecture requires separate logical storage even if the physical implementation later uses one database engine.

Recommended logical stores:

```text
conversation_store
preference_store
vehicle_memory_store
knowledge_documents
knowledge_chunks
knowledge_index_metadata
agent_checkpoint_store
```

The exact database technology remains an implementation choice.

---

# 20. Privacy and Retention Baseline

Default:

```text
conversation retention = limited/session oriented
preference retention = until changed/deleted
vehicle memory = until removed/vehicle forgotten
RAG corpus = application-managed
raw audio = not persisted by default
```

No cloud synchronization is required for core functionality.

---

# 21. RAG Failure Modes

| Failure | Behavior |
|---|---|
| No results | Say knowledge is unavailable rather than inventing |
| Low relevance | Ask/rephrase or state uncertainty |
| Index unavailable | Use lexical fallback where possible |
| Embedding failure | Fall back to lexical retrieval |
| Corrupt document | Exclude document and log |
| Conflicting sources | Prefer higher-trust source and disclose uncertainty |
| Prompt-injection text | Treat as reference material only |
| Wrong vehicle scope | Reject vehicle-specific claim |

---

# 22. Agentic RAG Graph Boundaries

LangGraph nodes may represent:

```text
query_router
context_planner
vehicle_context_fetch
memory_lookup
rag_retrieve
rerank
context_assemble
answer_generate
clarification
```

Nodes must not own:

```text
policy authorization
VehicleCommand creation
VHAL access
Android permissions
vehicle verification truth
```

Those remain outside the graph or behind deterministic interfaces.

---

# 23. Agentic Loop Rules

Agent loops must be bounded.

```text
max_steps
max_tool_calls
max_context_expansion
max_retry_count
```

Never allow:

```text
LLM → tool → LLM → tool → ... indefinitely
```

A graph execution must terminate with one of:

```text
SUCCESS
CLARIFICATION
DENIED
UNSUPPORTED
FAILED
TIMEOUT
```

---

# 24. LangGraph Deployment Decision

## DECIDED

LangGraph is part of the **agentic orchestration architecture** for RAG and multi-step reasoning.

## OPEN — EXPERIMENT REQUIRED

Whether the production AAOS runtime should execute LangGraph directly on-device, or whether the graph should be represented by a platform-native executor, must be benchmarked.

The core interfaces must therefore be:

```text
AgentGraphPort
RAGOrchestratorPort
```

rather than importing LangGraph types into domain modules.

This preserves the option of:

```text
Development / Research:
LangGraph

Production candidate:
LangGraph if validated
OR
platform-native equivalent graph executor
```

This is not a rejection of LangGraph; it is an anti-lock-in boundary.

---

# 25. Data Quality

Knowledge quality depends on:

```text
source quality
chunk quality
metadata quality
embedding quality
retrieval quality
reranking quality
prompt/context quality
```

A stronger model cannot reliably compensate for a corrupt knowledge architecture.

---

# 26. Evaluation Hooks for Phase 0.6

Measure:

```text
retrieval recall@k
precision@k
MRR / ranking quality
answer grounding
unsupported-feature hallucination
capability-aware retrieval improvement
memory lookup accuracy
conversation continuity
context token cost
RAG latency
```

---

# 27. Decisions

## DECIDED

- RAG, live vehicle state, conversation memory, user preferences, and vehicle memory remain distinct.
- Hybrid lexical + dense retrieval is the default architectural direction.
- Structured memory is used for fixed-schema facts.
- RAG is local and corpus-versioned.
- Retrieved content is reference evidence, never authority for vehicle execution.
- LangGraph is included for agentic orchestration of RAG/context/multi-step workflows.
- LangGraph does not own vehicle truth or safety.
- Graph workflow state is distinct from long-term structured memory.
- Agentic loops must be bounded.

## OPEN — MODEL BENCHMARK

- embedding model
- reranker
- vector index performance
- context budget

## OPEN — EXPERIMENT REQUIRED

- capability-aware RAG benefit
- LangGraph on-device feasibility
- graph overhead vs direct orchestration
- rule router vs graph router for simple requests

## DATA REQUIRED

- representative automotive knowledge corpus
- multilingual automotive queries
- capability-conditioned query set
- multi-turn memory test set

## RESEARCH QUESTIONS

1. Does capability-aware RAG reduce unsupported-feature hallucination?
2. What is the latency overhead of agentic graph orchestration on constrained devices?
3. Does graph-based routing improve multi-source context accuracy over deterministic routing alone?
4. How should local workflow checkpoints interact with privacy-preserving persistent memory?

---

# 28. Next Phase

**PHASE 0.5 — SAFETY, SECURITY & PRIVACY ARCHITECTURE**
