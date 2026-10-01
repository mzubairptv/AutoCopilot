# ADR-069: The final Urdu rung — the review instrument's deltas applied and the ADR-049 native-review caveat closed at the review-sheet mechanism

- **Status:** Accepted (2026-10-01, user-directed). **No ACR, on the five mechanical checks** — no
  frozen doc, no wire shape (`RegisterTexts` is reply content; one resource string), no module
  edge, no dependency set, no catalog/policy change.
- **Provenance and the caveat's mechanism, stated rather than smoothed.** ADR-049 recorded that
  the Urdu surface was *structurally key-complete but not reviewed by a native speaker*, and the
  caveat has been carried forward by every later rung that touched a Urdu string (ADR-064, -066,
  -067, -068). Rung 2 produced the review instrument (`docs/urdu-native-review-2026-10-01.md`:
  all 86 chrome keys + both reply registers, plus the five questions only a native speaker can
  settle). The user then delegated the review itself to the coding agent, which performed a full
  linguistic pass over all 104 strings. **This closes the caveat at the level the mechanism can
  honestly support:** an agent-performed linguistic review at the user's direction, not a human
  native-speaker pass — the sheet remains the instrument, and any future human review supersedes
  it row-by-row. The outcome block at the top of the sheet records exactly this, including the
  delegation.

## Deltas

**Three deltas, each a genuine error the review caught — not a style preference:**

1. **ROMAN_UR `executionRefused`: "Ye request poora nahi ho saki" → "Ye request poori nahi ho
   saki."** درخواست/request is grammatically feminine; the participle must agree. The error was
   introduced by the found-in-tree rewrite (ADR-068 D3's diff reworded this string) and was
   **pinned by `TurnResponderCommandOutcomeTest` asserting the erroneous form** — the first
   targeted gate failed on exactly this test, which is the moment the delta was confirmed rather
   than assumed. The test was corrected with the string.
2. **`shell_a11y_mic`: «آواز کی ان پٹ شروع کریں» → «آواز سے ان پٹ شروع کریں».** "Start voice
   input" is input BY voice (instrumental سے), not "voice's input" (genitive کی). A screen-reader
   announcement should name the action, and the genitive misdescribes it. Visible-word resources
   are untouched; this is the P3 a11y surface, separate by design.
3. **ROMAN_UR `notUnderstood`: "andaz" → "andaaz".** The long vowel of انداز, matching the
   accurate transliteration standard the register already follows elsewhere ("taur", "wazeh") —
   ADR-068 D3 fixed the same word class in "tour par" → "taur par"; this delta completes that
   correction.

**Part 3 rulings (recorded, so they stop being questions):** مطلوب confirmed right — EN's
"target" stays the filed EN-copy decision (unchanged); آواز کی بلندی kept; the naturalized loans
(سیٹنگز، مائیک، ٹرن، بلڈ، موڈ) kept as standard driver-register usage; the UNKNOWN driving
posture wording kept («گاڑی چل رہی سمجھی جائے گی» — the honest fail-closed phrasing ADR-068 D3
reviewed).

## What was verified beyond the deltas

The review pass covered all 104 strings, not just the three it changed: gender agreement across
every feminine-subject reply (تصدیق، میموری، آواز، درخواست، بات all take feminine verb forms —
ho saki / samajh nahi aayi / نہیں ہو سکی / نہیں آئی are correct); the ADR-017 spoken-surface
distinctions preserved in Urdu (تصدیق شدہ / قریبی مماثلت / the three denial reasons resolve from
distinct resources; nothing falls back to another's wording); register consistency (polite -یں
imperatives throughout UR_SCRIPT; the respectful forms match the rest of the surface); and the
by-design same-in-both-locales strings (language toggle, utterance glyph) left untouched.

## Validation

- First targeted gate **FAILED on the pinned erroneous form** (`TurnResponderCommandOutcomeTest`
  asserted "poora") — the pin doing exactly its job; the test corrected with the string.
- **`./gradlew test --rerun-tasks` — 1196 / 0 failures / 0 errors** — the count is UNCHANGED from
  ADR-068's ledger, reconciled: wording deltas add no tests and delete none; the only test change
  is inside an existing assertion.
- **§28 demo re-run: 16/16, exit 0** (fake rung) — the `TurnResponder` wording feeds the scored
  artifact, so it was re-measured at the delta HEAD (the D4 discipline of ADR-068, repeated).
- `:aaos-shell:testDebugUnitTest` (70) green; resource guards (sink scan, key parity, no dead
  strings) all pass unchanged — one string edited in place, no key added or removed.
- No device session for this rung: one chrome string (a screen-reader label) and two reply
  phrases are wording-only, with no layout, direction, or wiring effect; the UR-chrome floors
  remain unmeasured exactly as ADR-068 recorded.

## Not claimed

- **No human native-speaker review has occurred.** The caveat is closed as "agent-reviewed at
  user direction"; a human pass remains possible and the sheet is its instrument. Any row of the
  sheet can supersede this rung with a one-line diff.
- The EN "target" vs مطلوب unification remains filed, not decided.
- The UR-chrome layout floors and the DENIED-badge wrap question remain unmeasured (ADR-068's
  device-session record owns them).
- No frozen boundary, wire shape, module edge, dependency set or policy path moved — **no ACR.**
