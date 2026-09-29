# ADR-065: Rung 29 — the Open Knowledge Format: a portable bundle path into the L4 corpus, refusals as data, and the first external-corpus consumer

- **Status:** Accepted (2026-09-30). **Rung 29 of the post-roadmap extension ladder** — the first
  rung of the ladder to open *after* the sibling-app port ladder (which closed Port 2 / ADR-064), and
  the first rung in the project's history whose subject is the **knowledge corpus's intake** rather
  than a port, a surface or a model seam. **Amended the same day: D7's delivery question is decided
  and wired** — the corpus ships as an asset and crosses the seam as content — which is also why the
  gate this document reports is the amendment's (1175, not the 1171 the rung's commit recorded).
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

### D7 — The consumer and the delivery route: content over a path, and an asset that cannot break silently

> **Amended 2026-09-30 (same day).** The version below was first written as `okfBundlePath: String?`
> with the delivery route left **OPEN** (finding F1). The route was then decided and wired, and
> deciding it falsified the seam: a shipped corpus lives in `assets/`, which pure-JVM `:app` can
> never read, so a path forces the shell to write a copy the corpus does not need — and creates a
> staleness question the content form cannot have. The seam is therefore **`okfBundleJson: String?`**.
> The original paragraph is kept in this note rather than deleted, because the reasoning that ruled a
> path *out* is what makes the content form a decision instead of a preference.

ADR-039 had to give the `Reranker` port its first consumer and ADR-035 D7 had to delete a speculative
public field; an ingestion façade with no caller is the same class of record. The consumer is
therefore named and wired: **`AuroCopilotGraph` gains `okfBundleJson: String? = null`**, additively
and last, so every existing rung, test and the demo are byte-identical (null takes the pre-existing
branch verbatim).

- **Content, not an `OpenKnowledgeFormat` value**, for ADR-035 D6's reason: `:aaos-shell` reaches
  `:app` through `implementation` and cannot name a `:rag` type without widening the graph. The shell
  hands over a string; the composition root owns parsing it.
- **The embedding provider is fitted from the text the corpus will actually hold** — the bundle's
  usable documents when one is supplied, the fixtures otherwise. Fitting over the wrong set would
  weight the dense half to a corpus that is not there.
- **Fail-closed construction.** Malformed JSON, an unsupported version, or a refused bundle stops
  construction with the document and field named, rather than starting with a knowledge base that is
  silently empty or a subset of what was supplied — the durable memory stores' undecodable-payload
  posture (ADR-035 D5) and ADR-061's "stated failure, never a fixture fallback", applied to
  knowledge. Naming the FILE is `parseFromFile`'s property and is asserted in `:rag`; naming the
  *document* is this path's, and a test asserts it (that assertion was found by review, not by
  accident: a type-only check would have passed on any `IllegalArgumentException`).
- **The delivery route: a read-only asset, handed over as its CONTENT.** ADR-005 leaves no network
  route, so the APK is the only delivery channel and `assets/` is the only read-only form it takes.
  `:app` is pure JVM and can never read an asset; `:aaos-shell` cannot name a `:rag` type (it reaches
  `:app` through `implementation`). So the shell must hand something over, and the candidates are a
  path and the content:
  - **A path forces a write nothing needs.** The corpus does not have to exist as a file for the graph
    to ingest it, so a path seam makes the shell copy the asset into its own storage first — and then
    the copy is the corpus, which is a second thing to keep true. A copy that survives an APK upgrade
    would serve the *previous* corpus, so the copy would have to be rewritten on every launch anyway:
    all of the write, none of the benefit.
  - **Content has no such failure mode** and costs one line in the shell. It is also the same shape
    the repo already uses where a value and its source are both acceptable (`platformTts` /
    `platformTtsFactory`), and it keeps the seam to ONE input (ADR-036 D2's one-seam-per-rung rule)
    rather than gaining a second entry point for the same concern.
- **The shipped bundle** is `aaos-shell/src/main/assets/okf/knowledge.okf.json`, demo-grade content
  with the same two documents the fixture rung used and the same honest `demo-corpus` /
  `project_authored` labels — the INTAKE PATH being exercised in the shipped app, not a claim about
  corpus quality (D9). Its documents carry **explicit ids** (`okf-demo-hvac-climate`,
  `okf-demo-tire-pressure`), so their identities are stable across launches; an anonymous document
  would resolve to a fresh identity every launch and a citation could not be compared across
  sessions. The fixture (`DEFAULT_KNOWLEDGE_DOCUMENTS`) is deliberately **not** derived from the
  asset: one serves the demo/eval rungs in-process, the other serves the app, and a real OEM corpus
  will replace the asset without touching the fixture.
- **The asset cannot break silently, because it is guarded at BUILD time.** The delivery decision
  introduced a failure mode the JVM gate could not otherwise see: a malformed, refused or empty asset
  would fail **on the device, at launch, with a driver in front of it**, while every `:rag` unit test
  and every wiring test kept passing — because they build their own bundles in memory.
  `ShippedKnowledgeBundleTest` therefore reads the file from the module that packages it, parses it
  with the production parser, ingests it with the production ingestor, and queries the result through
  the production retrieval port. A broken shipped corpus fails `gradlew test`, not a launch. It lives
  in `:app`'s test source set rather than `:testing` (where the structural guards live) because
  `:testing` declares `:domain` only — a guard that cannot NAME `:rag` types could only be a
  hand-rolled JSON check, which is free to disagree with the parser it is standing in for.
- **The corpus is not part of the memory fallback.** The asset is read ONCE, before either graph
  construction, so the existing in-memory fallback stays a fallback for the durable STORE only: a
  shell that lost its durable memory must not silently trade its shipped corpus for the fixture one.
- **`parseFromFile`'s consumers are now tests** — a direct consequence of the content seam, stated
  rather than left for a reader to discover. It is kept because a portable FILE format without a file
  reader is odd, and its file-naming property (below) is asserted where the reader lives.

### D8 — The dependency, and the guard that did not cover it (F2) — gap closed the same day

`:rag` gains `kotlinx-serialization-json` and the serialization plugin — allowed (a pure-Kotlin
library, not Android and not an AI framework; `:app`'s build script already calls `kotlinx.*` "the
sanctioned third-party family", and the same pairing is used by `:agent` and `:app`), and it does not
disturb the module's `:domain`-only *module* edge.

It is recorded here because **no guard policed it**: the `:memory`/`:rag` boundary guard matches
import names (`android|androidx|com.google.android`, `langgraph|langchain`) and never reads the build
script, while its own KDoc claims it stops "a silent dependency-direction erosion". This addition rode
in on that gap.

> **Amendment (same day): the gap is closed rather than named.**
> `ModuleBoundaryTest` gains *"the L4 halves declare only Part 27's dependencies, not just Part 27's
> imports (ADR-065 D8)"*, which pins what the import scan cannot see: `:memory` and `:rag` declare
> **exactly** `project(":domain")` (a sideways edge now fails even if it never appears as an import),
> test scope names `libs.kotlin.test` and nothing else (a test-scope framework is how a
> production-looking dependency usually sneaks in), and production scope names only an explicit
> allow-list — `:rag` = the JSON runtime, `:memory` = nothing. It scans the build script's TEXT with
> a multiline pattern rather than line by line, because a declaration wrapped across lines is exactly
> how a dependency hides from a guard, and a guard that reformatting can evade is worse than none.
> **The gap was measured before it was closed**: `:testing:test` is UP-TO-DATE after a build-script
> edit — Gradle cannot see a file a test reads at runtime as an input — so the falsification only
> bites under `--rerun-tasks`, which is P13's cached-green lesson applying to a guard written to
> catch exactly this. With `--rerun-tasks`, adding one library to `:rag` fails that test and only
> that test (15 run, 1 failed); the probe was removed and the tree verified clean.

### D9 — What this rung does not do

- **No model selection.** The embedding and reranker cells stay `OPEN — MODEL BENCHMARK`; the fitted
  provider here is the same model-free baseline ADR-039 measured.
- **No corpus data.** No OEM bundle is committed. Phase 0.4 §22's corpora remain **DATA REQUIRED**
  (ADR-039 D1's own recorded gap) — what this rung proves is the intake path, never corpus quality.
- **No on-device re-run of the shell suite.** The delivery change is proven at the packaging level
  (the asset is in the APK, and its content is byte-equivalent to the two fixture documents the shell
  bound before), not by re-running `connectedDebugAndroidTest` — so no part of this amendment is
  device-verified, and it must not be worded as if it were.
- **No corpus data.** The shipped bundle is fixture-grade content: it exercises the path, and §22's
  corpora stay DATA REQUIRED (D9's first bullet stands unchanged).
- **The asset read happens on the main thread** at `bindGraph()`. For a 1 KB bundle that is nothing;
  for a real corpus it must move off it, which is a decision for the rung that ships real data.
- **No wire shape, no contract section, no module edge, no tool catalog entry, no policy path.**
- **No claim over existing corpora:** the default path (`okfBundleJson = null`) is behaviour-identical,
  including that it still ignores `KnowledgeCorpus.ingest`'s exclusion report — a pre-existing
  asymmetry, now visible because the bundle path is stricter, and left alone rather than quietly
  changed under this rung.
- **No wire shape, no contract section, no module edge, no tool catalog entry, no policy path.**
## Results

- `./gradlew test --rerun-tasks` — **1176 tests, 0 failures, 0 errors** against ADR-064's 1134
  baseline: **+42**, reconciling exactly as `:rag` 61 → **96** (+35: `OpenKnowledgeFormatTest` 20,
  `OpenKnowledgeIngestorTest` 15), `:app` 150 → **156** (+3 `RagWiringTest` cases and 3 in
  `ShippedKnowledgeBundleTest`) and `:testing` 27 → **28** (the D8 dependency-set guard), with every
  other module unchanged (their sum is 859 in all three states). `:aaos-shell` stays 64.
  `sh tools/verify-setup.sh` **PASS**. The count is reported as `1112 JVM + 64 :aaos-shell = 1176`,
  totalled across both result directories — ADR-037's counting correction, applied rather than
  re-learned. (The rung's own commit recorded **1171**; the delivery amendment added 4, the D8
  amendment 1 — each stated because a gate number that moves without its delta named is how a
  published count stops being checkable.)
- **Boundary guards re-run explicitly, not assumed** (ADR-035's habit): `ModuleBoundaryTest`
  **14/14**, including the `:memory`/`:rag` purity guard that covers this change, and
  `SlmEngineBoundaryTest` — the release-shell guard P13 found RED under a cached green — green.
- **Three guards were falsified rather than asserted**, each by breaking the production line or the
  shipped artifact and watching exactly the intended test fail, then restoring it and confirming the
  trees were clean:
  - Neutralizing the refusal path → exactly the **4 refusal/consistency tests fail**, the other 8 pass.
  - Neutralizing `AuroCopilotGraph`'s `require` → exactly the **construction-failure test fails**.
  - Spelling the shipped asset's `trustLevel` as the enum NAME (`PROJECT_AUTHORED`) — the exact defect
    D1 exists to prevent → exactly **2 of 3** `ShippedKnowledgeBundleTest` cases fail (ingest, and the
    retrieval that depends on it), while the identity case correctly still passes. This is the check
    that makes the delivery route safe rather than merely wired.
- **Packaging verified, not assumed.** `:aaos-shell:assembleDebug` green and the APK inspected:
  `assets/okf/knowledge.okf.json` is present (1033 bytes). The corpus reaches the device because the
  delivery path was verified end to end (commit → Gradle asset merge → APK → shell read), not because
  an asset directory now exists in the tree.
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
- **F1 (delivery route open)** → **closed by the D7 amendment**: the route is decided (a read-only
  asset handed over as content), wired in `:aaos-shell`, and guarded at build time. The finding's
  value survives the fix: it is what made the seam's shape a decision rather than a default.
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

**The shipped bundle is fixture-grade content, and no claim rides on it** (D7/D9 — the app now
ingests a real bundle, but §22's corpora remain DATA REQUIRED, so this is the path working, not
knowledge); **no on-device run of the shell suite was performed for the delivery change**, which is
proven at the packaging level and by byte-equivalence with the documents the shell bound before;
the asset read is on the main thread and must move off it before a real corpus ships; no model
selection of any kind
(D9); the single-writer limit is documented and test-pinned, **not enforced** (D3); the
batch-uniqueness contract of `RawDocument.documentId` is still its caller's invariant; `language`'s
`"EN"`/`"en"` split is declared, **not resolved**, and stays inert only until the first language
filter exists (D1.2); the `:rag` dependency-set guard is named and **not written** (D8); no
performance measurement of bundle parsing or of re-ingestion cost; the JSON codec's behaviour is
validated against one kotlinx-serialization version; and the rung's own origin — an uncommitted,
non-compiling artifact with no plan record — is preserved here rather than tidied away, because how it
got there is the part a later reader cannot reconstruct from the diff. No frozen boundary, wire shape,
module edge, dependency set or policy path moved — **no ACR**.
