# ADR-133 — ACR: a write must be shown to have applied, and "close" is not done

**Date:** 2026-11-04
**Status:** ACCEPTED by the owner, 2026-11-04 ("Never report CLOSE_MATCH, timeout, stale, mismatch, or uncertain
outcomes as successful"). Implemented. Gates: `./gradlew test --rerun-tasks` 2392/0, 3 opt-in skips; demo 16/16; `lintDebug` 0 errors; APKs assemble (2026-11-05). JVM and test doubles only: no device run.
**Amends:** contract spec §8 (the frozen licensing rule) and §13.1 (the failure list), ADR-017's "licenses a caveated claim", ADR-022 D3,
ADR-018 D3's list of failures (CLOSE_MATCH joins it), ADR-113's close-match caveat wording.
**Does not amend:** `verify()`'s frozen signature or results, `VerificationState`, the wire shape of
`VerificationRecord`, the `VehicleAdapter` port, the catalog.

## The ACR (freeze §15)

- **Change.** Only MATCHED licenses success. A write is verified against a baseline read, by bounded polling, with
  the catalog's tolerance class.
- **Reason.** The 2026-11-03 audit: a lost write at 22 with a target of 24 said "Done — … close to your requested
  24"; a fan asked for 3 that read 1 said "Done"; one immediate read could accept an old value or fail a correct
  write. ACR-G1 made those reachable on a provisioned image.
- **Problem with the frozen architecture.** Spec §8 let CLOSE_MATCH license a claim, while Phase 0.3 §15.5 says this
  exact case "must not say Done". The catalog's `verification` semantics were never read by production code.
- **Impact.** Below.
- **Migration.** `ActivityOutcome.VERIFIED_CLOSE` keeps its name because existing logs store it; its label changes.
  `CommandResult` is in-process, so `alreadyAtTarget` is additive. No stored data moves.
- **Risk.** A slow vehicle may be reported as unconfirmed if the provisional window is too short. That fails toward
  "couldn't confirm", never toward "Done". A write now also waits up to its window on failure, holding the
  single-flight lock.

## Decisions

- **D1: only MATCHED licenses success.** `licensesSuccessClaim` is `state == MATCHED`. A CLOSE_MATCH ends as
  `ExecutedUnverified` with lifecycle `EXECUTION_FAILED`, is audited, and the reply states both values.
- **D2: tolerance comes from the catalog.** `toleranceClassFor` reads the tool's frozen entry: fan speed and volume
  are EXACT_MATCH, power is EXACT_MATCH, temperature is NUMERIC_TOLERANCE. A name outside the catalog gets
  EXACT_MATCH.
- **D3: a baseline is read before the write.** If it cannot be read, the command is refused with
  `OBSERVATION_FAILED` and nothing is written.
- **D4: MATCHED means applied.** `VerificationEngine.verifyApplied`:

  | The read-back | Result |
  |---|---|
  | Not at the target | CLOSE_MATCH or MISMATCH, per `verify()` |
  | Exactly the target before the write, and still exactly the target | MATCHED, `alreadyAtTarget`: "No change needed — …" |
  | At the target, and closer to it than before | MATCHED: "Done — …" |
  | Within tolerance, and no closer than before (including a value that drifted off the target) | MISMATCH: it would read the same if the write never happened |
  | A number with no numeric baseline | MISMATCH: closeness cannot be measured |

  The write is still sent when the car is already at the target, so the chain and the lifecycle run in full.
- **D5: bounded settling.** Phase 0.3 §15.1's wait / read / compare / repeat. It reads at once, stops early only on
  proof, and otherwise runs to the tool's window, bounded by a count so it ends whatever the clock does. The verdict
  is what the LAST read shows; a failed last read is UNKNOWN. Windows (`VerificationSettleProfiles`, per tool, 1–3 s)
  are **OPEN — EXPERIMENT REQUIRED**: no actuator has been measured.
- **D6: the strategy recorded is the one that ran.** Records say BOUNDED_POLLING. The catalog names EVENT_DRIVEN for
  three tools, but §15.1 allows polling as the fallback and the event path is not implemented.
- **D7: the deadline is enforced.** A write call or settling that passes the command's deadline resolves to TIMEOUT.
  `Verified` is returned only after the lifecycle really reaches VERIFIED. After a write is sent, only VERIFIED still
  needs a live deadline: REPORTED, VERIFYING and EXECUTION_FAILED do not, or an overrun command could never end.
- **D8: one value.** The verification target must be among the written arguments, or the executor refuses.
- **D9: every unconfirmed outcome is audited** as `VERIFICATION_MISMATCH`, not only a mismatch.

## What the reply says

| Outcome | English reply |
|---|---|
| MATCHED, moved | Done — the temperature is set to 24 °C |
| MATCHED, already there | No change needed — the temperature is set to 22 °C |
| CLOSE_MATCH or MISMATCH | I couldn't confirm that took effect — the temperature reads 25.5 °C, and you asked for 24 °C. Please double-check the setting. |
| TIMEOUT or UNKNOWN | I couldn't confirm that took effect — please double-check the setting. |
| Baseline unreadable | I couldn't complete that request. |

The badge keeps "Close, not exact — the car reports X, you asked for Y" in amber, with `claimed = false`. MCP adds
`verification` on an unconfirmed result and `alreadyAtTarget` on a verified one. New wording is not native-reviewed.

## Known limits

- **STALE is still never produced.** No freshness check compares a reading's timestamp, because the port returns no
  timestamp and changing it needs its own ACR. A stale read cannot produce "Done", which requires the value to move,
  but "No change needed" could rest on a stale reading.
- **A hung adapter call cannot be interrupted.** TIMEOUT is decided when it returns, and it holds the lock until then.
- **After a thrown write, no read-back runs.** The reply is an honest "couldn't complete", but the car may have
  changed.
- **Something else moving the value toward the target during the window** would read as this write having applied.
- **A failed write replies only after its window**, about 3 s for temperature with the provisional values, on top of
  speech recognition and TTS. Phase 0.6's latency target needs a measurement against this.
- **A real adapter on an undeclared graph** (`dataOrigin = null`) could still take the default `GrantAllPermissions`.
  The shell always declares its origin, so this is not reachable from the production bind.
- **The activity log records `alreadyAtTarget` as VERIFIED** ("done and verified"), because it has no outcome for it.
- **The eval reports and committed scorecards predate this.** Their counts of "verified" were not re-measured.

## Validation

Run again after the second audit's fixes, on the JVM.

```bash
./gradlew :domain:test :tooling:test :agent:test :ui:test :app:test :vehicle-integration:test :aaos-shell:testDebugUnitTest
./gradlew :app:run                      # scenarios 2, 3, 4, 9 and 10 changed their expected wording; expect 16/16
./gradlew test --rerun-tasks --continue
./gradlew lintDebug
```

The privileged-image steps in `docs/PRIVILEGED_DEV_IMAGE.md` are still owed. Everything above runs on test doubles: it can show
the logic is right, and cannot show that any vehicle behaves this way.

**Guardian, by reading only: CLEAR TO PROCEED.** Its fixed findings: a value that merely changed could pass as applied;
§13.1 and the §3.1/§8 strategy wording; a command that could strand in REPORTED; stale comments; missing test pins.

**Second guardian audit of those fixes, by reading only: CLEAR TO PROCEED.** Its fixed findings: "No change needed" for a
value that drifted off the target; "Done" with no numeric baseline; no pin that an expired command cannot start executing;
knowledge text that contradicted a within-tolerance "Done". These last fixes have tests but were not audited a third time.
