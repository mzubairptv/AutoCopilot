# ADR-017: `VerificationState` gets a `CLOSE_MATCH` distinct from `MISMATCH`

- **Status:** Accepted
- **Introduced by:** Interface/Schema/Contract Specification §15 (post-freeze)
- **Source:** extracted verbatim from `docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`

## Decision

`VerificationState` gets a `CLOSE_MATCH` distinct from `MISMATCH` (spec §8) so the Response
Generator has a state that maps to Phase 0.3 §15.5's "on, but couldn't confirm the exact value"
phrasing, rather than forcing that nuance to live only in prose logic downstream of a binary
matched/mismatched signal.
