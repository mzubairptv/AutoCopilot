# ADR-126 — A write's value must be the number said; negations, questions and delays never write; and the reply asks "what number?"

**Status:** accepted 2026-11-01 by the owner, explicitly ("yes do both, and make it ask 'what number?'").
**Kind:** ACR. It tightens ADR-093 and ADR-125 at the same `IntentValidator` gate and changes one reply.
No module edge, tool, state or spec wire type changes. `IntentValidationResult.Rejected` gains an
optional `missingValueOf`; that type is `:tooling`'s own, not a spec shape.

## ACR

- **Change.**
  1. **The value must match.** When the sentence gives a number and no relative word, the decoded value
     must be that number. Numbers are read before punctuation is stripped, so "22.5" is one number and
     "to 3." is 3. A number beats an off word: "fan 3 band kar do" with value 0 is refused.
  2. **A sentence that asks for no change writes nothing,** on every write tool including power:
     - negations: not, don't, never, mat, nahi, نہ, نہیں, مت;
     - questions: a question mark or question word, and is/are/was/were/did/does when they open the sentence;
     - delays and counts: minute, baad, after, later, منٹ, بعد, baar, بار, دفعہ, and similar.
  3. **A modal or "please" marks a request to act,** so "kya aap fan 3 kar sakte hain" and "can you set the
     fan to 3?" stay commands. It does not excuse a negation or a delay.
  4. **The reply asks for the number.** When the device is named without a usable value, the driver hears
     "What number should the fan be? Say it like 'fan speed 3'.", in English, Roman Urdu or Urdu. The whole
     sentence is shown because the next turn is read on its own, and a bare "3" names no device.
- **Reason.** The guardian's audit of ADR-125:
  - F2: a typed "fan 3" decoded as 5 executes with no confirmation, the same failure ADR-125 exists to stop.
  - F4: "AC band mat karo" and "is the fan off?" passed as writes when the model decoded them so.
  - F5: the generic reply did not say what was wrong, so repeating the same words looped.
- **Problem with the frozen rule.** ADR-125's rule 1 checked only that a digit was present, and ADR-093
  and ADR-125 read neither negation nor question form.
- **Impact.** Only adds refusals, plus the new wording. A self-correction ("fan 3 nahi, 4") now asks. So does
  a value needing conversion ("72 fahrenheit" decoded as 22). Fixes stated up front:
  - "fan 3" decoded as 5 asks for the number, and the driver repeating "fan 3" gets the same decode and
    the same question. ACR-F1 step 2 is what closes that, since the parser takes the number from the words.
- **Migration.** None.
- **Risk.**
  - A recognizer that writes "?" on a command makes it ask. Not measured.
  - A sentence opening "is/was" that is really a command ("is fan ko 3 kar do", Roman Urdu "is" = "this")
    asks instead of acting. Safe, and a real cost in Roman Urdu; see below.
  - **Still open:**
    - a relative word licenses any value, with or without a digit: "fan high", or "fan 3 tez" decoded as 5;
    - a statement is not a question: "engine temperature is high" with any value passes;
    - a number not meant as a setting and with no delay or count word can still match ("fan 2 wala");
    - these closed lists miss what they miss, and a missed form behaves as it did before.
- **Validation.** The tests below, which failed before the rule, and the next AI-eval run.

## Tests

| Test | Covers |
|---|---|
| `IntentValidatorTest` (+6) | the value must match, with decimals, a sentence-ending dot and a number beating an off word; negations in three registers on the fan and power tools; questions likewise, including "؟" and "？"; polite requests stay commands, and the tag "na" and a mid-sentence "is" do not refuse; delays and counts; only a missing number names the tool for the question |
| `AnalyticsPreRouteTest` (+1, 1 extended) | through the real graph, typed: a negation, a question or a different number decoded as a write changes nothing; the exact "what number?" text in English and Urdu |

Four of the validator tests failed before the rule. The others pin what must keep working.
**One pinned row changed deliberately:** ADR-093's "make it 24" row used value 22, which this rule now
refuses, so it uses 24. No assertion changed.

## Evidence level

JVM, plus the deterministic §28 demo. **Unmeasured on the real model:** CI run 41306530893 predates this.
If the model often differs from the spoken number, spoken commands that used to ask with the wrong
value now ask "what number?" instead, and the next AI-eval's task success will show it. The wording has
no native review.
