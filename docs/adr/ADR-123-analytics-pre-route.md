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
  - The gate **admits** an utterance only when it carries a **question word** (`QUESTION_WORDS`:
    what / how / why …, kya / kitna / kaisa …, کیا / کتنا / کیسا …).
  - It still rejects one that has a digit (after normalization, so "تین" is already "3"), names a
    **controllable thing** (fan, volume, cabin temperature, climate, AC, heater), or holds a command
    verb, in English, Roman Urdu or Urdu script (`COMMAND_MARKERS`).
  - The question arm carries the guarantee: a command is an imperative and has no question word, so
    no list has to anticipate every command phrasing. The markers are the second net, for a command
    phrased as a question. Two earlier versions relied on word lists alone (verbs, then nouns), and
    the guardian broke both (B1, below).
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
| `AnalyticsPreRouteTest` (`:app`, new, 4) | both measured analytics questions answered as `AVERAGE_SPEED` with **0 model calls**; six fan or climate commands with no digit or listed verb (B1 and its re-audit) reach the model; "پنکھے کی رفتار تین کر دے" reaches the model and executes `set_fan_speed`, verified (**fails without the gate**); "speed up the fan" reaches the model |
| `CommandTurnProcessorTest` (`:agent`, +4) | the leg answers before the model (no intent attached, no model failure audited); a command the leg would claim is never offered to it (0 calls); the shape gate's table: questions in three registers pass, commands in three registers (the fourteen B1 phrasings, the eleven re-audit phrasings, and two commands phrased as questions) and a number do not; "score kam kyun hua" passes; a leg fault at a post-model exit is audited once |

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

## Guardian pass (aaos-architecture-guardian, 2026-11-01)

The first audit of `0de3145` found **ARCHITECTURE BLOCKER B1**, fixed in the follow-up commit:

- **B1 — fan commands were still answered as a speed question.** The gate checked verbs only, and
  Urdu and Roman Urdu inflect them freely:
  - "پنکھے کی رفتار بڑھائیں", "… بڑھا دیں", "پنکھے کی اسپیڈ بڑھائیں";
  - "pankhe ki raftar barha dein", "… badha do";
  - the verbless "پنکھے کی رفتار دو", whose number word is deliberately not folded.

  None had a digit or a listed verb, the matcher's guard has no "پنکھا", and "رفتار" is a
  CURRENT_SPEED keyword. **Fix:** the control nouns join `COMMAND_MARKERS` in all three registers,
  plus the missing polite and alternate-spelling verb forms.

  Fourteen such commands are now rows of the shape-gate table. `AnalyticsPreRouteTest` "fan commands
  without a digit or a listed verb still reach the model" runs three of them through the real matcher.
  **Both tests failed before the fix**, checked by running them first.

- **B1 re-audit (`954ece7`) — still open, then closed structurally.** The noun list was also
  incomplete. These commands avoided every list and were claimed by the matcher:
  - "hawa ki raftar halki rakhein", "ہوا کی رفتار ہلکی رکھیں", "ہوا کی رفتار تھوڑی اوپر";
  - "فن کی رفتار ہلکی رکھیں" ("فن" being ADR-122's own heard spelling), "اےسی کی رفتار ہلکی رکھیں";
  - "gaari thandi rakho" / "meri gaadi thandi rakho" (VEHICLE_STATUS);
  - "aaj gaari thandi rakhna" / "آج گاڑی ٹھنڈی رکھو" (DISTANCE_OVER_PERIOD).

  **Fix, the guardian's recommendation:** require positive question evidence (`QUESTION_WORDS`). None
  of those commands has a question word, and both measured analytics rows do ("what", "kya"). The
  guardian's suggested nouns and the "rakho / رکھیں" verbs were added to the second net too. Because
  the question arm now carries the guarantee, "kam" / "کم" left the markers, so "score kam kyun hua"
  and "میرا اسکور کیوں کم ہوا" (SCORE_EXPLANATION) are pre-routed again.

  All eleven re-audit phrasings, plus two commands phrased as questions, are rows of the gate table.
  Three go through the real matcher in `AnalyticsPreRouteTest`. **Both tests failed before the fix**,
  checked by running them first.
  - The original leg-fault test now uses "meri gareeb trip kaisi thi". It asserts that this exercises
    the pre-route, since the old utterance has no question word and had silently moved to a
    post-model exit.
- **B1 third pass (`79c315c`) — the polite-request class, closed.** "کیا آپ ہوا کی اسپیڈ کم کر سکتے
  ہیں", "kya aap hava ki raftar kam kar sakte hain", "کیا ایئر کنڈیشنر کی رفتار کم ہو سکتی ہے" and
  "kya a.c. ki raftar kam ho sakti hai" have a question word and name the fan in words no list held.
  The matcher read each as CURRENT_SPEED.

  **Fix:** the modal and politeness words ("can, could, would, please, sakte, sakti, sakta, zara,
  سکتے, سکتی, سکتا, ذرا, براہ کرم") join the second net as one class. A polite "can you …" is a request
  to act, and no analytics question needs one. The guardian's target words and "a c" (what "a.c."
  becomes after punctuation is stripped) were added too. The informational comfort-complaint finding
  ("it is too cold today", claimed as DISTANCE_OVER_PERIOD) is closed with "cold, hot, sardi, سردی,
  گرمی". Each of these is a row in the gate table, and two run through the real matcher. Both tests
  failed before the fix.
- **Residual risk, stated plainly.** For a command to be claimed now, it must contain a question
  word and an analytics keyword the matcher knows, with no digit, no control noun or target word, no
  command or setting verb, no modal and no "please". The guardian's fourth pass found no remaining
  instance in a common phrasing. It found two built from rare fan synonyms in a future-tense question
  ("کیا بلوئر کی رفتار کم ہو جائے گی", "کیا ہوا کے بہاؤ کی رفتار کم ہو جائے گی"). Those synonyms were
  added and both are now gate-table rows, but other rare synonyms may exist. Any miss is a missed
  command, never a wrong action: nothing actuates on the analytics path, and the reply is a
  read-only figure.
- **Cost of the net (guardian, informational).** Polite and modal analytics questions ("mera score
  batao please", "zara batao meri average speed", "can you tell me my average speed") and questions
  using "change", "start", "زیادہ", "tez", "hot" or "گرمی" now take the model path: one decode, then
  ADR-087 D3's redirect or a fallback exit answers them, exactly as before ADR-123. Polite
  Roman-Urdu questions are common, so part of the latency saving is given up for safety. To measure
  once the spoken corpus has analytics clips.

The guardian's fourth pass, on `d3c28b3`, returned **CLEAR TO PROCEED**.

Recorded, not blocking:
- **2 — the executor's `"*"` group precondition has no narrator counterpart.**
  `CommandExecutor` denies the ninth tool when no registry member is readable, or when every member
  is denied. The narrator checks per sensor (ADR-092), so it can still answer a trip-history kind
  when no live member is permitted. This was already true through ADR-087 D3's redirect and the
  fallback exits; ADR-123 makes it the common path. Sharing one gate is the follow-up.
- **4 — fault coverage.** The leg-fault test now faults on the pre-route. A new test, "a leg fault at
  a post-model exit is audited and the turn keeps the chain's reply", restores coverage of the
  post-model exit.
- **3** (ADR-087 pointer), **5** (the ADR-117 waiver caveat in ADR-122 and `TextNormalizer`) and
  **6** (ADR-121 D3 "refined by" note) are fixed in the same follow-up commit.
- **7 — "بائیز" rests on one synthetic clip.** DATA REQUIRED: native review; listed in ADR-122.

## Not changed

- ADR-087 D3's redirect and the two fallback exits remain for utterances the gate declines.
- The SLM preamble, grammar and eval set.
- `ur-cmd-fan` itself, a model-routing failure on the command path. The gate only guarantees this
  change does not make it worse.

## Evidence level

JVM only. The latency saving is structural (one fewer decode) and not yet measured on a device or in
CI. The audio eval's clips include no analytics question, so its numbers are not expected to move.
