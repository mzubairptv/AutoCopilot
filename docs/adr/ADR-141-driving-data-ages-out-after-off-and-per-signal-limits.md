# ADR-141 — Driving data still ages out after off, and shorter limits per signal (ACR-D5)

**Date:** 2026-11-09
**Status:** Accepted. ACR-D5 was **approved by the owner on 2026-11-09** ("close the gap, also add finer control for certain signals"), in answer
to a question stating the gap and that closing it reverses a decision in ADR-118. Written without a local build, at the owner's instruction: GitHub's run
is the first compile. Nothing has run on a device.
D3 (the clock guard) was approved the same day ("add the clock guard"), in answer to a question stating it would cover trips and the activity log too.
**Amends:** ADR-118 D3 (reverses "when the archive is off it is not swept"), ADR-089 (the sweep).

## ACR

| Field | |
|---|---|
| **Change** | The retention sweep also covers the driving-data archive while recording is off, and the driver can set a shorter limit for a group of signals. |
| **Reason** | `RetentionPeriod` promises there is no "forever", but a driver who turned the archive off and did not press Erase kept those readings with no time limit. Speed and gear say more about a person than coolant temperature does, and one period for everything cannot reflect that. |
| **Problem** | ADR-118 D3 stops pruning once the archive is off. Pruning is by whole minute only. |
| **Impact** | Two optional fields in the retention file, one progress file in the archive directory, one more port method on `SampleArchive`, a section on the Data and privacy card; for D3, one small port, `retention-clock.json` and a line with a button on the card. No module edge, permission, tool, wire-spec field or authorization path. |
| **Migration** | Older retention files load unchanged. An archive turned off before this version has no remembered period, so it uses 90 days, the longest choice it could have had. |
| **Risk** | Deletion cannot be undone. An unreadable policy still prunes nothing (ADR-089). A driver who relied on "stays until you erase it" now loses readings as they age; the card states this. |
| **Validation** | The tests below, on GitHub. |

## D1 — Off is not forever

- `RetentionBook.set` remembers the period when any caller turns the archive off (`drivingDataAfterOff`), so it does not depend on one screen.
- `RetentionPolicy.drivingDataKeptFor` is the recording period, else the remembered one, else `DRIVING_DATA_OFF_FALLBACK` (90 days).
- The sweep uses it always. With nothing on disk a sweep opens no key and makes no directory, so an archive never used stays untouched.
- The card now says how many days what was kept stays. Erase still removes it at once.

## D2 — A shorter limit for some signals

Five closed groups: movement (speed, gear, ignition, odometer, run time), engine and pedals, fuel/charge/range, climate and audio, and "everything else",
which any signal not named falls into. Limits are 1, 7 or 30 days. No limit means "same as above". Groups rather than single signals, because over 30
signal rows would not be usable on a car screen.

- If the archive's period is shorter, it wins: whole-minute removal still runs.
- A minute's signals are sealed together, so removing one group opens the chunk, drops those readings and seals the rest under the same path. A minute left empty is deleted. The nonce is fresh and the chunk format is unchanged.
- A limit is saved on the tap and acts at the next cleanup, so a mistaken tap can be changed back until then. Choosing the archive's own period still sweeps at once, as in ADR-118.
- One chunk per hold of the lock, so recording never waits for a whole pass. Other store writes and Erase share one store thread and do wait for it.
- `signal-progress.txt` records, per group, the minute below which it has been cleaned, so a sweep every six hours does not reopen every minute. It holds group names and minute numbers only and is deleted by Erase. If absent or unreadable the pass starts from the oldest minute: more work, never less deletion. The file is not authenticated, so a wrong but well-formed value could delay a limit; the archive's own period still bounds it.
- A limit made longer does not restore anything, and progress is not lowered.
- If the clock goes back and a minute is written behind the progress, the progress is lowered to it, and a pass during which that happened records no progress.
- A minute that cannot be opened keeps its signals and is stated on the card as a count. That pass records no progress, so the next sweep tries again. The archive's own period removes the minute whole.

## D3 — A cleanup does not trust a date it cannot believe

Age-based deletion is only as right as the date, and a head unit may not keep good time. `sweepClockProblem` stops a cleanup when the date is earlier than the last
cleanup, is before 2026-01-01 when there is no record yet, is more than 366 days after the last cleanup, or the record of the last cleanup cannot be read. It covers the whole sweep: trips, activity,
saved conversation and driving data.

- The last cleanup's time is in `retention-clock.json`, beside the retention file. No file means no record, which is the normal first run. An unreadable file holds the cleanup, and is never read as "no record".
- A held cleanup removes nothing and does not move the reference, so a good date later resumes on its own. A date behind the reference also resumes once real time passes it.
- The card states the pause and the date. **"This date is correct"** makes the current date the reference and runs the cleanup, unless the clock has moved by more than a day since the card was drawn, when the card is updated and nothing is deleted, so a car parked for over a year is not stuck. It follows the driving lock.
- 366 days is deliberately longer than the longest period the driver can choose.

**What it cannot catch:**
- A wrong date on the very first cleanup, above the floor, because there is nothing to compare it with.
- A forward jump of under 366 days. That cleanup runs, and removes what looks old at that date. The next real date is then behind the reference and is held until the driver confirms it.
- Erase and the 64 MB cap do not use the date, so they are unaffected.

## What this does not touch

- **Trip summaries** keep their own period (ADR-089). A trip's average speed is not removed by a limit on speed readings, and the card says so.
- **Service history and the vehicle capability cache** have no age limit. The cache is "until removed/vehicle forgotten" under Phase 0.4 §20.
- **Timing:** a sweep runs at start-up and every six hours while the app is open, so a limit can be exceeded by up to that, and by any time the app is not running.
- **Storage:** deleted bytes are not overwritten. The data was encrypted, and only Erase also destroys the key.

## Tests (GitHub is the first run)

| Test | Covers |
|---|---|
| `TripFileSealingTest`, 1 changed and renamed | it pinned ADR-118's "not swept while off" |
| `ProfileBooksTest` +5 | remembered period and re-choosing it; the 90-day fallback; per-group cutoffs; no limit means no pass; unreadable and failed passes stated; grouping |
| `SealedChunkSampleArchiveTest` +6 | a write in the middle of a pass; only that group and only past minutes, still sealed; cleaned minutes not reopened, after restart too, bad progress only costs work; an unopenable minute is counted and retried; clock going back; no key or directory when empty, and Erase takes the progress |
| `JsonProfileStoresTest` +1 | round trip; a file from before this ADR; an unknown group or limit, or a wrong type, is a stated problem |
| `ProfileSurfacesHostTest` +1 and 1 changed | choose and clear a limit, no deletion on the tap, the off line, chips locked while driving |
| `ProfileBooksTest` +5 (D3) | the rule at its edges; ahead and behind delete nothing; resuming; confirming; an unreadable record; a save that fails |
| `JsonProfileStoresTest` +1 (D3) | round trip; a bad file is a problem, never "no record" |
| `ProfileSurfacesHostTest` +2 (D3) | the pause and date stated; confirming clears it; no confirming while driving |
| `DrivingDataOptInTest` +2 | through the composition root with the real sealed archive, including a clock years ahead |

Urdu strings are in the review sheet and are not native-reviewed. The first render is `data_privacy_signal_limits.png`; nobody has looked at it yet.

## Fixed after the guardian audit

- **F1:** `TripFileSealingTest` still pinned the reversed decision and would have failed.
- **F2:** a limit deleted on the tap while the card said "at the next cleanup". It now acts at the next cleanup, and the card says when that is.
- **F3:** a minute written behind the progress during a pass could be skipped.
- **F6:** the host test no longer depends on a chip being on screen to click it.
- **F7:** stale KDoc and back-pointers in ADR-089 and ADR-118.
- **F8:** unreadable minutes are a count in the driver's language, not an identifier. A screen reader now hears each chip's group.

## Recorded, not fixed

- **A hold can last indefinitely on a unit whose driving state is never known.** Confirming the date follows the driving lock, and ADR-136's INFO_ONLY units report UNKNOWN for good, so there the button is hidden. A date gap over 366 days or an unreadable record then never clears. Data is kept and nothing is deleted. Changing that means changing ADR-136's lock, which needs its own ACR, so it is left for the owner to decide.
- The first pass over a full archive (about 40,000 minutes at the 64 MB cap) has not been timed on any device. A process killed during it repeats the work.
- Once every chunk has aged out, Erase is no longer offered, so `signal-progress.txt` stays. It holds no readings.
- An export running during a pass can report a just-removed minute as a problem, as it already could with whole-minute removal.
- Any future path that turns recording off must also call `discardPending`.
