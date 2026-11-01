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
  3. a number word that reaches the rule as a word: the ones the normalizer deliberately leaves unfolded
     ("بیس", "دو", "ایک", "نو", "اسی", "سو", and Roman forms) and spellings its tables lack ("pachis",
     "بائس", "تھری"), **only when the decoded value is that word's number**. "دو" and "ایک" count only
     when placed as a value (after a device or speed word, or before a postposition), so "کر دو", "رکھ دو",
     "ek baar" and "ایک منٹ" do not;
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
  - **A sentence of only symbols ("?", "...") now grounds no write at all** (guardian F1). Before, it
    skipped every grounding check, ADR-093's included.
  - **The real cost is larger than vague requests** (guardian F5). A command that gives a value in a form
    the closed lists do not hold now gets a clarifying question too. The first version missed many
    common forms; the lists were widened, and these remain or may remain:
    - compound code-switch numbers ("ٹوئنٹی ٹو"), and any spelling not listed;
    - the reply was generic and repeating looped. **ADR-126 makes it ask for the number and shows the sentence
      to say.** A spelling the lists lack still gets that question, and repeating that spelling still does;
    - on voice, these commands used to get a question stating the value; that safe path went too;
    - **no gate can see this**: every COMMAND row in the spoken corpus and the hold-out, and every numeric
      write in set 5, uses a digit or a folded word. The spellings have no native review.
  - The power tool, reads and the deterministic parser (ACR-F1, which claims only with a value) are
    untouched.
- **Migration.** None for data. Two fixture defaults now state the number they carry (below).
- **Risk.**
  - A real relative phrasing missing from the closed list gets a clarifying question. It is safe, and it
    costs the driver one repeat.
  - A listed word can license a value it did not state ("fan high" still lets the model pick). Rule 2
    limits *whether* the model may choose, not *what* it chooses; spoken writes still state the value.
  - **Rule 1 is presence only, and that is this ADR's largest remaining hole** (guardian F2). A typed "fan
    3" decoded as 5 executes with no confirmation, which is the same failure as this ADR's Reason. A digit
    need not be a value at all ("fan 5 minute baad"), and the normalizer folds English "one" without
    exclusions ("that one"). The real-model rate is unmeasured. **Closed by ADR-126:** the value must be
    the number said.
  - **Rules 2 and 4 read neither negation nor question form** (guardian F4): "fan band mat karo", "is the
    fan off?" with value 0, and "engine temperature is high" with any value, all pass. They passed under
    ADR-093 too, so nothing got worse, but an off word does not always state 0. Whether the model decodes
    these as writes is unmeasured. **Negations and questions closed by ADR-126;** statements ("temperature is
    high") remain open.
  - A hyphen splits words ("high-quality music" exposes "high"), and decomposed Urdu or Arabic letter
    forms miss the lists, which fails closed. `normalizeForGuard` turns "22.5" into "22 5": harmless while
    rule 1 checks presence, but any future equality check must tokenize first (guardian F13).
- **Validation.** The tests below, which failed before the rule, and the next AI-eval run.

## Tests

| Test | Covers |
|---|---|
| `IntentValidatorTest` (+8) | named device + no value refused in three registers, including the measured sentence; digits and relative words still pass; a number word grounds only its own value, with the "کر دو", "rakh do", "ek baar" and "ایک منٹ" traps; other spellings of numbers; other relative and off words; an off word grounds exactly 0; a symbols-only sentence grounds no write and reads stay ungated; the power tool is untouched |
| `AnalyticsPreRouteTest` (+1) | through the real graph on the **typed** path: the model's invented speed is refused and the fan does not move |

Three of the five validator tests and the graph test failed before the rule. The other two pin behaviour
that must not regress.

**Fixtures changed deliberately (no assertion changed).** Their default utterance named a device with no
number while carrying a value, which no real sentence does:
- `MockSlmOutput.intent` (`:tooling` mock) and `IntentValidatorTest.intent` now append any numeric
  argument to their default utterance. This fixed 10 tests across `:tooling` and `:vehicle-integration`.
- "boolean slot with a non-boolean value is INVALID" passes its old utterance explicitly, because it
  sends a number to the power tool on purpose.

## Guardian pass (2026-11-01): CLEAR TO PROCEED

No blockers: this only adds refusals at an existing gate. Closed in the follow-up commit: F1, F3, F5's
lists and disclosure, F6 (test and KDoc wording), F7 (`Intent.rawUtterance`'s KDoc states it holds
normalized text and is a veto input). The spec's own line 69 still says "for audit/debug": a frozen-doc
edit, recorded here and not made. F2, F4 (negations and questions) and F5's reply for a named device and for
a sentence asking no change are closed by ADR-126. A vague request with no device keeps the generic reply.

## Evidence level

JVM, plus the deterministic §28 demo (16/16). The real-model effect is unmeasured until the next AI-eval
run: CI run 41306530893 was dispatched before this change and does not include it. Expected there:
`mix-cmd-fan` at 15 dB moves from a wrong-value question to a clarifying question, and still fails as a
clip, since "ٹین" remains unreadable.
