# ADR-038: The androidTest harness, the first on-device proof, and release packaging

- **Status:** Accepted (2026-09-19)
- **Introduced by:** user direction — *"Start rung 22: build the androidTest harness, a way to drive
  the Fake VHAL, and the first on-device proof of the shell on the mock rung"*.
- **Resolves:** ADR-036 **D5** (rung 22's deliverable: the `androidTest` source set, a way to drive
  the Fake VHAL from a test, a first instrumented proof of the shell, and packaging that stops
  reading `0.1.0-sprint16`) — and discharges **half** of ADR-037's deferral. That record's *"no test
  presses a button and the emulator was not run, so the on-device proof is DEFERRED to rung 27"* is
  now: the emulator **has** run, and the L1 surface **is** device-proven for launch, render, and a
  full typed turn. The **button press alone** remains unproven, for a reason sharper than
  "deferred" (D4).
- **Amends:** ADR-036 (rung 22 marked LANDED and expanded with what it actually delivered; see D7).
  Nothing renumbered.
- **Source:** this record

## Background

### What was missing, precisely

Three separate gaps, which the rung closes together because each is what makes the others
believable:

1. **No instrumented source set existed anywhere in the repository.** `:aaos-shell` already declared
   `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"` and already depended on
   `androidx.test.junit`/`runner` (ADR-036 D3 recorded this as rung 22 *"begins partially wired"*),
   but there was no `androidTest` directory, no Compose test artifact, and therefore no way to assert
   anything about a rendered surface. A Compose screen is a single `AndroidComposeView` to a
   view-based matcher, so without the Compose test rule the shell's UI was **unassertable by
   construction**, not merely untested.
2. **Nothing could drive the Fake VHAL from a device test.** `FakeVehicleHardware` shipped in
   Sprint 3 as a pure-Kotlin model of the AIDL VHAL's hardware layer, and its only driver was a JVM
   test inside `:vehicle-integration` — a module whose *test* sources `:aaos-shell` cannot see. So the
   platform had a vehicle fake that no device test could reach, and Phase 0.2 Part 26's "Mock VHAL
   Tests" rung had no place to run on hardware.
3. **The app was not installable as a release.** Version pinned at the Sprint-16 placeholder
   `0.1.0-sprint16`, a single build type, no signing configuration, no R8, no keep rules.

### The host, measured rather than assumed

Rungs 22, 25, 26 and 27 are `HARDWARE DEPENDENT` in ADR-036's terms, so the first question was
whether this host boots the image at all. Measured facts, recorded because the next device rung
should not have to rediscover them:

| Fact | Measured value |
|---|---|
| AVD | `Automotive_1408p_landscape_with_Google_Play` (the only AVD installed) |
| Image | `ro.build.version.sdk=35`, `ro.build.characteristics=automotive` — the dev rung ADR-029 named |
| AVD memory | `hw.ramSize=3072` |
| Host memory at run time | **1,227 MB free of 7,583 MB** |
| Boot | `sys.boot_completed=1`; reached within the first poll interval after adb attached |
| Invocation | `emulator -avd Automotive_1408p_landscape_with_Google_Play -no-boot-anim -no-snapshot-save -gpu swiftshader_indirect` |

The emulator boots and runs a full instrumented suite on this host **despite** the AVD being
configured for roughly 2.5× the free RAM — software rendering (`swiftshader_indirect`) and a
snapshotless boot were the flags that made it reproducible. That is a real result for the ladder:
the constraint ADR-036 assumed might block rungs 22 and 25–27 is **not** a hard block for the mock
rung. It says nothing yet about the SLM rung, which is a memory-footprint question of a different
order.

## Decisions

### D1 — The device proof is the real Activity on the real image, and it stops short of the SLM by design

`ShellOnDeviceProofTest` drives the production `AuroCopilotActivity` — the artifact the emulator
installs — through `createAndroidComposeRule`, so the Activity lifecycle, the Compose surface and
the coroutine dispatchers are all the real thing, and the assertions are against the **rendered
tree** rather than a state object.

What it deliberately does **not** include is the SLM (ADR-036 D5's dividing line): the shell binds
`DemoSlmScripts`' deterministic fake, so the proof's footprint is Android plus the emulator only.
No multi-GB model is downloaded. That is the distinction that makes any device proof plausible on
this host at all, and it is a **scoping choice stated in the test's own KDoc**, not an accident of
what happened to work.

### D2 — The Fake VHAL harness configures itself from the production catalog

`FakeVhalHarness` (new, `androidTest`) builds its `FakeVehicleHardware` configs from
`AaosCapabilityCatalog.DEFAULT.bindings` — the same property ids, area ids and data types the real
`AaosVehicleAdapter` binds.

- **Why it matters:** a duplicated id table in test code is free to drift from production, and when
  it drifts every assertion built on it becomes **silently vacuous** — a test that passes because it
  is exercising a property no production path addresses. Configuring from the catalog makes a
  harness-driven property, by construction, a property the adapter binds.
- **Verified, not assumed:** `AaosCapabilityCatalog.Binding` exposes only `Int`/`Boolean`/`String`
  and project enums, and `android.car` is imported there solely for `VehiclePropertyIds`' inlined
  `const val` integers — so consuming the catalog from `:aaos-shell`'s test sources pulls **no
  android.car classpath entry** into the module. The `:aaos-shell` build-script guard
  (`ModuleBoundaryTest`) still passes on the tree, and it is an assertion about the build script
  rather than about intent.
- **Values stay RAW** (`Float`/`Int`/`Boolean`/`String`), never `:domain`'s `Value`. The fake models
  the layer *below* CarService; converting here would test the harness instead of the boundary.
- **The scripting surface mirrors the emulator's two real levers** (Phase 0.2 Part 26's "Mock VHAL
  Tests"): `inject` — the "Car data / Vhal properties" panel equivalent (feasibility §13), which is
  allowed to override a read-only property *because the panel is* — and `setFault`, for scripted
  `NOT_AVAILABLE`/`INTERNAL_ERROR` states.

### D3 — On the real-CarService rung, the assertions do not pin a vehicle outcome

The typed-turn test asserts the turn **arrived** and that the badge **left** its initial state. It
does not assert `VERIFIED`, and it does not assert `DENIED`. The reason is measured, not
hypothetical: the device transcript shows

```text
| Text = '[DENIED]'
| Text = '[LANGUAGE — English]'
| Text = '[» set the temperature to 24]'
| Text = '[That isn't something I can do yet.]'
| Text = '[Memory persistence — what this car may record]'
| Text = '[Stored turns: 2]'
```

**`DENIED` is what this image actually produces**, because the shell is not a priv-app/allowlisted
car app, so the real `CarPropertyManager` call is refused and the adapter maps that to a denial.
That is a **provisioning fact about the image, not a code defect** — and it is precisely why pinning
an expectation here would be the false-confidence failure this rung exists to avoid: the assertion
would encode this host's permission state as a truth and break on a differently-provisioned image,
while proving nothing about the chain. The badge is therefore **logged** (the transcript above is
the rung's evidence) and the deterministic posture is asserted where it is actually deterministic —
on the mock rung, in `MockRungDeviceTest`, where a completed turn reaches `Verified`/`MATCHED`.

This is worth its own decision because it is the line between a device proof and a
false-confidence generator, and the same line governs rung 27.

### D4 — What the device run actually found: two wrong expectations, both in the new tests

The first instrumented run was **12 of 14 passing**. Both failures were in this rung's own new test
file and **neither was in production code** — which is the finding. Both compiled, both read
correctly, and both were wrong:

| Failure | The wrong expectation | The truth |
|---|---|---|
| `a revoked scope writes nothing to the device filesystem` | The in-session store holds **0** turns while every scope is revoked | It holds **2** (both speakers). ADR-037's gate is on **persistence**, not on holding — the decorator refuses the write to disk while the session keeps its own memory, and that record's risk table says *"nothing is **written** while revoked"*. Reads are deliberately ungated so a mid-session grant cannot publish a snapshot missing history already on disk |
| `a granted conversation scope persists a turn that a rebuilt graph reads back` | The restart reads back **one** turn, `[set the temperature to 24]` | It reads back **two**: the utterance and the reply. §12 records both speakers, and the same file's earlier assertion (`size == 2`) had already passed — so the file contradicted itself and the device caught it |

The second fix is the more instructive one: the assertion now compares the rebuilt store against
**what the live store held**, rather than against a hand-written literal. A literal is free to drift
from the recording rule; a comparison against the live store cannot.

Recorded because it is the rung's own evidence about its own value: the JVM gate could not have
found either — the fail-closed path was already unit-tested and green — and code review did not.
Only running the suite on an Android runtime did.

**And the residual gap, named with its route rather than deferred.** The accept/deny press is still
unproven on device, because that control only appears on a `CONFIRMATION REQUIRED` state, which
requires a command the **policy** gates. On the real image the command is denied earlier (D3), and
the mock rung's default policy does not gate. So closing it needs one of: a graph whose policy
requires confirmation on the mock rung, or an allowlisted image. The Activity binds its own graph,
so the mock-rung route means letting the shell accept an injected graph for the test. That is a
rung-27-shaped change, and it is now a **route**, not a shrug.

### D5 — Release packaging: a real signing config, R8, a sprint-derived version, and a LOUD fallback

- **Signing, with no key in the repository.** `aaos.release.*` Gradle properties (or `AAOS_RELEASE_*`
  environment variables) are used when supplied; otherwise the build falls back to the local debug
  keystore that AGP already maintains. The fallback is the point — it makes `assembleRelease`
  runnable on a dev host and in CI **without secrets**, which is what the rung's evidence requires,
  and it keeps a distribution key out of the tree entirely (Phase 0.5 §22's never-commit
  discipline).
- **The fallback announces itself.** The first draft of this took the fallback **silently**, which is
  the fail-open shape this platform bans everywhere else: an unknown authorization state resolving
  quietly to a usable one. A release build that produced a debug-signed artifact without a word is
  the same defect at build time. The fallback now warns on every build that takes it — verified by
  running it:

  ```text
  aaos-shell: no aaos.release.storeFile / AAOS_RELEASE_STORE_FILE supplied — signing the release
  variant with the LOCAL DEBUG KEY. The artifact is installable for on-device proof and is NOT
  distributable; supply the aaos.release.* properties (or AAOS_RELEASE_* env vars) for a real
  release. No distribution key is ever committed (ADR-038 D5).
  ```

  A debug-signed release artifact is **not distributable** and nothing here is a deployment path;
  the ladder's rung 27 is what would even evaluate that question.
- **R8 lands here, not at the end**, per ADR-036 D5's rationale: minification failures are cheapest
  to diagnose while the reflective/codec surface is still small. `isMinifyEnabled` +
  `isShrinkResources` with `proguard-android-optimize.txt` plus an explicit keep file.
- **The artifact is proven to RUN, not merely to assemble.** The claim in ADR-036 D5 was *"assembles
  and runs"*, so it was discharged at full strength: the R8 APK (2,269,097 bytes) was installed on
  the image and launched, giving `topResumedActivity=com.aurocopilot.aaos/.AuroCopilotActivity` with
  no `FATAL`/`ClassNotFoundException`/`NoSuchMethodError` in logcat. R8 is the classic way to break a
  reflective path silently, so "it assembled" would have been the weaker half of the sentence.
- **The version tracks the sprint.** `versionCode = 22`, `versionName = "0.1.0-sprint22"` — monotonic
  across rungs and naming the rung a bug report came from. Still pre-1.0 by design: no rung in the
  ladder claims production readiness.
- **`applicationIdSuffix` is deliberately null on debug**, so the instrumented tests and the manual
  emulator loop install **one** package id and a debug/release mix-up cannot present as a passing
  test against the wrong variant.

### D6 — Instrumented results are reported separately and never folded into the unit gate

ADR-036 D3 fixed this as a rule; the rung is its first implementation. The two counts are reported
as two numbers and never summed, because an on-device test is **evidence**, not a unit test:

- **Unit gate:** 868 (858 JVM + 10 `:aaos-shell` `testDebugUnitTest`), 0 failures, 0 errors.
- **Instrumented, on the emulator:** 14, 0 failures — `FakeVhalDeviceTest` 6, `MockRungDeviceTest` 4,
  `ShellOnDeviceProofTest` 4.

The unit gate is **unchanged** from rung 21's 868, and that is the correct result rather than a
missed update: this rung added no JVM test. `animationsDisabled = true` is set for the instrumented
rung so a Compose assertion cannot fail on an animation timing rather than on behaviour.

### D7 — Rung 22 landed; the ladder is amended, not renumbered

ADR-036's rung 22 row now records what was delivered (harness, VHAL driver, first device proof,
packaging) and, honestly, that the accept/deny press is still unproven. Rungs 23–28 are untouched.
No work was inserted ahead of the ladder and no rung was renumbered — the same discipline ADR-036
D12 requires of its own amendments.

## Files

- **New in `:aaos-shell` (`androidTest`):** `FakeVhalHarness.kt` (the VHAL driver, catalog-configured),
  `FakeVhalDeviceTest.kt` (6 — Part 26's Mock VHAL scenarios against the VHAL layer),
  `MockRungDeviceTest.kt` (4 — the frozen chain, the L1 mapping, and L4 durability on the device),
  `ShellOnDeviceProofTest.kt` (4 — the first proof of the rendered shell).
- **New in `:aaos-shell`:** `proguard-rules.pro`.
- **Changed in `:aaos-shell`:** `build.gradle.kts` — the `androidTest` dependencies
  (`androidx.test:core` for `ActivityScenario`, Compose's `ui-test-junit4` for rendered-text
  assertions), two build types, the signing configuration with its announced fallback, R8, and the
  sprint-derived version.
- **Changed at the root:** `gradle/libs.versions.toml` — `androidx-test-core` and
  `compose-ui-test-junit4` added as named catalog entries, with the reason `core` is named
  explicitly (relying on a transitive arrival would make the harness break silently on an upgrade
  that reorganized the artifact).
- **Unchanged:** every frozen boundary, every wire shape, every module dependency edge, the
  `:domain` module, and all production behaviour. No `import android.car` was added anywhere outside
  `:vehicle-integration`. Nothing in `src/main` of any module changed except the shell's build script.

## Migration / Risk / Validation

**Migration:** none for the platform. The instrumented suite is new and additive; the packaging
change affects only how the shell is built and signed. Existing behaviour, the §28 demo and the CI
gate are untouched.

**Risks, and how they are contained:**

| Risk | Containment |
|---|---|
| A test drives a VHAL property production never binds, making assertions vacuous | D2 — the harness configures from `AaosCapabilityCatalog.DEFAULT`, and a capability the catalog does not bind is a hard `requireNotNull` failure with that reason |
| The device proof encodes this host's permission state as an expectation | D3 — the real-CarService rung asserts arrival, not outcome; the deterministic posture is asserted on the mock rung, where `DENIED` would be a capability-truth bug |
| "Assembles under R8" is mistaken for "runs under R8" | D5 — the release APK was installed and launched on the image, asserted via `topResumedActivity` and a clean logcat |
| A release artifact is debug-signed without anyone noticing | D5 — the fallback warns loudly on every build that takes it; the ADR states the artifact is not distributable |
| The new `androidTest` source set is not covered by the module-boundary guards | **Flagged, not fixed** (see audit) — `ModuleBoundaryTest` deliberately scans `src/main` only, so this source set is unguarded by the mechanical checks |
| Instrumented results get folded into the unit-test count | D6 — reported as two numbers, never summed |
| The emulator is treated as proof that the SLM rung is viable | Background — the mock rung fits this host; a multi-GB model's footprint is a different question, and rung 27 is where it is answered |

**Validation** — every number below was produced by running the command on the final tree:

| Gate | Result |
|---|---|
| `./gradlew test` | **868 tests, 0 failures, 0 errors** (858 JVM + 10 `:aaos-shell`) — unchanged from rung 21, correct because no JVM test was added |
| `./gradlew :aaos-shell:connectedDebugAndroidTest` | **14 tests, 0 failures** on `Automotive_1408p_landscape_with_Google_Play(AVD) - 15` |
| `./gradlew :aaos-shell:assembleRelease` | **passes**, 2,269,097-byte APK, with the signing fallback warning printed |
| Release APK installed + launched | `topResumedActivity=com.aurocopilot.aaos/.AuroCopilotActivity`; no crash in logcat |
| `:aaos-shell:compileDebugKotlin` | passes |

**Audit pass (read-only, run by the same session because this host has no subagent mechanism; the
roles were kept separate rather than collapsed).** Findings, classified with the Phase 0.7 §21
vocabulary:

- **Blocker, fixed (in this record's own work).** The release signing fallback was **silent** — the
  fail-open shape. Now announced; see D5.
- **Blocker, fixed (in this record's own work).** Two assertions in the new device tests were wrong
  in ways that compiled and read correctly; found only by running the suite on the device. See D4.
- **Non-blocking, flagged.** The `androidTest` source set is **outside the mechanical boundary
  guards**: `ModuleBoundaryTest` scans `src/main` by design, and the `:aaos-shell` build-script
  android.car guard covers the build script but not a test source needing an android.car type. The
  new harness holds no android.car reference (verified for this diff, D2), but nothing makes that
  structurally true for the next test. Extending the scan to the instrumented source set is the
  obvious follow-up and is deliberately **not** done here, because widening a frozen guard is a
  change to what the freeze enforces.
- **Non-blocking, flagged.** ADR-037's status line is dated `2026-09-21`, which is later than this
  record's date and later than any commit in the tree. It looks like a date typo. **Not corrected
  here**: editing an accepted record's header is not this rung's call, and the ledger should not be
  silently adjusted. Raised for a human.
- **Adversarial check on the frozen smells (Phase 0.7 §19).** None of the ten is engaged by this
  diff: no LLM reaches a vehicle API (the device proof uses the deterministic script — rule 7's
  *never select a production model without benchmarking* is respected by selecting **no** model), no
  RAG, no LangGraph and no AAOS import enters `:domain`, no permission logic sits in the SLM, no
  success claim precedes verification (the mock-rung test asserts a `VerificationRecord`, and the
  real-image test asserts only that the badge left its initial state), no unbounded loop, no network
  dependency, and no error was collapsed into one generic shape.
- **Fail-closed invariants — evidence rather than assertion.** `FakeVhalDeviceTest` pins three of
  them at the VHAL layer, on a real Android runtime: an unreported property fails with
  `NOT_AVAILABLE` instead of fabricating a value; a property outside the catalog is `NOT_SUPPORTED`
  rather than assumed; a scripted fault fails closed until explicitly cleared. That is *"unknown
  capability → DENY"* demonstrated below CarService.

**Not claimed.** The accept/deny **button press on device** is unproven — the route is named in D4,
the proof is not. The emulator booting says nothing about SLM viability on this host (Background).
`R8`-verified here is the **release build path**, not that every future codec/serialization path
survives minification — the keep rules are minimal because the surface is small, and each future
rung that adds reflection must re-check. The Phase 0.6 campaigns remain open; no model was
benchmarked or selected. And this rung adds no `androidTest` for `:app`, `:agent` or any other
module: instrumentation exists in exactly one module, by choice.
