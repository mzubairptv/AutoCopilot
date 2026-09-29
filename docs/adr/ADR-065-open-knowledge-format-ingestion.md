# ADR-065: Rung 29 — the Open Knowledge Format: a portable bundle path into the L4 corpus, refusals as data, and the first external-corpus consumer

- **Status:** Accepted (2026-09-30). **Rung 29 of the post-roadmap extension ladder** — the first
  rung of the ladder to open *after* the sibling-app port ladder (which closed Port 2 / ADR-064), and
  the first rung in the project's history whose subject is the **knowledge corpus's intake** rather
  than a port, a surface or a model seam.
- **Introduced by nothing.** This rung's provenance is stated first because it is unusual and the
  record should not pretend otherwise: the Open Knowledge Format arrived as **uncommitted working-tree
  files** (`rag/.../OpenKnowledgeFormat.kt` plus two test files and a `rag/build.gradle.kts` change),
  with **no plan entry, no ADR, and no mention anywhere in the ladder or the index** — and it did not
  compile (19 errors, 5 root causes). The rung therefore begins by *finishing* the artifact to this
  repository's bar and giving it the record it never had, rather than by designing it. The finding
  that made this an obligation rather than an option is the same one ADR-036 was written to close
  ("the drafted shape lived only in working notes, so 'what is next' was not answerable from the
  repository"), inverted: a rung whose code cites an ADR that has no text.
- **The ACR question, ruled on explicitly: NO ACR.** Four checks against the diff, each mechanical
  rather than argued: (1) **no module edge moves** — `:rag` still declares `:domain` alone (Part 27),
  and `:app` already imported `:rag`, so the two new imports are not a new edge; (2) **no wire shape
  changes** — `RawDocument`/`Document` are `:rag`-local model entities, and `Document.kt` already
  records why they carry no `schemaVersion` (they never cross L3→L5/L5→L6/L6→L7/L7→L8); (3) **no
  frozen doc is touched** — nothing under `docs/architecture/**` or `docs/adr/**` was edited; and
  (4) **no `android.car`, no `:domain` change, no tool catalog change** (spec §3.1 stays at eight,
  ADR-008 untouched). The one genuinely new thing is a **library** dependency (D8), which is a
  dependency-set question rather than a boundary one — and it is recorded here precisely because no
  guard polices it.
- **The guardian pass's blocker** — the six `ADR-065` citations in the diff with no such file and no
  ladder row — is discharged by this document and the two table updates it names. Its findings are
  dispositioned in **Audit pass** below; F1–F3 were folded into the decisions, F4–F8 were fixed in
  code and tests.

## Decisions

### D1 — What the format is, and the three conventions that are load-bearing

`OpenKnowledgeFormat` is a versioned JSON bundle (`formatVersion` + `documents[]`) whose fields map
1:1 onto the internal `RawDocument` ingestion shape. Three conventions are pinned rather than left to
be inferred, because each one is a silent failure if it is guessed wrong:

1. **`trustLevel` carries the closed-enum WIRE value** (`oem_docs`, `aosp_docs`,
   `curated_technical`, `project_authored`, `user_provided`) — **not** the enum constant's name. The
   artifact as found documented its own example as `"OEM_DOCS"`, which `TrustLevel.fromWire` REJECTS
   (spec §0: closed enums never coerce), so **the format's own example could never be ingested** — it
   would have been excluded by the corpus with the bundle author having done nothing wrong by the
   manual. The convention is now stated in the type's KDoc, enforced by
   `OpenKnowledgeDocument.validate()` (which reports a *present-but-unknown* value distinctly from a
   *missing* one), and pinned from **both** sides by tests: the wire spelling ingests, the
   enum-name spelling refuses.
2. **`language` is an opaque, non-blank tag** — deliberately no closed set and no case
   normalisation, because nothing in the pipeline compares a document's language yet (verified: zero
   language comparisons in `:rag`'s main sources). The trap this leaves is declared rather than
   discovered later: the corpus fixtures spell it `"en"` (`RagFixtures`) while this format's example
   and the composition root's fixtures spell it `"EN"`. **The first consumer that needs language
   matching must declare the convention first** — until then the two spellings are inert, and after
   it one of them silently matches nothing.
3. **Unknown JSON keys are ignored, and that is the only forward-compatibility mechanism.** The
   artifact as found also carried a declared `extraMetadata: Map<String, String>?` that was parsed,
   tested, and then **never carried into the corpus** — a data-loss surface with a test asserting the
   data survived. It is **removed**, for ADR-035 D7's reason (a speculative public field is a record
   of a decision nobody made): the §6 corpus model has no free-form metadata field, so a genuinely
   new field is a `formatVersion` bump plus a corpus-model change, never a silently-dropped key. A
   misspelled *required* key degrades to "missing" and refuses; a misspelled *optional* key is
   dropped, and that asymmetry is the price of forward compatibility, stated rather than assumed.

The version field is `formatVersion`, **not** `schemaVersion`, and the type's KDoc says why: this is
a file-format version for a local interchange artifact, not a spec §0 wire version. The distinction is
the same one `Document.kt` draws for the corpus model, and `OpenKnowledgeFormat.SUPPORTED_FORMAT_VERSION`
is checked by `validateFormatVersion` before anything else happens (fail-closed: an unknown version is
refused, never best-effort parsed).

### D2 — Document identity is real, and it did not used to be

The artifact as found parsed a document's `id` into a UUID and then **threw it away**: `RawDocument`
had no identity field, so `KnowledgeCorpus.ingest` minted a fresh id per document on every ingestion.
Its own KDoc claimed `id → documentId`, which the code did not implement — the "documented behaviour
the code does not implement" smell, in the direction that matters for a knowledge base, because
unstable identity means the same document re-ingested becomes a second document.

Identity is now real and **additive**:

- `RawDocument` gains `documentId: UUID? = null` as its **last** parameter with a default, so every
  pre-existing construction behaves exactly as before (ADR-039 D5's lesson about a positional
  parameter break is why it is last, not first).
- A UUID-shaped `id` is used verbatim. **Any other id is mapped through `UUID.nameUUIDFromBytes`
  (RFC 4122 v3)**, so `doc-hvac-guide-001` resolves to the *same* `documentId` on every ingest —
  the repo already uses this idiom (`DemoRunnerTest`). The derivation is pinned exactly in a test, so
  changing it becomes visible rather than silently re-identifying every document.
- A document with **no** `id` falls back to the caller's `ids` source, because the corpus cannot know
  that two anonymous documents are the same one.

The payoff is D3's upsert: append replaces a document it already holds instead of duplicating it, so
**re-ingesting a bundle is idempotent**.

### D3 — Append rebuilds from source text, not from the corpus, and its limit is executable

The artifact as found implemented append by converting every existing `Document` **back** into a
`RawDocument`: joining its chunks with `"\n\n"` and re-chunking the result. That is corrupting, not
merely lossy — the chunker keeps a 100-character overlap between consecutive chunks, so the join
duplicates that span in the text and the re-chunk then indexes the duplication. It also invented a
value (`sourceType ?: "unknown"`) and re-minted document identities.

Append now rebuilds from the ingestor's **own source-document history** — the original text as
ingested — which is the only lossless source. The limit this creates is stated rather than implied
and, following this repository's habit, **made executable**: `OpenKnowledgeIngestor` holds the history,
so a **second ingestor over the same corpus cannot see the first one's documents** and its append
rebuilds from its own (empty or stale) history, dropping them. Nothing in `KnowledgeCorpus` can
observe that, so it is pinned by a test that asserts the drop and names the hazard
(`a second ingestor over the same corpus appends from its own history`) instead of a comment that
claims a guard would catch it. Append also **upserts by identity** (replacing rather than adding), so
it converges instead of accumulating.

### D4 — Refusals are data, and a destructive replace can no longer be silent

This is the rung's most consequential decision, and it came from the audit rather than the design: the
artifact as found committed a corpus built from the **survivors** of validation, so a caller's
knowledge base silently became a *subset* of the bundle it handed over, reported only by a boolean.
The dangerous end of that spectrum is a wholly-rejected or empty bundle **replacing a populated corpus
with nothing** — a destroyed knowledge base reporting `isFullySuccessful = false`, which is a notice
rather than a refusal.

The shipped semantics:

- **`IngestionOutcome` is a closed enum** — `INGESTED`, `REFUSED_FORMAT_INVALID`,
  `REFUSED_EMPTY_BUNDLE` — and `corpusReport` is **nullable**, so `null` means *nothing was ingested*
  and a refused ingestion cannot be read as "ran and accepted nothing". That ambiguity is exactly what
  the old shape permitted.
- **Any invalid document refuses the WHOLE bundle.** A replace is all-or-nothing: a bundle either
  replaces the corpus or does not.
- **An empty (or wholly unusable) bundle refuses** rather than replacing, and a refused append does
  not bump the corpus version — so a refusal is never observable as a version bump with no content
  behind it.
- **`problem` is the single definition of "went wrong"**, and `isFullySuccessful` is `problem == null`
  — the flag and its explanation cannot disagree, and a caller has something specific to report.
- **The partial route stays reachable, explicitly**: the caller filters the bundle in its own code
  (`bundle.copy(documents = bundle.documents.filter { it.validate().isEmpty() })`). An auditable filter
  is a different thing from a switch that silently halves a corpus — the same reasoning ADR-040 D4
  gives for shipping no "disable encryption" flag, and the reason the refusal is reported as data
  rather than thrown an exception at the caller.

### D5 — One pass, and the report's two halves can be joined

Two consistency defects, both fixed by restructuring rather than by adding checks:

- **One judgment, one computation.** The format stage validates each document **once** and returns the
  report *and* the documents that cleared it (a private `FormatStage`), instead of a report whose
  validity a second `validate()` call re-derives. The set that was reported and the set that gets
  ingested are now the same objects, so they cannot diverge — rather than two computations that merely
  happen to agree today.
- **The report joins itself.** `DocumentValidation` now distinguishes `bundleId` (the bundle's own
  `id` string, as authored, for a human) from `documentId` (the **resolved `UUID`**, non-null). Before
  this, the format half spoke bundle strings and `IngestionReport.acceptedDocumentIds` spoke UUIDs, so
  a caller could not tell which of its documents landed. Identity is resolved exactly once per
  document per ingestion (`toRawDocument(documentId)` exists for precisely this), because resolving
  twice would mint a different id for an anonymous document and break the join it exists to enable.

### D6 — Two documents with one identity is a bundle defect, not an ingestion

A single bundle naming the same identity twice was accepted, producing two corpus documents that
retrieval cannot tell apart — so a citation would point at a coin flip. The check lives in the
ingestor's format stage (not in `KnowledgeCorpus`, whose batch-uniqueness contract is its own
callers'), because this is a property of the *bundle*, and failing it there keeps the format report
and the corpus report in agreement about the document. It is `REFUSED_FORMAT_INVALID`, with the
offending document bearing `id(duplicate-identity-in-bundle)`.

### D7 — The consumer: `okfBundlePath`, and the delivery question this rung does NOT settle (F1)

ADR-039 had to give the `Reranker` port its first consumer and ADR-035 D7 had to delete a speculative
public field; an ingestion façade with no caller is the same class of record. The consumer is
therefore named and wired: **`AuroCopilotGraph` gains `okfBundlePath: String? = null`**, additively
and last, so every existing rung, test and the demo are byte-identical (null takes the pre-existing
branch verbatim).

- **A path, not a bundle value**, for ADR-035 D6's reason: `:aaos-shell` reaches `:app` through
  `implementation` and cannot name a `:rag` type without widening the graph. The shell names a file;
  the composition root owns parsing it.
- **The embedding provider is fitted from the text the corpus will actually hold** — the bundle's
  usable documents when one is supplied, the fixtures otherwise. Fitting over the wrong set would
  weight the dense half to a corpus that is not there.
- **Fail-closed construction.** A malformed file, an unsupported version, or a refused bundle stops
  construction with the document and field named, rather than starting with a knowledge base that is
  silently empty or a subset of what was supplied — the durable memory stores' undecodable-payload
  posture (ADR-035 D5) and ADR-061's "stated failure, never a fixture fallback", applied to knowledge.
  Both failure modes **name the file** (a caller may hold several bundles; that gap was found by a
  test, not by review).
- **The delivery route for the shipped app is OPEN and is recorded as such.** A filesystem path is
  usable by a side-loaded bundle, but an AAOS app's *own* corpus would naturally live in `assets/`,
  which pure-JVM `:app` cannot read, and ADR-005's no-network rule closes the download route. The
  shell therefore passes nothing today. What is proven is that the **path is reachable and correct**,
  not that a bundle ships — so no part of this rung may be worded as "knowledge ingestion works on
  device", and the delivery decision (copy an asset out, or a build-time materialisation) is a
  subsequent decision with its own record.

### D8 — The dependency, and the guard that does not cover it (F2)

`:rag` gains `kotlinx-serialization-json` and the serialization plugin — allowed (a pure-Kotlin
library, not Android and not an AI framework; the same pairing `:agent` and `:app` already use), and
it does not disturb the module's `:domain`-only *module* edge.

It is recorded here because **no guard polices it**: the `:rag` boundary guard matches import names
(`android|androidx|com.google.android`, `langgraph|langchain`) and never reads the build script, while
its own KDoc claims it stops "a silent dependency-direction erosion". This addition rode in on that
gap. The general fix — a guard over `:rag`'s declared dependency set, the way `:voice`'s is guarded —
is named here and deliberately **not** taken in this rung (it would need an allow-list covering
`:domain` plus the JSON runtime, which is a policy decision, not a mechanical one).

### D9 — What this rung does not do

- **No model selection.** The embedding and reranker cells stay `OPEN — MODEL BENCHMARK`; the fitted
  provider here is the same model-free baseline ADR-039 measured.
- **No corpus data.** No OEM bundle is committed. Phase 0.4 §22's corpora remain **DATA REQUIRED**
  (ADR-039 D1's own recorded gap) — what this rung proves is the intake path, never corpus quality.
- **No shell wiring, no delivery decision** (D7), no `assets/` handling, no packaging change.
- **No wire shape, no contract section, no module edge, no tool catalog entry, no policy path.**
- **No claim over existing corpora:** the default path (`okfBundlePath = null`) is behaviour-identical,
  including that it still ignores `KnowledgeCorpus.ingest`'s exclusion report — a pre-existing
  asymmetry, now visible because the bundle path is stricter, and left alone rather than quietly
  changed under this rung.

## Results

- `./gradlew test --rerun-tasks` — **1171 tests, 0 failures, 0 errors** against ADR-064's 1134
  baseline: **+37**, reconciling exactly as `:rag` 61 → **95** (+34: `OpenKnowledgeFormatTest` 19,
  `OpenKnowledgeIngestorTest` 15) and `:app` 150 → **153** (+3 `RagWiringTest` cases), with every other
  module unchanged (their sum is 859 in both states). `:aaos-shell` stays 64. `sh tools/verify-setup.sh`
  **PASS**. The count is reported as `1107 JVM + 64 :aaos-shell = 1171`, totalled across both result
  directories — ADR-037's counting correction, applied rather than re-learned.
- **Boundary guards re-run explicitly, not assumed** (ADR-035's habit): `ModuleBoundaryTest`
  **14/14**, including the `:memory`/`:rag` purity guard that covers this change, and
  `SlmEngineBoundaryTest` — the release-shell guard P13 found RED under a cached green — green.
- **Two guards were falsified rather than asserted**, each by breaking the production line and
  watching exactly the intended test fail, then restoring it and confirming the trees were clean:
  - Neutralizing the refusal path → exactly the **4 refusal/consistency tests fail**, the other 8 pass.
  - Neutralizing `AuroCopilotGraph`'s `require` → exactly the **construction-failure test fails**.
- **No ACR** (the four checks in the header). No frozen boundary, wire shape, module edge, catalog
  entry or policy path moved.

## Audit pass

The guardian pass over the diff returned `ARCHITECTURE BLOCKER(S) FOUND` — one blocker, no boundary
violation — and its findings were dispositioned rather than absorbed:

- **B1 (blocker) — the code cited an ADR that did not exist.** Six `ADR-065` references in production
  and test sources, no `docs/adr/ADR-065-*`, and no ladder row. **Discharged by this document** plus
  the `GETTING_STARTED.md` §1 and `ADR_INDEX.md` updates it names. The finding is worth keeping in the
  record because the code was *correct* while the record was missing: a review that only read diffs
  would have called it clean.
- **F1 (delivery route open)** → folded into **D7** as an explicit constraint and a `Not claimed` item.
- **F2 (the unguarded dependency)** → **D8**.
- **F3 (the `language` case trap)** → **D1.2**, declared in the type's KDoc.
- **F4 (two computations of one judgment)** → **D5**, fixed by the single-pass format stage.
- **F5 (the report's halves could not be joined)** → **D5**, fixed by `bundleId` vs resolved
  `documentId`, with the join asserted by a test over a bundle mixing a UUID id, an opaque id and an
  anonymous document (the anonymous case is what makes the "resolve once" requirement load-bearing).
- **F6 (duplicate identity inside one bundle)** → **D6**.
- **F7 (`resolveDocumentId` had only test consumers; the ingestor is stateful/single-writer)** → the
  first half dissolved (the format stage is now a production consumer); the second is documented *and
  pinned by an executable test* rather than by prose, because nothing can guard it.
- **F8 (a type-only assertion on the malformed-file test)** → the test now asserts the message, and
  **found a real gap on its first run**: `parseFromFile` named the file when the *read* failed but not
  when the *parse* failed. Fixed, both directions asserted.

Two smaller corrections inside the diff, from the same pass: `DocumentValidation.missingFields` became
`invalidFields` (the list includes non-missing invalidity — a present-but-unknown trust level), and
the untouched `writeToFile`/`toJson` pair kept its shape while `parseFromFile` gained the read-failure
wrap its KDoc had always promised (`IOException` was escaping a method documented to throw one type).

## Not claimed

**No bundle ships and nothing on device ingests one** (D7 — the shell passes no path, and the
delivery decision is open); **no corpus data** (§22 DATA REQUIRED, D9); no model selection of any kind
(D9); the single-writer limit is documented and test-pinned, **not enforced** (D3); the
batch-uniqueness contract of `RawDocument.documentId` is still its caller's invariant; `language`'s
`"EN"`/`"en"` split is declared, **not resolved**, and stays inert only until the first language
filter exists (D1.2); the `:rag` dependency-set guard is named and **not written** (D8); no
performance measurement of bundle parsing or of re-ingestion cost; the JSON codec's behaviour is
validated against one kotlinx-serialization version; and the rung's own origin — an uncommitted,
non-compiling artifact with no plan record — is preserved here rather than tidied away, because how it
got there is the part a later reader cannot reconstruct from the diff. No frozen boundary, wire shape,
module edge, dependency set or policy path moved — **no ACR**.
