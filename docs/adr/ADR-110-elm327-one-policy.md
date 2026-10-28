# ADR-110 — One ELM327 setup list, one read-only allowlist, one reply cleaner

**Status:** accepted 2026-10-28 (Phase 1, step 1c; review-pack duplication finding).
**Kind:** ADR, a refactor with no intended behaviour change. No module edge is added, and the
cross-module part is drafted as ACR-P1 (`docs/review-pack/proposals/ACR-P1-obd-policy-edge.md`).

## Problem

The ELM327 knowledge was written out several times:

| What | Copies before |
|---|---|
| AT setup list `ATZ ATE0 ATL0 ATS0 ATH0 ATSP0` | `ObdCommandPolicy.SETUP` (`:domain-analytics`), `ObdLiveVehicleAdapter.SETUP` (`:vehicle-integration`) |
| Read-only allowlist (setup + modes 01-03) | `ObdCommandPolicy.isAllowed`, the adapter's private `BORROWED` check |
| Reply cleaning (upper-case, drop `SEARCHING...`, split, strip spaces) | `PidDecoder.dataBytes`, `PidDecoder.supportMask`, `Mode03Decoder.decode` |

## Decision

- **The canonical copies are in `:domain-analytics`.** These are `ObdCommandPolicy.SETUP`,
  `ObdCommandPolicy.isAllowed`, and the new `ObdReply.lines(reply)`. `Mode03Decoder` now reads replies
  through `ObdReply.lines`, and the shell's Bluetooth transport already uses `ObdCommandPolicy`.
- **`:vehicle-integration` keeps one mirror of each.** It may depend only on `:domain`
  (ModuleBoundaryTest), so it cannot import the canonical copies. Inside it:
  - the two reply cleaners are now one, `PidDecoder.replyLines`;
  - the borrowed-link check is `ObdLiveVehicleAdapter.isReadOnly`;
  - the live poll's own check is `isReadOnly` narrowed to setup and mode 01. This narrowing was the
    adapter's behaviour already.
- **The mirrors are pinned.** `ObdPolicyParityTest` (`:aaos-shell` JVM tests, the module that sees both
  sides) asserts three things: the two setup lists are equal; both sides allow exactly the same commands
  (35 commands, mode 04 included and refused on both); and both cleaners produce identical lines for
  11 replies (CAN multi-frame, SEARCHING, NO DATA, errors, blank).
- **ACR-P1 would remove the mirrors** by adding the edge `:vehicle-integration → :domain-analytics`.
  A new module edge crosses a frozen boundary, so it waits for a human decision.

## Behaviour

The behaviour is identical for every reply a transport can return. One theoretical difference remains:
`Mode03Decoder` now also splits at `>`, as the live decoder always did. Every transport returns the
text before the `>` prompt (`ObdBluetooth` stops reading at it, and so do the test fakes), so a reply
never contains one. Before, a synthetic reply with a trailing `>` was UNREADABLE in mode 03; now it is
read like the same reply without the `>`.

## Tests

- New: `ObdPolicyParityTest` (3 tests).
- Unchanged and green: `:domain-analytics` 40, `:vehicle-integration` 214,
  `:vehicle-integration-analytics` 131, and the shell's OBD tests. No pinned test changed.

## Evidence level

JVM only.
