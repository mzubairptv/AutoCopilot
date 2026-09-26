# Merge-day orders 2–4 — BLOCKED on ACR decisions (recorded 2026-09-26)

**Status:** Working record, not an ADR. Orders 2–4 of the port-agents merge-day plan are
blocked on the five parked ACR decisions; this file states exactly what is blocked, on which
decision, and what unblocks it. P11's deliverable is this record — the work itself cannot
proceed without a human ACR, and starting it would be the architecture doing the user's job.

## The gate

Nothing below lands until the corresponding ACR is **accepted by the user** (freeze §15).
Order 1 (driving-state awareness) is not blocked: its binding landed in P10 (ADR-054 D2), and
its UX-mode/contract work proceeds when merge day starts.

## Order 2 — Capability discovery behind `VehicleAdapter`

| Blocked on | Question for the user |
|---|---|
| ACR-A | May the shell expose discovered-but-non-catalog properties as **context** (never as tools)? Spec §3.1 freezes the 8-tool catalog; every new addressable property needs its own ACR. |
| ACR-B | Which vendor-extended property ids route through the adapter, and by which id scheme (platform literal vs. internal domain id)? |

**Unblock:** ACR-A + ACR-B accepted → capability discovery rides the existing
`CapabilityRegistry.refresh` path; the P10 driving-context binding is the pattern.

## Order 3 — Denial-reason taxonomy + permission audit

| Blocked on | Question for the user |
|---|---|
| ACR-C | New `PolicyDecision` reason kinds are **contract-spec changes first** (§7's closed vocabulary). Accept widening the spec, or keep the taxonomy internal to `:domain` with a mapping? |
| ACR-D | The runtime permission audit needs the request path proven reachable **without auto-granted test helpers** — accept the audit's cost (a device pass per permission)?

**Unblock:** ACR-C accepted → taxonomy lands in `:domain` behind the existing fail-closed
parse; ACR-D accepted → the audit schedule joins the device-pass ladder.

## Order 4 — Telemetry breadth (EV set, gear table, decoders)

| Blocked on | Question for the user |
|---|---|
| ACR-E | Telemetry lands as **context, never as tools** — accept `VehicleState` additions through the contract spec (schema-versioned, additive)? |

**Unblock:** ACR-E accepted → the EV property set and gear table route through the P10
driving-context pattern (`DrivingContext.gear` gains its first real source; the null there is
ADR-054 D2's recorded honesty).

## Why this is a record and not silence

The pass's own rule: a rung that cannot proceed states why instead of drifting. These five
decisions are the user's; the ladder stops asking after one clear statement of the cost.
