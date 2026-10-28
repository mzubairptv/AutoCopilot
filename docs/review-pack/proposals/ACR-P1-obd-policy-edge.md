# ACR-P1 — `:vehicle-integration` may depend on `:domain-analytics` (OBD policy only)

**Status:** DRAFT, waiting for the owner's decision. Not implemented.
**Raised by:** Phase 1 step 1c (ADR-110).

## Change

Add `implementation(project(":domain-analytics"))` to `vehicle-integration/build.gradle.kts`, and
allow this edge in `ModuleBoundaryTest`. Then delete the mirrors that `ObdLiveVehicleAdapter` and
`PidDecoder` keep:

- `ObdLiveVehicleAdapter.SETUP`;
- `ObdLiveVehicleAdapter.isReadOnly` and its `READ_ONLY_DATA` regex;
- `PidDecoder.replyLines`.

The adapter would use `ObdCommandPolicy.SETUP`, `ObdCommandPolicy.isAllowed` (narrowed to mode 01 for
its own poll, as now) and `ObdReply.lines`. Then delete `ObdPolicyParityTest`, which has nothing left
to compare.

## Reason

ADR-110 cut each duplicate down to one canonical copy plus one mirror, and pinned the mirror with a
parity test. A parity test only catches drift; it does not stop a third copy from appearing. With the
edge, the ACR-O1 hard line (no mode 04+) is written down once in the codebase.

## Frozen boundaries touched

- The module dependency graph (roadmap §16, freeze §17; `ModuleBoundaryTest`'s per-module allow-list).
  Today `:vehicle-integration → { :domain }`. After the change it is
  `→ { :domain, :domain-analytics }`.
- The direction stays legal. `:domain-analytics` is pure Kotlin and depends only on `:domain`, so no
  cycle forms. `:vehicle-integration` stays the only `android.car` importer.

## Tests added or changed

- `ModuleBoundaryTest`: the `:vehicle-integration` allow-list gains `:domain-analytics`. The test also
  gains an assertion that `:vehicle-integration` imports only `com.aurocopilot.domain.analytics.Obd*`
  from that module.
- `ObdPolicyParityTest`: deleted.
- `ObdLiveVehicleAdapterTest`: unchanged and must stay green, because the behaviour is identical.

## Risks

- A wider edge invites more coupling, for example the adapter starting to use analytics models. The
  import-scope assertion above is the mitigation.
- `:domain-analytics` becomes a transitive dependency of everything that depends on
  `:vehicle-integration`. It already reaches the shell, so the APK does not change.

## Alternative

Move the OBD policy into `:domain`. Rejected: `:domain` holds the frozen wire contract, and an ELM327
command list is protocol knowledge, not domain vocabulary.
