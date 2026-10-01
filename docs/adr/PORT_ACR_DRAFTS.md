# Port-ladder ACR drafts — five decisions for sign-off (drafted 2026-09-27)

> **STATUS (2026-10-01): ALL FIVE DECIDED.** ACR-C was resolved 2026-09-29 (option (b),
> implemented as ADR-066 with its stated channel as ADR-067). **ACR-A, ACR-B, ACR-D and ACR-E
> were accepted by the user on 2026-10-01 — ACR-B with the platform-literal id scheme — and the
> acceptance is filed as ADR-070.** The drafts below are retained as the record of what each
> decision contained; the acceptance record states the chosen options and the constraints each
> implementation rung now carries. Nothing is implemented by acceptance itself — every change
> lands through the normal loop, one rung at a time, each with its own ADR.

**Status:** Working record, not an ADR. `MERGE_DAY_ACR_BLOCKERS.md` states *what* orders 2–4 are
blocked on; this file drafts each blocked decision in the freeze §15 Architecture Change Record
template so a human can accept, reject, or amend it. An ACR becomes
binding only when the user accepts it, at which point it is filed as the next numbered ADR and
the changes it authorises land through the normal loop — implementer pass → tester pass →
guardian pass (`CLEAR TO PROCEED`) → ADR.

Context for all five: the first port rung (driving-state awareness) landed as **ADR-062** with
the accepted additive contract change. These drafts cover the remaining merge-day orders 2–4.
The port README's five decision buckets map onto these ACRs as: ACR-A/B ← order 2, ACR-C/D ←
order 3, ACR-E ← order 4; the allowlist-contents / vendor-id / App-Functions / packaging /
manifest-permission items in the README's "ACR decisions the user will need to make" list are
carried inside ACR-A, ACR-B, ACR-E and named where they are *not* yet drafted (packaging + App
Functions are deliberately not part of orders 1–4; they get their own ACR when a rung needs
them).

Each draft follows freeze §15's required fields: change / reason / problem / impact / migration /
risk / validation. A **Decision needed** line states the one question for the user.

---

## ACR-A — Discovered-but-non-catalog properties as CONTEXT (never as tools)

- **Change:** allow the adapter's discovery path to surface properties *outside* the frozen
  catalog into **context only** (`VehicleState` / `ContextPack` reads), with **no**
  tool-catalog entry, ever, for anything not in spec §3.1's eight tools. Mechanically: the
  `AaosCapabilityCatalog` binding set becomes data that may include `contextOnly = true`
  bindings, and those bindings are excluded from the capability registry's tool-addressable
  view.
- **Reason:** order 2 (capability discovery) exists because the four reference apps read far
  more than the eight catalog capabilities — CarToolForge profiles ~dozens of properties, and
  the P10 driving-context pattern already reads one non-tool capability (speed) as context.
  Without a sanctioned context-only path, every discovery widening is either blocked or sneaks
  in as a tool.
- **Problem:** spec §3.1 freezes the 8-tool catalog; ADR-008's safety-critical exclusion is
  absolute. "Read for context" and "addressable as an action" are currently the same registry
  population, so widening context is indistinguishable from widening the addressable surface.
- **Impact:** contract spec §4/§5 gain an explicit context-only binding posture; the
  `CapabilityRegistry` keeps one truth (what exists) with a derived view (what may be
  commanded); `:tooling` never sees a context-only id; no wire shape changes to existing
  entries; additive only.
- **Migration:** existing catalog entries stay tool-addressable exactly as today; context-only
  entries arrive additively and the registry's tool path filters them out. Suite re-run proves
  no existing tool resolution changes.
- **Risk:** a context-only property could leak into a prompt as if actionable, or a future rung
  could flip a flag and silently widen the catalog. Mitigations: the tool path asserts
  membership in the frozen eight, and a guardian check treats any ninth tool name as a blocker.
- **Validation:** JVM tests asserting (a) a context-only property is readable through the
  adapter/context path and (b) absent from every tool-addressable surface; guardian audit
  against ADR-008 and spec §3.1.
- **Decision needed:** *May the platform read discovered but non-catalog properties as context,
  with the tool catalog staying frozen at eight?*

## ACR-B — Vendor-extended property ids: which ones, and by which id scheme

- **Change:** authorise a **named, explicit** set of vendor-extended property ids for context
  reads (the ACR must list them; "all vendor properties" is not a reviewable decision), and fix
  the id scheme: **platform literal id in the binding table, internal domain id at the
  boundary** (the existing `AaosCapabilityCatalog` pattern), or car-api-hello-world's generated
  vendor-id artifact route.
- **Reason:** the reference apps read vendor-extended ids (car-api-hello-world's vendor
  counters, CarToolForge's YAML allowlist). The P7 permission work already proved that
  grantability is per-property-class truth we must model, not assume.
- **Problem:** vendor ids are OEM-specific; a wrong id is a silent no-read, and an
  allow-on-request posture would let an unreviewed id into the addressable space.
- **Impact:** binding-table entries (data, not code) per approved id; no tool entries; the
  context-only posture from ACR-A applies; no module edge moves.
- **Migration:** none for existing entries — ids are additive; a missing vendor id on an image
  degrades to "not discovered", which is already the fail-closed answer.
- **Risk:** an OEM image where the id means something different; mitigation — the id list names
  the expected type/unit per entry, and discovery proves presence before a read is attempted.
- **Validation:** per-id JVM read tests against the fake VHAL, and a device pass on the API-35
  image for whichever ids the image actually exposes; ids it does not expose are recorded as
  `AAOS DEPENDENT`, not silently dropped.
- **Decision needed:** *Approve the explicit vendor-id list (attachment of this draft) and pick
  the id scheme: platform-literal in the binding table (recommended) or generated-artifact
  resolution?*

## ACR-C — Denial-reason taxonomy: spec widening or internal mapping — **RESOLVED 2026-09-29: option (b)**

**Decision (user-directed, 2026-09-29): keep the taxonomy internal to `:domain` as a closed enum
behind the existing fail-closed parse, with an exhaustive mapping onto §7's frozen reason set at
every boundary. Spec §7 is NOT widened, so no contract change and no ACR.**

The reasoning, so the next reader can re-open it with an argument rather than a preference:

1. **The distinction is an environment fact, not a domain semantic.** "never declared" vs
   "declared-but-denied" is a property of the image/package (marketing name, build, OEM grants),
   which is precisely the detail the adapter layer exists to absorb. §7 is the platform's own closed
   vocabulary; putting deployment specifics in it buys wire visibility for something the core does
   not reason about.
2. **Promotion stays cheap; retraction does not.** If a later rung demonstrates the shell genuinely
   needs the distinction *on the wire*, promoting one member from the internal enum into §7 is a
   small additive ACR with evidence in hand. The reverse — shipping closed-enum members nothing
   consumes — is the shape ADR-035 D7 and ADR-042 D3 both recorded as a mistake (a speculative
   public surface kept alive by nothing).
3. **The parse stays fail-closed either way.** The internal enum is closed and unknown values are
   still rejected; the mapping table is the single place the two vocabularies meet and gets one test
   per member, so a member that lost its mapping would fail a test rather than collapse two denial
   kinds into one driver-facing sentence.
4. **The condition that goes with it (a constraint on the surface rung, not on this decision):** the
   driver-facing diagnosis must be fed through a **stated channel**, not invented at the surface —
   the live-activity-state precedent (ADR-051 D2 for the turn phase, ADR-064 D1 for the driving
   mode) is the shape to copy, and §21/§22 still govern the wording (structured reason in,
   resource-rendered text out; no permission internals in driver-facing text).
   **Amendment 2026-09-30 (satisfied by ADR-067, with the carrier changed):** the surface rung landed
   and fed the diagnosis through the **turn's outcome** (`CommandResult.Denied` → the shell badge and
   its spoken state description) rather than live activity state. The **requirement** here — stated
   channel, not invented at the surface — is met; the precedent named above was the shape guessed at
   before the rung existed. The reasons, recorded in ADR-067 D1: a denial is a *settled per-turn*
   fact rather than state that changes mid-turn (which is why ADR-051 D2 needed the live carrier), and
   a **group read produces several distinct denials at once** (`GroupEntry.Denied` per member), which
   a single live value cannot hold without inventing a rule for picking a winner. The taxonomy itself
   still never crosses the wire — §7 is unchanged — so this remains option (b).

**What would change this answer:** a surface that must act on the distinction without any path to
live activity state (i.e. a wire-only consumer), or a second consumer that needs it in the same
shape. Either is worth an additive §7 ACR with that evidence attached. The draft fields below are the
record of what option (a) would have been.

### (as drafted) ACR-C — Denial-reason taxonomy: spec widening or internal mapping

- **Change:** either (a) widen contract spec §7's closed `PolicyDecision` reason vocabulary with
  new denial kinds, or (b) keep the taxonomy internal to `:domain` (a closed enum behind the
  existing fail-closed parse) and map it onto the frozen reason set at every boundary.
- **Reason:** order 3's real gap, read from the tree: P7 (ADR-052) landed
  `PlatformShellPermissionState` + `CarPermissionProtection` (CAR_INFO normal, CAR_SPEED
  dangerous, CONTROL_CAR_CLIMATE signature|privileged), but the tree cannot yet distinguish
  **"never declared"** from **"declared-but-denied"** — the two failure signatures
  car-api-hello-world treats as different user problems ("permission is null" vs "requires …").
  A driver-facing diagnosis that collapses them is the P1-class defect (a refusal the driver
  cannot act on).
- **Problem:** §7's reason set is closed and mirrored on the wire; adding members is a contract
  change with schema implications, while an internal taxonomy that never crosses the boundary
  risks being invisible to the surface that needs it.
- **Impact:** option (a) is an additive wire change (new closed enum members — unknown values
  still rejected, spec §0); option (b) is `:domain`-internal with a pinned mapping table and no
  wire change. The diagnostic **surface** rendering either is a shell rung of its own.
- **Migration:** option (a) additive members only — no existing reason is renamed or removed;
  option (b) no migration at all, but the mapping table must be exhaustive (a mapping test per
  member).
- **Risk:** a taxonomy that leaks permission internals into driver-facing text (§22 governs the
  driver surface); mitigation — reason kinds are structured data, wording stays resource-based
  and separately reviewed.
- **Validation:** one test per reason kind; a mapping exhaustiveness test under (b); guardian
  check that no diagnostic path claims a permission state it did not observe.
- **Decision needed:** *Widen spec §7's closed reason set (a), or keep the taxonomy internal
  with a mapping (b)?*

## ACR-D — The runtime permission audit's cost: a device pass per permission

- **Change:** authorise the permission audit schedule — each runtime permission's **request path
  proven reachable without auto-granted test helpers**, on device, one pass per permission —
  as recurring rung work.
- **Reason:** the P1 lesson (ADR-048) and car-api-hello-world's test-only grant helpers: a suite
  that only ever runs the granted path is evidence of nothing; it stayed green over a production
  request path that did not exist.
- **Problem:** each audit is an emulator pass (RAM-gated on this host) and its cost recurs every
  time a permission or request flow changes.
- **Impact:** no code shape change — an accepted schedule plus test *policy*: instrumented tests
  must assert the gate's decision and counted action rather than pre-granting.
- **Migration:** existing tests that auto-grant keep their grant only where they are testing the
  granted path *as such*; the audit adds the reachability proof beside them.
- **Risk:** audit fatigue — a schedule that is skipped by habit; mitigation: the ADR records the
  list and the guardian checks the device-proof lines (`DEVICE_PROOF|…`) exist for each.
- **Validation:** the P1 pattern (forced state + counted action), applied to each permission the
  shell declares; results recorded with the measured evidence, deferrals stated.
- **Decision needed:** *Accept the per-permission device-pass cost as standing rung work?*

## ACR-E — Telemetry breadth as context (EV set, gear table, decoders)

- **Change:** accept additive `VehicleState` / `DrivingContext` additions through the contract
  spec (schema-versioned, additive) for the telemetry set — EV fields (battery level/capacity,
  range, charge rate), a gear value with its decode table, and the shared bitmask decoder —
  **as context, never as tools**.
- **Reason:** order 4; AndroidAutomotive's EV read set is the breadth the shell's future
  surfaces want, and `DrivingContext.gear`'s `null` is ADR-054 D2's recorded honesty — the gear
  column has never had a source. The decoder is the one piece all three reference apps
  re-implement; building one validated decoder is the anti-duplication win.
- **Problem:** every new field is a contract-spec change; a decoder that silently coerces an
  unknown value repeats the closed-enum violation class (spec §0) — unknown must be rejected or
  explicitly modelled, never defaulted.
- **Impact:** additive spec fields; new bindings in the adapter (platform ids; ACR-B's scheme);
  no new tools; the shell renders these only after its own screen rungs; `:domain` stays
  dependency-free.
- **Migration:** additive defaults stay `null`/absent; `gear` gains its first real source
  without changing its type; the capacity-divisor fix (AndroidAutomotive's hardcoded `MAX_WH`)
  is adopted as a read-from-config rule, matching P10's existing honesty.
- **Risk:** breadth without provenance — a field that is never updated must not ship looking
  signal-backed (the aaos-monitor defaults lesson); mitigation — every field names its source
  binding, and the mock/state tests pin which fields are signal-backed vs absent.
- **Validation:** per-field JVM tests with unit conversions named in the test name (m/s→km/h,
  kPa→bar, mL→%); the shared decoder validated against its bitmask set with unknown rejected;
  device sequence via the VHAL harness for whichever fields the image exposes.
- **Decision needed:** *Accept the telemetry additions as context-only contract changes, with
  the specific field list settled when the rung's ADR is drafted?*

---

## What acceptance unblocks (from `MERGE_DAY_ACR_BLOCKERS.md`)

| ACR accepted | What can start |
|---|---|
| ACR-A + ACR-B | Order 2: capability discovery rides the existing `CapabilityRegistry.refresh` path; the P10/ADR-062 context binding is the pattern |
| ACR-C | **RESOLVED 2026-09-29 — not parked.** Option (b): the taxonomy is `:domain`-internal behind the existing fail-closed parse, mapped exhaustively onto §7 at every boundary, spec §7 unchanged. Order 3's taxonomy work is therefore UNBLOCKED; only ACR-D (the audit's cost) remains for that order. |
| ACR-D | Order 3's audit schedule joins the device-pass ladder |
| ACR-E | Order 4: the EV set + gear table route through the driving-context pattern; `DrivingContext.gear` gains its first source |

**Not yet drafted here, by design:** privileged packaging / platform signing, the App Functions
`BIND_APP_FUNCTION_SERVICE` seam, and manifest permission widening. No order 1–4 rung needs
them; they get their own ACR when a rung does (the packaging triad and the manifest↔privapp
consistency rule are documented in the port skills).
