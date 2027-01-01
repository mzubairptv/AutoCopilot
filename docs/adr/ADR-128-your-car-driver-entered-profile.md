# ADR-128 — ACR-D4: your car, as the driver entered it

> **Amended by ADR-168 (2027-01-01):** deleting the car's details asks first.

**Status:** accepted 2026-11-02 under the owner's standing instructions ("auto approves acrs", 2026-10-26; "i will be
unavailable so auto approve acrs", 2026-11-01) and "meanwhile it is running, complete other features". It implements
`docs/review-pack/proposals/ACR-D4-pakistani-vehicle-profiles.md`, narrowed as listed below. **The owner has not
reviewed this ACR or these narrowings.**
**Kind:** ACR, for the new persisted, driver-authored store (Phase 0.4 and 0.5 posture) and the driver-supplied reference
in a derivation. No module edge, dependency, manifest change, tool or wire type.

## Decisions

- **D1 — The profile (`:domain-analytics`, `VehicleProfile.kt`).** Make, model, and four optional figures: model year,
  engine cc, fuel tank litres, reference consumption. A blank field is null, is never defaulted, and nothing is derived
  from it. Bounds catch a typing slip and are refused, never clamped. They do not say a figure is right for the car.
- **D2 — The catalog holds names only.** Honda Civic and City, Toyota Corolla and Yaris, Suzuki Alto, Cultus and Swift,
  or "Other" with typed text. `CatalogModel` has no figure fields, and a test pins that, so adding one is a deliberate
  change that must carry its source.
- **D3 — The store (`JsonVehicleProfileStore`).** One file, `vehicle_profile.json`, under the store convention, sealed always
  under the activity log's Keystore custody. With no custody there is no file and the screen says so. A SIMULATED graph
  keeps its own file. Delete removes the temp file, the copy kept aside and then the live file, so a failure part way
  leaves the car shown and still held.
- **D4 — Fuel left, on OBD and simulated data only.** "About 24 L, from the fuel gauge and the tank size you entered":
  whole litres, a fresh reading only, and it names both inputs. **On the car's own data (PLATFORM) it points at the car's
  gauge instead.** AAOS reports fuel in millilitres against its own capacity, so a mistyped tank would overstate the fuel
  when it is low. The tank size therefore has no use on an AAOS car today.
- **D5 — Consumption compared, on the card only.** The newest completed trip that measured its fuel use, beside the
  driver's figure, with no verdict. It does not feed the driving score, so the review pack's "efficiency is always
  unavailable" stays true for the score.
- **D6 — The surface.** A "Your car" card under the roster on the Drivers surface. Editing and delete are parked only, by
  the card's own lock, and an absent mode locks. While moving it shows the car and the fuel left, not a page of figures.
  Brand names are shown as literals: they are proper nouns or driver text.

## Narrowed from ACR-D4

- **No service intervals on the profile (the owner listed these).** `Maintenance.kt` already holds driver-entered km and
  month intervals, and a second copy could disagree. **So the ACR's trip-distance fallback is not built:** with no odometer
  reading, distance reminders stay UNKNOWN. Time-based ones still work.
- **No VIN stored.** Nothing uses it, so it is not kept. ADR-119's VIN stays masked and unstored.
- **No `fieldSources` map.** Every figure has one source, the driver, and the card says so. A rung that ships sourced
  figures would need it, with its own ACR.
- **One profile in one file,** not one per vehicle scope: a head unit is one car.
- **Not in the activity log or the agent.** `query_vehicle_analytics` gains nothing (ACR-D4 leaves that to ACR-M1).

## Guardian audit (2026-11-02): CLEAR TO PROCEED, findings fixed before commit

- **F1:** a gauge that stopped sending kept "(Live)" litres on an open screen, the defect `rememberTickingNow` exists for.
  The card now uses it.
- **F2:** `%.1f` turned 47.25 into 47.3, and saving an unchanged form wrote it back. Driver figures are now exact.
- **F3:** an unreadable file had no delete button, a crash's temp file survived delete, and the live file went first.
- **F4:** a failed delete said a save failed. It has its own wording now.
- **F5:** the intro said "every figure" is the driver's, on a card showing measured ones. Reworded.
- **F8:** litres were computed on every origin, against the ACR's OBD scope. See D4.
- **Smaller:** a refusal outliving its car; "enter your tank size" shown to a moving driver; "no trip has measured" overclaiming
  from absent data; quoted numbers accepted on decode; the Urdu "key" read as a particle; the review sheet covering 6 of 32 strings.
- **Checked, no change:** the Drivers surface scrolls (F6), and a raw-millilitre fuel reading with no usable capacity is
  never offered (F7).

**This fix round had no second audit.**

## Recorded, not fixed

- **M5:** on a device the car file, activity log and trips share one key with no per-file binding, so a sealed `activity.json`
  copied over this file would open, read as no car, and be overwritten by the next save with no copy kept. It needs root.
- **The ticking clock itself is not tested:** the test ages the reading through the card's `now` parameter, whose default
  is `rememberTickingNow()`.
- **The custody-unavailable line in the shell has no test.** It is one `Text`.
- **No delete confirmation,** as with a driver's row.

## Privacy posture

On the device only, sealed at rest, excluded from backup (`allowBackup=false`, every domain in `data_extraction_rules.xml`),
never sent anywhere, with no input to policy or the tool catalog. It holds what the driver typed. Retention does not sweep
it, as with the roster; the card's delete is the only way to remove it short of the app's own data being cleared.

## Tests and gates

| Test | Covers |
|---|---|
| `VehicleProfileTest` (12) | the list and the names-only guard; blank stays null; figures in either script; slips refused; bounds and schema version; litres; the comparison's trip; the book's save and delete failures |
| `JsonVehicleProfileStoreTest` (7) | round trip; sealed, wrong key, kept aside; strict decode including quoted numbers; delete removing every copy |
| `YourCarCardHostTest` (24) | the card under Robolectric, including each audit fix and its place on the Drivers surface |
| `ProfilesActivityRetentionWiringTest` (+1) | through the graph: sealed, survives a restart, simulated kept apart, delete |

- Mutation check: with the stale guard removed, 2 tests failed; restored.
- Full JVM suite: **2,240 tests, 0 failed, 3 skipped** (2,196 + 44). Run without `--rerun-tasks`, because of this host's memory.
- Demo 16/16. `:aaos-shell:assembleDebug` and `assembleDebugAndroidTest` build. `:ui-analytics:lintDebug` passes. `verify-setup` passes.
- Renders: `docs/evaluation/host-renders/2026-11-02-your-car/`, looked at.

## CI (run 41477331361, `120c5e4`, 2026-11-02)

All 6 jobs green, including the 4 emulator jobs, so the app with this card builds and its existing device tests pass. **No device test opens the card,** so that says nothing about how it looks or behaves on a device.

## Owed to a device

Nothing here has run on a device or an emulator: the layout on a real head unit, the Urdu right-to-left layout, the keyboard,
and the sealed file under the real Keystore. The Urdu text has no native review.
