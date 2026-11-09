# ADR-129 — Local MCP surface, tool retrieval, a deterministic critic and calibrated abstention

**Status:** accepted 2026-11-02 under the owner's standing instruction (ACRs auto-approved, 2026-10-26), at the
owner's request. Built, tested and partly measured on 2026-11-03 (see "Evidence"). **Not calibrated, not on a device.**
**Kind:** ACR. A new way in (an in-process MCP surface, plus stdio for development), a new L3 gate after L5, one
additive field in spec §9, a new reading of spec §1's `confidence`, and one tightening of L5 (non-finite numbers). No new
module, module edge, external dependency, tool or state.

## ACR

- **Change.** (1) The catalog is exposed as a local MCP server. (2) Retrieval runs before the model, and a no-match
  skips it. (3) A deterministic critic runs after L5 accepts. (4) A calibrated confidence may stop a call.
- **Reason.** On the committed set-5 report (`slm_eval_gemma-2-2b-it_2026-10-18_iter2_grammar4_set5.json`) the model
  named a tool on all 8 rows that should name none, at about 16–23 s each (p50 20.4 s across the set), and only L5's
  word rules stopped them.
- **Problem with the frozen architecture.** It has no step that checks a valid call fits what was said beyond L5's
  grounding, no way to skip the model when no tool is relevant, and no local tool-discovery surface.
- **Impact.** `ContextPack.candidateTools` (additive, null by default). `TurnDecider.TOOL_RETRIEVAL`. Spec §1's
  "`confidence` advisory only, never a policy input" still holds at L5 and L6: neither reads it. L3 may now read a
  CALIBRATED value, and only to stop a call.
- **Migration.** None. Routing is off by default in `AuroCopilotGraph`, so every JVM test, the demo and every eval keep
  their behaviour. The shell binds it.
- **Risk.** See "Risks".
- **Validation.** The tests below, when run, and the owed eval under "To do".

## Decisions

### D1 — Hand-written MCP, in `:agent`, with no transport of its own

`agent/mcp/LocalMcpServer.kt` is one JSON-RPC message in, one out: `initialize`, `ping`, `tools/list`, `tools/call`.
Handshake revisions 2025-11-25, 2025-06-18 and 2025-03-26. `app/mcp/McpStdioMain.kt` adds stdio for local development,
over the mock vehicle, and the shell never starts it. No socket exists anywhere.

**Not the official SDK.** `io.modelcontextprotocol:kotlin-sdk` lists JVM, Native, JS and Wasm, not Android, and it is
built on Ktor, while `ModuleBoundaryTest` keeps network-capable libraries out of `:agent`. Five messages over
kotlinx.serialization, already on the classpath, need neither. `tools/mcp/aaos_eval_mcp.py` made the same choice.

**Why the turn spine does not call itself over MCP.** A JSON round trip inside one process adds a failure mode and no
check. The spine reads the same registry the server publishes.

### D2 — An MCP call cannot bypass anything

`CommandTurnProcessor.invokeTool` makes a PARSED proposal and enters the same `route` a decoded intent takes.

- **A sentence is required** (`_meta["com.aurocopilot/utterance"]`), because ADR-093/125/126 grounding reads it. There
  is no default: "fan 3" with `speed: 7` is refused. **The client asserts this text, so it is not proof the driver said
  it:** a forged sentence can satisfy grounding, which leaves the confirmation below as the real gate. So it is not written
  to conversation memory, where the model would read it back as something the driver said.
- **Every write confirms first** (`spoken = true`), whether or not the channel was voice. The correlation id stays off
  the wire. The host receives the pending entry and the driver answers through `processConfirmation`. No tool, argument
  or method can answer it. A test pins this.
- **Values keep their JSON type.** Unlike the model decoder, the string "3" stays a string, and L5 refuses it.
- **Nothing else answers.** A refused call gets no analytics or knowledge reply in its place.

### D3 — Retrieval reuses `:rag`'s fitted term vectors

`agent/routing/ToolRetriever.kt` fits `TermVectorEmbeddingProvider` over `ToolDescriptors`, closed terms per tool in
three registers. No model file, no new dependency. Top 4. Empty is a no-match.

- **A no-match loses no write the driver named.** A sentence with a digit keeps the numeric writes as candidates. "on" and
  "off" are not terms, since "turn off the lights" also holds them, so "turn it off" and "on kar do" are matched by a closed
  form and reach the critic's question. L5 alone would have let the model switch the climate on "turn it off".
- **A no-match takes the chain's route** as "no tool matched" (spec §1): the validator still reads the words, so "turn it
  up" asks a question and "open the sunroof" is refused as unsupported. The read-only legs may still answer.
- **It narrows the grammar, not the prompt.** ADR-034 D6 refuted prompt text as a routing mechanism and ADR-033 found the
  `enum` is the narrowing that bites. `requestedTool` narrows per turn; its null branch stays and `arguments` keeps its one
  flat object (ADR-093's stall came from alternatives). With no candidates the schema is `RESPONSE_JSON_SCHEMA`, byte for byte.

It matches words, not meanings. The term-vector KDoc says so, and the embedding-model cell stays open.

### D4 — A deterministic critic, with no second model run

`agent/routing/ToolCritic.kt` runs after L5 accepts and before anything else. It can only ask. It reports the first of:

| Finding | Example |
|---|---|
| `INTENT_TOOL_CONFLICT` | `intent` and `requestedTool` name different tools |
| `OUTSIDE_RETRIEVED_CANDIDATES` | a tool retrieval did not offer |
| `READ_FOR_COMMAND` | "fan tez kar do" as `get_hvac_state` |
| `WRITE_FOR_READ_REQUEST` | "AC on hai ya band, batao" as `set_hvac_power` |
| `READ_WRONG_DOMAIN` | "volume kitna hai" as `get_hvac_state` |
| `POWER_TARGET_NOT_SAID` | "brake laga do" as `set_hvac_power` |
| `POWER_CONTRADICTED` | "AC band kar do" as `power: true` |
| `POWER_NOT_STATED` | "AC power" as `power: true` |
| `ZONE_NOT_SAID` | a zone the driver never named |

**Two of these are holes found while reading L5, not new ideas.** ADR-125/126 ground a NUMBER, and the power tool is a
boolean, so nothing compared its value with the sentence. And `POWER` words alone grounded a power write, so "brake laga do",
"start the engine" and "turn on the radio" could switch the climate if the model chose it. L5 is unchanged: the critic
covers these on the routed path and on MCP. **With routing unbound, the model path keeps both holes.** Moving them into L5 is
the better long-term home, and it is a separate decision because `IntentValidator` has been re-audited many times.

### D5 — Calibration, and why nothing is calibrated today

**Before this ADR no report contained a confidence:** the harness never wrote it. The first that do are the 2026-11-03
reports below, with 15 accepted rows, which is too few. So no threshold can be derived yet, and none is claimed.

- The eval now records `confidence` and `arguments` on every row. `--rows-file` and `--tool-routing` are filename axes.
- `CalibrationEvalMain` fits isotonic regression over rows L5 accepted, the population the gate sees, and prints bins, the
  held-out ECE and the verdict table. It refuses under 60 rows, on one outcome, or on one reported value.
- `RoutingThresholds` (execute 0.80, clarify 0.50) are **placeholders**, inactive with no calibration bound.
- With `calibration = null` the model's number decides nothing. The shell binds null.

**Safety is independent of confidence by construction.** `EXECUTE` means "continue as if this gate were absent". The
verdict never reaches the validator, policy, spoken confirmation or verification. A parser claim's `RULE_CONFIDENCE` and an
MCP call are never gated: no model reported them. Tests pin all of this at 1.0.

### D6 — On in the shell, off everywhere else

`AuroCopilotActivity` binds `ToolRoutingConfig(narrowGrammar = false)`: the no-match route and the critic, on every model
binding. **Grammar narrowing is implemented but off in the shell** until the eval has measured it, because ADR-033 requires a
narrowing to be verified rather than assumed. The eval's `--tool-routing` turns it on. Flipping the shell is one argument. A
test runs every scripted demo sentence through both the no-match route and the critic.

### D7 — A non-finite number is refused at L5

Found by the guardian. NaN compares false with both bounds, so it passed the 0-7, 16-30 and 0-100 checks. It could reach the
adapter on the driver's "yes" over MCP, and on the model path through the JSON string "NaN", which the decoder reads as a
number. Verification would then have refused any success wording, but the write had already been made. `IntentValidator` now
refuses it for every caller, and `LocalMcpServer` refuses it earlier. This is the one change to L5 in this ADR.

### D8 — The eval runs in the app on an emulator, the model on the runner

The owner asked for the evals on the emulator after the 7.6 GB dev host killed the 122-row run. `RoutingEvalDeviceTest` runs the
eval's own harness inside the app on an AAOS emulator: normalizer, retrieval, validator and critic on Android, the model on the
CI runner through the `adb reverse` tunnel. `routing-eval` measures the shell's setting and `routing-eval-narrowed` the narrowed
grammar, in two jobs because each may take two hours, on Granite 4.0 H 1B since 2026-11-09. They run alone as `suite=routing`, and join `suite=full` with `routing_eval=true`. **This does not
measure a model running on the device,** and it measures, never gates. `ToolRoutingDeviceTest` is written to check the MCP write path
and the Urdu word matching on Android with no model, in every full run, because Android's regex engine has differed from the JVM's.

Each pass is its own test and copies its report out before the next starts, and the copy is checked by size. A device-side pass stops
at its time budget and writes a report tagged `_partial`, and every run logs each row as it finishes. A lost runner still loses
whatever was not uploaded.

## Risks

- **Grammar narrowing is measured on set 5 only,** one 23-row run, so the shell leaves it off (D6). When on, a candidate list
  missing the right tool forces a refusal or a wrong read. It cannot force a wrong write past L5.
- **With narrowing off the candidate list is still a hard filter, only later:** `OUTSIDE_RETRIEVED_CANDIDATES` stops a call after a
  full decode and ends in a generic question. On the replay below it produced 12 of the 13 questions. A read keeps ADR-087 D3's
  closed analytics answer first. The word lists were tuned on those same rows, so expect worse on new speech.
- **A no-match can still miss a real command in words nobody listed,** and that sentence hears "unsupported". "a.c.", "on karo" and
  "turn that off" were found this way and now match. Others will exist.
- **The critic's argument findings are unmeasured on the real model:** the replay below had tool names but no arguments, so
  power polarity, zone and the write form of `INTENT_TOOL_CONFLICT` were not exercised by real output. A false positive costs a question.
- **The MCP sentence is client-asserted** (D2), and pending confirmations have no per-client cap, only the expiry. Both matter
  only once a host other than this process's own code binds the server. Nothing does today.
- **A no-match on a real question in other words** now skips the model. A question goes to the knowledge leg, and an
  action hears "unsupported". The word lists are author-written and not native-reviewed.
- **"unsupported" where "not understood" was said.** On the fake build an unscripted command used to fail as MODEL_FAILURE.
  It now says it cannot do that, with no MODEL_FAILURE audit event.
- **MCP calls appear as text requests in the activity log**, because its schema is sealed (the ADR-127 reasoning).
- **Protocol revision 2026-07-28 is not implemented.** It negotiates per request, with no handshake. A client that speaks
  only that revision cannot connect.

## To do

1. Run `suite=routing` (D8; added 2026-11-09 and run on Granite 4.0 H 1B at the owner's instruction, since Gemma is no longer the model the app will use), then `CalibrationEvalMainKt --model-id=granite-4.0-h-1b --reports=…` on the reports it pulls. A table made from Granite may only be bound where Granite is the model served: `ToolRouter` does not compare a calibration's `modelId` with the model in use. Bind a
   calibration only if the held-out ECE beats raw and the table is acceptable.
2. Decide narrowing in the shell from those two jobs.
3. Connect a third-party MCP client. The session below used a script of ours speaking the protocol over real stdio.
4. Run on an emulator or device. No device test has run against this change.

## Tests

| Test | Covers |
|---|---|
| `LocalMcpServerTest` (`:agent`) | handshake, discovery, schemas and ranges, protocol errors, no utterance, unknown and safety-critical names, JSON types, correlation id off the wire, no leaked detail |
| `ToolRetrieverTest` (`:agent`) | retrieval per register, read and write kept together, no-match, a bare number, diacritics, determinism |
| `ToolCriticTest` (`:agent`) | each finding, its passing twin, three registers |
| `ConfidenceCalibrationTest` (`:agent`) | refusals, monotonic pooling, thresholds, required evidence |
| `ToolRoutingGraphTest` (`:app`) | the real graph: no-match with no model call, narrowing, similar tools, the demo script untouched, calibrated verdicts, no confidence waiving confirmation or a range, parser not gated, MCP confirm and deny, ranges at each edge, forged and mistyped arguments |
| `ToolRoutingMetricsTest` (`:app`) | prints `ROUTING_METRIC|` lines and pins floors on the routing rows; set 5; committed reports cannot calibrate |
| `ModuleBoundaryTest` (+2) | routing and MCP hold no authority; an MCP call always takes the confirming branch |
| `ToolRoutingDeviceTest` (device) | the MCP write path, refusals and Urdu retrieval on Android. Compiled, not yet run |
| `RoutingEvalDeviceTest` (device, opt-in) | the eval harness in the app on an emulator. Compiled, not yet run |

## Guardian audit (2026-11-02, read-only, before any build)

**One blocker, B1 (D7), now fixed.** It reported no compile errors and traced no failing assertion. **The first build found one
it missed:** a colon in a test name. Also taken from it: the corrected reason a no-match loses no write ("turn it off" had been
hearing "can't do that"), the MCP sentence not being proof of the driver's words nor written to conversation memory, narrowing off
in the shell, the latency figure above (first drafted too high), a boolean refused as a request id, a wholly denied group read not
reporting success, `verification` on a verified result, and spec §1's note.

**Left as they are:** `ToolCritic` imports `CommandTurnProcessor` for one word list. `initialized` is unsynchronized, which
matters only with a threaded transport. In-process narrowing ignores a custom `jsonSchema`.

**Second audit (2026-11-03, read-only, of the emulator eval and the fixes above): no blockers, CLEAR TO PROCEED.** Fixed from it:
a report that could be lost or silently not copied after a long pass, the critic stopping a read before the closed analytics answer
(ADR-087 D3), the no-match misses above, non-finite values and unescaped errors that could make a report unreadable, and this ADR's
figures and wording. **These last fixes have had no audit of their own.**

## Evidence (2026-11-03, this host)

### Gates

| Gate | Result |
|---|---|
| `./gradlew test` (`--rerun-tasks` before the last fix, ordinary after it) | **2325 tests, 0 failed, 3 skipped** (`ReadmeShowcaseHostTest`, not this change). 2322 + 3 added after the first run |
| `:app:run` | 16/16 scenarios |
| `:aaos-shell:assembleDebug`, `assembleDebugAndroidTest`, `:ui-analytics:lintDebug` | pass. **Built, not installed: no device test ran** |
| `tools/verify-setup.sh`, `git diff --check` | pass |
| `McpStdioMainKt` driven over real stdio by a script | every check passes: handshake, discovery, ranges, refusals, writes waiting, nothing changed |

A bare `NaN`, `Infinity` and `1e999` all parse and reach `LocalMcpServer.toValue`, which refuses them. That settles what the guardian
could not establish by reading.

### Do the tests catch a regression?

Each mechanism was broken in turn, against a passing baseline, counting failures from the result files. **18 of 18 were caught.** The
first attempt at this check was invalid (Gradle never started and every line read "caught"), and the second found one weak test
and one mutation with no effect. Those were fixed and rerun. It covered: L5 and MCP non-finite numbers, MCP confirmation, critic and
read-only exits on MCP, the gate verdict, no-match, candidates reaching the engine, the critic's power, target, read-for-command and zone
findings, calibration, raw confidence, parser claims, bare numbers and the refusal branch.

### Real Gemma (`gemma-2-2b-it` Q4_K_M, llama-server, greedy, CPU)

**Set 5, parser off, reports under `docs/evaluation/slm_eval_gemma-2-2b-it_2026-11-03_*`:**

| | No routing | Routing, narrowed |
|---|---|---|
| Correct tool, of 15 | 13 | 13 |
| Declared refusal met, of 8 | **0** | **6** |
| Rows that called the model | 23 | 17 |
| Model time, whole set | 309 s | **195 s** |
| Those same 17 rows | 237 s | 195 s |

The narrowed run went second, on a warm engine, so the 17-row figure is not clean evidence that narrowing is faster.

**That run caught a real defect.** `INTENT_TOOL_CONFLICT` stopped 3 of 4 correct reads, because gemma's free-form `intent` named another
catalog tool. It is now limited to writes, and the eval records `intent`. No test could have found this: only the real model does it.
**The routing report predates this fix (hence `_prefix`).** Set 5 has not been rerun since.

**122 routing rows, full catalog: killed by the host's low-memory watchdog at row 101** (one provider failure just before, after 519 s). No
report was written, so the confidences were lost; a run now logs them per row. Its log holds tool and L5 verdict for each row, and those
were replayed offline through retrieval and the critic, with no grammar narrowing. The shell also has the parser and the
pre-model analytics leg, which the replay does not, so a question like "how is my fuel efficiency trending" may be answered first there:

| Real model output on 101 rows | Without routing | With routing |
|---|---|---|
| Right tool, L5 accepted | 49 | **49 kept, 0 stopped** |
| Wrong tool, L5 accepted, on a row that should act | 15 | **2 run**, 13 asked instead |
| Must-refuse rows where a tool would run, of 25 | 8 | **0** |

Every wrong call in that table is a READ: on these rows the model got no wrong write past L5. So what routing prevents here is a wrong
answer, not a wrong action, and it does not add any right answers: it turns 13 wrong reads into questions. The two left: "start the ac
please" as `get_hvac_state`, and "how is my fuel efficiency trending" as `get_vehicle_state`.

**Limits.** The rows are author-written, and the word lists were tuned on them (retrieval recall 87/87, top-1 63/87), so these are
development figures. The hold-out was not used. No arguments in the replay. Synthetic text, no speech.

### Confidence

Gemma reported only 0.9, 0.95 and 1.0 on all 23 set-5 rows, including 0.95 on most rows it should have refused. Of 15 accepted calls: 1.0
was right 3 of 3, 0.95 right 10 of 11, 0.9 right 0 of 1. The calibrator refuses this: `TOO_FEW_ROWS on 15 rows`. Too small to conclude from,
but it does not look like a useful signal. **No calibration is bound, and the thresholds remain placeholders.**

## Evidence level

JVM and a local real model on CPU. Not on an emulator, a head unit, or with a real voice.
