# Merge-day orders 2–4 — UNBLOCKED (all ACRs resolved; recorded 2026-09-26, updated 2026-10-01)

**Status (2026-10-01):** **Orders 2–4 are UNBLOCKED.** All five ACRs are now decided: ACR-C on
2026-09-29 (option (b), implemented as ADR-066/067), and **ACR-A, ACR-B (platform-literal scheme),
ACR-D and ACR-E on 2026-10-01 — accepted by the user and filed as ADR-070**. This file remains as
the record of what was blocked, on which decision, and what the acceptance unblocked. The unblocked
work itself lands through the normal loop — one rung at a time, each with its own ADR — in the
dependency order ADR-070 records (discovery before telemetry).

## The gate (now satisfied)

The gate was: nothing lands until the corresponding ACR is **accepted by the user** (freeze §15).
Order 1 (driving-state awareness) was never blocked: its binding landed in P10 (ADR-054 D2), and
its UX-mode/contract work proceeded as ADR-062/063.

## Order 2 — Capability discovery behind `VehicleAdapter` — **UNBLOCKED 2026-10-01**

| Was blocked on | Resolution |
|---|---|
| ACR-A | **ACCEPTED 2026-10-01** (ADR-070) — discovered-but-non-catalog properties may be read as context, never as tools; the 8-tool catalog stays frozen. |
| ACR-B | **ACCEPTED 2026-10-01** (ADR-070) — platform-literal id in the binding table, internal domain id at the boundary; the explicit vendor-id list is drafted and tested at the discovery rung's own ADR. |

**Unblocked:** capability discovery rides the existing `CapabilityRegistry.refresh` path; the P10
driving-context binding is the pattern.

## Order 3 — Denial-reason taxonomy + permission audit

| Blocked on | Question for the user |
|---|---|
| ACR-D | **ACCEPTED 2026-10-01** (ADR-070) — the per-permission device-pass audit is standing rung work; the P1 pattern (forced state + counted decision) is the instrument, `DEVICE_PROOF` lines guardian-checked. |
| ~~ACR-C~~ | **RESOLVED 2026-09-29 — the internal-mapping arm.** The taxonomy stays
`:domain`-internal (a closed enum behind the existing fail-closed parse) and maps exhaustively onto
§7's frozen reasons at every boundary, so **spec §7 is not widened and no ACR is needed** for this
item. The driver-facing diagnosis rides a stated channel (the ADR-051 D2 / ADR-064 D1
live-activity-state shape), which is a constraint on the surface rung, not a contract change. The  full reasoning and the evidence that would reverse it are in `PORT_ACR_DRAFTS.md` |

**Unblocked:** the taxonomy landed as ADR-066 with its stated channel as ADR-067 (2026-09-30);
the audit schedule joins the device-pass ladder as of 2026-10-01 (ACR-D accepted, ADR-070).

## Order 4 — Telemetry breadth (EV set, gear table, decoders) — **UNBLOCKED 2026-10-01**

| Was blocked on | Resolution |
|---|---|
| ACR-E | **ACCEPTED 2026-10-01** (ADR-070) — the EV set, gear table and one shared decoder land as additive, schema-versioned context fields, never tools; the field list is settled at the telemetry rung's own ADR. |

**Unblocked:** the EV property set and gear table route through the P10 driving-context pattern
(`DrivingContext.gear` gains its first real source; the null there is ADR-054 D2's recorded
honesty). Order 4 follows Order 2 — its bindings use ACR-B's scheme and ACR-A's posture.

## Why this is a record and not silence

The pass's own rule: a rung that cannot proceed states why instead of drifting. These five
decisions were the user's; the ladder asked once per decision, stated the cost, and every one
was answered — four on 2026-10-01 (ADR-070), one on 2026-09-29 (ACR-C, implemented as
ADR-066/067). No port-ladder work remains parked on an ACR.
