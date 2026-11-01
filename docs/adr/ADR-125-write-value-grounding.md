# ADR-125 — A numeric write's value must be grounded in what was said, not only its device

**Status:** accepted 2026-11-01 by the owner, explicitly ("yes make that change to the write-grounding
rule"). **Kind:** ACR. It tightens ADR-093's rule at the same `IntentValidator` gate. No module edge,
wire type, tool or state changes, and the rule can only refuse.

## ACR

- **Change.** `IntentValidator.writeGroundingRisk` gains `valueGrounded`. A write with a required NUMBER
  parameter (temperature, fan speed, volume; read from the tool's schema) is grounded only if the
  utterance has one of:
  1. a digit (after `TextNormalizer`, so "تین" is already "3");
  2. a relative or qualitative word from a closed list ("up", "faster", "full"; "tez", "kam"; "بڑھا",
     "کم", "ہلکی"), where choosing the value is the model's job;
  3. a number word the normalizer deliberately leaves unfolded ("بیس", "دو", "ایک", "نو", "اسی", "سو",
     and Roman forms), **only when the decoded value is that word's number**. "کر دو" / "kar do" is the
     verb, not a two, and "ek baar" / "ایک دم" are idioms, not a one;
  4. an off word ("off", "band", "بند", "mute"), **only when the decoded value is exactly 0**.

  Anything else exits through ADR-093's existing AMBIGUOUS route: the driver hears a request to be
  clearer, and nothing moves.
- **Reason.** CI run 41288205277, clip `mix-cmd-fan` at 15 dB. For "فن سپیٹ ٹین کر دو" the model invented
  fan speed 0, and the turn asked "پنکھے کی رفتار 0 کر دوں؟" (`askedWrongValue` 1).
- **Problem with the frozen rule.** ADR-093 grounds the *device* and deliberately requires no number, so
  "speed up the fan" passes. That also passes a named device with an invented number. Spoken, a
  confirmation states the value (ADR-112). **A typed command has no confirmation**, so the same decode
  would have changed the car directly. ADR-122 widened the exposure: naming the fan in that sentence is
  what let the decode through.
- **Impact.**
  - A named device with no value now asks instead of guessing: "set the temperature", "fan speed kar
    do", "turn on the fan".
  - Vague requests that used to get a guess now get a clarifying question. This is the accepted cost.
  - The power tool, reads and the deterministic parser (ACR-F1, which claims only with a value) are
    untouched.
- **Migration.** None for data. Two fixture defaults now state the number they carry (below).
- **Risk.**
  - A real relative phrasing missing from the closed list gets a clarifying question. It is safe, and it
    costs the driver one repeat.
  - A listed word can license a value it did not state ("fan high" still lets the model pick). Rule 2
    limits *whether* the model may choose, not *what* it chooses; spoken writes still state the value.
  - Rule 1 is presence only: a digit in the sentence does not prove the decoded value is that digit. That
    gap is unchanged by this ADR and is not claimed closed.
- **Validation.** The tests below, which failed before the rule, and the next AI-eval run.

## Tests

| Test | Covers |
|---|---|
| `IntentValidatorTest` (+5) | named device + no value refused in three registers, including the measured sentence; digits and relative words still pass; an unfolded number word grounds only its own value, with the "کر دو" and "ek baar" traps; an off word grounds exactly 0; the power tool is untouched |
| `AnalyticsPreRouteTest` (+1) | through the real graph on the **typed** path: the model's invented speed is refused and the fan does not move |

Three of the five validator tests and the graph test failed before the rule. The other two pin behaviour
that must not regress.

**Fixtures changed deliberately (no assertion changed).** Their default utterance named a device with no
number while carrying a value, which no real sentence does:
- `MockSlmOutput.intent` (`:tooling` mock) and `IntentValidatorTest.intent` now append any numeric
  argument to their default utterance. This fixed 10 tests across `:tooling` and `:vehicle-integration`.
- "boolean slot with a non-boolean value is INVALID" passes its old utterance explicitly, because it
  sends a number to the power tool on purpose.

## Evidence level

JVM, plus the deterministic §28 demo (16/16). The real-model effect is unmeasured until the next AI-eval
run: CI run 41306530893 was dispatched before this change and does not include it. Expected there:
`mix-cmd-fan` at 15 dB moves from a wrong-value question to a clarifying question, and still fails as a
clip, since "ٹین" remains unreadable.
