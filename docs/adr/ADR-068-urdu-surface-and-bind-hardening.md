# ADR-068: The Urdu surface and bind-hardening rung — a found-in-tree pass finished under user direction (Nastaliq line heights, the degraded-bind surface, register rewording, the demo scripts rebuilt)

- **Status:** Accepted (2026-10-01, user-directed). **Provenance is stated, not tidied away — the
  ADR-065 precedent.** This pass began as twelve modified files and one untracked test found in the
  working tree on 2026-09-30 (`docs/BUILD_PLAN_2026-09-30.md` F2, +326/−53), with no ADR, no ladder
  row and no recorded run. `BUILD_PLAN_2026-09-30.md` §4 scheduled exactly one thing before any
  other work: *identify the owner, and if the tree is ours to finish, the first deliverable is an
  ADR, not code*. On 2026-10-01 the user confirmed the tree is ours and chose the "finish it" route
  (Rungs 0–2 of the gap-closure plan). This record is that deliverable. By close of the pass the
  diff had grown to +478/−62 before this rung's own five polish edits.
- **No ACR, on the five mechanical checks.** No frozen doc touched; **no wire shape changed** (the
  `RegisterTexts` wording is reply content, not a wire type; `UiMemoryError` and the two new string
  resources are surface-side); **no module edge moved** (everything lands in `:aaos-shell` and the
  existing `:agent`/`:app` seams; `TurnResponder` already owns register texts); no dependency set
  moved; no tool catalog entry and no policy path changed.
- **Amended 2026-10-01 (same day) — THE DEVICE SESSION RAN.** The rung-1 session executed every
  instrumented class at this HEAD: **14 classes, 45 tests, 0 failures** on the API-35 automotive
  image, recorded in `docs/evaluation/device/rung0-urdu-surface-device-session-2026-10-01.md`.
  Its first attempt (the full suite) was aborted by an **emulator system_server death** under a
  2 GB headless guest on a ~700 MB-free host — 6 failures, **all green on a targeted re-run**,
  with no `com.aurocopilot` crash in any logcat; the instability and its attribution are recorded,
  not tidied. Instrumented results never enter the JVM count (ADR-038 D6).
- **What the found work was, in three halves.** (1) **A3 — the bind-hardening half:** a cold-boot
  startup crash (a null `Car` handle while CarService was still coming up) killed the process at
  launch; the fix degrades instead of crashing (D1). (2) **B3 — the Urdu typography half:** the
  Nastaliq line-height defect — the Latin-tuned type scale forced Urdu into ~60% of its natural
  line height, so multi-word Urdu clipped and overlapped (D2). (3) **The wording half:** reply
  register texts rewritten in both Urdu registers, seven chrome strings corrected, and the demo
  scripts rebuilt to cover all eight catalog tools in all three registers (D3, D4).

## Decisions

### D1 — A3: a failed CarService bind DEGRADES, it never crashes; recovery is a stated action

The shell's adapter resolves the CarService connection lazily per operation, and the FIRST such
operation is the graph's capability discovery. On a cold boot that handshake can briefly fail —
the discovered crash was exactly that window. The fix:

- **The bind attempt is bounded and off the main thread:** a fixed retry window —
  `CONNECTION_RETRY_COUNT = 3` attempts with `CONNECTION_RETRY_DELAY_MS = 1_500 ms` between them
  (the window's worst case is ≤ ~3 s plus the handshake time, parked in `onCreate`, well inside the
  ANR bar) — with the handshake run on `Dispatchers.Default` inside a `runBlocking`
  bridge parked in `onCreate` — a synchronous binder call either way, but the blocking work does not
  sit on the main worker. `CancellationException` rethrows; every other failure counts against the window.
- **Exhausting the window is a STATED surface, never a crash:** the graph stays null, `memoryError`
  carries a `VEHICLE_BIND_FAILURE_CAUSE` marker (which the memory-error surface branches on to offer
  **RECONNECT** rather than the memory-erase action — a connection failure is not a storage failure),
  and the failure detail lives in logcat, never in driver-facing prose (§22). The fallback graph
  construction is individually try-caught too: when the failure was capability discovery, the
  fallback repeated the identical failing discovery and that second throw was the actual crash.
- **Every turn entry no-ops safely on a null graph:** typed submit, mic press and confirmation
  each state `VEHICLE_NOT_BOUND_CAUSE` through the existing turn-failure surface rather than dying
  silently or throwing. Driving-state observation is skipped while unbound (the mode stays at the
  port's own UNKNOWN default — restrictive, never fabricated), and resumes on rebind.
- **Recovery is `retryVehicleBind()`:** rebinds the REAL rung without touching stored memory — the
  inverse of `resetStoredMemory`, for a handshake that failed at launch and may succeed now. The
  degraded-bind surface is `internal` for the device proofs, per the rung-22 discipline of driving
  the entry the surface calls.

Two new resources in BOTH locales (`shell_vehicle_bind_failed`, `shell_vehicle_reconnect`),
key-complete with the existing guard.

### D2 — B3: the Nastaliq line-height fix is a metrics fix with ONE constant and TWO application sites

Urdu renders in Noto Nastaliq, whose hanging baseline and tall ascenders/descenders need ~2.2× the
font size per line; the Latin-tuned scale forced ~1.36×, so multi-word Urdu lines clipped and
overlapped vertically. The words can be right and the text still unreadable — a metrics defect, not
a translation one.

- **`URDU_LINE_HEIGHT_SCALE = 1.6`** raises each declared line height computed FROM the Latin
  baseline (the reply's 22sp line → 35.2sp, inside the Nastaliq-safe band). Font sizes never move —
  the 16sp floor (ADR-049 D5) is a language-invariant decision.
- **Two application sites, matching ADR-049 D4's two independent language questions:** the whole
  type scale swaps under UR chrome (`typographyFor(chromeLanguage)` via the new `LocalChromeLanguage`,
  provided by the same `ChromeLanguageProvider` that already localises the Context — exactly ONE
  place the chrome language enters composition), and the reply style merges the same computed height
  on the RTL path only, so an Urdu reply renders unclipped under ENGLISH chrome too.
- **The two sites cannot compound:** both SET the value from the Latin baseline; neither multiplies
  an already-adjusted value. UR chrome + UR reply yields exactly one adjustment.
- **EN metrics are untouched BY CONSTRUCTION and by test:** `typographyFor(EN)` returns
  `ShellTypography` itself, and `UrduTypographyTest` (4 tests, untracked file adopted by this rung)
  pins the baseline byte-identity, the per-style multiplication, the band, and the ADR-055 direction
  contract (AUTO → Content, explicit → Unspecified; the height rides ONLY the RTL path).
  **The claim about the layout floors is narrowed to what this proves:** the EN-baseline floors
  (P3) are untouched because EN chrome is byte-identical — that much is structural. Whether the UR
  chrome surface fits is a NEW measurement that has not been taken; see *Not claimed*. The
  `shot-p3.png` left in the tree is an uncommitted screenshot whose content this rung did not
  inspect; it is not evidence in this record.

### D3 — The wording half: the found rewrites, the five corrections this rung added, and one observation filed for a later EN decision

The found diff had already rewritten `TurnResponder`'s ROMAN_UR and UR_SCRIPT `RegisterTexts` (with
its two tests updated) and corrected seven `values-ur` chrome strings, each with its reason in an
XML comment (ہدف→مطلوب term unification; the UNKNOWN driving-mode calque; §20's title softened
"what it can remember" → "what it may record"; the split negation word order; کلائمیٹ→درجہ حرارت;
the settings noun unified to سیٹنگز). This rung reviewed all of it at register level and added five
corrections:

1. **Roman-Urdu "wazeh tour par" → "wazeh taur par"** — the borrowed word is طور; "tour" is a
   different word with different vowels, and this is a spelling no native reader types.
2. **UR_SCRIPT clarification "بتائے" → "بتائیں"** — the bare jussive is the wrong register for a
   polite assistant; the -یں respectful form is what the rest of the surface uses.
3. **`shell_verify_failed` "عدم مطابقت/ناکام" → "مطابقت نہیں یا ناکام"** — a slash is not Urdu
   prose; the disjunction is spelled out (the badge shows the specific state beside it, so the
   shorter form loses nothing).
4. **`shell_mic_permission_blocked` "بلاک ہے" → "اجازت … بند ہے"** — "blocked" is an anglicism; the
   permission-is-off construction matches the denied string and needs no loanword.
5. **`shell_first_run_audio` "آواز مقرر کریں" → "آواز کی بلندی مقرر کریں"** — the card line
   transliterated "audio" and then translated "volume" as "sound"; آواز کی بلندی (volume) is what
   the audio tool actually sets, in the same mixed loanword register the climate line already uses
   for its domain noun.

One cross-locale observation is FILED, not fixed: EN's matched badge says "target" while the UR
badge now says مطلوب ("requested") — the UR unification is right, and EN's "target" is now the
drifted term. That is an EN copy decision for a later pass (it re-renders device proofs that pin
the visible wording); this rung did not touch EN wording.

### D4 — The demo scripts are rebuilt, and the committed result re-measured — because the scripts feed a scored artifact

`DemoSlmScripts` grew +174 lines: the hand-authored map becomes an explicit two-part map (base
script + `numericCoverage`) with one envelope builder (`envelope(...)`) replacing every hand-split
JSON literal — a single construction point is where a quoting mistake cannot hide. Coverage now
spans **all eight frozen catalog tools** (spec §3.1) in EN / ROMAN_UR / UR_SCRIPT, with bounded
numeric generation (temperatures 16–30, fan 0–7, volume in tens), so a scripted utterance the
first-run card invites resolves instead of answering "didn't understand". Two normalization facts
the keys depend on are documented in the file itself (the synonym rule rewrites `ac` → `AC`; the
unit rule rewrites `degrees`/`°C` → `celsius`). The fake NEVER guesses — an unscripted utterance
still raises and fails loudly (unchanged invariant), and this stays a FIXTURE, not a model claim:
arbitrary phrasings remain the real-SLM rung's job.

Because the scripts and `TurnResponder` wording feed the committed §28 demo result, the demo was
**re-run at the post-pass tree: 16/16 passed, exit 0** (fake rung). The committed "16/16" claims
remain true AT THE NEW HEAD; no scored artifact was silently invalidated.

### D5 — The device test's honest-skip discipline is adopted, not executed

The found diff extends `DrivingStateDeviceTest` (+56 lines) with a stated-skip route for the
gear-transition stimulus: a `SecurityException`-gated probe on this host's `user`-build AVD logs a
reportable `DEVICE_PROOF|…|SKIPPED|reason=…` line and returns — NOT a JUnit `Assume`, because AGP
reports `AssumptionViolatedException` as a FAILURE and would leave the default connected suite
permanently red on exactly the image it was written to be honest about (the ADR-046 D4 lesson). On
a userdebug/AOSP image the full DRIVE → PARKED assertions run. **The change was compile-verified
in this rung and then EXECUTED in the same day's device session** (amendment above): both
transition tests took the stated-skip route on this `user`-build image with their reason logged,
and the stationary read PROVED `PARKED` on-device — the split the design predicted, observed
in situ.

## Validation

- `./gradlew :agent:test :aaos-shell:testDebugUnitTest` — GREEN (targeted, during iteration).
- **`./gradlew test --rerun-tasks` — 1196 / 0 failures / 0 errors** (1126 JVM + 70 `:aaos-shell`
  `testDebugUnitTest`; both result dirs counted per the ADR-037 counting correction). **Delta +4
  over the ADR-067 ledger's 1192**, reconciled against the previous commit's static count: the new
  `UrduTypographyTest` (4 tests). No other module count moved.
- **§28 demo re-run at the post-pass tree: 16/16, exit 0** (fake SLM rung) — the scored-artifact
  re-measurement D4 requires.
- `:aaos-shell:compileDebugKotlin` and `:aaos-shell:compileDebugAndroidTestKotlin` GREEN
  (targeted gate includes the AGP module's debug compile).
- **Device session (amendment):** every instrumented class run singly on the settled API-35
  automotive image — **45/45 green across 14 classes**, discharging P1/P2/P3's deferred
  instrumented proofs (PTT permission decisions, RTL-under-EN), ADR-067's floor re-measurement
  for the four states its test covers, and the §28 device transcript TEST; run 1's six failures
  all passed on re-run. Full record: `docs/evaluation/device/rung0-urdu-surface-device-session-2026-10-01.md`.

## Not claimed

- **The device session's own limits (amended).** The DENIED-badge wrap question still has **no
  test** — ADR-067's gap is discharged only for the four states `LayoutRegressionDeviceTest`
  measures; the **UR-chrome layout floors were not measured** (no test renders UR chrome at floor
  level); the gear-transition assertions stay **skipped-by-design** on the user-build image (the
  userdebug/AOSP discharge route is unchanged); the committed rung-27 transcript was not
  regenerated (the scenario keys/values are unchanged by this diff, and the DemoTranscript test
  itself passes at this HEAD). Run 1's instability (system_server death) is recorded with its
  attribution rather than presented as a clean run.
- **The Urdu surface is still not reviewed by a native speaker** — the standing ADR-049 caveat.
  This rung's wording edits deepen the debt; rung 2 is the review pass with user sign-off.
- The EN "target" vs مطلوب unification is filed, not decided (D3).
- `shot-p3.png` sits untracked in the tree; its content was not inspected and it is not
  evidence in this record.
- No model, transport, catalog, policy or memory behaviour changed; the fake-never-guesses
  invariant is unchanged.
- No frozen boundary, wire shape, module edge or dependency set moved — **no ACR.**
