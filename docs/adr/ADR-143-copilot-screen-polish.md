# ADR-143 — Copilot screen polish: one status row, the confirmation in words, host renders of the screen

> **Amended by ADR-165 (2027-01-01):** the mode and data badges are in sentence case.
>
> **Amended by ADR-166 (2027-01-01):** the result is on the horizon above the input row, and spoken commands show theirs.

**Status:** accepted 2026-11-18. The owner asked for the Copilot screen next ("yes start the copilot screen"), after
ADR-142. Built and tested on this host; no device run.
**Kind:** ADR. No module edge, production dependency, manifest change, wire field, tool or vehicle property. Test-scope
dependencies only in `:aaos-shell`. The §13.2 confirmation authority is unchanged.

## What was already done (not this rung)

Plain replies ("Done — climate is on") and the badge's wording ("Confirmed by the car: 22 °C") are ADR-113; the compact
input row is ADR-103. The owner's older screenshots predate both. This rung starts from host renders of the screen as it is.

## Decisions

- **D1 — Host renders of the Copilot screen** (`CopilotScreenHostTest`, 8 states). `:aaos-shell` gains Robolectric,
  Roborazzi and the Compose UI-test artifacts in TEST scope only, as `:ui-analytics` has. An application module's unit-test
  manifest does not merge the UI-test manifest, so the test registers `ComponentActivity` with Robolectric's package
  manager. The APK's dependency set is unchanged.
- **D2 — One status row of pills.** The verification badge no longer takes a line of its own: it is the first pill in the
  existing status row, followed by the driving mode, the simulated or info-only chip and the response language
  (`StatusPill`: `labelMedium`, 3 dp vertical padding, the tone colour as text over a 14 % wash). The row is a `FlowRow`,
  so a pill that does not fit moves whole to the next line. The verdict may wrap to two lines; the language pill
  ellipsizes. **Every visible word and spoken state is unchanged**: the device proofs match "no command yet", "PARKED",
  "DRIVING — text input locked, use the mic", "LANGUAGE — auto (no turn yet)" and "CONFIRMATION REQUIRED". The badge's
  colour still follows only the closed tone (ADR-049 D5). Its size moves from `labelLarge` (20 sp) to `labelMedium`
  SemiBold (16 sp), still ADR-049 D5's minimum. The mode badge and the chips draw as pills only on this screen (an opt-in
  `pill` parameter); the cockpit pages keep their plain lines.
- **D3 — The confirmation in words, only when the words are the whole command.** `UiConfirmationPrompt` gains
  `capability`, `target` and `switchedOn`, filled by `UiStateMapper` from the frozen catalog. The prompt is worded ("Confirm:
  set the temperature to 20 °C", "Confirm: turn the climate on") only when (a) the tool is one of the catalog's four
  writes, (b) it binds exactly one argument (`PendingConfirmation.boundArgumentNames`, new), and (c) the shown digits are
  the exact value. Otherwise the prompt keeps the raw "Confirm: tool (arguments)". One whole sentence per capability, so each
  language orders it itself. The card has a caveat-tone border; Yes stays a filled button and No becomes an outlined one.
  Heights and padding are unchanged, and both buttons still only submit the answer word to the one §13.2 authority.
- **D4 — The field and the replies.** The text field is rounded (28 dp) and filled like the pill buttons beside it, at
  the same height. Reply text is drawn in `onSurface`, at the same contrast as the driver's own words.

## Fixed after the guardian audit (CLEAR TO PROCEED)

- **F1:** the worded prompt could state less than the command: a bound zone was dropped, and the one-decimal display
  rounds (20.25 would read 20.3). Now worded only under D3's three conditions; tests pin the zone and rounding fallbacks.
- **F2:** a value-less write would have read "set … to —". The exact-display check returns null, so it falls back.
- **F4:** two weighted pills capped the verdict at a share of the row. The row is now a `FlowRow` with no weights.
- **F5:** the typography comment that still called `labelLarge` the badge style is corrected.

## Recorded, not fixed

- **Layout floors are unproven.** In the common case the status row is about 28 dp shorter than the two lines it replaces
  (36 dp against 64 dp), and the confirmation card is no taller, so the risk to `LayoutRegressionDeviceTest`'s floors runs
  the safe way. On a very narrow window with driving, simulated data and a long verdict, the pills take three lines (about
  86 dp), as the `copilot_narrow_driving_simulated` render shows at 600 dp. The automotive windows the floors cover are
  wider. A device run must confirm.
- The Urdu confirmation sentences are agent-written and not native-reviewed.

## Strings and tests

- 5 EN+UR strings: `shell_confirm_set_temperature`, `_set_fan`, `_set_volume`, `shell_confirm_climate_on`, `_off`.
  Logged in `docs/urdu-native-review-2026-10-01.md`.
- Tests: `CopilotScreenHostTest` (8), `UiStateMapperTest` (+6), `ConfirmationAndLanguageLabelTest` (+2),
  `ConfirmationTurnProcessorTest` (+1). `BenchModeTest`'s source-scan line was changed deliberately to
  `DrivingModeBadge(drivingMode, pill = true)`; it still pins the observed mode, not the gate mode.
- Renders in `docs/evaluation/host-renders/2026-11-18-copilot-screen/`, each one looked at.

## Proofs

- Gates on this host, 2026-11-18, after the audit fixes: `./gradlew test --rerun-tasks --continue` **2556 tests, 0 failed,
  3 skipped** (2539 after ADR-142 + 17 in this rung); `:app:run` 16/16 scenarios; `:aaos-shell:assembleDebug
  :aaos-shell:assembleDebugAndroidTest` built (not installed); `:aaos-shell:lintDebug` 0 errors, 4 warnings, all in files
  this rung did not touch; `verify-setup.sh` PASS; `git diff --check` clean.
- **Owed to a device window:** `LayoutRegressionDeviceTest` at 1408x792 and 1024x768, `ConfirmationPressDeviceTest`,
  `DrivingModeSurfaceDeviceTest`, and the Urdu chrome on an AAOS display.
