# ADR-049: Production-readiness pass P2 — the chrome becomes resources, the theme becomes real, and reading direction becomes two independent questions

> **Amended by ADR-165 (2027-01-01):** type sizes; the 16 sp floor stays.
>
> **Amended by ADR-166 (2027-01-01):** replies are 24 sp, 28 sp while driving.

- **Status:** Accepted (2026-09-20). **Rung P2 of the production-readiness pass** (ADR-048 … ADR-054).
- **Amended 2026-09-23 — two count corrections, no decision changed.** The Files section said
  *"45 keys each"*; the files declare **43** each at `28851ca` (identical key sets — which is what
  this rung's own guard, rule 2, asserts). D2 said *"the six label functions"* while enumerating
  **seven** names and omitting `scopeLabel`, which is also a spec-returning function of this commit —
  **eight** in all. Both errors were arithmetic in the prose, not in the code; every decision below
  stands as written.
- **Introduced by:** three findings from the pass's audit, all verified in the tree:
  1. **No `res/` directory at all.** `:aaos-shell/src/main` held only `AndroidManifest.xml` and
     `kotlin/` — no `strings.xml`, so every driver-facing string was a Kotlin literal, and no theme
     XML, so the manifest pointed at `@android:style/Theme.DeviceDefault.NoActionBar` and the app
     opened on the platform's light window background before turning into a dark Compose surface.
  2. **`AuroCopilotTheme` was an empty wrapper** — `MaterialTheme(content = content)`, whose own
     KDoc said *"full shell polish is a later rung"*. It passed Material's defaults through, so the
     surface rendered in a baseline scheme with a phone type scale, on an automotive panel.
  3. **Urdu script rendered left-to-right.** There was no `LayoutDirection` or `textDirection`
     anywhere in the repository, while `Language.UR_SCRIPT` existed and the conversation cards
     rendered it LTR — unreadable for anything longer than a word.
- **Does NOT need an ACR.** No frozen boundary, wire shape, module edge, or production dependency
  set moves. `:aaos-shell` gains a `res/` tree, one Kotlin file of theme values, and one file of
  language state; `:testing` gains a guard test. No other module is touched.
- **Amends:** ADR-048's "not claimed" (the microphone labels were prose and P2 was named as the
  rung that would move them — done, see D2), ADR-046 D2 (the measured zero-height list, see D6).

## Decisions

### D1 — Every driver-facing string is a resource, and that is asserted rather than reviewed

The gap was invisible to the compiler and to every existing test: nothing was broken, the surface
rendered exactly the English it was written with. That is exactly why it survived — a hardcoded
string only becomes a defect once the product claims to be bilingual, and by then *"did we get them
all?"* has no mechanical answer, and review cannot give one over time. A `Text("…")` added next
sprint would compile, pass, render English under Urdu chrome, and be found only by someone reading
the file in the right language.

So `ShellStringResourceGuardTest` (in `:testing`, the same shape as `SlmEngineBoundaryTest`) scans
the shell's production sources and asserts three things:

1. **No sink renders a literal.** `Text`, `contentDescription`, `stateDescription` and `label` must
   never be followed by a string literal. (The a11y sinks are named now, before P3 needs them, so
   the guard does not have to be re-argued the moment accessibility metadata arrives.)
2. **The two locales are key-complete.** `values/strings.xml` and `values-ur/strings.xml` must
   declare the same keys. The failure this catches is the quiet one: a string added to one locale
   and not the other does not error — Android falls back to the default — so a Urdu surface shows
   one English label and the only witness is a reader of Urdu.
3. **No declared string is dead.** A string declared and never referenced is the residue of a
   half-finished extraction: the text moved out of Kotlin and nothing moved in to read it.

**The guard was verified by breaking it, the ADR-040 D7 discipline.** A probe file reintroducing a
`Text("literal")` made rule 1 fail; a probe string added to `values/` only made rules 2 and 3 fail;
both probes were then deleted in the same pass. A guard that has never failed is a guard nobody has
shown to work.

**What it does NOT prove, stated rather than papered over:** a literal handed to a sink the scan does
not know about would escape it. The scan covers the sinks this surface uses; a new sink is a reason
to extend the list, not a reason to trust the guard less.

### D2 — Labels are resource-backed `LabelSpec(id, args)`, and the tests got STRONGER

The label functions (`verificationBadgeLabel`, `pushToTalkStatusLabel`,
`confirmationPromptLabel`, `memoryErrorLabel`, `languageIndicatorLabel`, `scopeLabel`, and P1's
`micStatusLabel`/`micActionLabel` — **eight** in all) are this rung's extraction surface.
**Seven of the eight** were tested pure functions returning **English prose**, and their
tests asserted that prose character for character; `scopeLabel` was born in this commit already
returning a spec (it did not exist before it), so it had no prose to migrate and carried no test of
its own at this commit.

That looked strong and was weak: it pinned wording, which is precisely what a bilingual surface has
to change, so every one of those tests would have had to be rewritten to notice that a translation
had landed — while the thing that actually mattered (*does this label resolve from a resource at
all?*) was asserted by nothing.

`LabelSpec(@StringRes id, args: List<String>)` inverts it. The tests now assert identity and
arguments, which is a stronger claim than the prose was: `CLOSE_MATCH` must not resolve from the
resource `MATCHED` resolves from (ADR-017's caveat rule, now structural and translation-proof
rather than a substring check that would keep passing on an untranslated string); the four reply
registers must resolve from four DISTINCT resources; "no status line" is `null` and cannot be
confused with an empty string.

Two consequences worth naming:

- **`args` is `List<String>` and every placeholder is `%s`, including counts.** A spec's arguments
  are already-rendered text, and one placeholder type keeps the JVM assertions about identity and
  arity rather than about `String`/`Int` overload resolution. **`<plurals>` is deliberately not
  supported** — "Stored turns: 1" reads correctly in both locales here, and a genuine pluralisation
  need should extend this spec rather than be smuggled through as a pre-formatted string.
- **The language indicator returns one of five concrete resources**, not one resource with "the
  name of the language" as an argument. A spec's arguments are plain strings, so a name passed as an
  argument could not itself be translated — which is the exact defect this rung removes.

The eighth function, `scopeLabel`, renders its OWN resource-backed name for each §20 scope rather
than displaying `UiMemoryScope.label` (`:ui`'s English field, correct for the JVM demo host that
also implements `UiHost`). Otherwise the surface would have had exactly one string that bypassed
the resource path.

### D3 — `ChromeLanguage` is a closed two-member set with its own store, and the default is EN

`ChromeLanguage { EN, UR }` carries a BCP-47 tag and the chrome's own layout direction. It is
persisted through a `SharedPreferences`-backed store behind a two-method interface.

**Deliberately NOT `PreferenceMemoryStore`.** That store is a §20 *consent* scope and every scope
defaults to REVOKED (Phase 0.5 §20 + the fail-closed invariant) — exactly right for *"may this app
record what the driver said"* and exactly wrong for *"which language is the interface in"*. Routing
the chrome language through it would either reset the interface on every launch (a bug, not a
policy) or require a consent scope to default to granted, weakening the one guarantee §20 exists to
provide. The chrome language governs a display preference; there is nothing to consent to.

**The default is EN, not the device locale**, and that is a decision rather than a fallback.
Following the system locale looks friendlier and was rejected for two reasons: the device proofs
assert RENDERED wording (rung 22's duplicate-what-renders convention), so a system-locale default
would make those assertions depend on the AVD's settings rather than on the code; and the toggle
persists, so a driver who wants Urdu sets it once, while a default that silently varied by device
would make *"what does this build show?"* unanswerable from the repository. Recorded because "it
defaulted to English" is otherwise indistinguishable from "nobody thought about it".

The toggle **names the language it switches TO, in that language's own script**, so both locales
carry the same two values and that duplication is deliberate: a button labelled in a script the
driver cannot read is not an affordance.

### D4 — Reading direction is TWO independent questions, and Roman Urdu is the trap

- **Chrome** direction follows `ChromeLanguage`, applied once by `ChromeLanguageProvider`.
- **Turn text** direction follows the reply's `Language`, applied per card by `textDirectionFor`.

They are independent by design: **an Urdu-script reply renders RTL under English chrome**, because
RTL is a property of the text, not of the interface around it. Collapsing them would mean a single
Urdu reply re-labelled the entire interface.

`textDirectionFor` maps `UR_SCRIPT → RTL`, `EN → LTR`, **`ROMAN_UR → LTR`**, `MIXED → AUTO`. The
Roman-Urdu row is the one most likely to be got wrong by reasoning "Urdu means RTL": Roman Urdu is
Urdu written in **Latin** script, so its direction is left-to-right, and the plausible-looking bug
is a Latin-script answer laid out backwards. `MIXED` resolves to **no override at all** rather than
a default — a mixed turn contains both scripts, so the correct direction is whatever the text
declares, and choosing one here would be inventing a fact about content this layer has not seen.
`AUTO` is therefore a real answer, not a missing case.

`ChromeLanguageProvider` supplies a locale-adjusted `Context` as well as the direction, which is what
makes `stringResource` return Urdu — it reads `LocalContext.current.resources`. Doing it once at the
top means a label added later cannot forget to localise.

### D5 — The theme is real, and it is dark-only

`AuroCopilotTheme` now builds a `darkColorScheme` from an explicit palette and a type scale whose
smallest style is 16sp (Material's default `bodySmall` is 12sp). The whole scale is shifted up
rather than tuned per-style, because a car surface is read at a glance with the eyes off the road
for well under a second.

**Only a dark scheme is provided, and that is a decision.** Glare is the default condition in a car,
so a light surface is the degraded case, not an alternative — a driver who wants one is asking for a
different product decision, not a missing toggle, and a toggle whose other position is worse in
every driving condition would exist only to look complete.

The accent set is narrow and each accent means exactly one thing: verified (success-licensable
verification only), caveat (`CLOSE_MATCH` and other qualified states — deliberately neither the
success nor the error colour), and error. `res/values/themes.xml` exists separately because the
Android WINDOW — the frame before the first composition, and the system bars — cannot read Compose
colours; before this rung it resolved to a light background and the app opened on a white flash.

### D6 — The toggle's layout cost is placed where it is free, because rung 27 measured the alternative

Rung 27's device proof MEASURED the conversation list at **zero height** under fixed chrome
(ADR-046 D2). A control with a 76dp touch target costs 76dp wherever it is put, so the
chrome-language toggle went into the **input row** — which already pays that height for Mic and
Send — rather than as a row of its own. This is a layout decision, not an information-architecture
one, and it is recorded as such: the toggle is semantically closer to the language indicator above
it, and it lives where it does because that is where it costs nothing.

P3's layout regression guard is what turns "the list is still visible" from a hope into an
assertion.

## Files

**`:aaos-shell/src/main/res`** — `values/strings.xml`, `values-ur/strings.xml` (new, 43 keys each),
`values/colors.xml`, `values/themes.xml` (new).

**`:aaos-shell/src/main/kotlin`** — `LabelSpec.kt` (new: the spec + the Compose resolver);
`ui/theme/Color.kt`, `ui/theme/Type.kt`, `ui/theme/Theme.kt`, `ui/theme/ChromeLanguage.kt` (new);
`AuroCopilotScreen.kt` (every literal replaced; the seven prose label functions migrated to specs,
plus `scopeLabel` born as one — eight returning specs in all; per-turn
direction; the toggle); `AuroCopilotActivity.kt` (the theme swap, the language state and store, the
provider, `toggleChromeLanguage`, the store seam); `MicPermission.kt` (P1's labels moved to specs);
`AndroidManifest.xml` (`@style/Theme.AuroCopilot`, `@string/shell_app_name`).

**`:aaos-shell/src/test`** — `VerificationBadgeLabelTest`, `PushToTalkStatusLabelTest`,
`ConfirmationAndLanguageLabelTest` (all three migrated to `(id, args)`);
`TextDirectionTest.kt` (new); `MicPermissionLabelTest` (id assertions added).

**`:aaos-shell/src/androidTest`** — `ChromeLanguageDeviceTest.kt` (new, 2 proofs).

**`:testing/src/test`** — `ShellStringResourceGuardTest.kt` (new, 3 rules, verified by breaking).

## Not claimed

- **The two instrumented proofs were NOT RUN on this pass.** They compile and are committed; no
  emulator was started, and this host's memory budget is the standing constraint (rung 27's record).
  A test that has not run is not evidence, and this record says so rather than letting a committed
  green file imply a green run.
- **No screenshot, visual-regression or contrast-ratio measurement.** The palette and type scale are
  reasoned, not measured against a glare model.
- **The Urdu translations are not reviewed by a native speaker.** They are written to be correct and
  are structurally key-complete; translation quality is a review question this record does not
  pretend to have answered.
- **The layout guard is P3's, not this rung's.** D6 places the toggle where it costs no height, and
  that reasoning is unverified until P3 asserts it.
- **`<plurals>`, RTL-aware iconography, and bidi isolation for mixed turns** are all out of scope
  and named here so their absence is a boundary rather than an oversight.
- **No ACR**: no frozen boundary, wire shape, module edge, or production dependency set moved.
