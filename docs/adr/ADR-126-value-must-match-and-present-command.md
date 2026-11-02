# ADR-126 — A write's value must be the number said; negations, questions and delays never write; and the reply asks "what number?"

**Status:** accepted 2026-11-01 by the owner, explicitly ("yes do both, and make it ask 'what number?'").
**Kind:** ACR. It tightens ADR-093 and ADR-125 at the same `IntentValidator` gate and changes one reply.
No module edge, tool, state or spec wire type changes. `IntentValidationResult.Rejected` gains an
optional `missingValueOf`; that type is `:tooling`'s own, not a spec shape.

## ACR

- **Change.**
  1. **The value must match.** With a number and no relative word, the sentence must hold exactly one
     number, unsigned, and the decoded value must be it. So "fan 3" decoded as 5, "fan 3 ya 5", "fan 3, no 4",
     "volume +10" and "22,5" are refused. "22.5", "22 point 5" and "1 hundred" are one number, and "to 3."
     is 3. A number beats an off word: "fan 3 band kar do" with value 0 is refused.
  2. **A sentence that asks for no change writes nothing,** on every write tool including power:
     - negations: not, contractions ("didn't"), never, mat, مت; "na" / "نہ" before a verb, not as a final tag;
       "nahi" / "نہیں" inside a sentence, not opening one, where it answers the last question;
     - conditions: if, unless, agar, اگر;
     - delays and counts: after, later, baad, بعد, der; a unit only after its number ("5 min", "2 baar"), so
       "ek baar" and "ek minute" stay softeners;
     - questions: a question mark or question word; is/are/was/were/did/does only when opening the sentence
       with no command verb, so Roman "is fan ko 3 kar do" and "are yaar …" stay commands.
  3. **A modal, "please" or a polite future marks a request to act,** and excuses a yes/no question only:
     "kya aap fan 3 kar sakte hain" and "can you set the fan to 3?" stay commands. "how can I set the fan
     to 3?" does not. It never excuses a negation, a condition or a delay.
  4. **The reply says what to do next.**
     - A named device without a usable value: "What number should the fan be? Say it like 'fan speed 3'."
     - A sentence asking for no change: "I didn't change anything. To make a change, say it like 'fan
       speed 3'."
     - Both in English, Roman Urdu and Urdu. The Urdu fan example is "fan speed 3 کر دو", not "پنکھے کی رفتار
       3", the sentence the model is measured to misread (`ur-cmd-fan`).
  5. **A question keeps its answer.** A question decoded as a write tries the read-only analytics and
     knowledge exits, grounded answers only, before the reply above.
- **Reason.** The guardian's audit of ADR-125:
  - F2: a typed "fan 3" decoded as 5 executes with no confirmation, the same failure ADR-125 exists to stop.
  - F4: "AC band mat karo" and "is the fan off?" passed as writes when the model decoded them so.
  - F5: the generic reply did not say what was wrong, so repeating the same words looped.
- **Problem with the frozen rule.** ADR-125's rule 1 checked only that a digit was present, and ADR-093
  and ADR-125 read neither negation nor question form.
- **Impact.** Adds refusals and the new wording, and moves one case: a question decoded as a write with bad
  arguments was INVALID and is now a question-form refusal; item 5 keeps its answer. A self-correction ("fan
  3 nahi, 4") now asks. So does a value needing conversion ("72 fahrenheit" decoded as 22). Also:
  - "fan 3" decoded as 5 asks for the number, and the driver repeating "fan 3" gets the same decode and
    the same question. ACR-F1 step 2 is what closes that, since the parser takes the number from the words.
- **Migration.** None.
- **Risk.**
  - A recognizer that writes "?" on a command makes it ask. Not measured.
  - **Still open:**
    - a relative word licenses any value, with or without a digit: "fan high", or "fan 3 tez" decoded as 5;
    - a statement is not a question: "engine temperature is high" with any value passes;
    - a number with no device can still name a setting the model picks: "pichle 2 trips ka average" decoded
      as volume 2, "gear 3" decoded as the fan (ADR-093's `valueOnly`, which "make it 24" relies on);
    - **a bare "3" answering "what number?"** lands on whichever device the model picks. The prompt holds the
      earlier turn, so it may be right, but typed input would execute it at once. The reply steers away
      from this by showing the whole sentence; it does not prevent it;
    - "ساڑھے 22" reads as 22; a decoded 22.5 asks and a decoded 22 passes;
    - these closed lists miss what they miss, and a missed form behaves as it did before.
  - Everyday sentences that now ask, with no test able to see them: every COMMAND row in the corpus,
    hold-out and set 5 avoids these lists, so only a native-speaker sample would measure this cost.
- **Validation.** The tests below, which failed before the rule, and the next AI-eval run.

## Tests

| Test | Covers |
|---|---|
| `IntentValidatorTest` (+14) | the value must match, with decimals, a sentence-ending dot and a number beating an off word; several or signed numbers; spoken decimals and hundreds; negations in three registers on the fan and power tools, positional "na" / "نہ", contractions; conditions; questions, including "؟" and "？"; a modal excuses only yes/no; polite requests, openers and softeners stay commands; time and count units need their number; only a missing number on a NAMED device names the tool; which kind of no-change it is |
| `CommandTurnProcessorTest` (+1) | a question decoded as a write keeps its read-only answer; a negation does not reach the analytics leg and says nothing changed |
| `AnalyticsPreRouteTest` (+1, 1 extended) | through the real graph, typed: a negation, a question or a different number decoded as a write changes nothing; the exact reply text in English and Urdu |
| `ParserShadowTest` (+1) | every claim the parser makes on set 5, the corpus scripts and the near-miss set passes the real validator |

The first version's rows and seven of the guardian follow-up rows failed before their rules, checked by running
them first. The guardian round's other new tests (which kind of no-change, a device nobody named, a question
keeping its answer, the parser cross-check) were written with the fix and were not seen failing first.
**One pinned row changed deliberately:** ADR-093's "make it 24" row used value 22, which this rule now
refuses, so it uses 24. No assertion changed.

## Guardian pass (2026-11-01): CLEAR TO PROCEED

No blockers. Its findings on the first version are closed above: F1 (modal), F2 ("na"), F3 (Urdu example), F4
(answer kept), F5 (reply), F6 and F9 (number reading), F7 (conditions, contractions, delay forms), F8
(openers and softeners), F11 (a device nobody named). Recorded as still open in Risk: F10 (a bare "3"), and
F6's "number with no device". The new reply text and word lists are in the native-review sheet.

## Evidence level

JVM, plus the deterministic §28 demo. **Unmeasured on the real model:** CI run 41306530893 predates this.
If the model often differs from the spoken number, spoken commands that used to ask with the wrong
value now ask "what number?" instead, and the next AI-eval's task success will show it. The wording has
no native review.
