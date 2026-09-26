# ADR-054: Production-readiness pass P10 — a crash leaves evidence, and the driving context becomes real

- **Status:** Accepted (2026-09-26). **Rung P10 of the production-readiness pass** (the planned
  ADR-054 scope: logging/crash surface + the driving-state awareness that merge-day order 1
  converges on; the full structured-logging track is scoped below).
- **Introduced by:** the audit's findings: no crash surface anywhere (an uncaught exception was
  a silent process death with no evidence), and the `ContextAssembler`'s `drivingContextSource`
  seam — declared in Sprint 4, consumed by the prompt renderer, and bound by NOTHING — so the
  model never saw speed even on the real-CarService rung where the read exists.
- **Does NOT need an ACR.** The crash handler is shell-internal platform wiring; the driving
  context flows through the EXISTING `DrivingContextSource` seam (`:agent`, declared since
  Sprint 4) and the spec §9 `DrivingContext { speed, gear }` shape — no wire shape changes.
  The source reads through the adapter's OWN `getProperty` port; no new vehicle surface, no
  tool-catalog entry, no module edge moves.
- **Amends:** ADR-046 D5's remaining named deferral (the crash surface half); the ADR-019 D2
  fail-closed posture is applied to a new read, not changed.

## Decisions

### D1 — The crash handler logs, then still terminates

An uncaught exception is logged (exception CLASS + stack trace to logcat — the §22 never-log
rule governs what reaches the DRIVER surface, and logcat is a diagnostic channel, not the
driver) before the platform's default handler runs. Swallowing uncaught throws was rejected:
a process that continues past an unexpected throw is a corrupted half-state wearing a smile —
the same reasoning that keeps the durable stores fail-closed at construction. The intended
production surface (a driver-facing "something went wrong" state with recovery) rides on the
P4 turn-failure surface for turn-scoped failures; process-death recovery is the restart path
P6 built (durable history restore).

### D2 — The driving context reads the real speed, fail-closed, and never guesses

The production source binds when the capability registry reports `VEHICLE_SPEED` as supported
and readable (§14: discovery wins); each assemble does ONE adapter read and maps a numeric
value into `DrivingContext(speed, gear = null)`. A refused or failed read yields **absent**
context — never a guessed or stale value. Gear stays null: nothing in the frozen catalog
exposes a gear property, and a fabricated gear would be worse than none. The seam's "present
only when safety-relevant" contract is honoured by the assembler's existing logic; this rung
only binds the source it always wanted.

### D3 — Scope statement: what structured logging is deliberately NOT here

A full §22-constrained logging framework (levels, sinks, rotation, a never-log enforcement
guard over message content) is a rung of its own and is NOT claimed; what lands is the crash
evidence path and the existing discipline (exception class names at every seam — ADR-037 D5,
ADR-045 D2, P4 D3). The enforcement guard over free-text logging is named as owed for a
future rung. The merge-day driving-state work (UX-mode closed enum, 3-valued fail-closed
UNKNOWN, VHAL-injection device proof) rides on this binding but needs its own record when it
lands.

## Results

- JVM gate +2 (`DrivingContextWiringTest`: present-with-real-value/no-guessed-gear,
  failed-read-absent); `:app` and `:aaos-shell` compile green.
- **Not claimed** — no device proof of the crash path (a deliberate crash on-device is the
  next device pass's work); no gear context; no structured-logging framework; no driving-state
  UX mode. No frozen boundary, wire shape, module edge or dependency set moved — **no ACR**.
