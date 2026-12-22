# ACR-R1 — Relative commands ("awaz thori kam kar do", "make the fan faster") change the current value by one step

**Status:** ACCEPTED 2026-12-21 by the owner and built 2026-12-22: filed as **ADR-154** (`docs/adr/ADR-154-relative-commands-step.md`), which records the owner's answers. The text below is the proposal as accepted.

**Raised by:** ADR-153 D3. The owner chose "build real +/− support first" over two other answers to relative commands:
asking for a number every time, or letting the model guess one.

**Related:**
- ADR-127 / ACR-F1, the deterministic parser before the model. This ACR uses the same shape, and ACR-F1 left relative
  commands out on purpose.
- ADR-125 rule 2, ADR-126 "still open", ADR-093 (write grounding).
- ADR-112 (spoken-write confirmation), ADR-019 D2 (the vehicle read is fail-closed).

## Problem

The three numeric tools take only an absolute value:
- `set_hvac_temperature`, 16–30 °C;
- `set_fan_speed`, 0–7;
- `set_audio_volume`, 0–100.

A relative command therefore needs the current value plus a step. Today the step is chosen by the model:
- **ADR-125 rule 2 lets a relative word license any value the model decodes.** ADR-126 lists this as still open.
- **The model sees the current value only when the app's `[VEHICLE STATE]` section holds it.** No test measures whether
  it then picks a sensible value.
- **Where it had no state (CI run 50830966815), the base model guessed.** "awaz thori kam kar do" ("a little lower")
  became volume 50, "lower the volume" became 10, "fan a bit faster" became 1.5.
- **The fine-tuned model asks "which value?" instead,** because its training data says so (ADR-153 D2). It is safe, but
  the driver must repeat themselves with a number.

## Change

1. **A deterministic relative leg in `:agent`, beside `CommandPatternParser`** (`agent/.../command/`, e.g.
   `RelativeCommandParser`):
   - **Input:** the normalized utterance.
   - **It claims only this:** one device word, one direction word, optional closed softeners, and **no number**.
   - **It returns a device and a direction (UP / DOWN), or a decline.** It reads no vehicle state itself and stays a pure
     function over closed tables, as ACR-F1's parser is.
2. **Closed tables, per register.** Native review is still owed, as for every table in this project.

   | Device | Up | Down |
   |---|---|---|
   | Volume: volume, awaz/awaaz, آواز, والیوم; "music" / "sound" with a verb | up, louder, increase, raise, barha, tez, اونچی, بڑھا, زیادہ | down, lower, quieter, decrease, reduce, kam, دھیمی, ہلکی, کم |
   | Fan: fan, pankha/pankhe, پنکھا, فین, blower, "fan speed" | faster, up, increase, tez, تیز, بڑھا, زیادہ | slower, down, decrease, kam, آہستہ, کم |
   | Temperature: temperature, ٹمپریچر, درجہ حرارت; "warmer" / "cooler" with the AC | warmer, hotter, up, garam, گرم, بڑھا | cooler, colder, down, thanda, ٹھنڈا, کم |

   Softeners, which are allowed and leave the step unchanged: a bit, a little, slightly, thora/thori/thoda, zara, تھوڑا,
   تھوڑی, ذرا, please, kar do, کر دو / دیں.
3. **It runs in `CommandTurnProcessor.runTurn` in ACR-F1's place,** after the absolute parser has declined and before the
   model. For a claim:
   1. **The current value comes from the same fail-closed vehicle read that context assembly uses** (ADR-019 D2). The
      value must be AVAILABLE and fresh. Otherwise nothing is computed (step 4).
   2. **The new value is current ± one step,** clamped to the tool's range:
      - **volume ± 10;**
      - **fan ± 1;**
      - **temperature ± 1 °C.**
   3. **That becomes an ordinary absolute `Intent`** through the unchanged chain: `IntentValidator`, policy, ADR-112's
      spoken confirmation ("آواز 30 کر دوں؟" says the computed number), execution and verification. Nothing downstream
      knows the value was relative.
   4. **A claim with no usable current value never guesses.** The turn asks for the number with ADR-126's reply ("What
      number should the volume be? Say it like 'volume 30'."). It does not fall through to the model.
   5. **Already at the end of the range** ("louder" at 100, "fan slower" at 0): nothing is written. The reply states the
      current value and that it is the limit.
4. **ADR-125 rule 2 narrows on the model path.** A relative direction word with no number no longer licenses a value the
   model chose. Such a turn reaches the model only when the relative leg declined (an unlisted word, two devices). It
   then gets ADR-126's "what number?" reply instead of the model's number.

   Qualitative words that name an end of the range ("full", "max", "band" as 0) are out of this ACR's scope; they stay
   under rule 2 as today.
5. **Evaluation.** Calibration rows v1 expect the tool on relative rows, and the model alone cannot know the current
   value. A new versioned row set (ADR-034's rule) will:
   - mark relative-with-device rows as decided by the relative leg and score them at system level (ParserShadow's
     path), as ADR-127 does for closed commands;
   - expect "which value?" from the model when it sees them with no vehicle state.

   v1 stays as it is, so earlier runs remain comparable.
6. **The second fine-tune (ADR-153 D4)** keeps relative-with-device rows labelled "which value?". In the app the relative
   leg answers them before the model, and on the model path rule 2 (item 4) refuses a model value anyway.

## Impact

- "awaz thori kam kar do", "make the music louder", "pankha tez kar do" and "AC thoda thanda karo" change the car by one
  step from where it is, with no model involved: fast, and the same every time.
- **A typed relative command executes at once,** as a typed absolute one does (ADR-112 confirms spoken writes only). The
  value it writes is the measured value ± one step.
- **INFO_ONLY / no-vehicle builds and OBD-only cars have no readable volume, fan or temperature.** There, these commands
  ask for the number, exactly as today on the fine-tuned model.
- No new module, module edge, tool, wire type or state. One new closed decline reason, if reports count the relative leg's
  declines like ACR-F1's.

## Risk

- **The step sizes are a product choice, not measured.** 10 volume points may feel large on a head unit whose 0–100 maps to
  few audible steps. They are named constants, so changing one is a one-line ADR.
- **A stale read moves from the wrong base.** The leg uses the read the turn already takes, and verification compares the
  result after the write, but the base value itself is only as fresh as that read.
- **Tables miss what they miss.** A missed word declines, and the model path then asks for the number (item 4). That is
  safe, and it costs the driver one repeat.
- **"thanda karo" with no device:** "kuch thanda kar do" names no device and stays a clarification, as calibration
  expects (`ru-c-01`). The temperature row requires an AC or temperature word.
- **Negations, questions and delays keep ADR-126's rules:** "awaz kam mat karo", "is the fan fast?" and "fan baad mein tez
  karna" decline.

## Validation

- JVM tests per table entry and per decline:
  - three registers;
  - each at a mid value, at both range ends and with no readable value;
  - negations, questions, two devices, a number present.
- A device test on the emulator's VHAL: volume 40, then "awaz thori kam kar do", reads back 30 and is verified.
- The guardian audit, ACR-F1's P1 rule (0 wrong tool or value on every row it claims) on the AI-eval run, then the second
  fine-tune's scan.

## Questions for the owner

1. **The steps:** volume ± 10, fan ± 1, temperature ± 1 °C. Keep them, or change them?
2. **"bohat" / "much" / "a lot":** decline (ask for the number), or a double step?
3. **Typed input:** execute at once, like typed absolute commands, or confirm first?
