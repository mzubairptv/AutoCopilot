# ADR-051: Production-readiness pass P4 — the turn becomes visible: a decode-progress caller, an honest turn-phase machine, and stated failure instead of a dead process

- **Status:** Accepted (2026-09-26). **Rung P4 of the production-readiness pass** (ADR-048 … ADR-054).
- **Introduced by:** three findings from the pass's audit, all verified in the tree:
  1. **`decodeProgress` had no production caller.** Rung 26 (ADR-042 D3) built the partial-decode
     mirror and its own record stated the leg had no production caller; rung 27 measured the
     consequence on the real surface — a turn is invisible for its whole span, and with the real
     engine measured at p50 21.4 s a driver stares at a frozen screen and can only guess whether
     the press registered.
  2. **An unexpected throw killed the process.** The chain catches `SlmProviderException`
     (`CommandTurnProcessor.runTurn`) and cancellation; everything else — any defect on the
     execute/verify legs, in the memory layer above the recorder's own catch, in the responder —
     propagates out of `submitUtterance`'s coroutine and crashes the app. The three dispatch
     entries in `:aaos-shell` had no catch at all.
  3. **`AccessibilityDeviceTest` flaked on the cold-first-boot composition race** (ADR-050's
     recorded one-in-38 flake): it asserted directly after `waitForIdle()`, while its siblings
     poll with `waitUntil`.
- **Does NOT need an ACR.** No frozen boundary, wire shape, module edge, or production dependency
  set moves. `UiTurnPhase`/`UiTurnFailure` are `:ui` presentation vocabulary (the ADR-025 D1 L1
  layer is explicitly not wire-shaped — `UiScreenState` carries no `schemaVersion`); the
  `AuroCopilotGraph.decodeProgress` parameter is an additive trailing constructor parameter on the
  composition root (the ADR-039 D5 positional rule, applied), forwarding to the `:agent` spine's
  existing `decodeProgress` seam — declared since rung 26; `FakeSlmProvider.streamGenerate` gains
  the final-token envelope its own provider contract (ADR-042 D3) already requires — a
  contract-conformance fix inside `:agent`, not a shape change. The shell names no new module type.
- **Amends:** ADR-042 D3/D4 (the decode mirror gains its production caller and the fake honours
  the final-token contract), ADR-050 D4/D7 (the cold-boot flake is hardened away rather than
  recorded again), ADR-035 D5/ADR-037 (nothing — the memory failure surface is untouched; the
  turn-failure surface is a distinct fact about the CHAIN, not the stores).

## Decisions

### D1 — The phase machine is THREE states, not five

`UiTurnPhase { IDLE, IN_FLIGHT, FAILED }`. The planned five (`IDLE → SLM_PENDING → EXECUTING →
VERIFYING → SETTLED | FAILED`) was **refuted by the spine's own shape before it was written**:
`CommandTurnProcessor.route()` runs policy → authorize → execute → observe → verify as one
synchronous block, so no seam between the shell and the reply can distinguish "executing" from
"verifying" — emitting both would state a distinction nobody can observe, which is exactly the
"stale/misleading UI state" failure this rung exists to remove. What IS observable is the model
leg (whose decode partials tick the mirror) and the whole-turn span, so liveness comes from
`partialTokenCount` rather than from phase granularity.

### D2 — The phase is LIVE activity state, deliberately not a `UiScreenState` field

`UiStateMapper.map` runs at settle points; the phase changes mid-turn from a background thread
(the dispatch happens before the first suspension, and the decode mirror fires per token).
Carrying the phase through the mapper would force a full re-map per token — re-deriving the
memory persistence, the stored-turn count and the recorder failure on every partial — or show a
stale phase for the whole turn. So `turnPhase`, `partialTokenCount` and `turnFailure` are
`mutableStateOf` fields on the activity passed straight to the composable, and the first draft's
mapper-plumbed version was **reverted in the same pass** rather than left as the record's shape.

### D3 — The failure surface states the CLASS NAME and is dismissed by the driver, never by the next turn

An unexpected throw sets `turnPhase = IDLE` (the next press runs) and `turnFailure =
UiTurnFailure(cause = e.javaClass.simpleName)` — the §22 rule (a message could carry utterance
content) applies to what the platform displays. The notice is deliberately NOT auto-cleared: a
notice that vanishes the moment the next command succeeds is how "the last one failed" becomes
"everything is fine". This is a different fact from `pushToTalkStatusLabel`'s stale-failure rule
(ADR-045), which clears on success — that is per-control status; this is a standing notice about
a break in the chain. The distinction is recorded because the two rules look contradictory and
are not.

### D4 — The fake honours the provider contract, and the contract is what let the rung proceed

`FakeSlmProvider.streamGenerate` emitted its final token WITHOUT `decoded`, but `runTurn`'s
streamed leg requires a non-null final envelope (`requireNotNull(decoded)` — the ADR-042 D3
provider-defect rule). Binding `decodeProgress` naively would have turned every shell turn into
`SlmProviderException` → MODEL_FAILURE: the mirror seam had only ever been exercised by test
doubles that DID honour the contract. The fix gives the fake the same final-token envelope the
production twin emits (`OnDeviceSlmProvider.kt` — `decoded` rides only on `isFinal`), pinned by
a new `FakeSlmProviderTest` case that also asserts intermediate tokens stay envelope-free
(partial text can never masquerade as a decision). The graph parameter is a DECODE listener,
deliberately not a streaming-transport binding: `streamingOverride` stays unbound and the mirror
works on whichever model is behind the seam.

### D5 — The shell mirrors only progress, and the mirror can never alter an outcome

`AuroCopilotActivity.bindGraph` passes `decodeProgress = { _, partial -> if (!partial.isFinal)
partialTokenCount = partial.index + 1 }` — a counter, from a UI thread it is already entitled to
write (Compose snapshot state), reading only the index. The final token's envelope feeds the
identical chain per ADR-042 D3. The liveness label renders the tick as bounded dots
(`"·" × min(count/4, 8)`) — a raw count would invite the driver to read progress INTO a number
that is liveness, not a percentage — and the label function returns `null` for settled/failed
phases so a stale "working" cannot outlive the work.

### D6 — The cold-boot flake is hardened, and the poll targets a real node

`AccessibilityDeviceTest` gains `waitUntilFirstComposition()` — a bounded `waitUntil` on the mic
control's announcement (a real, always-present launch node), replacing both `waitForIdle()`
launch assertions and re-observing the toggle's re-composition by polling the flipped
announcement rather than assuming it. Two API constraints were discovered by compiling, not by
reading: `fetchSemanticsNodes` on a single-node interaction is `internal`, and the collection
form requires a `atLeastOneRootRequired`-shaped signature — so the poll uses the public
collection API. The extension-function-in-companion draft was abandoned for a plain private
method for the same reason.

## Results

- JVM gate **1050 / 0 / 0** (1044 + 6: `:agent` +1 final-token contract test, `:aaos-shell`
  +5 `TurnPhaseLabelTest`), reconciled by module; `:aaos-shell:compileDebugAndroidTestKotlin`
  GREEN (the instrumented suite is NOT re-run here — RAM-gated as before; the hardening is
  compile-verified and its run is owed to the next device pass).
- The turn is visible from dispatch (before the first suspension) through the model leg; a
  settled turn shows no progress chrome; an unexpected throw is a dismissible stated failure
  instead of a dead process.
- **Not claimed** — no streaming/partial-token reply UI (the mirror drives a counter, not text;
  streaming transport stays unbound until a real model needs it); no device run of the hardened
  a11y test; no timing/latency claim from the tick; the IME-send and in-flight input-disable
  belong to the next rung (P5), as planned. No frozen boundary, wire shape, module edge or
  dependency set moved — **no ACR**.
