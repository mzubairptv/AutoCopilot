# ADR-055: Production-readiness pass P5 — MIXED resolves from its content, and the input row stops having dead controls

- **Status:** Accepted (2026-09-26). **Rung P5 of the production-readiness pass** (planned in the
  P4–P12 ladder; numbered after ADR-051).
- **Introduced by:** three findings from the pass's audit, all verified in the tree:
  1. **A MIXED reply renders with no direction decision at all.** ADR-049 D4 mapped
     `MIXED → AUTO → no override` and *recorded* that as "letting the text declare its own
     direction" — but nothing implemented the declaration: the Compose `Text` took the default
     first-strong heuristic from the platform, which under an RTL chrome or an RTL-leading
     paragraph misplaces mixed-script runs the bidi algorithm would otherwise isolate.
  2. **Enter did nothing.** The text field's IME action was unspecified, so the only submit was
     the 76dp Send button — a dead keyboard action on the one control a driver is already holding.
  3. **A second press during a turn queued invisibly.** The executor's single-flight discipline
     means a press during the model leg does not run "now"; before P4's phase existed the surface
     could not even know.
- **Does NOT need an ACR.** All changes are inside `:aaos-shell`. `submitEnabledFor` and
  `replyTextStyle` are new internal pure functions; no resource keys change (the two locales stay
  key-complete under the ADR-049 guard); no module edge, dependency, wire shape or frozen
  boundary moves.
- **Amends:** ADR-049 D4 (the AUTO arm now *implements* the recorded decision instead of leaving
  it to the platform default), ADR-051 D1 (the phase machine gains its first consumer beyond the
  progress line).

## Decisions

### D1 — The plan's "MIXED → LTR override" was refuted by the tree's own recorded decision, and the honest fix implements the record

The ladder planned "MIXED resolves to LTR with unicodeWrap isolation". ADR-049 D4 had already
**rejected exactly that** with a stated reason: a mixed turn's direction is a property of text
this layer has not inspected, and choosing one here would be inventing a fact. Overriding the
record would have been the SUBSTITUTED-decision shape this platform audits for. The shipped fix
implements the recorded decision: the AUTO path merges `TextDirection.Content`, so the
paragraph's own first strong character resolves the base direction and opposite-script runs take
the Unicode bidi algorithm. The explicit LTR/RTL paths stay style-Unspecified — their direction
already comes from the CompositionLocal, and re-stating it in a style would create two sources
of truth for one property.

### D2 — One submit path, disabled while work runs

`submitEnabledFor(phase)` gates Send, the IME action and the Mic control: IN_FLIGHT disables,
IDLE and FAILED enable (a stated failure must not lock the input — the driver's next action is
usually to try again). `KeyboardActions(onSend)` and `KeyboardOptions(imeAction = Send)` make
Enter submit through the same `sendInput()` closure the button calls — one path, two triggers,
no drift.

### D3 — What is deliberately NOT here

Unicode `unicodeWrap()` isolation on the *visible* utterance string is not added: ADR-049 D4
named bidi isolation a boundary for a rung that can test it against real mixed content on
device, and the content-direction resolution above removes the case that made it urgent. It
stays named as owed. No device run in this pass (RAM-gated as before).

## Results

- JVM gate unchanged plus 2 (`SubmitAndDirectionTest`), shell module green; instrumented suite
  not re-run.
- **Not claimed** — no device proof of IME behaviour on an automotive keyboard; no wrap yet; no
  TalkBack check of the disabled state's announcement. No frozen boundary, wire shape, module
  edge or dependency set moved — **no ACR**.
