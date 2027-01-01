# ADR-089 — Driver profiles, the activity log, and automatic data retention (all on-device)

> **Amended by ADR-168 (2027-01-01):** deleting a profile, erasing, and choosing a shorter period ask first.

**Date:** 2026-10-17
**Status:** ACCEPTED — implemented, JVM + host-render tested; device floors owed to the Firebase batch
**Amended by:** ADR-141 (the sweep covers the driving-data archive while off, and per-signal limits)
**Depends on:** ADR-079/080 (the store convention), ADR-035/037 (§20 memory and consent), ADR-064 (the driving lock), ADR-017 (CLOSE_MATCH), ADR-088 D4 (the ASR locale)

## Context

The user asked for "management of user and other activity" and for "vehicles' data which is
periodically removed automatically ... as we are storing the data on device", with everything local.
On 2026-10-17 they chose **local driver profiles** (name + language, an active-driver switch,
deleting a profile erases its data) plus an **Activity** log. Before this rung the app kept trips
until a count bound, kept no record of what happened, and had no notion of who was driving.

No ACR: no module edge, no dependency, no manifest change, no wire type (spec §§) — every new type
is process-internal to `:domain-analytics` / `:vehicle-integration-analytics` / `:ui-analytics`, and
no tool, policy or verification path changes. Profiles are deliberately NOT an authorization input.

## Decisions

- **D1 — driver profiles** (`DriverProfiles.kt`). A profile is a name (1–30 chars, unique ignoring
  case) and a closed `ProfileLanguage { EN, UR }`; at most 8; the first added becomes the active
  driver; removing the active one hands over to the first remaining (or none); a dangling active
  id is repaired, never left pointing at nobody. **Units are not per driver** (decided while
  building): the dashboards are metric and the spoken-answer unit is a car-wide preference read
  when the graph is built, so a per-driver unit control would only half work — left out rather
  than shipped half-built. The language drives the interface (the shell switches chrome once per
  selection, retained so a recreation does not undo a later manual toggle) and the speech
  recognizer's language (ADR-088 D4: the selected driver wins over the chrome choice).
  **A profile never changes what the car may do**: the policy engine has no input from it (stated
  on screen).
- **D2 — the activity log** (`ActivityLog.kt`): one entry per completed turn, per ended trip, per
  driver switch, per retention sweep that removed something, per manual erase. Every field is a
  CLOSED value — kind, outcome, a catalog tool id or `knowledge` (pattern-checked: a sentence cannot
  be a subject, on construction and on read). **Never the driver's words or the car's reply**: free
  text is personal data the §20 conversation store keeps under its own consent gate, and an
  ungated copy here would be a leak (a wiring test reads the file and finds neither). Outcomes
  follow the verification chain: a MATCHED record is VERIFIED, a CLOSE_MATCH record is
  VERIFIED_CLOSE — worded with its caveat, "done, close to what you asked" (spec §8, ADR-017);
  executed-unconfirmed is UNVERIFIED; reads/analytics/knowledge are ANSWERED; denials DENIED; the rest NOT_HANDLED.
  Bounded at 1,000 entries, newest first. Deleting a driver erases their entries.
- **D3 — the producer is a mirror.** `CommandTurnProcessor` gains an optional `turnObserver`
  (completed turns + a closed `TurnChannel { TEXT, VOICE }`), called after the turn is recorded,
  with its own fault contained — a broken activity log never breaks the driver's turn (tested).
  `VoiceTurnProcessor` passes VOICE. `CommandTurnOutcome` carries the catalog id of the tool the
  turn ran (`toolName`). Ended trips come from the repository's trip stream while collection runs.
- **D4 — retention** (`DataRetention.kt`, `RetentionSweeper`). The driver chooses, per store, from a
  closed set — 7 / 30 / 90 / 365 days — for trips (default 90), activity (30) and saved conversation
  turns (30). There is no "forever". A trip is past retention by when it ENDED; the trip in progress
  is never touched. The sweep runs at every bind and every 6 hours while the app is open, on the
  store dispatcher; a store that fails is reported by class name and the others are still pruned;
  the sweep records only COUNTS. `VehicleRepository` gains `removeTripsEndedBefore` and
  `removeAllTrips` with **no default bodies** (a repository that silently kept everything would make
  the driver's choice a promise nothing keeps); the in-memory repository synchronizes its trip list
  for the sweep's thread and persists the shorter history. Saved conversation turns are pruned
  through the existing `ConversationMemoryStore.purgeOlderThan` (Phase 0.4 §20's age-based seam).
- **D5 — a policy that cannot be read prunes NOTHING**, and says so ("nothing is being removed —
  choose your settings again"). Guessing a period could delete history the driver chose to keep,
  and deletion is the one outcome that cannot be undone; pruning resumes when the driver saves
  again. The flag behind this is set only by a failed load and cleared only by a successful save,
  so a later failed save cannot re-enable pruning on the guess (tested: failed load, failed save,
  successful save).
- **D6 — stores** (`JsonDriverRosterStore`, `JsonActivityLogStore`, `JsonRetentionPolicyStore`) follow
  the ADR-079/080 convention, factored once in `VersionedJsonFile`: `formatVersion`, temp-then-rename,
  STRICT decode (a wrong type or an unknown enum name fails the entry — never coerced), an
  unsupported version left untouched, a lossy load backed up to `<file>.unreadable-backup` before the
  first overwrite, closed `StoreProblem` kinds, exception class names only. A SIMULATED graph keeps
  its activity in `activity.simulated.json`, like its trips.
- **D7 — the books** (`DriverRosterBook`, `ActivityBook`, `RetentionBook`): single writers that SAVE
  before they PUBLISH (a failed save leaves the screen unchanged and is stated), a load problem stays
  stated after later saves; each book serializes its own writes.
- **D8 — surfaces** (`:ui-analytics` `ProfileSurfaces.kt`; two new rail destinations, **Activity** and
  **Drivers**, and a **Data and privacy** card on System): every list has a stated empty line; every
  form, switch, delete, period change and erase is offered only when the driving lock allows text
  input (an absent mode is UNKNOWN, which locks — tested); a subject id with no label is shown as
  nothing, never raw (tested). EN + UR in the same commit (UR not native-reviewed; appended to the
  review sheet).
- **D9 — FIXED (found while wiring): a pruned or erased trip would have stayed on screen.** The
  dashboard's trip list only ever grew from the trip stream. `AnalyticsUiState.refreshTrips()` (no
  default body) re-reads the list and the latest score — a score from an erased trip is no longer
  shown as current — and the shell calls it after a sweep that removed trips and after an erase.

## Guardian pass (2026-10-17)

**BLOCKER found and fixed:** CLOSE_MATCH was recorded and shown as "done and verified" — now
`VERIFIED_CLOSE` with caveat wording in both locales, and a test. **Fixed from the design
clarifications and notes:**

- D5's guard had a hole (a failed save after a failed load re-enabled pruning) — separate flag.
- Conversation pruning while the driver has REVOKED conversation saving on a durable store emptied
  memory but not the disk (a purge is a gated rewrite) and reported counts the file did not
  reflect. The sweep now leaves conversation alone in that state (0 removed, nothing claimed); the
  driver's own "clear" still works in every state. Tested, and mutation-checked.
- The conversation store had two writers on two threads (the recorder and the purge) and no lock —
  `SynchronizedConversationStore` puts one monitor around every call.
- The trip stream replays its last trip to a new collector, so every rebind re-recorded it (even an
  erased one) — only trips that end after collection starts are recorded now.
- Trip removal deleted from memory before saving — now saved first, removed only if saved, 0 on
  failure (tested).
- A period change swept without refreshing the trip list — ONE observer of the sweep report now
  refreshes it after any sweep that removed trips; an erase refreshes it itself.
- Retention ran only on binds that had analytics — profiles and the sweep now initialise on their
  own, so conversation and activity retention run regardless.
- A roster over the bound (hand-edited file) was truncated silently — now disclosed and backed up.
- (re-audit) The retention loop's job was a plain Activity field: after a recreation and a Reconnect the OLD graph's loop kept writing the same activity file as the new one — the job is now retained with the session, like the analytics job. The re-audit ended **CLEAR TO PROCEED**.

**Recorded, not fixed — for the user to decide:**

- **The activity log is outside the §20 consent gate and not encrypted at rest.** It holds no
  words (closed ids only, checked on write and on read), but a per-driver timeline of what was
  done is arguably sensitive local information (Phase 0.5 §21). Whether activity should honour the
  conversation-saving control, or be encrypted like the §20 stores, is your call.
- After an unreadable policy, the first chip tap saves all THREE periods; the two not touched are
  defaults that now count as chosen. The card shows all three before the tap.
- Activity is written on the turn's thread (a whole-file rewrite, up to 1,000 entries) — turn
  latency on a device is owed (EXPERIMENT REQUIRED).
- Deleting a driver while one of their turns is being recorded can leave one entry shown as
  "No driver".
- The surface's labels for the nine catalog ids are a hand-copied table; an unknown id fails safe
  (shows nothing).

## Privacy posture

Everything stays on the device; nothing is synced or sent. The roster holds a name and a language;
the activity log holds closed ids and times; the retention file holds three periods. None is
encrypted at rest (unlike the §20 memory stores, ADR-040): none holds what was said, and the
roster name is the only free text, entered by the driver as a label. Recorded for the Phase 0.5
ledger.

## Tests

`ProfileBooksTest` (domain), `JsonProfileStoresTest` + 4 retention cases in
`InMemoryVehicleRepositoryTest` (stores, repository), 3 observer cases in `CommandTurnProcessorTest`,
`ProfilesActivityRetentionWiringTest` (composition root), `ProfileSurfacesHostTest` (Robolectric +
Roborazzi renders) and `AnalyticsUiStateRefreshTest` (D9).

## Gates

- `./gradlew test --rerun-tasks --continue`: **1735 tests / 0 failures / 0 errors** — 1681 (ADR-088) + 54: `ProfileBooksTest` 17, `JsonProfileStoresTest` 8, `InMemoryVehicleRepositoryTest` +4, `CommandTurnProcessorTest` +3, `ProfilesActivityRetentionWiringTest` 10, `ProfileSurfacesHostTest` 11, `AnalyticsUiStateRefreshTest` 1 (the guardian fix pass added 2 and strengthened 2)
- §28 demo **16/16**; `:aaos-shell:assembleDebug` + `assembleDebugAndroidTest` OK (device tests compiled, **not run**)
- `:ui-analytics:lintDebug` 0 errors, 4 warnings — all pre-existing (the one this rung introduced, a `%d days` PluralsCandidate, was fixed with a real `<plurals>` resource in both locales)
- **Mutation checks:** with D5's "unreadable policy prunes nothing" guard removed, exactly the D5 test fails; with the consent-revoked conversation guard removed, exactly its test fails; both restored
- Host renders (not an AAOS display; approximate theme, no rail): `docs/evaluation/host-renders/2026-10-17-profiles/`

## Owed to the device batch (Firebase) — not claimed here

- The eight-item rail on the 792 dp window (the guard's arithmetic says 716 dp), the new surfaces'
  layout floors in both chrome languages, and the chrome switch on driver selection.
- The 6-hour sweep cadence under real process lifetimes (a killed process sweeps at its next bind).
