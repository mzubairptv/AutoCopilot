# ACR-D1 — Data foundation: opt-in, encrypted, downsampled time-series with retention; encrypted trip file; user-initiated CSV export

**Status:** ACCEPTED by the owner 2026-10-30; implemented in ADR-118 (deviations recorded there).
**Owner decisions applied:** opt-in; encrypted with the same Keystore custody as the activity log;
downsampled raw time-series storage with retention; trip file encryption; user-initiated CSV export.

## Change

1. **A new port in `:domain-analytics`:** `SampleArchive`, with `append(batch)`,
   `read(metricIds, from, to)`, `prune(olderThan)`, `erase()`, `exportCsv(from, to, sink)` and
   `sizeBytes()`. It has no Android types.
2. **An implementation in `:vehicle-integration-analytics`:** `SealedChunkSampleArchive`.
   - It writes one-minute chunks.
   - It seals each chunk with the existing `AesGcmEncryptionProvider` under the activity log's custody:
     `AndroidKeystoreKeySource` wraps a 32-byte payload key under a non-exportable Keystore AES key
     (ADR-040 / ADR-092). It gets a **separate** payload key, `archive.key.wrapped`, so erasing the
     archive is a key delete plus a file delete and never touches the activity log.
3. **Opt-in.** A new setting, "Keep driving data on this car", defaults to OFF. While it is off,
   nothing is written, and the in-memory history (`InMemoryVehicleRepository`) behaves exactly as
   today. Turning it off offers "erase what was kept" (key and files).
4. **Retention.** The driver chooses 7 / 30 / 90 days (default 30). It is enforced by the existing
   ADR-089 retention sweep (`RetentionBook`, every 6 h and at bind), which deletes whole chunk files
   older than the window. There is a hard cap of 64 MB; the oldest chunks go first, and the cockpit
   says so.
5. **Trip file encryption.** `JsonTripHistoryStore` (`trips.json`, plaintext today) is sealed the same
   way (`trips.json.sealed`).
   - A plaintext file found at bind is migrated once: read, sealed, verified by decrypting, and only
     then deleted.
   - A file that fails to decrypt is disclosed through the existing `getTripHistoryProblem` (kept
     aside, never silently wiped), and the store fails closed.
6. **CSV export, user-initiated only.**
   - Starting it: a button in the cockpit's data card, then a period picker, then the Android
     `ACTION_CREATE_DOCUMENT` picker, so the driver chooses the destination. The app holds no
     storage permission and makes no network call.
   - The export is decrypted chunk by chunk and streamed. Nothing is staged in plaintext on disk.
   - Columns: `timestamp_utc,metric_id,value,unit,source`. Units are the capability's own (ADR-109).
   - There is no automatic or background export, and no share intent by default.

## Schema and storage format

- **Chunk file:** `samples/YYYY/MM/DD/HHMM.chunk`, one per minute while the archive is on and
  samples arrive.
- **Sealed frame:** `"SA" | version u8 = 1 | 12-byte nonce | ciphertext ++ 16-byte GCM tag`. The AAD is
  the file's relative path, so a chunk renamed to another minute does not decrypt.
- **Plaintext (before sealing):**
  ```text
  header:   formatVersion u8 | vehicleScope (u8 length + UTF-8) | chunkStartEpochMs i64 | metricCount u8
  per metric: metricIndex u8 (into a fixed, versioned id table) | unitIndex u8 | sampleCount u16
              then sampleCount × ( deltaMs varint (from the previous sample) | value float32 )
  ```
  A value that was NOT observed is absent, never stored as 0 or NaN. Errors are not archived.
- **Downsampling at write:**

  | Metric group | Rate | Examples |
  |---|---|---|
  | Fast | 1 Hz, last value in each second | speed, RPM, throttle, engine load |
  | Slow | 0.1 Hz | coolant, fuel level, ambient, fuel rate |
  | Change-only | on change | gear, ignition |

### Size per hour of driving

| Item | Calculation | Size |
|---|---|---|
| Fast metrics | 4 × 3,600 samples × (≈1.5 B delta + 4 B value) | ≈ 79 KB |
| Slow metrics | 4 × 360 × 5.5 B | ≈ 8 KB |
| Change-only (gear, ignition) | ≈ 200 × 5.5 B | ≈ 1 KB |
| Headers + GCM (60 chunks × ≈ 60 B) | | ≈ 4 KB |
| **Total** | | **≈ 92 KB/h** |

At the default 30 days × 2 h/day that is ≈ 5.5 MB. A JSON row form was rejected: at ≈ 40 B/sample
it is ≈ 650 KB/h. The OBD-II link today delivers at most ≈ 8 PIDs/s (review pack §5.4,
HARDWARE DEPENDENT), so real rates may be lower than the table.

## Frozen boundaries touched

- **Memory and data posture.** Phase 0.4 (four memory stores; memory ≠ RAG) and Phase 0.5 privacy
  (at-rest protection, retention, user control). A new persistent store of driving telemetry is
  exactly the kind of addition the freeze reserves for an ACR.
- **Offline guarantee** (Phase 0 Refinement §20). It is kept: there is no network path, and export
  goes only to a document the user picks.
- **ADR-040 / ADR-092 key custody.** It is reused, not changed. The new key is a new wrapped blob
  under the same scheme.
- **`OfflineGuaranteeTest` and `ModuleBoundaryTest`:** no new module edge (the port goes in
  `:domain-analytics`, the implementation in `:vehicle-integration-analytics`, wiring in `:app`).

## Tests it adds or changes

- `SealedChunkSampleArchiveTest`:
  - round trip, and absent values stay absent;
  - a chunk renamed to another minute fails AAD;
  - a truncated chunk is disclosed, not dropped;
  - `prune` deletes exactly the chunks out of the window;
  - `erase` deletes the key and every file;
  - the 64 MB cap evicts the oldest first.
- `ArchiveOptInTest`: with the setting off, nothing touches the disk (asserted on a temp dir).
- `TripFileSealingTest`:
  - plaintext → sealed migration, and the plaintext is deleted only after a verified decrypt;
  - tampered ciphertext is disclosed and the store fails closed;
  - `maxTrips` still holds.
- `CsvExportTest`: the header, the units, no row for an unobserved second, and no temp plaintext file.
- `OfflineGuaranteeTest`: unchanged and still green.
- Device: `KeystoreCustodyDeviceTest` gains an archive-key case.
- Changed: `JsonTripHistoryStore` tests move to the sealed store. Each changed pinned test is listed
  in the implementing ADR.

## Risks

- **A bigger privacy surface.** Location is not stored (that is ACR-D3's question), but a speed
  trace can still identify driving habits. Mitigations: opt-in, retention, one-tap erase, and a
  user-chosen export target only.
- **Key loss.** A wiped Keystore (factory reset, OEM key-store reset) makes the archive unreadable.
  That is stated as "the kept data can no longer be read", never presented as an empty history.
- **Flash wear and I/O on head units.** One small write per minute is negligible.
- **Clock jumps.** Chunks are keyed by wall clock, so a GPS or NTP jump can create overlapping
  minutes. Readers merge by timestamp and never assume order across files.
