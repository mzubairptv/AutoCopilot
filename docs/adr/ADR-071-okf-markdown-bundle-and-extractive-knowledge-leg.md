# ADR-071: Plan phases 3+4 — the knowledge bundle as OKF v0.1 Markdown, and an extractive cited knowledge leg 

- **Status:** Accepted (2026-10-10, the user's decision to file it as drafted, recorded in the build session). Implemented in commit c946906 (determinism fix in 99e3085); guardian verdict CLEAR TO PROCEED. **ADR-recordable, not an ACR**: no module edge, wire shape, tool, policy path or frozen port moved (guardian audits). Where this record states a READING of a frozen text, the user's acceptance of this ADR is the acceptance of that reading.
- **D1 — Authoring format.** The shipped knowledge is authored as an Open Knowledge Format **v0.1**
  directory (`knowledge/okf/`, CommonMark + YAML frontmatter; the spec requires only `type`), with a
  project profile: closed `type`/`language`/`trust_level`, `source` + `source_ref`, `vehicle_scope`,
  `safety_critical`. Rules enforced at build time: no "this vehicle" in a generic concept; any
  non-`project_authored` concept names its source; links resolve; no nested YAML; section size bound.
- **D2 — Compile, don't parse on device.** `rag/OkfMarkdownBundle` compiles each `##`/`###` section to
  one existing **format-v1** `OpenKnowledgeDocument`. **Recorded field reuse** (guardian P3-4):
  `title` = "Concept › Section", `source` = concept path, `version` = frontmatter version + content
  hash, `sourceType = "safety_critical"` marks escalation, and the heading path is prefixed into the
  indexed text (stripped again when quoting). No corpus-model change; ADR-065's runtime path and its
  all-or-nothing ingestion are unchanged. The compiler lives in `:rag` main (packaged in debug; nothing
  on the device calls it).
- **D3 — Golden asset.** `ShippedKnowledgeBundleTest` asserts the shipped asset is byte-identical to
  the compiled Markdown; `OKF_REGENERATE=1` regenerates (a test writing into `src/main/assets` — a
  stated tooling convenience). **Supersedes ADR-065 D7's "demo-grade, two documents" asset statement**;
  the unsourced "32 PSI for this vehicle" claim is removed.
- **D4 — The knowledge leg's placement (the reading this ADR asks the user to accept).** Freeze §6 /
  Phase 0.4 §4 draw `Evidence → ContextPack → SLM → answer`. Spec §12's `LocalModelProvider` returns
  only `Intent`, so that drawn path cannot be implemented without widening the model ("SLM for
  language understanding only"). This rung instead answers knowledge questions **extractively** —
  fixed per-register framing + corpus text verbatim + cited sections — reducing model authority
  rather than widening it. Abstractive (SLM-written) answers remain a separate future ACR (plan J-5).
- **D5 — Fallback only.** `CommandTurnProcessor` consults the leg only at the model-failure catch and
  at non-AMBIGUOUS validator rejections; a grounded answer may replace the chain's reply, an abstain
  only the generic not-understood one (never "That isn't something I can do yet"). Live-state and
  personal-data questions are declined (Phase 0.4 §3.1/§9). Unbound = byte-for-byte unchanged; the
  JVM demo graph stays leg-free.
- **D6 — Determinism.** The OKF corpus gets sequential chunk ids (retrieval breaks score ties by
  chunk id; random ids flipped identical eval runs between 0.700 and 0.667). Reproducibility test.
- **Validation:** eval v2 (37 rows): citation accuracy 0.667 (stable), abstain rate on unanswerable
  rows 1.0, live-state probes 2/2 declined; floors pinned (EVAL_SET_VERSION 2).
- **Not claimed / owed:** second-source selection ranks by score, not trust (Phase 0.4 §21 — no
  conflict in the corpus today); `capabilityFilter` not passed by the leg (capability-aware RAG still
  EXPERIMENT REQUIRED); real-model check that corpus command examples in context do not produce a
  write ToolCall (MODEL BENCHMARK REQUIRED); reply length while DRIVING (EXPERIMENT REQUIRED);
  individual DTC meanings (DATA REQUIRED — a licensed source).
