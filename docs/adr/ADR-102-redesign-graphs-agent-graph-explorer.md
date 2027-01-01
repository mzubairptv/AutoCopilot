# ADR-102 — Cockpit redesign, live Graphs, the agent-graph explorer, and a project-only repository

> **Amended by ADR-165 (2027-01-01):** true black, cards without borders.
>
> **Amended by ADR-166 (2027-01-01):** the last command's colour is on the Copilot's horizon.
>
> **Amended by ADR-167 (2027-01-01):** time runs left to right in every language, and the signals stand beside the charts.
>
> **Amended by ADR-168 (2027-01-01):** the agent graph is the last card on System and starts closed.

**Status:** accepted 2026-10-26 (the user delegated every decision for this rung: "make the
decisions yourself")
**Kind:** ADR-recordable, plus **ACR-R1** (spec §12 `AgentGraphPort` reconciliation, D4b), accepted
under the user's standing approval of 2026-10-26 ("auto approves acrs"). No module edge, production
dependency, tool-catalog entry or policy path moves (checks below).

## Context

The user asked for four things: a better UI/UX, a new OBD-II-app-style graphs feature, use of
LangGraph and modern agentic concepts "where feasible", and a repository that carries the project
only — the AI coding-agent configuration kept locally — with a proper product README.

## Decisions

**D1 — Repository hygiene.** The agent setups (`.claude/ .cursor/ .zcode/ .verdent/ .agents/`),
their entry points (`CLAUDE.md`, `AGENTS.md`, `GETTING_STARTED.md`), `.mcp.json`,
`docs/AGENT_SETUP_PARITY.md`, `docs/FREEBUFF_SETUP.md` and `tools/verify-setup.sh` are untracked and
git-ignored; they remain on the developer's machine. The cloud workflow drops its agent-setup parity
step and the QA report builder drops that gate. Earlier ADRs that cite those files keep their text
(history is not rewritten); the files are still present in git history.

**D2 — Redesign (presentation only).** One token change in `AuroTokens` (deeper night palette,
`Hairline`, decorative `BrandStart/BrandEnd`, 18 dp cards); `colors.xml` re-pinned equal
(CockpitTokensTest). The ADR-049/090 meaning rules are unchanged: verified/caveat/error keep their
colours and meanings, category hues stay cool, the accent stays neutral; the brand gradient is
decorative and never marks a value or status. Gauges gain graduations, scale ends, a gradient fill,
a glow and an end marker — still no warning band (no sourced threshold exists). **Motion:** the
original "no animation" rule is narrowed, not dropped — `LocalAuroMotion` is provided `true` only by
`DrivingModeLayout` while PARKED (default `false`), so a value eases (450 ms) only for a parked
driver and jumps while DRIVING/UNKNOWN; printed numbers never animate. The rail becomes the
Material 3 pattern (pill behind the glyph, `RAIL_GAP` 0 because items no longer need a gap to stay
distinct; the rail SCROLLS — the measured AAOS window is 1408×792 px at density ~1.43, ≈ 554 dp tall,
which no ten-item rail at the 76 dp floor can fit; guardian F4 corrected an earlier "fits 792 dp"
claim that read pixels as dp), pages get a heading, Copilot turns become chat bubbles (same nodes and tags; the
`» ` marker resource is removed — the device tests match the utterance by substring), and the
first-run card offers four suggestion chips that call the SAME `onSend` path as typing and are
offered only when `drivingSurfaceLockFor(mode).textInput` holds.

**D3 — Graphs destination.** `ShellDestination.GRAPHS` (after LIVE) renders
`:ui-analytics`' `GraphsSurface` over the existing `AnalyticsUiState.series` — no new data path, no
new store. The pure half (`GraphsModel.kt`) owns windowing on the readings' own timestamps,
display-unit conversion via `displayNumber`, downsampling (stats over every reading), nice axes,
selection (cap 4, restored only for signals still offered), and `trendNote` — the "Copilot
observations": deterministic descriptions of movement past a noise floor, worded as descriptions
and explicitly **not warnings** (ADR-078: only the vehicle raises warnings). Parked-only via
`liveShowsFullView` (UNKNOWN locks). Every strip carries its signal's `DataStatus`. Per-line colours
come from `GraphSeriesPalette` (cool/neutral; hue distance from verdict colours pinned).

**D4 — LangGraph and agentic concepts, where feasible.** A real LangGraph runtime is Python/JS and
the on-device runtime remains the benchmark-gated open item of Phase 0.4 §24; the platform-native
runner behind `AgentGraphPort` stays. Two additive changes:
(a) `DeterministicGraphRunner` records its execution **trace** (`GraphRunResult.trace`,
`AgentGraphResult.trace`, default empty, node names only — no state or utterance text);
(b) `AuroCopilotGraph.traceContextGraph(utterance)` runs ONE bounded context-graph execution and
returns a plain `ContextGraphTrace` (route, nodes, terminal, steps, context counts), which the System
surface's **Agent graph** card draws (fixed probes, one per route, run off the main thread). The live
turn path is **not** rewired through the graph; the explorer only makes the existing graph
observable, and the driver-facing text and the README say so (guardian F1). A probe **acts on
nothing** — nodes cannot hold a tool call, command or policy decision — but a run that ends
`FAILED`/`TIMEOUT` appends an `UNEXPECTED_GRAPH_TERMINATION` audit event carrying the probe's synthetic
turn id (guardian F3).

**D4b — ACR-R1: spec §12 `AgentGraphPort` reconciliation (accepted under standing approval).**
*Change:* record the implemented port, `execute(AgentGraphRequest): AgentGraphResult{terminal, state,
stepsTaken, trace: List<GraphNodeName>}`, against spec §12's `route(pack)` +
`runBoundedWorkflow(pack, route) → WorkflowResult{intent, trace: List<String>}`. *Reason:* the graph
assembles context only and is structurally barred from producing an `Intent` (GraphState has no
ToolCall/Command/Policy field); a `WorkflowResult.intent` would hand the graph an output policy must
gate. *Problem:* §12 pins an Intent-returning port the fail-closed design deliberately does not build;
the divergence dates from Sprint 5 (`14a8a3c`) and was never recorded. *Impact:* `:agent` only — the
port's consumers are `:app`, the §28 demo and the explorer. *Migration:* this record is the
reconciliation; when the turn path is rewired through the graph, an adapter will produce §12's shape
(or §12 is amended to the typed form) in that rung's ADR. The `trace` this rung adds is additive,
defaulted, diagnostic-only (§12's own rule for `trace`) and typed to the closed `GraphNodeName` set —
stricter than `List<String>`. *Risk:* low; the trace authorizes nothing. *Validation:*
`AgentGraphTest` trace assertions, `ContextGraphTraceWiringTest`. The frozen spec text is not edited
by this rung.

**D6 — A telemetry crash found by the demo footage, fixed.** The `suite=demo` runs surfaced a
`ConcurrentModificationException` in `InMemoryVehicleRepository.trim` (runs 40336182584,
40339991967, 40347962814): `TelemetryCollector` collects each metric in its own coroutine on a
multi-threaded scope, and the dashboard and the agent read the repository from their own threads,
while the class assumed a single collector thread. The exception killed the process on a simulated
drive. Every read and write of the history maps and the open-trip state now holds one private
monitor; the trip list keeps its own (taken only inside the new one, so no lock-order inversion).
`RepositoryConcurrencyTest` reproduces the crash shape (4 writers trimming at a cap of 8 with the
analytics engine on, 4 readers) — it FAILS on the previous code and passes now.

**D7 — Guardian follow-ups.** Route and terminal names localised (unknown names stated as unknown,
never coerced); trend arrows are decorative mirrored glyphs, not spoken literals; roles/selected states
on signal chips, probe chips, suggestion chips and Pause; the overlay chart has a description; the
rail's pill motion follows `LocalAuroMotion` (the frame provides it from the driving mode); the
suggestion gate is a pure `suggestionsOffered` pinned for every mode; `MotionGateHostTest` pins
motion off for DRIVING/UNKNOWN and by default; `LayoutRegressionDeviceTest` waits on the utterance
NODE (a suggestion chip carries the same words); a knowledge answer's citation line now HEADS the
reply bubble — full run 40354123749 failed CockpitDeviceTest at 1408x792 because the taller bubble
layout pushed a trailing citation below the ~235 dp conversation list (the list anchors on the top of
the newest turn), so at the top it is visible whenever the turn is; the real-model device job reaches the host's
llama-server over an `adb reverse tcp:8083` tunnel on the device loopback (allowed hosts pinned in the
test) — the same full run booted with netd failing to install the 10.0.2.2 default route ("Network is
unreachable"), so the 10.0.2.2 path could not come up at all; that path remains the fallback, with a
one-time Wi-Fi toggle to redo the route setup; the README states ADR-008's actual exclusion list
and the in-process engine's "not device-proven" caveat; FEATURES.md no longer points at untracked
agent files.

**D5 — README and media.** The README is rewritten as a product README. Its animations are host
renders of the production composables (`ReadmeShowcaseHostTest`, opt-in with
`-Paaos.showcase=true`) assembled by `tools/media/build_readme_media.py` (Pillow, dev-only), plus a
hand-written animated SVG banner. The cloud workflow gains `suite=demo`: a
`-Paaos.vehicleSource=SIMULATED` build walked by `DemoVideoDeviceTest` while `screenrecord`
captures the display (MP4 → GIF). The screen tour now also captures Graphs.

## Mechanical checks (why no ACR)

- No frozen doc edited. The trace field is additive on the result of `AgentGraphPort`, which spec
  §12 DOES pin (in a different shape) — recorded as ACR-R1 (D4b) rather than claimed to be unpinned
  (guardian F2). `ContextGraphTrace` is plain display data in `:app`, not a §0 wire boundary.
- No module edge: `:aaos-shell` already depended on `:app` and `:ui-analytics`; `:ui-analytics`
  still depends on `:domain-analytics` and `:ui` only.
- No production dependency: FlowRow/TextMeasurer are in the Compose BOM already on the classpath;
  Pillow is a dev script dependency only.
- No tool-catalog or policy change; ADR-008 untouched; no new permission; offline guarantee intact.

## Validation

- `:ui-analytics:testDebugUnitTest` green, including the new `GraphsModelTest` (13) and
  `GraphsSurfaceHostTest` (8 host tests with renders) and every pre-existing render test.
- `:aaos-shell:testDebugUnitTest` green (with the new `AgentGraphExplorerTest`), `:testing:test`
  green (the string-resource guards: EN/UR key parity, no literals, no dead strings).
- `:agent:test` green (trace assertions added to four graph tests), `:app` `ContextGraphTraceWiringTest` green.
- `:aaos-shell:compileDebugAndroidTestKotlin` green (`DemoVideoDeviceTest`, tour update).
- `:vehicle-integration-analytics:test` 131/131 including `RepositoryConcurrencyTest` (shown to fail
  before D6); `MotionGateHostTest`; the extended `AgentGraphExplorerTest`.
- Architecture guardian: CLEAR TO PROCEED (F1–F12 addressed in D4, D4b, D7 and the D2 correction).
- **Full test plan, run 40358618391 on `32ed64c`: ALL GATES PASSED** — JVM 1928/1931 across 16
  modules (the 3 not run are `ReadmeShowcaseHostTest`, opt-in by design), lint 0 errors, every
  variant builds, platform-API floor and offline guarantee held, §28 demo 16/16, 81/81 device tests
  on four emulator configurations (incl. the real model reached from the emulator), AI quality gate
  PASS. Report: `docs/qa/QA_REPORT_2026-10-26.pdf`, campaign log `docs/qa/campaign-2026-10-26.json`
  (the five failures found on the way and their fixes). The `suite=demo` walk passed on run
  40351718363.

## Not claimed

- The Urdu strings added here are agent-reviewed, not native-reviewed (the standing ADR-069 caveat).
- Layout floors at 1024×768 remain the open product item from ADR-101; the rail's ten items are an
  arithmetic fit at 792 dp, re-measured by the device suite.
- Observations describe the plotted window only; they are not diagnostics and carry no threshold.
