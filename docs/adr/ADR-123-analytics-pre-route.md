# ADR-123 — Analytics questions are answered before the intent model, behind a question-shape gate

**Status:** accepted 2026-11-01 under the owner's standing ACR approval (2026-10-26: "auto approves
acrs"). **Kind:** ACR — it changes the turn-spine ordering that ACR-N1's migration set (ADR-087). No
module edge, no tool, no wire type and no policy rule changes.

## ACR

- **Change.** In `CommandTurnProcessor.runTurn`, after the explanation-question route (ADR-107) and
  before context assembly and the model, an utterance that passes `isAnalyticsQuestionShape` is
  offered to the analytics leg. If the leg answers, that is the turn. If it declines or faults, the
  turn runs the chain exactly as before, and the leg is not asked again in that turn.
- **Reason.** CI run 41186831297 (gemma-2-2b-it Q4_K_M, set 5): both analytics rows,
  `en-analytics-1` "what was my average speed on the last trip" and `ru-analytics-1` "pichle safar ka
  average speed kya tha", decoded to `get_vehicle_state`, as ADR-087 measured on 2026-10-17. ADR-087
  D3's redirect then replaced that state read with the matcher's answer. So the driver already got
  the right answer, but only after a model decode that decided nothing: p50 33.8 s on the CI runner,
  20.4 s on the dev host.
- **Problem with the frozen ordering.** ACR-N1's migration moved the matcher after the model so the
  ninth tool's selection could be scored in the product path. On the bound model that selection
  never happens for these questions (preamble iteration 2 names eight tools; a preamble naming the
  ninth cost two of the frozen eight in ADR-087's experiment). The ordering bought nothing and cost
  a decode per analytics question.
- **Impact.**
  - Analytics questions are answered without the model: one decode saved per such turn.
  - The scored SLM eval is unaffected: `RealSlmEvalMain` calls the provider directly, so the
    ninth-tool selection is still measured there.
  - The ninth tool's executor path is still taken whenever the pre-route declines and the model
    selects it.
  - Permission gating is not bypassed: the narrator refuses any answer whose sensors the policy
    denies (ADR-092, `AnalyticsNarrator.narrate`).
- **Migration.** None for data. Tests that pinned "the model runs first" were moved to utterances the
  shape gate declines, so the post-model exits stay under test (listed below).
- **Risk.** A command answered as analytics. This is the reason for the shape gate:
  - The matcher's own control guard has no Urdu "کر دو / کر دے", and its CURRENT_SPEED keyword
    "رفتار" matches "پنکھے کی رفتار تین کر دے", a fan command.
  - The gate rejects any utterance with a digit (after normalization, so "تین" is already "3"), or with
    a command verb or setting word in English, Roman Urdu or Urdu script (`COMMAND_MARKERS`).
  - It is stricter than the matcher on purpose, and a false rejection is always safe: the turn runs
    as it did before this ADR.
  - Bare English "on/off/up/down" are not markers, because "average speed on the last trip" is a
    question; "turn" and "switch" cover the commands.
- **Validation.** `AnalyticsPreRouteTest` (`:app`, real matcher, real graph) fails when the gate is
  disabled. This was checked by temporarily making the gate always true: the Urdu fan command was
  then answered as analytics.

## Tests

| Test | Covers |
|---|---|
| `AnalyticsPreRouteTest` (`:app`, new, 3) | both measured analytics questions answered as `AVERAGE_SPEED` with **0 model calls**; "پنکھے کی رفتار تین کر دے" reaches the model and executes `set_fan_speed`, verified (**fails without the gate**); "speed up the fan" reaches the model |
| `CommandTurnProcessorTest` (`:agent`, +3) | the leg answers before the model (no intent attached, no model failure audited); a command the leg would claim is never offered to it (0 calls); the shape gate's table: questions in three registers pass, commands in three registers and a number do not |

**Pinned tests changed deliberately** (`CommandTurnProcessorTest`). Each one kept its purpose by
moving to an utterance with a number, which the gate declines, so it still exercises the exit it was
written for:
- "an analytics turn the decode refused is answered by the leg (ACR-N1 fallback)": "how was my last
  trip" → "how was trip 2";
- "an analytics decode with a kind outside the closed twelve is rejected and falls back to the leg":
  → "what did fuel cost me on 2 trips" (scripted);
- "a decoded group read whose words the leg owns is answered by the leg" (ADR-087 D3): → "what was my
  average speed on trip 2" (scripted), now also asserting the model decoded it;
- "a model failure still gets the deterministic analytics answer": → "how was trip 2";
- "a leg fault is audited": now also asserts the fault is audited exactly once per turn.

## Not changed

- ADR-087 D3's redirect and the two fallback exits remain for utterances the gate declines.
- The SLM preamble, grammar and eval set.
- `ur-cmd-fan` itself, a model-routing failure on the command path. The gate only guarantees this
  change does not make it worse.

## Evidence level

JVM only. The latency saving is structural (one fewer decode) and not yet measured on a device or in
CI. The audio eval's clips include no analytics question, so its numbers are not expected to move.
