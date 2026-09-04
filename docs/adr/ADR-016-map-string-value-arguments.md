# ADR-016: `Intent.arguments` / `ToolCall.boundArguments` use `Map<String, Value>`

- **Status:** Accepted
- **Introduced by:** Interface/Schema/Contract Specification §15 (post-freeze)
- **Source:** extracted verbatim from `docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`

## Decision

`Intent.arguments` and `ToolCall.boundArguments` use `Map<String, Value>` (a tagged-union value
type) rather than per-tool generated classes at the wire boundary. Rationale: the Tool Catalog
(Part 4) is already the single source of truth for each tool's shape via `ToolSchema`; generating
a distinct typed class per tool would duplicate that source of truth in two places that could
drift, and the whole point of L5's schema validation step is to be the place that shape-checks a
generic map against the catalog — a strongly-typed argument class would make that validation step
redundant with the compiler in a way that hides drift instead of catching it.
