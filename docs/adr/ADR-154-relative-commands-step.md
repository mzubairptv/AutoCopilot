# ADR-154 — Relative commands change the current value by one step (ACR-R1 accepted and built)

**Status:** accepted 2026-12-21 by the owner ("Accept, build it"), built 2026-12-22. **Kind:** ACR (freeze §15), filed
from the proposal `docs/review-pack/proposals/ACR-R1-relative-commands.md` (committed `463913f`).

**Name.** The proposal's label "ACR-R1" is also used for an unrelated earlier record (ADR-102, the AgentGraphPort
divergence). This change is cited as **ADR-154** from here on; code comments that say "ACR-R1" mean this ADR.

**Raised by:** ADR-153 D3 ("build real +/− support first"). Related: ADR-127 / ACR-F1 (rule parser before the model),
ADR-125 rule 2, ADR-126, ADR-093 (write grounding), ADR-112 (spoken-write confirmation), ADR-019 D2 (fail-closed read).

## The owner's answers (2026-12-21)

| Question | Answer |
|---|---|
| Step sizes | volume **10**, fan **1**, temperature **1 °C** |
| "bohat" / "much" / "a lot" | **ask for the number** (no bigger step) |
| Typed relative commands | **execute at once** (spoken ones keep ADR-112's confirmation) |

## Decisions

**D1 — A deterministic relative leg, after the absolute parser.** `RelativeCommandParser` (`:agent`, pure, closed
tables in English, Roman Urdu and Urdu script) gives `Claim(tool, direction)`, `AskForNumber` or `Decline(reason)`.
It declines any digit, question, unknown word, two devices, conflicting directions, a direction that does not fit the
device, the AC alone with a non-temperature direction, and "do"/"دو" outside verb position (it may be the number 2).
A Roman-Urdu or Urdu direction word needs a verb; English direction words do not.

**D2 — The value comes from a fresh reading, one step, clamped.** `RelativeCommandLeg` reads the vehicle snapshot
through the same fail-closed read as the rest of the turn. **No write** when any of these holds; the turn asks "what
number?" (ADR-126) instead: tool or numeric range missing; capability not supported, readable and writable; the read
throws; the value missing, not `FRESH`, not a number, NaN, out of range, or fractional for fan/volume. At the range
end there is **no write** and the reply says the limit and the reported value ("Nothing changed").

**D3 — A Write plan goes through the normal path.** `CommandTurnProcessor` turns it into an ordinary absolute claim
(`rules.intentFor`), then validator → policy → (spoken: ADR-112 confirmation naming the computed number) → executor →
verification, `decidedAhead = RULE_PARSER`. The leg has no write path of its own and no success wording.

**D4 — ADR-125 rule 2 narrowed on the model path.** `IntentValidator.validate(intent, steppedValue: Double? = null)`:
`steppedValue` is an in-process argument only, never a wire field (`Intent` and `ToolCall` are unchanged).
- A **direction word alone** ("tez", "louder", "kam") no longer grounds a model-chosen value.
- **Level words** (full, max, half, low …) still do, as before.
- A direction word **plus a number** grounds only when the number is placed as the target ("to/at N",
  "N pe/par/tak/پر/پہ/تک", a unit word allowed in between). So "volume barha ke 30 kar do" is now refused
  (fail-closed); "fan ko 3 pe kar do" still passes.
- With `steppedValue` (only the leg sets it): grounded only if a direction word is present, the text has no number,
  and the value equals the stepped target. The CLIMATE device grounds `set_hvac_temperature` only in this case.

**D5 — Wiring.** `AuroCopilotGraph` builds the leg only when `deterministicCommands` is on (the same switch as
ADR-127). No new module edge, dependency, manifest entry, tool-catalog entry or wire field; `:domain` is untouched.

## Recorded, not fixed (from the guardian audit, CLEAR TO PROCEED)

- **"music"/"sound" without a verb.** The proposal said these count as volume only with a verb. The parser maps
  them to volume always, and English directions need no verb, so "music louder" claims. Kept: it is the natural
  phrase and still goes through verification.
- **Stale base on spoken turns.** The base value is read when the turn is planned; a spoken write happens after the
  confirmation, seconds later. Verification still checks the stepped target, so nothing is falsely claimed, but the
  step can start from an outdated value (proposal Risk 2).
- **The absolute path got stricter** (D4): some phrasings that mixed a direction word and a number now get the
  "what number?" reply.
- The step sizes are a product choice, not measured. The new word tables and the six AT_LIMIT strings are
  **not native-reviewed** (appended to `docs/urdu-native-review-2026-10-01.md`).

## Owed

- `RelativeCommandDeviceTest` (aaos-shell androidTest): **compiled, not run** (no emulator on this host).
- ACR-F1's P1 rule on the AI-eval run, and a versioned **calibration row set v2** in which relative rows are the
  leg's job, before the Granite round-2 rescan.

## Gates (2026-12-22)

- Full JVM suite (`./gradlew test --rerun-tasks --continue`): **2633 tests, 0 failures, 3 skipped** (2610 before + 23 new).
- New tests: `RelativeCommandParserTest` 9, `RelativeCommandLegTest` 5, `RelativeCommandRoutingTest` 8, plus
  updated `IntentValidatorTest`, `AnalyticsPreRouteTest`, `CommandParserRoutingTest`, `StateQuestionRoutingTest`,
  `ToolRoutingGraphTest`. Calibration v1 with the rules: 24 decided right, 0 wrong, 3 at the limit; set 5: 15/15
  tool rows with no model.
- Mutation checks: removing the `FRESH` check fails `RelativeCommandLegTest`; removing the D4 narrowing fails
  `:tooling:test`. Both restored.
- `:app:run` 16/16; `:aaos-shell:assembleDebug` + `assembleDebugAndroidTest` OK; `lintDebug` OK; verify-setup PASS.
