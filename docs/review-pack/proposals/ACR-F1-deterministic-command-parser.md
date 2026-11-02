# ACR-F1 — A deterministic command parser for the closed set of single-value comfort commands, before the intent model

**Status:** ACCEPTED by the owner 2026-11-01 ("yes commit it and start shadow mode"). Being implemented in shadow mode first (ADR-124): the parser records what it would decide, the model still decides.
**Raised by:** CI run 41186831297 (spoken corpus `ur-cmd-fan`) and the review-pack tool-call analysis.
**Related:** ADR-123 (analytics pre-route, the same "deterministic leg before the model" shape),
ADR-093 (write grounding), ADR-112 / ADR-117 (spoken-write confirmation), ACR-M1 ("a fast on-device
intent classifier … needs its own ACR" — this is that ACR, done with rules instead of a model).

## Change

1. **A new deterministic leg in `:agent`:** `CommandPatternParser`
   (`agent/src/main/kotlin/com/aurocopilot/agent/command/`).
   - It takes the **normalized** utterance, after `TextNormalizer` v5, so Urdu and Roman-Urdu number
     words are already digits and "فن سپیٹ" is already "fan speed".
   - It returns either a fully-formed `Intent`, or `null` to mean "not mine".
   - It holds no model, no vehicle access and no policy. It is a pure function over closed tables.
2. **It runs in `CommandTurnProcessor.runTurn`** after the nicety, explanation and analytics routes,
   and before context assembly and the model.
   - The `Intent` it builds goes to the existing `route(intent, …)` exactly as a decoded model intent
     does: `IntentValidator` (L5 schema and range, unsupported-domain patterns, ADR-093 write
     grounding) → `PolicyEngine` → `CommandExecutor` → ADR-112 spoken-write confirmation → verify.
   - **Nothing downstream changes, and nothing downstream knows who parsed the intent.**
   - `null` means the turn runs the model exactly as today.
3. **What it claims: one device, one value, one verb, nothing else.** The closed patterns, per
   register (EN / Roman Urdu / Urdu script):

   | Tool | Device words (closed) | Value | Example it claims |
   |---|---|---|---|
   | `set_fan_speed` | fan, pankha/pankhe, پنکھا/پنکھے, فین, "fan speed" | exactly one integer | "پنکھے کی رفتار 3 کر دے", "fan speed 4 kar do" |
   | `set_hvac_temperature` | temperature, ٹمپریچر, درجہ حرارت, temprature; also "AC" + a number (the Phase 0.2 worked example "AC 22 pe kar do") | exactly one number | "temperature 22 pe set kar do", "درجہ حرارت 22 کر دیں" |
   | `set_audio_volume` | volume, awaz/awaaz, آواز, والیوم | exactly one integer | "آواز 40 کر دیں", "volume 30 kar do" |
   | `set_hvac_power` | AC / climate / اے سی / کلائمیٹ | an on/off word (on, off, chala, band, آن, آف, چلا, بند) and **no** number | "AC band kar do", "اے سی آن کریں" |

4. **It declines (returns `null`) whenever any of these is present.** Precision over recall: a
   decline costs latency, a wrong parse costs a wrong action.
   - **two device words, or two numbers:** "fan 3 aur temperature 22";
   - **a relative change with no number:** increase, decrease, barha, kam, تیز, "turn it up", "speed
     up the fan" — the value depends on current state, which the model path and its context pack
     handle;
   - **a negation or a condition:** don't, mat, نہ, نہیں, if, agar, اگر, unless;
   - **a question word** (ADR-123's `QUESTION_WORDS`) or a modal (can, could, sakte, سکتے): a question
     or a polite question is not this parser's;
   - **a zone word:** driver, passenger, ڈرائیور. v1 emits no `zone`, so a zoned request takes the
     model path instead of losing its zone;
   - **any unsupported-domain word** (`IntentValidator.UNSUPPORTED_DOMAIN_PATTERNS/PHRASES`, read, not
     copied), or **any word not on the closed tables** except closed function words (کی، کو، پر،
     ka، ki، pe، to, the, set, kar, کر). An utterance with an unknown content word is never claimed.
5. **The `Intent` it builds.**
   - The same wire shape as spec §2. `schemaVersion` is current. `requestedTool` and `intent` are the
     catalog name. `arguments` carry only the value taken from the utterance. `ambiguityState` is
     RESOLVED. `responseMode` is CONFIRM_RESULT. `rawUtterance` is the **normalized** text, as on the model path (corrected after the guardian's ADR-125
     audit: with the original text, ADR-125 would refuse "پنکھے کی رفتار تین کر دے", which has no digit until
     it is normalized). `language` is
     the caller's register.
   - **`confidence` is `CommandPatternParser.RULE_CONFIDENCE`,** a named constant documented as "a rule
     match, not a probability". No gate reads `Intent.confidence` today (checked: no comparison in
     `:tooling` or `:agent`), and the ACR-S1 lesson — a placeholder number that looks like certainty
     — is avoided by naming it.
6. **Provenance.** `CommandTurnOutcome` (an `:agent` type, not a spec wire type) gains
   `decidedBy: TurnDecider { MODEL, RULE_PARSER, ANALYTICS, KNOWLEDGE, NICETY }`. It feeds the
   activity log's closed values and the eval reports, so every parsed turn is countable.

## Reason

- **A measured miss the model keeps making.** `ur-cmd-fan` ("پنکھے کی رفتار تین کر دے") fails with a
  correct transcript:
  - in CI run 41186831297, clean and at 15 dB;
  - in the oracle-transcript run on 2026-10-27.
  - gemma-2-2b reads it as a state read. The normalizer already turns it into
    "پنکھے کی رفتار 3 کر دے"; the device, value and verb are all there, and the model still picks
    `get_hvac_state`.
- **Latency.**
  - Every command waits for one model decode: p50 33.8 s on the CI runner (AI gate, run
    41186831297), 20.4 s on the dev host.
  - Spoken commands in the audio eval took 79–105 s end to end on CI (`mix-cmd-fan` 78.9 s to `ur-cmd-temp` 105.3 s).
  - A driver saying "fan 3" should not wait half a minute.
  - Commands of the claimed shape are the bulk of the eval's `set` family (9/23 rows in set 5).
- **Prompt changes are not a safe lever.** ADR-034 D6 and ADR-087 measured three times that changing
  the preamble to fix one routing regresses others. The remaining levers are a different or
  fine-tuned model (an SLM-track decision with no candidate ready) or not asking the model at all
  for the cases where the answer is fully determined by the words.

## Problem with the frozen architecture

- **Phase 0 Refinement §8's responsibility table** assigns "Intent/Task Router, Context Planner,
  **Tool Selection**, Response Generator" to the LLM. For the claimed subset, this ACR moves tool
  selection and slot filling to deterministic rules.
- **The feasibility report (§10, Urdu / Roman Urdu / code-switching strategy)** says code-switching "is best handled at the SLM
  intent-extraction stage, not the ASR stage". Its point is *against ASR-stage handling*, and this ACR
  keeps the ASR stage untouched. But it also routes some code-switched commands ("AC 22 pe kar do")
  away from the SLM, which the sentence did not anticipate.
- **Freeze §10 (the binding text, stronger than the feasibility report):** "ASR → LangID →
  Normalization → SLM … Code-switch semantic interpretation remains an SLM task." For the claimed
  subset, this ACR amends that sentence: a code-switched command fully determined by closed words
  ("AC 22 pe kar do") is read by rules. Everything else stays an SLM task.
- **Phase 0.3 §25.1** uses that very example and says "The SLM then interprets … intent =
  SET_HVAC_TEMPERATURE". This ACR relies on the example and changes who interprets it.
- **Freeze §8:** the safety chain begins with "SLM proposal". After step 2, a rule proposal enters at
  the same box. Every box after it is unchanged.
- **What does not change, and why it stays consistent with the freeze:**
  - **Principle 1 ("the SLM is not the authority") is strengthened, not touched.** The parser is not
    an authority either. Its intent is validated, policy-checked, confirmed when spoken, executed
    and verified on the identical chain.
  - **Principle 10 (providers replaceable):** unchanged. The `LocalModelProvider` port is untouched,
    and the parser is not a provider.
  - **Phase 0.2's rule-based Context Router and Phase 0.3 §12.2's rule-based coarse intent sketch**
    are frozen precedents for deterministic keyword mapping in front of the SLM. This ACR extends
    that precedent from *routing* to *selection* for a closed, fully-determined subset.

## Impact

- **Behaviour.**
  - Claimed commands skip the model. They are expected to be answered in milliseconds plus the
    unchanged execute/verify time.
  - Spoken writes still ask before acting (ADR-112), unless an ADR-117 calibrated waiver applies
    (none exists).
  - Unclaimed turns are byte-for-byte as today.
- **Expected eval effect** (to be measured, not assumed):
  - `ur-cmd-fan` should pass.
  - The set-5 rows the parser would claim are listed in Validation.
  - The refusal and ambiguous rows ("turn it up", "set it to the usual", "کچھ ٹھنڈا کر دو", "make it
    comfortable") must all be **declined**, staying with the model and the L5 guards.
- **The SLM eval is unaffected.** `RealSlmEvalMain` calls the provider directly and keeps measuring
  the model on every row. The parser gets its own track.
- **Module graph:** no new module and no new edge. The parser lives in `:agent` and reads
  `:tooling`'s catalog and `IntentValidator` tables, which `:agent` already depends on.
  `ModuleBoundaryTest` and `SlmEngineBoundaryTest` are unaffected (no engine import).
- **Wire contract: the shape does not change, but one field's meaning does** (corrected after the
  guardian's ADR-124 audit). Spec §1 documents `Intent.confidence` as "model self-reported", and a rule
  constant is not that. Step 2's ADR records the clarification. It must also fill `target`, `entities`,
  `contextRequirements`, `state`, `turnId` and `userRequestId`, which the Change section does not list.
  `TurnDecider` is an `:agent`
  type.

## Migration

- None for data. Behind a constructor flag `commandParser: CommandPatternParser? = null` on
  `CommandTurnProcessor`, bound in `AuroCopilotGraph` (the same opt-in seam shape as the analytics
  and knowledge legs).
- Pinned tests that assume "every command reaches the model" are moved to utterances the parser
  declines, or bound without the parser, and each is listed in the implementing ADR (ADR-123's
  pattern).

## Risk

| Risk | Mitigation |
|---|---|
| **A wrong parse becomes a wrong action** — the one risk that matters | (1) Claim only one device + one number (or on/off) + nothing unknown. (2) The value must appear in the words, which `IntentValidator`'s ADR-093 grounding re-checks (not truly independently: it reads the same words with overlapping device tables, so a parser misreading is likely to pass it too). (3) L5 range checks (16–30, 0–7, 0–100). (4) Every SPOKEN write asks with the value ("Set the fan speed to 3? Say yes or no."); a typed command executes directly (ADR-112), so for typed input (1) is the real protection. (5) The parser track's ship gate requires **0 wrong tool and 0 wrong value** on a near-miss set. |
| A number folded by the normalizer that the driver did not mean as a value ("ek baar", "do") | The normalizer already refuses those words (ADR-094/096, ADR-122's attested-only list). The parser adds nothing to number reading. |
| A command the model would have zoned correctly loses its zone | Zone words make the parser decline (v1). |
| Coverage drift: the tables grow until they are a second, untested grammar | Every table entry needs a test row. A guard test pins that no question word, modal, negation or relative word is on the tables (ADR-124 D5: the original "no overlap with the analytics keywords" cannot hold, because the speed words overlap by design). |
| A relative command answered as absolute ("fan thora tez") | Relative words make it decline. |
| The parser and the model disagree, and nobody notices | The eval's oracle-transcript run records `decidedBy` per clip. A shadow mode (below) runs both on the eval corpus and reports disagreements. |

## Validation

- **New JVM tests:**
  - `CommandPatternParserTest`:
    - each tool in three registers;
    - every decline rule, with at least one row each: two devices, two numbers, relative, negation,
      condition, question word, modal, zone, unsupported domain, unknown content word;
    - the set-5 refusal and ambiguous rows are all declined;
    - the table guards from the Risk row.
  - `CommandParserRoutingTest` (`:app`, real graph): `ur-cmd-fan`'s transcript reaches
    `set_fan_speed` = 3, asks to confirm when spoken, and executes on "haan", with **0 model calls**;
    a declined utterance makes exactly 1 model call.
  - `ConfirmationPressDeviceTest` and the voice tests run unchanged, because a parsed spoken write
    asks exactly as a decoded one does.
- **A parser eval track** (Phase 0.6 separate track, never the Gradle gate): `ParserEvalMain` over
  - eval set 5,
  - the spoken corpus's clean and noisy transcripts,
  - and a new **near-miss set** (≥ 40 rows): two-device sentences, negations ("fan band mat karo"),
    relative commands, zone requests, numbers that are not values ("pichle 2 trips"), and
    look-alike nouns ("فن" as art).

  The report gives claimed/declined per row and wrong-tool / wrong-value counts.
- **Ship rule (stated before any measurement):** the parser is bound in the shipped graph only if,
  on the parser track:
  - **P1:** 0 wrong tool and 0 wrong value across all rows. Amended 2026-11-01, before any measurement
    of it: on a heard transcript, a differing value counts as MISHEARD rather than wrong only with
    evidence (the script itself parses to the expected value, and no normalizer table produced the claimed
    one). MISHEARD rows are reported, and the excuse relies on the spoken confirmation, so it lapses for
    any recognizer with an ADR-117 calibrated waiver;
  - **P2:** every set-5 refusal and ambiguous row is declined;
  - **P3:** `ur-cmd-fan` (clean and noisy transcripts) is claimed correctly;
  - **P4:** the audio gate's A1 (wrong actions) stays 0.

  Failing P1, P2 or P4 leaves the parser unbound. Failing only P3 binds it, with the miss recorded.
- **P5 — the hold-out (added 2026-11-01, before it was measured):** 0 WRONG on `eval/audio-holdout`'s
  heard transcripts. The corpus rows cannot serve as unseen data: whisper gave identical transcripts for
  all 38 rows in runs 41186831297 and 41288205277, and the parser's tables were written with those in
  view. A value the recognizer changed is reported as MISHEARD, apart from WRONG. A wrong tool, or a
  claim on a must-decline row, is WRONG. Failing P5 leaves the parser unbound. So does a hold-out **not measured**: below 80% of its rows
  transcribed, it reports that instead of a pass, because an empty transcript declines and a recognizer
  that is down would otherwise score 0 WRONG.
- **Shadow mode first:** for one CI run, the parser runs on every eval utterance and records what it
  *would* have decided, while the model still decides. The disagreement table goes into the
  implementing ADR before the parser is allowed to decide anything.

## Not in this ACR

- **Multi-command turns** ("fan 3 and temperature 22"): declined, left to the model.
- **Relative commands** ("thora tez"): declined. They need the current value, and a separate record
  could add them using the context pack's live state.
- **Zones:** declined in v1.
- **A learned intent classifier:** still ACR-M1's "own ACR" item, if ever needed.
- **Any change to the model, preamble, grammar or eval set 5.**

## Evidence level

Step 1 (shadow mode) is implemented in ADR-124; step 2 (deciding) in ADR-127. The latency figures are the model's, from CI run
41186831297; the parser's own latency and accuracy are unmeasured until the parser track exists.
