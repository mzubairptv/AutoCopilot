# ADR-059: Production-readiness pass P12 — hardening and hygiene sweep, and the honest list of what stays open

- **Status:** Accepted (2026-09-26). **Rung P12 of the production-readiness pass** (new rung,
  ADR-055 numbering; the ladder's final rung in the approved plan).
- **Introduced by:** the pass's P2-class findings (correctness with no user-visible failure)
  and the hygiene residue the earlier rungs recorded.
- **Does NOT need an ACR.** `countAll()` is an additive `ConversationMemoryStore` port method
  (a new capability on a `:memory` port — the ADR-040 D3 pattern: the port grows without
  changing any existing signature); the shell change swaps one read for another. No wire
  shape, module edge or dependency set moves.
- **Amends:** ADR-037 D7 (the stored-turn count's implementation).

## Decisions

### D1 — The §20 stored-turn count stops decrypting history

`countAll()` replaces the `recentTurns(500).size` read: the count was the only consumer that
read no content, so the old read paid a full durable decode (up to 500 payloads, per render)
to produce an integer. Both store implementations answer in O(1) on their in-memory list; the
durable store's list is already loaded at construction (fail-closed), so no payload read
happens at count time at all. The retired `STORED_TURN_VIEW_LIMIT` constant is removed with
the read that needed it.

### D2 — What stays open, stated (the sweep's second half is the list)

- **Pending-confirmation clipped turn** (ADR-050's open limitation, 99.21dp vs the 99dp
  floor): NOT fixed here — reclaiming the 12dp means either breaking a 76dp touch target or
  compressing the prompt's legibility, and both options need a device measurement to choose
  honestly. It remains the recorded tripwire; the guard will fail if it gets WORSE.
- **Monochrome icon layer, `versionCode` bump, native-speaker Urdu review, a real TalkBack
  session**: outside this host's reach (a launcher-tint check and a human review each), named
  so they stay visible rather than silently expired. `versionCode` moves when the next
  release build is cut — it is release metadata, not code, and faking it now would desync it
  from the build that actually ships.
- **Repo hygiene**: `.freebuff/` was already ignored at Rung 0; `NEXT_PLAN.md` is consumed by
  this pass and should be deleted at the next rung boundary (its own header requires it once
  consumed, and its content is superseded by ADR-051…059 plus this file); the root
  `build_sprint27_*.log` / `compile.log` / `emulator-p3.log` files are gitignored build
  residue, deletable at will. The port-agents kit fixes stay outside this repo (no gate cost).

## Results

- JVM gate **1069 / 0 / 0** (unchanged count: the conformance suites gained `countAll`
  assertions through the existing store tests, not new test classes — the port change is
  proven by the two implementations the suites already exercise); every module green.
- **Not claimed** — the clipped-turn fix, the icon/version/review items above, and every
  device-side proof named across P4–P10 (owed to the next device pass, as each record states).
