# ADR-102 — Cockpit redesign, live Graphs, the agent-graph explorer, and a project-only repository

**Status:** accepted 2026-10-26 (the user delegated every decision for this rung: "make the
decisions yourself")
**Kind:** ADR-recordable — no ACR. No frozen boundary, wire shape, module edge, production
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
Material 3 pattern (pill behind the glyph, `RAIL_GAP` 0 — ten 76 dp items fit 792 dp by the same
arithmetic test), pages get a heading, Copilot turns become chat bubbles (same nodes and tags; the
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
(b) `AuroCopilotGraph.traceContextGraph(utterance)` runs ONE bounded, read-only context-graph
execution and returns a plain `ContextGraphTrace` (route, nodes, terminal, steps, context counts),
which the System surface's **Agent graph** card draws (fixed probes, one per route, run off the main
thread). The live turn path is **not** rewired through the graph — that would be a frozen-boundary
change (ACR); the explorer only makes the existing graph observable. Nodes still cannot hold a tool
call, command or policy decision, so a probe cannot act.

**D5 — README and media.** The README is rewritten as a product README. Its animations are host
renders of the production composables (`ReadmeShowcaseHostTest`, opt-in with
`-Paaos.showcase=true`) assembled by `tools/media/build_readme_media.py` (Pillow, dev-only), plus a
hand-written animated SVG banner. The cloud workflow gains `suite=demo`: a
`-Paaos.vehicleSource=SIMULATED` build walked by `DemoVideoDeviceTest` while `screenrecord`
captures the display (MP4 → GIF). The screen tour now also captures Graphs.

## Mechanical checks (why no ACR)

- No frozen doc edited; no wire type changed (the trace fields are additive defaults on in-module
  result types that are not spec §-pinned wire shapes; `ContextGraphTrace` lives in `:app`).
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
- Full repository JVM gate and device suites: owed to the cloud workflow (host RAM), see the run
  recorded in the commit that closes this rung.

## Not claimed

- The Urdu strings added here are agent-reviewed, not native-reviewed (the standing ADR-069 caveat).
- Layout floors at 1024×768 remain the open product item from ADR-101; the rail's ten items are an
  arithmetic fit at 792 dp, re-measured by the device suite.
- Observations describe the plotted window only; they are not diagnostics and carry no threshold.
