# ADR-015: Every cross-boundary object carries `schemaVersion`

- **Status:** Accepted
- **Introduced by:** Interface/Schema/Contract Specification §15 (post-freeze)
- **Source:** extracted verbatim from `docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`

## Decision

Every cross-boundary object carries `schemaVersion`, additive-only for non-breaking change, so
`:domain`-consuming modules can detect a breaking shape change at parse time rather than failing
silently deep in a pipeline.
