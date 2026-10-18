# ADR-092 — Pre-session decisions: the activity log sealed at rest, analytics answers scoped to their exact sensors, and the BLUETOOTH_CONNECT device audit

**Date:** 2026-10-17
**Status:** ACCEPTED (the user's decisions, 2026-10-17) — implemented 2026-10-17 (written without running
commands, at the user's request); compiled, gated, mutation-checked and guardian **CLEAR TO PROCEED**
on 2026-10-18 together with the lint/production pass in §7. Device proofs owed to the Firebase batch.
**Rung:** pre-device-session closure (after ADR-091)
**Depends on:** ADR-040 (at-rest cipher + custody), ADR-048 P1 (the permission-gate seam), ADR-058
(ASR benchmark gate), ADR-070 (ACR-D accepted), ADR-087 (ninth tool; per-kind authorization left
open), ADR-089 (activity log + retention), ADR-091 (OBD-II; ACR-D audit owed)

## Context

`docs/DEVICE_SESSION_RUNBOOK.md` §4 left four decisions with the user, and ADR-091 recorded the
BLUETOOTH_CONNECT device audit as not written. The user decided (verbatim intent):

1. keep scripted voice as the default per ADR-058 — do not change the decision;
2. keep the activity log independent of Save Conversations, encrypt it at rest, and honour its own
   retention setting;
3. restrict each analytics answer to the exact sensors it requires;
4. retain the rule-based analytics fallbacks until the new tool passes the full evaluation without
   regressions;
5. write the missing Bluetooth per-permission device audit test and update the runbook.

## Decisions

- **D1 — voice: no change.** `AsrBinding.FAKE` stays the default; `PLATFORM_ON_DEVICE` stays opt-in
  (`-Paaos.asrBinding=PLATFORM_ON_DEVICE`) until a candidate passes ADR-058's gates (WER EN ≤ 0.15 /
  UR ≤ 0.25, p95 ≤ 2 s, offline trace). Recorded so the question is closed, not reopened per session.

- **D2 — the activity log is sealed at rest, always.** A new `StoreCipher` port (`:domain-analytics`)
  lets `VersionedJsonFile` seal the WHOLE file — the version marker included — and `:app` binds it to
  ADR-040's `AesGcmEncryptionProvider` through `SafetyBackedStoreCipher` (the
  `SafetyBackedMemoryPayloadCodec` join; no new module edge — `:vehicle-integration-analytics` still
  never names `:safety`). There is **no plaintext option**: the graph always seals when it has an
  activity file (ADR-040 D4's "no flag to disable sealing").
  - **Custody.** JVM rungs: `FileKeySource` at `<log>.key`, beside the log, so the two are erased
    together. The shell: `AndroidKeystoreKeySource` in its own `activity-custody/` directory (it can
    never collide with the durable memory's wrapped key). Custody is resolved ONCE before the bind's
    two attempts, so a Keystore refusal costs the activity log only — never the bind — and the
    Activity surface states it (`shell_activity_custody_unavailable`, EN + UR): **no activity log is
    kept rather than a plaintext one.**
  - **Fail-closed reads.** A file the cipher cannot open — plaintext, another key, modified — is
    `UNREADABLE`, left untouched, and kept aside as `<file>.unreadable-backup` before the next save,
    exactly like any other unreadable store file. It is never read as plaintext. Consequence, stated:
    an `activity.json` written by the ADR-089 build is unreadable after this change. ADR-089 never ran
    on a device, so this affects dev-host files only.
  - **Independence and retention — already true, now pinned.** The activity log was never behind the
    §20 conversation consent gate, and the sweep already prunes it on its own period. A new wiring test
    pins both: with conversation saving revoked on a durable store, activity is still recorded to disk
    and pruned on its own 7-day period while the conversation count is untouched.

- **D3 — every analytics answer is scoped to the sensors it reads (closes ADR-087's open item).**
  ADR-087 authorized the ninth tool when ANY readable signal was permitted; the rule leg — which still
  answers most analytics questions (ADR-087 D3) — was not authorized at all. Now:
  - **One map** (`:tooling` `AnalyticsSensorRequirements`): the kind → sensor set, from what the engine
    actually integrates. Trip figures (distance, duration, average/top speed, idle, the acceleration /
    braking / consistency components) come from `VEHICLE_SPEED`; consumption and the score's efficiency
    component also read `ENGINE_FUEL_RATE` or `HV_BATTERY_POWER_KW`.

    | Kind | Sensors |
    |---|---|
    | `CURRENT_SPEED` | `VEHICLE_SPEED` |
    | `CURRENT_RPM` | `ENGINE_RPM` |
    | `AVERAGE_SPEED` | `VEHICLE_SPEED` |
    | `DISTANCE_OVER_PERIOD` | `VEHICLE_SPEED` |
    | `TREND` | `VEHICLE_SPEED` on the tool path; on the rule leg, the metric the utterance names (speed or RPM) |
    | `LAST_TRIP`, `EFFICIENCY`, `DRIVING_SCORE`, `SCORE_EXPLANATION`, `TRIP_COMPARISON` | `VEHICLE_SPEED`, `ENGINE_FUEL_RATE`, `HV_BATTERY_POWER_KW` |
    | `VEHICLE_STATUS`, `VEHICLE_HEALTH` | each discovered signal, shown only if itself permitted |

  - **Semantics.** For a fixed set: every sensor in it **that the vehicle exposes** must be permitted,
    or the whole answer is refused — never answered "from the rest". A sensor the vehicle does not
    expose contributes no data, so it needs no grant (otherwise every car without a fuel-rate signal
    could never be asked about a trip). A roll-up names only permitted signals; when the car has
    signals and none is permitted, that is said — it is not "no live signals".
  - **Tool path** (`CommandExecutor`): ADR-087 D2's any-of group check stays as a precondition, and
    on top of it every exposed sensor of the kind is authorized by the UNCHANGED policy engine, the
    first denial returned and audited exactly as a single read's is. A kind outside the twelve refuses
    before the source. Strictly narrower than before; no policy-engine change.
  - **Both paths** (`AnalyticsNarrator`): a new `AnalyticsSensorGate`, which the composition root binds
    to `CommandExecutor.analyticsSensorAccess` — the same policy evaluation, the same audit events. A
    refusal is a stated, ungrounded answer with `UnavailableReasons.SENSOR_NOT_PERMITTED` and its own
    words in all three registers. `AnalyticsSensorGate.UNGATED` exists for narrator unit tests only.
  - **Recorded, not fixed:** on the rule leg the narrator receives no turn id, so a denial's audit
    event carries a fresh correlation id per check rather than the turn's. The event type and error
    type are exact; the correlation to the turn is not.

- **D4 — the rule-based analytics fallbacks stay.** No code change. Retirement criterion, so it is
  not decided by habit: the ninth tool must pass the FULL analytics evaluation (every analytics row of
  the set in use, all three registers) **and** the set-3 tool rows with no regression (12/12 today),
  measured on the bound model and recorded in an ADR. Until then the rule leg answers analytics
  questions and ADR-087 D3's matcher routing stands.

- **D5 — the ACR-D device audit for BLUETOOTH_CONNECT is written** (`BluetoothPermissionDeviceTest`,
  three proofs, **no `GrantPermissionRule`**). The ADR-048 P1 instrument:
  `AuroCopilotActivity.installBluetoothTestSeam(state, PermissionActionRecorder)` forces the derived
  card state and counts the gate's decision with the platform launch suppressed; `onAllowBluetooth()`
  — the card's own entry, now `internal` — is what the proofs drive. The `requested` flag now flips
  BEFORE the launch (the ADR-048 rule; it was set only in the result callback). The proofs:
  1. without a grant helper, the state the shell derives on its own is never one that lists or reads
     an adapter (no path / no Bluetooth / permission needed — the observed one is logged as evidence);
  2. not yet asked: the card states the need, rendering asks for nothing, and "Allow Bluetooth" asks
     exactly once and never opens settings;
  3. permanently denied: the action never re-asks and opens the settings route exactly once.
  Each emits `DEVICE_PROOF|BLUETOOTH_PERMISSION|…`. Not provable through a Compose rule, and listed
  as manual runbook items: the platform dialog itself, the settings page, and pairing a real ELM327.

## Tests added (written, NOT run)

| Suite | New | What it pins |
|---|---|---|
| `JsonProfileStoresTest` | 2 | a sealed log round-trips with nothing readable on disk; plaintext / foreign-key files are UNREADABLE, untouched, backed up before the next save |
| `ProfilesActivityRetentionWiringTest` | 3 (+1 rewritten) | sealed at rest through the real AES-GCM key; a lost key is stated unreadable, never shown empty; kept and pruned on its own period while conversation saving is revoked (the "never contains what was said" test now decrypts first) |
| `QueryVehicleAnalyticsToolTest` | 7 | another granted signal no longer authorizes a speed answer; each kind answers on its own sensors; trip kinds need an exposed fuel-rate grant; absent sensors need none; the gate's three verdicts (denial audited); the map covers exactly the twelve kinds; an unknown kind refuses before the source |
| `AnalyticsSensorGateTest` | 9 | rule-leg and tool-path refusals; per-sensor (not all-or-nothing); roll-ups filtered; all-denied roll-ups said so; trend gated on the named metric; three-register wording; the narrator's sets equal the map; the map's literals equal `MetricIds` and the engine's defaults |
| `AnalyticsSensorGateWiringTest` | 2 | the graph binds the gate to the executor's policy: a denied speed permission refuses the RULE LEG's answer and is audited; granted, it is not refused |
| `BluetoothPermissionDeviceTest` (device) | 3 | D5 |

JVM: **+23 tests — gate 1805/0/0 (run 2026-10-18), exactly the predicted count.**

## Files changed

- `domain-analytics`: `ActivityLog.kt` (`StoreCipher`), `AnalyticsModels.kt` (`SENSOR_NOT_PERMITTED`)
- `vehicle-integration-analytics`: `VersionedJsonFile.kt` (sealed read/write), `JsonProfileStores.kt` (the activity store takes the cipher)
- `tooling`: `AnalyticsSensorRequirements.kt` (new — map, `AnalyticsSensors`, `SensorAccess`, `AnalyticsSensorGate`), `CommandExecutor.kt` (per-kind check, `analyticsSensorAccess`)
- `agent-analytics`: `AnalyticsNarrator.kt` (the gate on both paths), `AnalyticsQueries.kt` (`healthSummary` filter), `AnalyticsRegisterTexts.kt` (`notPermitted`, three registers)
- `app`: `AuroCopilotGraph.kt` (`activityKeySource`, sealed activity store, `activityKeyFile`, the narrator's gate), `engine/SafetyBackedStoreCipher.kt` (new)
- `aaos-shell`: `AuroCopilotActivity.kt` (activity custody; Bluetooth seam + `PermissionActionRecorder`; request flag before launch), `ShellSession.kt`, `CockpitScreen.kt`, `res/values{,-ur}/strings.xml` (`shell_activity_custody_unavailable` — UR not native-reviewed)
- tests as listed; `docs/DEVICE_SESSION_RUNBOOK.md`, this ADR and the index rows

## 6. Gates (run 2026-10-18) and what is still owed

- `./gradlew test --rerun-tasks --continue` **1805/0/0**; `./gradlew :app:run` **16/16**;
  `:aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest` OK (the first assemble caught a
  device-test name with commas, which dex cannot represent — renamed); `lintDebug` **0 errors**;
  `sh tools/verify-setup.sh` PASS; `git -c core.whitespace=cr-at-eol diff --check` clean.
- Mutation checks, all caught: removing `kindDenial` fails 3 tool tests; an ungated graph narrator
  fails 1 wiring test; an unsealed activity store fails 4 wiring tests.
- Guardian: **CLEAR TO PROCEED**. Clarifications recorded: the rule leg's audit correlation id (D3);
  the `UNGATED` / `cipher = null` defaults are fail-open but each has exactly one production
  construction site that binds the real one, pinned by the mutation checks — a future rung may make
  both required. Its OBD note was fixed (a permission revoked mid-listing reads "permission needed"
  again, not "nothing paired") and its stale KDocs corrected.
- Still owed: item 4 below (the device). The original pre-run plan is kept for the record:

1. Compile and run every gate: `./gradlew test --rerun-tasks --continue` (expect 1805/0/0),
   `./gradlew :app:run` (16/16 — the demo's mock sensors are NORMAL-protection, so D3 cannot refuse
   them), `:aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest`, `:ui-analytics:lintDebug`,
   `sh tools/verify-setup.sh`, `git diff --check`.
2. Mutation checks: widening `kindDenial` back to any-of fails the `ADR-092` tool tests; an
   ungated narrator in the graph fails `AnalyticsSensorGateWiringTest`; a cipher-less activity store
   fails the sealed-at-rest tests.
3. The architecture guardian's audit, its fixes in a separate pass, then this ADR's gate numbers and a
   local commit.
4. On the device: D5's three proofs, and which analytics answers the image's permission states now
   refuse (a car permission that is runtime-dangerous on the image will refuse its answers until granted).

## 7. The lint and production pass (2026-10-18)

The gates had only ever linted `:ui-analytics`. Linting every Android module found **2 errors** in
`:aaos-shell` (ADR-091's code: `MissingPermission` at the paired-device listing) and 14 warnings.

- **Errors fixed:** `ObdBluetooth.kt` checks BLUETOOTH_CONNECT explicitly at the listing and the
  socket open (`hasBluetoothConnect`); a revocation still reads "permission needed".
- **Privacy:** `android:dataExtractionRules` excludes every domain from cloud backup AND device
  transfer (`allowBackup="false"` covers only Android 11 and below) — the offline guarantee holds
  on Android 12+.
- **Runtime language toggle:** `bundle { language { enableSplit = false } }`, so an install always
  carries both EN and UR.
- **Grammar:** four count strings became plurals (EN + UR) — no more "1 signals fresh".
- **Tidy:** SharedPreferences KTX, `mutableIntStateOf`, `mipmap-anydpi-v26` → `mipmap-anydpi`.
- **Intentional, marked:** the monochrome launcher layer (a documented boundary in the icon file) and
  three palette colours kept for `CockpitTokensTest` (`tools:ignore`, with the reason).
- **Left as a warning on purpose:** `OldTargetApi` — targetSdk 35 is the Automotive API-35 image
  (ADR-029); raising it changes runtime behaviour that cannot be verified without a device.
- **Documentation:** KDoc added to the 33 of 717 top-level declarations that had none.

Result: `:aaos-shell` 0 errors, 1 warning (above); `:ui-analytics` no issues.
