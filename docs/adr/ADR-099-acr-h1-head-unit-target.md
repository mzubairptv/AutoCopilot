# ADR-099 — ACR-H1 accepted: the head-unit target (driving state from speed, OBD_ADAPTER as a graph origin, Android 12+)

**Date:** 2026-10-22
**Status:** ACCEPTED. The user decided the ACR; the host parts are implemented and tested. The guardian
audits this commit. The shell build target is ADR-100.
**Amends:** ADR-062 (driving state), ADR-091 D4 (graph origin), and the `VehicleAdapter` and
`VehicleDataOrigin` KDoc.

## ACR-H1 (freeze §15)

1. **Change.** A head-unit build whose vehicle binding is the OBD-II live adapter (ADR-098):
   - its driving state comes from speed;
   - its graph declares `OBD_ADAPTER`;
   - it targets Android 12+.
2. **Reason.** The user asked for the app on "both AAOS + infotainment systems" and chose Android
   head units.
3. **Problem.**
   - ADR-062 forbade a speed-derived driving state. A head unit has no platform driving-state
     service, so it would have read UNKNOWN forever. The rail, Live, Diagnostics and Trips, and the
     parked-only OBD card (ADR-091 D6) would have been unreachable.
   - ADR-091 D4 refused `OBD_ADAPTER` as a graph origin, and labelling OBD data `PLATFORM` would be
     untrue.
4. **Impact.**
   - `ObdLiveVehicleAdapter`, which gets driving state and a borrowed link;
   - `AuroCopilotGraph`'s origin checks and diagnostics wiring;
   - the shell's status label (EN/UR);
   - the `:domain` and `:domain-analytics` KDoc (text only, no code).
5. **Migration.** Additive. An AAOS build is unchanged: the AAOS adapter still reads only
   `CarUxRestrictionsManager`, and PLATFORM and SIMULATED graphs behave as before.
6. **Risk.**
   - A speed of 0 is not proof of being parked: a car at a long red light becomes PARKED after 5 s.
     The user accepted this, the same trade any speed-based head unit makes.
   - Bluetooth reliability. Every gap reads UNKNOWN, the restrictive answer.
7. **Validation.** The tests below, plus a device proof on a real ELM327, owed to the device session.

## The user's decisions (2026-10-22, via question)

| Question | Choice |
|---|---|
| Driving state on a head unit | **A fresh speed of 0 held for 5 s = PARKED** |
| Data label of a head-unit build | **`OBD_ADAPTER`** (amending ADR-091 D4) |
| Minimum Android | **Android 12+ (minSdk 31)**: BLUETOOTH_CONNECT only, so ACR-O1's "never legacy BLUETOOTH" stands |

## Decisions

- **D1 — Speed-derived driving state, in `ObdLiveVehicleAdapter` only.**
  - A fresh speed of exactly 0 held for 5 s is PARKED.
  - Any fresh non-zero speed is DRIVING.
  - Inside the hold window the state stays DRIVING if it was DRIVING, else UNKNOWN. It is never
    PARKED early.
  - UNKNOWN covers: a missing, failed, stale or unsupported speed reading; a lost link;
    `disconnect`; and a new `connect`.
  - A gap in the readings restarts the hold.
  - `drivingState()` also answers UNKNOWN once the speed reading behind the answer has aged out,
    even if polling stopped without a failure.
  - The AAOS adapter is untouched.
- **D2 — `OBD_ADAPTER` as a graph origin, both ways.**
  - `AuroCopilotGraph` refuses `OBD_ADAPTER` unless the binding is `ObdLiveVehicleAdapter`.
  - It refuses `ObdLiveVehicleAdapter` under any other origin, PLATFORM, SIMULATED or undeclared.
  - Neither can be mislabelled.
  - OBD data is measured, so it keeps real trip history and carries no "(simulated)" suffix.
- **D3 — One link for live data and stored codes.**
  - An ELM327 serves one connection, so on a head unit `Obd2DiagnosticsSource` reads mode 03 over
    the live adapter's **borrowed link** (`borrowedLink()`).
  - Each send is serialised with polling under the I/O lock. Closing the borrowed link leaves the
    adapter's link open.
  - The source still wraps the link in ACR-O1's `PolicedObdTransport`.
  - With no link open, the answer is `OBD_ADAPTER_UNREACHABLE`, never "no codes".
- **D4 — The shell states the source.** "Vehicle data: from the OBD-II adapter" /
  "گاڑی کا ڈیٹا: OBD-II اڈاپٹر سے". It is a new resource and joins the native-review sheet.

## Tests

- `ObdLiveVehicleAdapterTest` (21):
  - the 5 s hold;
  - DRIVING at once;
  - the red-light case (DRIVING through the window, then PARKED);
  - an aged reading is not parked;
  - a gap restarts the hold;
  - a lost link is UNKNOWN;
  - a car with no speed PID is never parked.
- `ObdWiringTest`:
  - the origin pairing in both directions;
  - a head-unit graph reads P0133 over the borrowed link, and the live link stays usable afterwards;
  - no mode-04 command is sent.
- `SystemStatusLabelTest`: the OBD origin is named as the adapter.

## Gates

- `:vehicle-integration` 204/0, `:app` 238/0, `:aaos-shell` JVM suite 112/0.
- The full multi-module gate was not run (host memory; the user asked to skip full runs).

## Guardian blockers fixed (2026-10-22, before any wiring)

The guardian's audit of `3caddba` found three paths that failed open. They were unreachable at the
time, because nothing constructed the adapter, but they had to be fixed before ADR-100. All three are
fixed and tested:

- **B1 — a failed reconnect left the stream at PARKED.** `connect()` now resets to UNKNOWN right
  after closing the old link, so every exit, success or failure, starts from UNKNOWN.
- **B2 — a time gap did not restart the hold.**
  - Speed readings more than `DEFAULT_MAX_READING_GAP` (4 s) apart are a gap. The hold restarts,
    and DRIVING is not carried across the gap either.
  - Polls run every second, so 4 s leaves room for a slow adapter's full PID round. This value is
    HARDWARE DEPENDENT and is to be measured in the device session.
- **B3 — the stream froze when polling stopped or a read hung.**
  - An adapter-owned watchdog, ticking every 1 s, sets the **stream** UNKNOWN once no speed reading
    has arrived for 4 s. It takes only the state lock, never the I/O lock that a hung read holds.
  - The adapter is now `AutoCloseable`, and `AuroCopilotGraph.close()` stops the watchdog and closes
    the link.
- **The defect-only rethrow paths** in `poll()` set UNKNOWN before rethrowing.

Optional hardening, also taken:
- The borrowed link polices its own sends: AT setup and ACR-O1's modes 01–03 only.
- An `OBD_ADAPTER` graph refuses an `obdAdapters` factory, so a second RFCOMM connection is never
  opened.
- Not taken: holding the I/O lock for a whole codes session instead of per command. Interleaving a
  poll between setup commands fails closed (an unreadable reply), so it was left as is.

Tests:
- B1, both B2 cases (hold restart, DRIVING not carried) and both B3 cases (polling stopped, read
  hung) are pinned.
- The borrowed-link policy and the graph refusal are pinned too.

`:vehicle-integration` 210/0, `:app` 238/0.
