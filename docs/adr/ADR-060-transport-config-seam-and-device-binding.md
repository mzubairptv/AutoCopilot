# ADR-060: Production-readiness pass P13 — the model transport gets a config seam, the device binding gets its first caller, and the gate that was red the whole time

- **Status:** Accepted (2026-09-26). **Rung P13 of the production-readiness pass** (scope chosen
  by the user 2026-09-26: "the real SLM on device", wired now and measured later).
- **Introduced by:** two facts found by reading the tree rather than assumed. (1) `:aaos-shell`
  pinned `val SLM_BINDING = SlmBinding.FAKE` in its companion — there was **no config seam at
  all** (no `BuildConfig`, no intent extra), so the device-capable transport ADR-052 built had
  no production caller and could only be reached by editing source. (2)
  `RealSlmAttemptDeviceTest` bound `LlamaServerInference` — the `java.net.http` JVM transport —
  on the device, which is *exactly* the rung-27 finding (`NoClassDefFoundError:
  java.net.http.HttpClient`) still present in the tree, re-deferred in prose rather than fixed.
- **Does NOT need an ACR.** No default binding changes (`FAKE` stays the default), no wire shape,
  no module edge, no dependency set, no frozen boundary. New `BuildConfig` fields in `:aaos-shell`
  and one additive trailing parameter on the composition root, mirroring ADR-028 D5's
  `slmOverride`, ADR-052's `slmBinding` and ADR-056's precedent.
- **Amends:** ADR-052 D1's seam — the enum existed but nothing outside a test could select from
  it. P13 gives it the caller it was written for.

## Decisions

### D1 — The transport is a BUILD fact, validated at build time, parsed through the closed enum

`aaos-shell/build.gradle.kts` resolves `aaos.slmBinding` / `aaos.slmBaseUrl` into
`BuildConfig.SLM_BINDING` / `BuildConfig.SLM_BASE_URL`. The Gradle side validates the name
against the closed member set and **fails the build** on anything else; the runtime side
(`SlmBinding.parseWire`) rejects an unknown name rather than coercing it to `FAKE` (spec §0).

Both halves matter and for different reasons. The build-time check means a misconfigured release
artifact cannot be produced at all. The runtime check exists because a second entry point could
invent a value the enum does not carry, and the seductive form —
`parseWire(value) ?: FAKE` — reads as defensive while actually making a broken configuration
present as a working deterministic fake. That is the fail-open shape this platform bans
everywhere else, so it is banned here.

**Why a build property and not a source literal:** `SlmEngineBoundaryTest` (ADR-046 D8) forbids
`:aaos-shell`'s production sources from naming a model endpoint or engine, and two of the three
member names contain exactly the banned token. The shell therefore names only
`SlmBinding.parseWire(BuildConfig.SLM_BINDING)`; the fact travels as a string produced by the
build, and `BuildConfig` is generated (not `src/main`), so the guard's scope is unchanged.

### D2 — The endpoint is a caller-supplied string, honoured by both server transports

The composition root gains an additive trailing `slmBaseUrl: String? = null` and passes it to
whichever transport the enum selected. Null keeps each transport's own default, which is what
every JVM rung and every existing test does — so the change is behaviour-preserving by
construction, and the tests that assert the old default still assert it.

This is the same constraint ADR-035 D6 and ADR-041 D1 recorded: the caller that must opt in
(`:aaos-shell`) cannot name a `:voice`/`:app`-internal type and must not name an endpoint in its
source. The shell states a fact; the composition root decides what to do with it (freeze
principle 10).

### D3 — The device attempt binds the DEVICE-CAPABLE transport, through the seam a configured build uses

`RealSlmAttemptDeviceTest` no longer constructs `LlamaServerInference(baseUrl = HOST)`. It selects
`SlmBinding.LLAMA_SERVER_DEVICE` and passes `slmBaseUrl = HOST`, which is the same code path a
build with `-Paaos.slmBinding=LLAMA_SERVER_DEVICE` takes. The test stops being the only caller of
a transport and starts exercising the production route — the rung-22 discipline ("drive the entry
the caller drives") applied to the model seam.

The JVM wiring test asserts the stronger fact end-to-end: with the device transport selected and
a scripted local chat-completions server, a turn reaches a **verified command**
(`CommandResult.Verified`), and with an unreachable endpoint the same graph produces a stated
`MODEL_FAILURE` and **no** success wording. A dead engine cannot read the script.

### D4 — The tree was RED, and the cache is what hid it

Running the JVM gate **with `--rerun-tasks`** — not the cache-served default — surfaced a failing
test that predates this rung:

```
SlmEngineBoundaryTest > shell main sources name no model endpoint or engine (local-only release
guard, ADR-046 D8) FAILED
```

`AuroCopilotActivity.bindGraph` carried a P7 comment naming the model engine's process. The guard
scans source **text, comments included**, and it is right to: the endpoint's name has no business
in the installed artifact's sources even as prose. Gradle's up-to-date check then served a cached
green on every subsequent `./gradlew test`, so P7–P12 each recorded a clean gate over a tree that
was not clean.

Two consequences, both recorded rather than quietly repaired:

1. **The fix is the wording, not the guard.** The guard is a load-bearing part of the local-only
   release posture and was not weakened to accommodate a comment.
2. **A cached green is not a gate.** The counts this ADR publishes are from a `--rerun-tasks` run.
   The pass's own claim in ADR-052/055/056/057/058/059 that the JVM gate was `1069/0/0` was the
   COUNT with one FAILURE underneath it; the honest baseline is **1069 tests, 1 failure**. Any
   future rung close that reports a gate it did not re-execute is repeating this.

## Live run (2026-09-26, this host)

The user's verification bar for this pass included a live model run, and it was executed rather
than approximated. The bound artifact was started with the shipped engine
(`llama-server.exe`, the same build family the committed reports name), the sha256-pinned
`gemma-2-2b-it` Q4_K_M GGUF — **1,708,582,752 bytes**, byte-for-byte the ADR-030 artifact — at
`-c 1024`, on a port chosen deliberately (`8085`; 8080–8083 are the ports earlier rungs recorded
being taken on this host).

**§28 demo on the bound model: 15/16.** Rung 17 recorded **13/16** on the same demo under
preamble iteration 2 × **grammar 1**. This run is preamble iteration 2 × **grammar 2** (ADR-033),
so the two are not a like-for-like comparison and this is **not** claimed as a regression or an
improvement — it is a measurement of a different configuration, recorded as such.

The one failure is worth stating precisely because it is a MODEL result, not a wiring one:
**scenario 5 (relative/contextual command)**. Its first turn (`set the temperature to 22`) verified
at 22.0; its follow-up (`make it 24`) re-applied **22.0** instead of 24 — the model did not resolve
the contextual update against the conversation history. The demo exits non-zero on any scenario
failure by design, so the run's exit code was 1 and the transcript was still written
(`app/build/demo/transcript.json`). Note also that the demo's per-scenario label is honest about
its own age (`SLM rung: llama-server`).

**Eval harness smoke: `--limit=3` → 3/3 PARSED, correct tool on all three, L5 accepted,
~17–18 s per turn** (host CPU; the same order as the committed `p50 ≈ 19–23 s` rows). The report
landed in `build/eval/` and is **not committed**: three rows are a smoke proving the instrument
still runs live against a real model, not a scored row, and the scorecard's cells stay
`OPEN — MODEL BENCHMARK` (ADR-047's rule is per-candidate and a smoke measures nothing about a
candidate). The full scored run is the same invocation without `--limit`.

The engine was stopped after the run.

## Results

- JVM gate **1095 tests, 0 failures, 0 errors** (`--rerun-tasks`): the 1069-test baseline (with
  its 1 pre-existing failure now fixed) **+26** — `:voice` 35 → 42, `:app` +11 (three new classes
  across this rung and P14), `:aaos-shell` 58 → 61.
- `:aaos-shell:assembleDebug` and `:aaos-shell:assembleDebugAndroidTest` GREEN; the retargeted
  device attempt compiles against the device-capable transport.
- `sh tools/verify-setup.sh` PASS.
- **Not claimed** — no device run (RAM-gated; the attempt is opt-in behind
  `realSlmAttempt=1` and is recorded when it runs); no model selection or swap (the scorecard's
  cells stay `OPEN — MODEL BENCHMARK`); no default-binding flip. No frozen boundary, wire shape,
  module edge or dependency set moved — **no ACR**.
