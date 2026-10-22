# ADR-091 — The OBD-II adapter: stored trouble codes, read-only, over a paired Bluetooth adapter (R7, implements ACR-O1)

> **Amended by [ADR-099](ADR-099-acr-h1-head-unit-target.md) (ACR-H1, 2026-10-22):** D4's refusal of `OBD_ADAPTER` as a graph origin
> is replaced. A graph declares `OBD_ADAPTER` exactly when its vehicle binding is the OBD-II live adapter (a head unit),
> and the graph enforces this in both directions. Mode 01 live data, already inside ACR-O1's read-only modes, becomes
> that graph's vehicle data. On a head unit the stored codes travel the live adapter's own link. ACR-O1's "never legacy
> BLUETOOTH" stands, because the head-unit target is Android 12+ (minSdk 31).

**Date:** 2026-10-17
**Status:** ACCEPTED — implemented, JVM + host-render tested, guardian CLEAR TO PROCEED; device behaviour owed to the Firebase batch
**Rung:** R7 (`FEATURE_PLAN_2026-10-14.md` §2)
**Depends on:** ADR-086 (ACR-O1 accepted), ADR-076 D5 (the diagnostics shape), ADR-072 (declared origin), ADR-048 (runtime-permission pattern)

## Context

ADR-076 D5's Diagnostics surface had two producers: the platform source (always
`NO_APP_LEVEL_API` on a normal install) and the simulator (labelled demo codes). On a real car
neither yields a real trouble code. ACR-O1 (accepted 2026-10-14) adds the industry-standard
sidestep: an ELM327-class Bluetooth adapter in the car's OBD-II port, read-only.

## Decisions

- **D1 — read-only by construction.** `ObdCommandPolicy` allows exactly the `AT` setup commands
  (`ATZ ATE0 ATL0 ATS0 ATH0 ATSP0`) and OBD modes 01–03; `PolicedObdTransport` wraps EVERY adapter
  and refuses anything else before a byte is written — mode 04 (clear codes) and every higher mode
  can never be sent (tested; **mutation check**: widening the policy to admit mode 04 fails exactly
  the two policy tests). The card has no clear-codes control in any state (tested on clickable
  nodes). A write needs its own ACR.
- **D2 — the decoder fails closed** (`Mode03Decoder`): SAE J2012 byte layout to `[PCBU][0-3][0-F]{3}`;
  pre-CAN frames (three pairs, zero padding dropped), CAN single frames (a count byte then exactly
  that many pairs) and CAN ISO-TP MULTI-frame replies (a byte-count line then frames `0:`, `1:` …,
  reassembled in order and cut to the count — how a car with three or more codes answers); anything malformed, an adapter error, or a mode-01 reply where a mode-03
  one was expected is UNREADABLE — never a partial list. **`NO DATA` is "the car did not answer", not
  "no codes"**: some ECUs say it when they will not answer, and the app cannot tell (stated in the UI:
  "This does not mean no codes are stored"). Only a `43`-prefixed reply with no pairs is "none stored".
- **D3 — no Bluetooth I/O on the main thread.** `DiagnosticsSource.readDiagnostics()` is read
  synchronously by the UI state, so `Obd2DiagnosticsSource` serves its LAST reading there and does
  the I/O only in `refresh()`, which the shell runs on `Dispatchers.IO` when the driver taps "Read
  codes now" (or chooses an adapter). Nothing is read from the car until the driver asks (tested).
  `AnalyticsUiState.refreshDiagnostics()` (no default body) shows the new reading at once.
- **D4 — closed vocabulary.** `VehicleDataOrigin.OBD_ADAPTER` labels a diagnostics READING and is
  refused as a graph's declared origin (a graph's origin is its vehicle binding). Its data status is
  LIVE (measured from the car). `DiagnosticsUnavailableReason` gains `OBD_ADAPTER_UNREACHABLE`,
  `OBD_PERMISSION_NEEDED`, `OBD_NO_RESPONSE`, `OBD_UNREADABLE_RESPONSE`, each with its own words —
  and the Diagnostics surface now words EVERY reason separately (it said "not available from this
  vehicle interface" for all of them); none reads as "no codes stored" (tested).
- **D5 — the shell's Bluetooth half** (`BluetoothObdTransport`): RFCOMM/SPP to an adapter the driver
  PAIRED in the car's own Bluetooth settings — no scanning, so **`BLUETOOTH_CONNECT` only** (runtime,
  asked from the card's "Allow Bluetooth"; no `BLUETOOTH_SCAN`, no legacy permissions,
  `android.hardware.bluetooth` not required). Replies are read to the `>` prompt with a 10 s
  timeout. The chosen adapter (address + the name the driver saw) is kept in the shell's
  preferences. **Still no INTERNET permission** — `OfflineGuaranteeTest` passes unchanged.
- **D6 — the card** (`ObdAdapterCard`, closed `ObdAdapterState`: no Bluetooth / permission needed /
  choose from paired (possibly none) / chosen with a read in flight). Every action is parked-only;
  an absent mode locks (tested). A SIMULATED build has no adapter path and keeps its labelled demo
  codes (tested). EN + UR (UR not native-reviewed; on the review sheet).
- **D7 — deviations from ACR-O1's text (recorded here, as ADR-086 requires; none moves a frozen boundary).**
  (a) **Placement.** ACR-O1 named
  `:vehicle-integration` for the source. That module does not depend on `:domain-analytics` (where the
  `DiagnosticsSource` port and the codes live), so placing it there would ADD a module edge — itself an
  ACR. The source therefore lives beside the existing platform and simulator sources in
  `:vehicle-integration-analytics`, with the transport ports in `:domain-analytics` and the Bluetooth
  implementation in `:aaos-shell`. No new edge; `android.car` is untouched (Bluetooth is not `android.car`).
  (b) **Opt-in moved from the build to the driver.** ACR-O1 said a caller opts in through the declared
  origin and "a build bound to the platform or simulator origin never sees the new source". Instead a
  PLATFORM build wraps the platform source and the opt-in is the DRIVER choosing a paired adapter;
  `OBD_ADAPTER` is a reading's origin and refused as a graph's. Behaviour is identical to the platform
  source until the driver chooses (tested), and a SIMULATED build never sees the source (tested).
  (c) **"`:domain-analytics` and the Diagnostics UI untouched"** — not so: four unavailable reasons, the
  transport ports and the read-only policy were added to `:domain-analytics`, and the Diagnostics
  surface gained per-reason wording, the adapter card and the reading's freshness line. All additive.
  (d) **`BLUETOOTH_SCAN` not declared** — narrower than ACR-O1 allowed: the app never discovers devices.

## Guardian pass (2026-10-17): CLEAR TO PROCEED — clarifications fixed

- **Freshness** (ACR-O1 said adapter readings follow "the existing freshness rules"): a kept reading
  now says when it was read and its codes turn STALE after `STALE_AFTER` like every other reading
  (`dtcStatus`), so a list — or "no codes stored" — read hours ago is never shown as LIVE.
- **The protocol subset was over-claimed**: ISO-TP multi-frame replies (three or more codes from one
  ECU) were rejected; they are now reassembled (tested, including missing and out-of-order frames,
  which stay unreadable).
- **A permanent Bluetooth denial left "Allow Bluetooth" a silent dead control**: a `PermissionBlocked`
  state now routes to the app's system settings (the ADR-048 mic precedent).
- **A policy refusal was mislabelled "unreachable"**: it now has its own exception type and is rethrown
  (a structural defect must be loud). The read-only policy moved to `:domain-analytics` so the shell's
  Bluetooth transport checks it too — no caller can bypass it with the raw transport.
- **Recorded, not fixed:** `computeObdState` runs on the main thread from `onResume` (a preferences
  read and a `bondedDevices` binder call — no socket I/O; StrictMode may flag it).

## Tests (+35)

`Obd2DiagnosticsSourceTest` (16: the policy, the policed transport, a full read sends nothing above 03
and closes the socket, J2012 decoding, pre-CAN and CAN frames, NO DATA, every malformed arm, kept
reading with no extra I/O, no adapter ⇒ platform answer, unreachable / dropped mid-read, missing
permission, a rejected setup command sends no code request, ISO-TP multi-frame, broken multi-frame,
a loud policy refusal), `ObdAdapterCardHostTest` (10, incl. the settings route and freshness),
`ObdAdapterStateTest` (5), `ObdWiringTest` (4).

## Gates

- `./gradlew test --rerun-tasks --continue`: **1782 tests / 0 failures / 0 errors** — 1747 (ADR-090) + 35
- §28 demo **16/16**; `:aaos-shell:assembleDebug` + `assembleDebugAndroidTest` OK (device tests compiled, **not run**)
- `:ui-analytics:lintDebug` 0 errors, 4 warnings (all pre-existing)
- Host renders: `docs/evaluation/host-renders/2026-10-17-obd/`

## Owed to the device batch (Firebase) — not claimed here

- Whether the AAOS image exposes a Bluetooth adapter to apps at all (`AAOS DEPENDENT`); if not, the
  card states "no Bluetooth available to the app".
- **The ACR-D audit artifact is NOT written yet** (not merely unrun): the BLUETOOTH_CONNECT path has no
  forced-state seam, no counted-request hook and no `DEVICE_PROOF|…` instrumented test (ADR-048 P1's
  pieces). Owed before the Firebase batch can prove it; then the request and the pairing round trip.
- The ISO-TP and pre-CAN decoders against a real ECU (only the subset stated in D2 is supported; a
  reply outside it is unreadable, never guessed).
- A real ELM327 adapter on a real car: protocol search time, multi-ECU replies, firmware quirks. The
  protocol subset this source supports is stated above (mode 03 on pre-CAN and CAN framing); a reply
  outside it is unreadable, never guessed.
- The card's layout floor above the Diagnostics surface in both chrome languages.
