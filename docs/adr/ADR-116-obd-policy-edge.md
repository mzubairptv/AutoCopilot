# ADR-116 — ACR-P1: `:vehicle-integration` uses the one OBD policy in `:domain-analytics`

**Status:** accepted 2026-10-30. **ACR-P1 was accepted by the owner** ("I accept ACR-P1 and ACR-S1,
implement them"). The draft with change / reason / boundaries / tests / risks is
`docs/review-pack/proposals/ACR-P1-obd-policy-edge.md`.
**Kind:** an ACR implementation. It moves one frozen boundary, the module graph: `:vehicle-integration`
gains a production edge to `:domain-analytics`.

## Decision

- **The edge.** `vehicle-integration/build.gradle.kts` now declares
  `implementation(project(":domain-analytics"))`.
  - No cycle: `:domain-analytics` depends only on `:domain`, and that is still pinned.
  - `:vehicle-integration` remains the only `android.car` importer.
- **The adapter uses the canonical copies.** `ObdLiveVehicleAdapter` and `PidDecoder` now use:
  - `ObdCommandPolicy.SETUP`;
  - `ObdCommandPolicy.isAllowed`, the borrowed link's check. The live poll narrows it to setup and
    mode 01, as before;
  - `ObdReply.lines`.
- **The ADR-110 mirrors are deleted:** `ObdLiveVehicleAdapter.SETUP`, `isReadOnly`, `READ_ONLY_DATA`
  and `PidDecoder.replyLines`. ACR-O1's read-only line (never mode 04) is now written once in the
  codebase.
- **`ObdPolicyParityTest` is deleted.** There is nothing left to compare.
- **The new guard, `ModuleBoundaryTest`** "vehicle-integration reaches domain-analytics for the OBD
  policy only (ACR-P1)", checks:
  - the production project edges are exactly { :domain, :domain-analytics };
  - the only `com.aurocopilot.domain.analytics` names imported from `:vehicle-integration`'s sources
    are `Obd*`.
  - Negative check: a planted `import com.aurocopilot.domain.analytics.TripSummary` failed it, and it
    was removed again.

## Behaviour

Unchanged. ADR-110 already made the mirrors character-identical to the canonical copies, and the
guardian verified that equivalence. Two tests that named the deleted mirror now name
`ObdCommandPolicy.SETUP`: `ObdLiveVehicleAdapterTest` (the sent-commands assertion) and
`ObdLiveAnalyticsTest`. The assertions are unchanged.

## Found on the way (separate commit 9e1b924)

- `ShellStringResourceGuardTest` failed at HEAD with `--rerun`, on `shell_conversation_mode_title`.
  That string has been declared since ADR-105 and is read nowhere, so it was removed from both
  locales.
- The failure was hidden because `:testing:test` reads other modules' files at run time without
  declaring them as inputs, so Gradle reported it up to date. `testing/build.gradle.kts` now declares
  them: `*/src/**`, build scripts, the version catalog, `.github/**`. A probe edit in `:aaos-shell`
  made the task rerun.

## Results

JVM: `:testing` 36, `:vehicle-integration` 214, `:vehicle-integration-analytics` 131,
`:domain-analytics` 40, `:aaos-shell` 149 (ObdPolicyParityTest's 3 removed), `:app` 277; 0 failures.

## Evidence level

JVM.

## Guardian audit (2026-10-30): CLEAR TO PROCEED. Follow-up applied

The ACR-P1 guard scanned only `import` lines, so a fully qualified non-`Obd` reference would have
bypassed it. It now also scans code lines (comments skipped). The `Obd*` prefix still admits any
future `Obd`-named type in `:domain-analytics`, which is the scope that was accepted.
