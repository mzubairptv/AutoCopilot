# ADR-083: The Order-2 discovery rung landed — the vendor context-binding table (ACR-070 ACR-B) implemented behind `VehicleAdapter.getCapabilities()`

> **Amended by [ADR-094](ADR-094-host-closures-platform-property-ids.md) (2026-10-22):** the ODOMETER note
> ("needs a DOUBLE value type — contract change") rested on a misread id: 0x11400401 is CURRENT_GEAR.
> The odometer is PERF_ODOMETER = 291504644 (0x11600204), a FLOAT — no contract change, only an
> ACR-E field-list entry. The "absent on this image" ids were matched the same way and are unreliable.

**Date:** 2026-10-14 · **Status:** Accepted (implementation record — ACR-A/ACR-B were accepted in
[ADR-070](ADR-070-port-acrs-accepted.md); this rung executes them)

## What landed (rung 1 of `docs/FEATURE_PLAN_2026-10-14.md`)

The CarToolForge port's Order 2 (ACR-070's merge-day order), executed per ACR-A/ACR-B's
exact scheme: platform-literal id in the binding table, internal domain id at the boundary,
handwritten table (the generated-artifact route stays rejected), allowlist ∩ image exposure,
reason-carrying compatibility gate, discovery ≠ availability kept as two distinct states.

1. **The vendor context-binding table** (`AaosCapabilityCatalog.vendorContextBindings`,
   `Binding.contextOnly` additive-default-false): four invariants enforced structurally in
   the catalog `init` — vendor ids share one namespace with the catalog (duplicate id or
   duplicate propertyId/areaId pair rejected at construction), every vendor entry must carry
   `contextOnly = true` (a vendor entry without the flag would widen the tool-addressable
   surface by construction and is rejected, not policed call-site).
2. **The drafted id list** carries only VERIFIED transcriptions; every candidate that did not
   fully verify is RECORDED in comments, never silently dropped:
   - `HVAC_TEMPERATURE_CURRENT` (358614274, verified; SIGNATURE_PRIVILEGED by HVAC family
     parity — AAOS DEPENDENT: re-confirm) · `ENV_OUTSIDE_TEMPERATURE` (291504901 = 0x11600305
     per the released API reference; **master has moved to 291505923 — recorded**; NORMAL
     tier, "Normal permission" in AOSP car-lib source; NORMAL means the failure mode is safe:
     an over-optimistic grant cannot manufacture a read)
   - Expansion candidates recorded: `PARKING_BRAKE_ON` (value verified twice, permission tier
     NOT verifiable from public sources this pass — held out rather than guessed; the
     ADR-062-class defect a tier guess would be), `TIRE_PRESSURE` (needs an area-id
     decision), `ODOMETER` (needs a DOUBLE value type — contract change), `INFO_*` (STRING
     type), `EV_*` (belongs to R2 / ACR-E).
3. **Discovery surfaces both tables** (`getCapabilities` maps `bindings + vendorContextBindings`,
   each capability carrying its own `contextOnly`), and **the read path needed no widening**:
   `bindingForCapability`/`bindingForProperty` already cover both lists, so vendor reads travel
   the SAME `requireBinding -> requireExposed -> read` gate. `VehicleCapability.contextOnly`
   (additive, default false) crosses the boundary with `schemaVersion` untouched.
4. **The stub gained the one constant it was missing** (`ENV_OUTSIDE_TEMPERATURE`, build-time-only
   `carStubs`), with the master divergence recorded in its comment.

## Validation

- `:vehicle-integration:test` 171 tests green, including 8 NEW falsification tests
  (`VendorContextDiscoveryTest`): posture proofs (contextOnly true/false split), the read
  path (vendor read through the same gate, absent property fails closed as `CAPABILITY_ERROR`,
  unknown id as `CAPABILITY_ERROR`), and the structural invariants (a vendor entry with
  `contextOnly = false` rejected; a colliding id rejected).
- Repository-wide `./gradlew test` **BUILD SUCCESSFUL** (the JVM gate for this rung; the
  repo's standing gate count updates at the next full ledger run).
- Guardian pass: **CLEAR TO PROCEED**, no ACR needed — no frozen boundary, spec § text, tool
  catalog, or dependency set moved. Three non-blocking notes (NORMAL-tier grantability is
  grant-free under the §4 rule even in a deny-all state — the blanket assertion was
  strengthened to assert the rule per tier; ENV_OUTSIDE_TEMPERATURE AAOS DEPENDENT re-verify;
  domain FLOAT reads surface as Double, consistent with existing FLOAT behavior).

## What is NOT claimed (device owed — Firebase Test Lab batch)

- No property id has been measured on a concrete image since 2026-10-03; the two vendor
  bindings' live exposure and read permission are unverified until then (fail-closed fail —
  they would discover `supported=false`, never fabricate).
- `PARKING_BRAKE_ON` remains unbound (tier unverified) — expansion candidate on record.
- No SLM, tool-catalog, or policy-engine change touched this rung.
