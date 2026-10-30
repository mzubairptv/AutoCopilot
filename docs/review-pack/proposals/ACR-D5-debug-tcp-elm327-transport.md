# ACR-D5 — A debug-only TCP ELM327 transport, for an ELM327 emulator on the development PC

**Status:** DRAFT, waiting for the owner's decision. Not implemented.

## Change

1. **`TcpObdLink`** implements `ObdLink` / `ObdTransport`. It is a plain socket to `host:port`,
   reads until the `>` prompt as `ObdBluetooth` does, with the same timeouts. It lives in the
   **debug source set** of `:aaos-shell` (`src/debug/kotlin`), so the release APK does not contain
   the class.
2. **Selection.** `-Paaos.obdTransport=TCP` and `-Paaos.obdTcp=10.0.2.2:35000` are read by Gradle
   for debug builds only, the same pattern as `aaos.vehicleSource=SIMULATED` ("applies to DEBUG
   only", which fails the build otherwise).
   - On the emulator, `10.0.2.2` is the development PC.
   - Target emulators: `ELM327-emulator` (Python, `python -m elm -n 35000`) and similar.
3. **The policy is unchanged.**
   - Every command still goes through `PolicedObdTransport`, the ACR-O1 allowlist (mode 04 refused)
     and the adapter's own mirror (ADR-110).
   - The TCP link is a new byte pipe under the same gate, not a new gate.
4. **Network permission.** The debug manifest needs `INTERNET` for a loopback/LAN socket.
   - It goes in `src/debug/AndroidManifest.xml` only.
   - The release manifest stays without `INTERNET`, and a release-manifest test asserts that.
   - The host is limited to a private or loopback address (`10.0.2.2`, `127.0.0.1`, RFC 1918); any
     other address is refused at connect.
5. **CI.** A new optional job, `obd-emulator`, runs the ELM327 emulator on the runner next to the
   AAOS emulator. It points the head-unit build at it, connects, polls, reads mode 03, and asserts
   values. This is the first real end-to-end proof of the OBD path, which until now was proven
   against JVM fakes only.

## Frozen boundaries touched

- **The offline guarantee** (Phase 0 Refinement §20) and `OfflineGuaranteeTest`, which assert that
  no network capability exists. A debug-only socket is a scoped exception, and it must be written
  down as one.
- **The manifest permission set** (`CarPermissionManifestTest`): a debug-only `INTERNET`.
- **ACR-O1.** The transport changes; the command policy does not.

## Tests it adds or changes

- `TcpObdLinkTest` (JVM, against a `ServerSocket` fake):
  - prompt framing;
  - a timeout is an I/O failure;
  - a non-private host is refused before a connect;
  - the policed wrapper still refuses `04`.
- `ReleaseManifestTest`: the merged release manifest has no `INTERNET`, and the release dex has no
  `TcpObdLink` class (an APK-content check in CI).
- `OfflineGuaranteeTest`: amended to allow the network API in `src/debug` of `:aaos-shell` only. It
  is still enforced for every main source set.
- CI `obd-emulator` job: connects, finds the supported PIDs, gets non-null speed and RPM, and gets
  the stored-codes list from the emulator's scenario.

## Risks

- **A debug build leaking into a car.** Debug builds are not distributed, and the address guard
  stops it from talking to anything but a private network.
- **Emulator fidelity.** An emulator answers more cleanly than real clones (no `SEARCHING...`
  jitter, no bus errors). It proves the plumbing, not hardware behaviour.
- **The offline-test exception weakening over time.** It is scoped by source-set path, and the test
  fails if `INTERNET` appears in any main manifest.
