# ADR-118 — ACR-D1: an opt-in, encrypted driving-data archive; a sealed trip file; CSV export the driver starts

> **Amended by ADR-168 (2027-01-01):** erasing the driving data, and choosing a shorter period, ask first.

**Status:** accepted 2026-10-30. **ACR-D1 was accepted by the owner** ("I accept ACR-D1, implement
it"). The draft is `docs/review-pack/proposals/ACR-D1-data-foundation.md`.
**Kind:** an ACR implementation. It moves the memory/data posture (Phase 0.4, Phase 0.5): a new
persistent store of driving telemetry. **No new module edge.**
- The port is in `:domain-analytics`.
- The implementation is in `:vehicle-integration-analytics`, which seals through the existing
  `StoreCipher` port. `:app`'s `SafetyBackedStoreCipher` binds AES-256-GCM, exactly as the activity
  log does.
- The shell sees only the port type.

## Decisions

- **D1 — Opt-in.**
  - `RetentionPolicy.drivingData: RetentionPeriod?`, with **null = off**, the default.
  - The choices are 7, 30 and 90 days (`DRIVING_DATA_CHOICES`).
  - Older `retention.json` files have no such field and read as off.
  - The graph appends a sample only while the policy is readable and the period is set. A retention
    file that cannot be read never opts anyone in.
  - Until the first write nothing touches the disk, not even a key: the cipher is opened lazily.
- **D2 — `SampleArchive` (`:domain-analytics`) and `SealedChunkSampleArchive`.**
  - One chunk per UTC minute: `driving-data/samples/YYYY/MM/DD/HHMM.chunk`.
  - Each chunk is sealed through `StoreCipher`.
  - The key's custody is `driving-data/custody/`. On a device that is an `AndroidKeystoreKeySource`
    of its own, so the payload key is separate from the activity log's and the Keystore wrapping is
    the same. **Erase deletes the directory, so chunks and wrapped key go together.** The next write
    mints a fresh key.
  - Downsampled at write:
    - VEHICLE_SPEED, ENGINE_RPM, THROTTLE_POSITION and ENGINE_LOAD keep the last value per second;
    - every other metric keeps the last value per 10 s;
    - GEAR_SELECTION and IGNITION_STATE are kept on change only.
  - Unobserved values are never stored; errors are not archived. A warning flag is stored as 1 / 0
    with an empty unit.
  - A chunk for a minute that already exists (a restart, or the clock going back) is merged, not
    overwritten. An existing chunk that cannot be opened is set aside (`.unreadable`), never
    overwritten.
  - A 64 MB cap evicts the oldest minutes first and counts them. The cockpit states it.
  - A failed write is stated (`lastWriteFailure`, class name only). The minute is dropped, never
    half-written, and nothing is written unencrypted.
- **D3 — Retention.** `RetentionSweeper` prunes the archive with the driver's period, every 6 h and
  at bind, as for the other stores (ADR-089). Whole minutes are removed only when they end before the
  cutoff. When the archive is off it is not swept; it is erased by the driver. **Reversed by ADR-141 (ACR-D5):** it is swept while off, at the period last chosen.
- **D4 — The trip file is sealed.**
  - `JsonTripHistoryStore(…, cipher)` writes `analytics_trips.json.sealed`.
  - A plaintext `analytics_trips.json` from an earlier version is migrated once: read, sealed, read
    back and compared, and only then deleted.
  - A plaintext file that cannot be read whole is never migrated or deleted. Its problem is
    disclosed as before.
  - A sealed file that fails to open is UNREADABLE, the store fails closed, and the original is kept
    aside on the next save.
  - On the device the trips use the activity log's Keystore custody (`tripKeySource = activityKey`).
- **D5 — CSV export, started by the driver only.**
  - On the Data and privacy card the driver chooses "Export last 24 hours" or "Export everything
    kept".
  - The system save dialog opens (`CreateDocument("text/csv")`): the driver picks the destination,
    and the app holds no storage permission.
  - The archive streams `timestamp_utc,metric_id,value,unit,source` one decrypted chunk at a time
    into that document. Nothing is staged in plaintext, and nothing is sent anywhere.
  - Units are the capability's own (ADR-109). There is no automatic or background export.
- **D6 — The surface.** The Data and privacy card gains a Driving data section:
  - the explanation, Off / 7 / 30 / 90 days, and what is kept (minutes and size);
  - the cap and write-failure lines;
  - Export ×2 and Erase.
  - All controls follow the driving-mode lock, and erase is recorded in the activity log
    (`DATA_ERASED`). EN and UR strings are included.
- **D7 — Flush.** The minute being collected is written when the app leaves the foreground.

## Deviations from the draft, and why

- **No separate AAD.** The draft said "AAD = the file's relative path". `AesGcmEncryptionProvider`
  (ADR-040, frozen key handling) has no AAD parameter. Instead the relative path is written inside
  the sealed plaintext and checked on read. GCM authenticates the plaintext, so a chunk moved to
  another minute is still refused (`ArchiveFormatException`), with the same effect.
- **The framing is the provider's.** The draft's `"SA" | version | nonce | ct+tag` frame is the
  existing provider's frame (its own magic, version and nonce, plus the GCM tag).
- **Series are named by string.** The draft had a fixed metric-index table; series are named by
  id and unit string instead (u8 length + UTF-8). There is then no version-pinned id table to keep in
  step with discovery. The cost is about 20 B per series per minute, ≈ 10 KB/h, so the estimate
  becomes **≈ 100 KB/h** instead of ≈ 92 KB/h. That is ≈ 6 MB for 30 days × 2 h/day.
- **A weaker fallback for trip-key custody.** If the Keystore refuses the activity custody, the
  trips keep the pure-JVM `FileKeySource` beside the trip file (the ADR-040 default). That is weaker
  custody, but never plaintext. The activity log in that case is unavailable (ADR-092), unchanged.

## Pinned test changed, and why

`SimulatedVehicleWiringTest` "simulated trips never load into a vehicle build's history" now asserts
`analytics_trips.simulated.json.sealed`, not the plaintext name, because trips are sealed (D4). It was
also strengthened: no plaintext file is written, and the vehicle build's sealed file isn't either.

## Tests

| Test | Cases | Covers |
|---|---|---|
| `SealedChunkSampleArchiveTest` | 9 | round trip with no invented values and a sealed file; the three downsampling rules; one chunk per minute and merge on restart; relocated, tampered and truncated chunks disclosed, not dropped; retention removes whole minutes only; the cap evicts the oldest first; erase deletes files and the next write gets a fresh key; an unreadable same-minute chunk is set aside byte-for-byte; CSV header, units, observed rows only, no temp or plaintext file |
| `TripFileSealingTest` | 5 | verified migration; a partly unreadable plaintext is never migrated or deleted; a tampered sealed file is disclosed and kept aside; `maxTrips`; drivingData off when absent, persisted, swept only while on (ADR-141: swept after off too) |
| `DrivingDataOptInTest` | 3 | through the composition root: off means no directory and no key; opted in gives sealed chunks with the capability's units, CSV and erase, and turning it off writes nothing again; an unreadable retention policy means off |
| `ProfileSurfacesHostTest` | +2 | opt in, kept line, export range (24 h), erase; while driving, chips disabled and no export or erase. Render: `build/outputs/roborazzi/data_privacy_driving_data.png` |
| `KeystoreCustodyDeviceTest` | +1 (device) | the archive under its own AndroidKeyStore-wrapped key; no plaintext in the chunk; erase removes chunks and wrapped key |

## Results

- Full JVM suite: 2,073 tests, 0 failures, 3 skipped (the `ui-analytics` showcase).
- `lintDebug` (`:aaos-shell`, `:ui-analytics`) and `compileDebugAndroidTestKotlin` pass.

## Evidence level

JVM and host-rendered. **Not emulator-verified yet.** The Keystore custody case runs in the next full
CI run (`KeystoreCustodyDeviceTest` is in the full-1408x792 job). The export picker
(`CreateDocument`) has no device test.

## Guardian audit (2026-10-30): CLEAR TO PROCEED. Follow-ups applied

| # | Finding | Fix | Test |
|---|---|---|---|
| G1 | A set-aside chunk was invisible to status, retention and Erase; a second failure overwrote the first; a key failure could set a good chunk aside | Set-aside chunks get unique names (`.unreadable`, `.unreadable.1`, …). They are counted in `ArchiveStatus.setAside` and stated on the card, swept by retention and erased. Erase is offered whenever anything is on disk. The key is opened BEFORE the existing chunk is decoded, so a key failure fails the write (`lastWriteFailure`) and never sets a good chunk aside | `SealedChunkSampleArchiveTest` G1 ×2 |
| G2 | The trip migration could throw out of `load()`, so the graph failed to build on every launch; an un-migrated plaintext dropped out of view | Every failure in `migratePlaintext` becomes a disclosed problem, and the trips are still shown. A plaintext file still present beside the sealed one is disclosed on every load | `TripFileSealingTest` G2 ×2 |
| G3 | Turning the archive off could still write the minute being collected, and even create a key | `SampleArchive.discardPending()` runs when Off is chosen. With data still kept while off, the card says it stays until erased (ADR-141: it now ages out) | `SealedChunkSampleArchiveTest` G3 |
| G4 | Derived figures were archived as vehicle observations | The sink receives the snapshot's RAW readings only | `ArchiveSinkTest` |
| G6 | The sink's sealing and disk I/O ran under the repository lock; export held the archive lock while writing to the document | The sink runs after the repository lock is released. Export takes the file list under the lock, decrypts each chunk under it, and writes outside it | `ArchiveSinkTest` (it fails if the sink is put back under the lock, which was checked) |
| G7 | Units were read once and frozen empty if discovery failed | They are cached only after discovery answers, and re-read for an unlisted metric | (covered by `DrivingDataOptInTest` units) |
| minor | "1 minutes"; the sweep line left out driving data; the KDoc size estimate | Plurals for kept, erased and set-aside; a sweep line with driving-data minutes; the KDoc says ≈ 100 KB/h | `ProfileSurfacesHostTest` |

**Recorded, not changed:**
- **G5.** Trip custody can flip between the Keystore and the file key if Keystore availability changes
  between boots. That fails closed (the file is UNREADABLE and kept aside), but the weaker custody is
  not yet stated on a surface.
- **G8.** The device custody case and the `CreateDocument` path are proven only when the next full CI
  run passes.
- **D3 confirmed as decided.** While off, kept data is not aged out; it stays until the driver erases
  it, and the card now says exactly that. **Reversed by ADR-141 (ACR-D5).**

Full JVM suite after the follow-ups: 2,079 tests, 0 failures, 3 skipped.

## CI finding (run 41086692991): an API-34 call on the API-31 head unit, fixed

The CI platform-API level check found `java.util.stream.Stream#toList()` (API 34) in
`SealedChunkSampleArchive`. On an Android 12 or 13 head unit the archive would have crashed the first
time it listed its files. The JVM tests cannot see this (the JDK has the method). It now uses
`Collectors.toList()`, the pattern `OkfMarkdownBundle` already uses, as does the device custody case.
The same check, run locally on the rebuilt head-unit APK and on its instrumentation APK, reports no
API above minSdk 31.

