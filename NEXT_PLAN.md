# NEXT_PLAN — where the work stands and what happens next

Working note, not a deliverable. Written 2026-09-23 for cross-IDE handoff. Delete once consumed.

Companion to `P3_HANDOFF.md` (the P3-specific in-flight note) — **since deleted at rung close**, as
its own header required and Part 1.3 below instructed. Where the two disagreed, this file is newer:
it was written after re-verifying the repo state from scratch.

---

## PART 0 — Verified repo truth

Re-derived this session by running the gates, not from memory:

| Fact | Value | How it was established |
|---|---|---|
| Branch | `sprint27-device-proof-closure` (**name is stale** — sprint 28, P1, P2 and P3 all landed on top of it) | `git branch --show-current` |
| HEAD | `28851ca` "pass P1+P2: mic runtime permission (ADR-048) and bilingual chrome/theme/RTL (ADR-049)" | `git log` |
| Working tree | dirty — the whole of P3, uncommitted | `git status` |
| JVM gate | **1041 tests, 0 failures, 0 errors, 0 skipped** across 12 modules | `./gradlew test` then counted from every `*/build/test-results/*/*.xml` |
| Setup verifier | **PASS** — all checks clean | `sh tools/verify-setup.sh` |
| Device suite | **38 tests, 0 failures** (rung-27 baseline 38 held) | recorded from the P3 device run; **NOT re-run this session** |

Per-module JVM counts (the shape the next gate count must be reconciled against):

```
aaos-shell 51   agent 202   app 113   domain 189   memory 102   rag 61
safety 29       testing 27  tooling 111  ui 10      vehicle-integration 111  voice 35
```

`aaos-shell` = 51 (P2's 42 + P3's 9 `VerificationStateDescriptionTest`), and its results live under
`testDebugUnitTest`, not `test` — a counter that globs only `test-results/test` silently under-counts
by the whole shell module.

### Ladder position

| Ladder | Rungs | Status |
|---|---|---|
| Roadmap sprints | 1–9 (§19–§27) | done |
| Extension ladder | 10–28 (ADR-022 … ADR-047) | done; rung 28 closed at `338cbd2` |
| Production-readiness pass | **P1–P7 (ADR-048 … ADR-054)** | **P1 + P2 committed (`28851ca`); P3 implemented + ADR'd, uncommitted** |

**P3 is not the "no ADR written yet" state the port-agents README still describes.** ADR-050 exists,
is registered in `docs/adr/ADR_INDEX.md`, and the `GETTING_STARTED.md` ladder row is written. What
remains is the part that gates everything: the scope claims in that ADR are wrong, so the rung cannot
be called closed on its own evidence yet.

---

## PART 1 — Close P3 (do this first; it gates everything else)

### 1.1 Fix two factual errors in ADR-050 (found this session)

The D8 guardian fix edited **`:agent`**, not just `:aaos-shell`. Two places in the ADR still say
otherwise:

- **"Does NOT need an ACR"** states *"Every change is inside `:aaos-shell` (plus one JVM test in
  `:aaos-shell/src/test`)."* — **false**. The diff also carries
  `agent/src/main/kotlin/com/aurocopilot/agent/conversation/CommandTurnProcessor.kt` and
  `agent/src/main/kotlin/com/aurocopilot/agent/respond/TurnResponder.kt`.
- **The "Files" section** lists only `:aaos-shell` paths; both `:agent` files are missing.

Why this is not pedantry: the ACR argument is *"this rung moves no frozen boundary"*, and that
argument's first premise is a claim about the diff's extent. An ACR argument that understates which
modules it touched is exactly the kind of claim the freeze process exists to check. The conclusion
still stands (no wire shape, signature, module edge or dependency set moved — the change is inside an
existing class body), but it must be stated against the real file list.

Also worth adding while in there: the D8 fix is *in* `:agent`, i.e. the reply-register defect was a
**core-spine** defect surfaced by a UI rung — which is the more interesting fact and belongs in the
record.

### 1.2 Re-audit the post-verdict diff

The guardian returned `ARCHITECTURE BLOCKER(S) FOUND`, and the fix then landed in a separate pass —
correct per the repo's own rule. But that means **no audit has run over the fixed diff**. The verdict
in the ADR is claimed, not earned, until a read-only pass covers:

- the two `:agent` files (register resolution gated on `IntentState.REJECTED/INVALID/UNPARSED` —
  verified to compile and the three enum values verified to exist in `domain/…/Intent.kt`)
- the `verificationStateDescription` closed mapping + `shell_a11y_state_pending` in both locales
- `FLOOR_MARGIN_DP` and the per-state floor enum
- the retagged turn nodes

Same pattern as before: audit in one pass, fixes in a separate one, never the same turn.

### 1.3 Hygiene before commit

- ~~**Delete `P3_HANDOFF.md`**~~ — **DONE**: deleted before the commit, so it cannot appear in the
  rung's diff as though it were evidence.
- **Decide on `.freebuff/`** — untracked, and **not in `.gitignore`**. Either ignore it or leave it
  untracked deliberately; do not let a tooling directory ride into the commit.
- Confirm the three temporary diagnostics (`P3DiagnosticTest`, `P3ConfirmDiagTest`, `P3UrduDiagTest`)
  are gone — **verified gone this session**, the androidTest directory carries only the 12 committed
  classes.

### 1.4 Device evidence — **SETTLED 2026-09-23: option (a), executed**

The device suite was re-run on the post-D8 tree (12 classes, one per invocation, one boot on the
API-35 automotive AVD): **11/12 first-pass green; `AccessibilityDeviceTest` failed once with
`No compose hierarchies found` — the cold-first-boot race, class runs first on a fresh emulator —
and passed unchanged on immediate re-run.** Layout floors reproduced exactly (235.46 / 127.86 /
99.21 / 27.95 dp), the typed-turn proof shows the post-D8 register arm behaving on device
(`reply_present=true`), and **the run discharges ADR-048/ADR-049's instrumented-not-run deferrals**
(PTT permission decisions via the D5 seam; `TURN_DIRECTION|ur_script_under_en_chrome|layoutDirection=RTL`).
ADR-050's Results section records the run and the flake; the ADR-048/049 caveat paragraphs remain
theirs to amend. **Follow-up owed: harden `AccessibilityDeviceTest` against the cold-start race**
(poll for the first composition like its `waitUntil`-based siblings, instead of asserting directly).
One cold-boot flake in 38 tests is recorded, not retried away.

### 1.5 Commit

One commit in the P1+P2 pattern (`28851ca` bundled two rungs; P3 is its own rung, so it can stand
alone):

```
pass P3: icon, first-run surface, accessibility metadata, layout guard (ADR-050)
```

Then the rung is closed and Part 3's order-0 gate is satisfied.

---

## PART 2 — The pass continues: P4 → P7

Nothing below starts until Part 1 is closed. Each rung runs the same five-beat loop the repo requires:
**implementer → tester → guardian (`CLEAR TO PROCEED`) → ADR + index + ladder → `verify-setup.sh`**.
Fixes go back through the implementer in a *separate* pass from the audit that produced them.

| Rung | Gap it closes (from `GETTING_STARTED.md` §1) | ADR | Notes |
|---|---|---|---|
| **P4** | A **23-second frozen screen** because `decodeProgress` has no production caller | ADR-051 | Rung 26 already recorded that `decodeProgress` has no production caller, so the seam exists and is unbound. This is the natural next rung. A streaming/decode-progress UI rung is also the first one since P1 with a **timing** claim in it — the budget comes from the latency table, not from vibes, and a "progress shown" assertion must not be a sleep. |
| **P5** | **No way to point the shell at a real model** | ADR-052 | Config seam. Rung 27's real-SLM device attempt failed honestly on `java.net.http` being absent on Android — that finding is the constraint this rung designs against, not a bug to re-attempt blindly. |
| **P6** | Vehicle memory, the **L2 agent graph** and the **RAG corpus** all reach production through nothing | ADR-053 | Largest rung. Three subsystems wired to production in one rung is a scope flag — consider whether it splits, and if it does, that is an ACR-free roadmap decision that still needs recording. |
| **P7** | **No logging, no crash surface, and no driving-state awareness** | ADR-054 | This is where the **aaos-driving-state** port lands (merge order row 1) — the two tracks converge here. |

---

## PART 3 — Merge day (port-agents kit)

Order and gates as the kit's `README.md` records them. The gating rule is unchanged: **nothing lands
while P3 is unclosed.**

| Order | Work | Gate it must pass |
|---|---|---|
| 0 | Close P3 | `./gradlew test`, guardian `CLEAR TO PROCEED` |
| 1 | **Driving-state awareness** (P7's scope) | UX-mode closed enum, 3-valued fail-closed UNKNOWN, through the contract spec; device proof via VHAL injection |
| 2 | **Capability discovery** behind `VehicleAdapter` | No widening of the frozen 8-tool catalog (spec §3.1); every new addressable property is an **ACR** |
| 3 | **Denial-reason taxonomy** in `:domain` + permission audit | New error kinds are contract-spec changes first; runtime-request path proven reachable without auto-granted test helpers |
| 4 | **Telemetry breadth** (EV set, gear table, decoders) | `VehicleState` additions through the contract spec; telemetry lands as **context, never as tools** |

**Five ACR decisions parked for the user** (README §"ACR decisions"): allowlist contents;
vendor-extended properties (and which id route); App Functions as an integration seam; privileged
packaging for the shell; manifest permission widening for the telemetry bundle.

---

## PART 4 — Port-agents audit findings (the resumed task)

The kit was audited file-by-file against the four apps' actual source. Method: every cited path
resolved against the real trees, then every countable claim recounted. Result — **the kit's structure
is sound; one skill's inventory is wrong in five ways, and one README snapshot is stale.**

### What held up

- All four agent + four skill **frontmatter blocks match the canonical `.claude` shape** (`name`,
  `description`, `tools`, `model`, `color`; skills `name` + `description` only).
- Every **agent↔skill pair** exists and the directory names match the agent `name` fields.
- Every concrete path in the kit resolves — the `.../` elisions are deliberate and the real files
  behind them all exist (`ConfigGenerator` 11 tests, `CarPropertyRepositoryTest` 9 tests,
  `test_properties.sh`, `AospDemo.jks`, the committed vendor jar, `car-api-hello-world.mk`,
  both `Android.bp` files).
- **The five-check compatibility gate is real and exactly five**: `verifyPropertyConfigCompatibility`
  → `verifyAccessValue`, `verifyAreaTypeValue`, `verifyChangeMode`, `verifyDataType`, `verifyAreaId`.
- **The 11-test count is right** — 11 `@Test` in `VehiclePropertyConfigGeneratorTest`, and the 11 case
  names cover exactly the validation rules the kit claims (missing/empty/invalid categories, missing
  file, missing `properties` key, duplicate names, duplicate ids, system property carrying an id,
  missing name key, missing description, happy path).
- The **closed category set is enforced at codegen** (`VALID_CATEGORIES` as a build-time `setOf`,
  validated per property).

### Finding 1 — `skills/aaos-property-bridge/SKILL.md` §1.2 inventory is wrong (5 errors)

Recomputed from `config/vehicle_properties.yaml`: **50 entries, 50 distinct names, 6 categories,
5 multi-category entries.**

| # | Claim in the skill | Truth |
|---|---|---|
| 1 | "~50 properties (**49 unique names**)" | **50 entries, 50 unique names** — there are no duplicate entries. The "49 unique" correction introduced in the earlier review pass was itself wrong. |
| 2 | `BODY_CONTROL` lists `CABIN_LIGHTS_SWITCH`, `READING_LIGHTS_SWITCH` | Both are **LIGHTING_SYSTEM**. BODY_CONTROL's real list includes **`EV_CHARGE_PORT_OPEN`** and **`HVAC_SIDE_MIRROR_HEAT`**, both absent from the skill. |
| 3 | `ENERGY_MANAGEMENT` lists 9 names | The real list has **11** — it also carries **`INFO_EV_BATTERY_CAPACITY`** and **`INFO_FUEL_CAPACITY`** (dual-category with VEHICLE_INFO). |
| 4 | LIGHTING_SYSTEM lists `FOG_LIGHTS_SWITCH (front/rear)` and `CABIN/READING_LIGHTS_SWITCH` | Those slashes are **conflation artifacts**. The real names are separate entries: `FOG_LIGHTS_SWITCH`, **`FRONT_FOG_LIGHTS_SWITCH`**, **`REAR_FOG_LIGHTS_SWITCH`**, plus `CABIN_LIGHTS_SWITCH` and `READING_LIGHTS_SWITCH`. Real LIGHTING_SYSTEM has 7 names; the skill renders 4. |

BODY_CONTROL and ENERGY_MANAGEMENT each happen to keep the right *count* while naming the wrong
members, which is why a count-check alone would have passed them.

### Finding 2 — "Categories form a closed enum" overstates the source

The YAML key is **`categories:` — a list, not a single `category`** — and 5 entries are genuinely
multi-category: `EV_CHARGE_PORT_OPEN`, `FUEL_DOOR_OPEN`, `HVAC_SIDE_MIRROR_HEAT` (×2 each) and
`INFO_EV_BATTERY_CAPACITY`, `INFO_FUEL_CAPACITY` (×2 each). Flat per-category lists cannot express
that, which is how Finding 1's errors arose.

More important for the port: the closed set exists **only at codegen time** (`VALID_CATEGORIES` in
buildSrc). At runtime the query surface is a **nullable free `String`** with `"ALL_CATEGORIES"` as a
**magic string sentinel**, compared with `==` (`CarPropertyApi.kt:17`,
`CarPropertyRepository.kt:48`). There is no category enum in `Constants.kt`. So the correct port
statement is: *CarToolForge validates its category set at build time and then exposes it untyped* —
and our closed-enum rule (spec §0) requires the opposite at the boundary: an unknown category is a
**typed rejection**, not an empty result set. The skill currently reads as though the source already
does what we require.

### Finding 3 — `README.md`'s ladder snapshot is stale

It states P3 is *"implemented but unclosed — no ADR written yet, guardian pass pending."* ADR-050 is
written, indexed, and ladder-tabled; the guardian has run and its blockers are discharged. Update that
paragraph — and note that it will keep drifting, so it should state the rung *and* its gate rather
than the pass's narrative.

### Finding 4 — smaller omissions worth one line each

- **`aaos-monitor`'s DI layer** (`di/AppComponent.kt`, `RepositoryModule.kt`, `ViewModelFactory.kt`)
  and `MonitorApplication.kt` are unmentioned, though the driving-state skill leans on the repository
  pattern they wire.
- **CarToolForge's only actual "gate"** is `.github/workflows/cartoolforge-gate.yml` (a CI quality
  gate: spotlessCheck → buildSrc tests → `clean build`). The word "gate" appears nowhere in its own
  `README.md`, `config/README.md` or `integration_guide.md` — so "the compatibility gate" is the
  kit's name for the runtime `verifyPropertyConfigCompatibility`, which is correct but worth saying
  out loud, and the CI gate is a separate, adoptable discipline we have no equivalent of.
- **`CarLibSystemPackage/`** is covered (property-bridge only) — correct, it is the system-package
  artifact.
- `car-api-hello-world`'s app sources are **Java**, and the kit already says so — no action.

---

## Recommended sequence

1. **Part 1.1 + 1.2** — correct ADR-050's scope claims, then re-audit the post-verdict diff.
2. **Part 1.3–1.5** — hygiene, device evidence decision, commit. **P3 closes here.**
3. **Part 4 findings** — fix the property-bridge inventory and the stale README snapshot while the
   P3 gate is running; the kit is outside the repo, so it costs no gate.
4. **P4 (ADR-051)** — decode-progress/streaming, then P5 → P7 in order.
5. **Merge day** — driving-state first, landing inside P7's rung.
