# ADR-070: The four parked port ACRs accepted — ACR-A, ACR-B (platform-literal scheme), ACR-D, ACR-E — and merge-day orders 2–4 are unblocked

- **Status:** Accepted (2026-10-01, user decisions recorded via the four-option ruling). **This is
  the acceptance record, not the implementation record.** Per `PORT_ACR_DRAFTS.md`'s own rule, an
  ACR becomes binding when the user accepts it and is filed as the next numbered ADR — this is that
  filing. **Every change these acceptances AUTHORISE still lands through the normal loop** — one
  rung at a time, implementer → tester → guardian → its own ADR, with the id list (ACR-B) and the
  field list (ACR-E) named, tested, and recorded at their rungs as the drafts require. No code
  changes in this record.
- **ACR-A — ACCEPTED.** Discovered-but-non-catalog properties may be read as **context only**
  (`VehicleState` / `ContextPack` reads), with the tool catalog **frozen at eight** (spec §3.1) and
  ADR-008's safety-critical exclusion untouched. Mechanically, when the discovery rung lands: the
  adapter's catalog binding set may carry `contextOnly = true` bindings, excluded from the
  capability registry's tool-addressable view; the tool path asserts membership in the frozen
  eight, and any ninth tool name is a guardian blocker. Spec §4/§5 gain the posture additively in
  the discovery rung's own record.
- **ACR-B — ACCEPTED, with the scheme DECIDED: platform-literal id in the binding table, internal
  domain id at the boundary** (the existing `AaosCapabilityCatalog` pattern; the generated-artifact
  route was rejected). The **explicit vendor-id list is not accepted in blank** — the rung that
  binds vendor ids drafts the list (each id naming its expected type/unit), tests each against the
  fake VHAL, records which ids the API-35 image actually exposes (unexposed = `AAOS DEPENDENT`,
  never silently dropped), and carries the list in its own ADR. A missing id on an image degrades
  to "not discovered" — the fail-closed answer the draft fixed.
- **ACR-D — ACCEPTED.** The runtime-permission audit schedule is standing rung work: each runtime
  permission's request path must be proven reachable **on device without auto-granted test
  helpers** (the P1/ADR-048 lesson — a suite that only runs the granted path is evidence of
  nothing). The P1 pattern is the instrument: forced state + counted decision, `DEVICE_PROOF|…`
  lines per permission, guardian-checked. Existing tests keep a test-only grant only where the
  granted path *as such* is what is under test; the reachability proof sits beside it. The cost is
  accepted as recurring whenever a permission or request flow changes.
- **ACR-E — ACCEPTED.** Telemetry breadth lands as **additive, schema-versioned
  `VehicleState`/`DrivingContext` context fields — never tools**: the EV set (battery
  level/capacity, range, charge rate), a gear value whose decode table rejects unknown values
  (spec §0 — never defaulted), and **one shared bitmask decoder** replacing the three reference
  apps' copies. The concrete field list is settled when the telemetry rung's ADR is drafted, with
  per-field unit-conversion tests named in the test names (m/s→km/h, kPa→bar, mL→%) and every
  field naming its source binding — a field with no live source ships as absent, not as a default
  (the aaos-monitor defaults lesson). `DrivingContext.gear` gains its first real source,
  discharging ADR-054 D2's recorded null honestly; the capacity-divisor fix is adopted as a
  read-from-config rule matching P10's posture.
- **What each acceptance unblocks (per `MERGE_DAY_ACR_BLOCKERS.md`, now updated):**

| ACR | Unblocked |
|---|---|
| ACR-A + ACR-B | **Order 2** — capability discovery rides `CapabilityRegistry.refresh`; the P10/ADR-062 context binding is the pattern |
| ACR-D | **Order 3's remainder** — the audit schedule joins the device-pass ladder |
| ACR-E | **Order 4** — the EV set + gear table route through the driving-context pattern |

  With ACR-C resolved 2026-09-29 and its stated channel closed by ADR-067, **no port-ladder work is
  parked on an ACR decision anymore** — orders 2–4 proceed on the ladder's own dependency order
  (discovery first: ACR-E's bindings use ACR-B's scheme and ACR-A's posture, so Order 2 precedes
  Order 4).
- **Precedents that bind the implementation rungs:** ADR-039 D5 (new parameters additive and
  LAST); ADR-035 D7 / ADR-042 D3 (no speculative surface without a consumer — the id list and
  field list land WITH their consumers); spec §0 (closed enums reject unknowns, never coerce);
  ADR-008 (no safety-critical tool entry, absolute); ADR-066 D2 (a taxonomy member with no
  producer is a defect — every accepted field/id names its producer before it ships).
- **Not claimed here:** nothing is implemented; no spec § is edited by this record; the
  privileged-packaging / App-Functions / manifest-widening ACRs remain undrafted by design until a
  rung needs them; no validation numbers exist yet (the rungs produce them).
