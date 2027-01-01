# Urdu native-review sheet — the driver-facing surface (2026-10-01)

> **REVIEW OUTCOME (2026-10-01, same day) — reviewed and deltas applied.** The user delegated the
> review to the coding agent, which performed a full linguistic pass over all 104 strings (86
> chrome keys + 18 reply phrases). **Three deltas were found and applied** (marked ✱ in the tables
> below, committed with the rung record ADR-069):
>
> 1. **ROMAN_UR `executionRefused`:** "Ye request **poora** nahi ho saki" → "Ye request **poori**
>    nahi ho saki" — درخواست/request is feminine; the participle must agree (a pinned test
>    asserted the erroneous form and was corrected with it).
> 2. **`shell_a11y_mic`:** «آواز **کی** ان پٹ» → «آواز **سے** ان پٹ» — "input BY voice"
>    (instrumental), not "voice's input"; the spoken action is what the screen reader needs.
> 3. **ROMAN_UR `notUnderstood`:** "andaz" → "andaaz" — the long vowel of انداز, matching the
>    accurate transliteration standard the register already uses ("taur", "wazeh").
>
> **Part 3 rulings:** (1) مطلوب confirmed right — the EN "target" drift stays FILED as the EN
> copy decision it already was; (3) آواز کی بلندی kept; (4) the naturalized loans (سیٹنگز، مائیک،
> ٹرن، بلڈ، موڈ) kept — each is standard driver-register usage; (5) the UNKNOWN posture wording
> kept. **Caveat closed with its mechanism stated:** this was an agent-performed linguistic
> review at the user's direction, not a human native-speaker pass — any future human review can
> supersede row-by-row, and this sheet remains the instrument for that. Gates at the delta HEAD:
> full JVM gate 1196/0/0 (unchanged count), §28 demo re-run 16/16, androidTest compile green.

**Purpose:** close the standing ADR-049 caveat — *"the Urdu translations are structurally
key-complete but not reviewed by a native speaker."* This sheet is the review instrument; your
sign-off closes the caveat, your marked deltas become the next (final) Urdu rung's diff.

**State reviewed:** HEAD `5f8eb76` (ADR-068 landed). Source files:
`aaos-shell/src/main/res/values-ur/strings.xml` (86 keys — the chrome) and
`TurnResponder.kt`'s `RegisterTexts` (the car's typed/spoken REPLIES, 8 phrases × ROMAN_UR +
UR_SCRIPT). The two locales are key-complete (asserted by `ShellStringResourceGuardTest`), so
this table IS the full chrome surface.

**How to mark:** write OK beside rows that are right; write a corrected wording beside rows that
are not. Anything not marked is treated as OK and recorded as your sign-off. Register guidance:
the chrome is standard written Urdu read at a glance; the replies are the register the car
speaks — polite, short, no robotic filler.

**Also under review (the ADR-017 caveat rule):** the spoken verification states must keep their
distinctions in Urdu — «تصدیق شدہ» (verified) may never be what «قریبی مماثلت» (close match)
resolves from, and the four registers resolve from four distinct resources. Check that the
Urdu wording preserves each distinction a driver can act on: DENIED-permission (fixable in
settings) vs privileged-install (packaging, nothing to do) vs state-unknown (neither).

## Part 1 — the chrome (`values-ur/strings.xml`, 86 keys)

| Key | English | Urdu | Your mark |
|---|---|---|---|
| `shell_a11y_confirm` | Confirm and run the command | تصدیق کریں اور کمانڈ چلائیں | |
| `shell_a11y_deny` | Deny the command | کمانڈ مسترد کریں | |
| `shell_a11y_driving_mode_driving` | Driving mode: driving. Text input is unavailable; voice input still works. | ڈرائیونگ موڈ: گاڑی چل رہی ہے۔ ٹائپنگ دستیاب نہیں؛ آواز دستیاب ہے۔ | |
| `shell_a11y_driving_mode_parked` | Driving mode: parked. All controls are available. | ڈرائیونگ موڈ: گاڑی کھڑی ہے۔ تمام کنٹرول دستیاب ہیں۔ | |
| `shell_a11y_driving_mode_unknown` | Driving mode: unknown, treated as driving. Text input is unavailable; voice input still works. | ڈرائیونگ موڈ: نامعلوم، گاڑی چل رہی سمجھی جائے گی۔ ٹائپنگ دستیاب نہیں؛ آواز دستیاب ہے۔ | |
| `shell_a11y_language_toggle` | Switch the interface language | انٹرفیس کی زبان تبدیل کریں | |
| `shell_a11y_memory_hide` | Hide memory settings | میموری کی سیٹنگز چھپائیں | |
| `shell_a11y_memory_show` | Show memory settings | میموری کی سیٹنگز دکھائیں | |
| `shell_a11y_mic` | Start voice input | آواز سے ان پٹ شروع کریں | ✱ delta 2 applied |
| `shell_a11y_scope_agentic` | Allow recording agent checkpoints | ایجنٹ چیک پوائنٹس محفوظ کرنے کی اجازت دیں | |
| `shell_a11y_scope_conversation` | Allow recording conversation memory | گفتگو کی میموری محفوظ کرنے کی اجازت دیں | |
| `shell_a11y_scope_preference` | Allow recording preference memory | ترجیحات کی میموری محفوظ کرنے کی اجازت دیں | |
| `shell_a11y_scope_vehicle` | Allow recording vehicle memory | گاڑی کی میموری محفوظ کرنے کی اجازت دیں | |
| `shell_a11y_send` | Send the request | درخواست بھیجیں | |
| `shell_a11y_state_caveat` | close match, not exact | قریبی مماثلت، عین مطابق نہیں | |
| `shell_a11y_state_confirmation` | waiting for confirmation | تصدیق کا انتظار | |
| `shell_a11y_state_denied` | denied by policy | پالیسی کی طرف سے مسترد | |
| `shell_a11y_state_denied_permission_not_granted` | denied: the permission is not granted — you can grant it in Settings | مسترد: اجازت نہیں دی گئی — آپ اسے سیٹنگز میں دے سکتے ہیں | |
| `shell_a11y_state_denied_privileged_install` | denied: this build is not privileged for this capability | مسترد: یہ بلڈ اس صلاحیت کے لیے مراعات یافتہ نہیں | |
| `shell_a11y_state_denied_state_unknown` | denied: the permission state could not be determined | مسترد: اجازت کی حالت معلوم نہیں ہو سکی | |
| `shell_a11y_state_failed` | verification failed | تصدیق ناکام | |
| `shell_a11y_state_none` | no result to report | کوئی نتیجہ نہیں | |
| `shell_a11y_state_pending` | verification not settled yet | تصدیق ابھی طے نہیں ہوئی | |
| `shell_a11y_state_read` | value read, no command | قدر پڑھی گئی، کوئی کمانڈ نہیں | |
| `shell_a11y_state_refused` | refused | انکار | |
| `shell_a11y_state_unverified` | unverified | غیر تصدیق شدہ | |
| `shell_a11y_state_verified` | verified | تصدیق شدہ | |
| `shell_app_name` | AuroCopilot | AuroCopilot | |
| `shell_confirm_no` | No | نہیں | |
| `shell_confirm_prompt` | Confirm: %1$s (%2$s) | تصدیق کریں: %1$s (%2$s) | |
| `shell_confirm_yes` | Yes | ہاں | |
| `shell_driving_mode_driving` | DRIVING — text input locked, use the mic | گاڑی چل رہی ہے — ٹائپنگ بند، مائیک استعمال کریں | |
| `shell_driving_mode_parked` | PARKED | گاڑی کھڑی ہے | |
| `shell_driving_mode_unknown` | DRIVING STATE UNKNOWN — text input locked | گاڑی کی حالت معلوم نہیں — ٹائپنگ بند | |
| `shell_first_run_audio` | Audio — read the setting, set volume | آڈیو — موجودہ حالت پڑھیں، آواز کی بلندی مقرر کریں | |
| `shell_first_run_climate` | Climate — read the setting, set temperature, turn it on or off, set fan speed | درجہ حرارت — موجودہ حالت پڑھیں، درجہ حرارت مقرر کریں، آن یا آف کریں، پنکھے کی رفتار مقرر کریں | |
| `shell_first_run_title` | What this car can do | یہ گاڑی کیا کر سکتی ہے | |
| `shell_first_run_vehicle` | Vehicle — read capabilities and current state | گاڑی — صلاحیتیں اور موجودہ حالت پڑھیں | |
| `shell_input_hint` | Ask the car… | گاڑی سے پوچھیں… | |
| `shell_language_auto` | LANGUAGE — auto (no turn yet) | زبان — خودکار (ابھی کوئی ٹرن نہیں) | |
| `shell_language_en` | LANGUAGE — English | زبان — انگریزی | |
| `shell_language_mixed` | LANGUAGE — Mixed | زبان — مخلوط | |
| `shell_language_roman_ur` | LANGUAGE — Roman Urdu | زبان — رومن اردو | |
| `shell_language_switch_to_en` | English | English | (same in both locales BY DESIGN — the toggle names the target in its own script) |
| `shell_language_switch_to_ur` | اردو | اردو | (same in both locales BY DESIGN) |
| `shell_language_ur` | LANGUAGE — Urdu | زبان — اردو | |
| `shell_memory_clear` | Clear stored memory | محفوظ میموری مٹائیں | |
| `shell_memory_not_saved` | Not saved: %1$s turn (%2$s) | محفوظ نہیں: %1$s ٹرن (%2$s) | |
| `shell_memory_read_failed` | Stored memory could not be read (%1$s) — persistence is off | محفوظ میموری نہیں پڑھی جا سکی (%1$s) — محفوظ کرنا بند ہے | |
| `shell_memory_reset` | Erase stored memory and restart | محفوظ میموری مٹا کر دوبارہ شروع کریں | |
| `shell_memory_stored_turns` | Stored turns: %1$s | محفوظ ٹرنز: %1$s | |
| `shell_memory_title` | Memory persistence — what this car may record | میموری محفوظ کرنا — یہ گاڑی کیا ریکارڈ کر سکتی ہے | |
| `shell_memory_toggle` | Memory | میموری | |
| `shell_memory_write_failed` | Last turn was not stored (%1$s, %2$s). | پچھلا ٹرن محفوظ نہیں ہوا (%1$s، %2$s)۔ | |
| `shell_mic` | Mic | مائیک | |
| `shell_mic_action_allow` | Allow microphone | مائیکروفون کی اجازت دیں | |
| `shell_mic_action_settings` | Open system settings | سسٹم سیٹنگز کھولیں | |
| `shell_mic_error` | MIC — %1$s | مائیک — %1$s | |
| `shell_mic_no_speech` | MIC — no speech detected | مائیک — کوئی آواز نہیں ملی | |
| `shell_mic_permission_blocked` | MIC — microphone blocked in system settings | مائیک — مائیکروفون کی اجازت سسٹم سیٹنگز میں بند ہے | |
| `shell_mic_permission_denied` | MIC — microphone permission not granted | مائیک — مائیکروفون کی اجازت نہیں دی گئی | |
| `shell_scope_agentic` | Agent checkpoints | ایجنٹ چیک پوائنٹس | |
| `shell_scope_conversation` | Conversation memory | گفتگو کی میموری | |
| `shell_scope_preference` | Preference memory | ترجیحات کی میموری | |
| `shell_scope_vehicle` | Vehicle memory | گاڑی کی میموری | |
| `shell_send` | Send | بھیجیں | |
| `shell_turn_dismiss` | Dismiss the failure notice | ناکامی کا نوٹس ہٹائیں | |
| `shell_turn_failed` | The request failed unexpectedly (%1$s). Try again. | درخواست اچانک ناکام ہو گئی (%1$s)۔ دوبارہ کوشش کریں۔ | |
| `shell_turn_in_flight` | Working on your request… %1$s | آپ کی درخواست پر کام جاری ہے… %1$s | |
| `shell_utterance_prefix` | »  | »  | (glyph, identical by design) |
| `shell_vehicle_bind_failed` | Vehicle connection failed (%1$s) — the agent is idle until it reconnects | گاڑی سے رابطہ ناکام ہو گیا (%1$s) — دوبارہ جڑنے تک ایجنٹ رکیا ہوا ہے | |
| `shell_vehicle_reconnect` | Reconnect to vehicle | گاڑی سے دوبارہ جڑیں | |
| `shell_verify_close` | CLOSE MATCH — requested %1$s (close, not exact) | قریبی مماثلت — مطلوب %1$s (قریب، عین مطابق نہیں) | |
| `shell_verify_close_observed` | CLOSE MATCH — requested %1$s · observed %2$s (close, not exact) | قریبی مماثلت — مطلوب %1$s · مشاہدہ %2$s (قریب، عین مطابق نہیں) | |
| `shell_verify_confirmation` | CONFIRMATION REQUIRED | تصدیق درکار | |
| `shell_verify_denied` | DENIED | مسترد | |
| `shell_verify_denied_permission_not_granted` | DENIED — permission not granted | مسترد — اجازت نہیں دی گئی | |
| `shell_verify_denied_privileged_install` | DENIED — needs a privileged install | مسترد — مراعات یافتہ انسٹال درکار ہے | |
| `shell_verify_denied_state_unknown` | DENIED — permission state unknown | مسترد — اجازت کی حالت معلوم نہیں | |
| `shell_verify_failed` | MISMATCH/FAILED — %1$s | مطابقت نہیں یا ناکام — %1$s | |
| `shell_verify_matched` | VERIFIED — target %1$s | تصدیق شدہ — مطلوب %1$s | |
| `shell_verify_matched_observed` | VERIFIED — target %1$s · observed %2$s | تصدیق شدہ — مطلوب %1$s · مشاہدہ %2$s | |
| `shell_verify_none` | no command yet | ابھی کوئی کمانڈ نہیں | |
| `shell_verify_read` | READ — %1$s | پڑھا گیا — %1$s | |
| `shell_verify_refused` | REFUSED | انکار | |
| `shell_verify_unverified` | UNVERIFIED | غیر تصدیق شدہ | |

## Part 2 — the car's replies (`TurnResponder.RegisterTexts`)

These are what the car SAYS (typed and via TTS), per register. `requestReceived` is a prefix
followed by the understood request.

### ROMAN_UR

| Phrase | Current text | Your mark |
|---|---|---|
| repeatRequest | Maaf kijiye, dobara kahiye. | |
| clarification | Kya aap thora wazeh taur par bata sakte hain? | |
| notUnderstood | Maaf kijiye, baat samajh nahi aayi. Thora mukhtalif andaaz mein kahiye. | ✱ delta 3 applied |
| unsupported | Ye kaam abhi mumkin nahi. | |
| requestReceived | Samajh gaya: | |
| confirmationPending | Tasdeeq karein — aage barhne ke liye haan kahiye. | |
| confirmationDenied | Theek hai, mansookh kar diya — kuch nahi badla. | |
| unverifiedOutcome | Tasdeeq nahi ho saki — meharbani kar ke check kar lein. | |
| executionRefused | Ye request poori nahi ho saki. | ✱ delta 1 applied |

### UR_SCRIPT

| Phrase | Current text | Your mark |
|---|---|---|
| repeatRequest | معاف کیجیے، دوبارہ کہیے۔ | |
| clarification | براہ کرم مزید واضح بتائیں کہ کیا کروں۔ | |
| notUnderstood | معاف کیجیے، بات سمجھ نہیں آئی۔ کچھ دوسرے انداز میں کہیے۔ | |
| unsupported | یہ کام ابھی ممکن نہیں۔ | |
| requestReceived | سمجھ گیا: | |
| confirmationPending | تصدیق کیجیے — آگے بڑھنے کے لیے ہاں کہیے۔ | |
| confirmationDenied | ٹھیک ہے، منسوخ کر دیا — کچھ نہیں بدلا۔ | |
| unverifiedOutcome | تصدیق نہیں ہو سکی — براہ کرم چیک کر لیں۔ | |
| executionRefused | یہ درخواست مکمل نہیں ہو سکی۔ | |

## Part 3 — questions only a native speaker can settle

1. **مطلوب vs ہدف** — the badges now say مطلوب ("requested") everywhere. Right call?
2. **EN-side drift (filed, not fixed):** EN still says "target" where UR says مطلوب. If you
   confirm مطلوب, the EN side becomes the one to change (a later pass — it re-renders pinned
   device proofs).
3. **آواز کی بلندی** for "volume" — natural, or would you prefer another term (e.g. والیوم)?
4. **The borrowed words** — سیٹنگز / مائیک / ٹرن / بلڈ / موڈ are deliberately kept as
   naturalized loans. Any that a driver would not use?
5. **The UNKNOWN driving posture** — «گاڑی چل رہی سمجھی جائے گی» ("will be treated as
   driving"): does this read as the safe, honest wording it is meant to be?

## Sign-off

When you return this sheet (marked deltas or "OK as reviewed"), the next rung applies every
delta, re-runs the resource guard + full JVM gate, re-measures the UR-chrome device floors in
the same device session, and records your sign-off in the ADR ledger — which closes the
ADR-049 native-review caveat for the whole surface.

## Addendum (2026-10-10) — strings added after the ADR-069 sign-off (NOT yet reviewed)

ADR-069 closed the native-review caveat for the strings reviewed on the sheet above. These were
added later (plan Phase 5, the simulated-data label; plus the analytics rung's unknown-code key)
and are **outside that sign-off** until marked here.

| Key | English | Urdu / Roman Urdu | Your mark |
|---|---|---|---|
| `shell_data_simulated` | SIMULATED DATA | مصنوعی ڈیٹا | |
| `shell_a11y_data_simulated` | Vehicle data is simulated. No value shown comes from a real vehicle, and controls change the simulation only. | گاڑی کا ڈیٹا مصنوعی ہے۔ دکھائی گئی کوئی قدر اصل گاڑی سے نہیں، اور کنٹرول صرف سمولیشن بدلتے ہیں۔ | (review note: "…اصل گاڑی سے نہیں…" may read elliptical) |
| `RegisterTexts.simulatedSuffix` (Urdu script, `AnalyticsRegisterTexts.kt`) | (Simulated data, not from a real vehicle.) | (یہ مصنوعی ڈیٹا ہے، اصل گاڑی کا نہیں۔) | |
| `RegisterTexts.simulatedSuffix` (Roman Urdu) | (Simulated data, not from a real vehicle.) | (Yeh simulated data hai, asli gaari ka nahi.) | |
| `analytics_unknown_code` (`ui-analytics/values-ur`) | Unknown code %1$s | نامعلوم کوڈ %1$s | |
| `shell_reply_sources` | Source: %1$s | ماخذ: %1$s | |
| `analytics_distance_km` | %1$s km | %1$s کلومیٹر | |
| `shell_nav_copilot` | Copilot | معاون | |
| ~~`shell_nav_vehicle`~~ (removed 2026-10-10, OBD-UI plan P3: split into Live / Diagnostics / Trips) | Vehicle | گاڑی | |
| `shell_nav_system` | System | سسٹم | |
| `shell_status_title` | System status | سسٹم کی حالت | |
| `shell_status_vehicle_platform` | Vehicle data: from the car | گاڑی کا ڈیٹا: گاڑی سے | |
| `shell_status_vehicle_simulated` | Vehicle data: simulated (demo build) | گاڑی کا ڈیٹا: مصنوعی (ڈیمو بلڈ) | |
| `shell_status_vehicle_connecting` | Vehicle: connecting… | گاڑی: رابطہ ہو رہا ہے… | |
| `shell_status_vehicle_not_connected` | Vehicle: not connected | گاڑی: رابطہ نہیں | |
| `shell_status_model_demo` | Language model: demo phrases only (no on-device model in this build) | زبان کا ماڈل: صرف نمونہ جملے (اس بلڈ میں آلے پر ماڈل نہیں) | |
| `shell_status_model_server` | Language model: local development server | زبان کا ماڈل: مقامی ڈیولپمنٹ سرور | |
| `shell_status_model_overridden` | Language model: test engine | زبان کا ماڈل: ٹیسٹ انجن | |
| `shell_status_model_ready` | Language model: on this device, ready | زبان کا ماڈل: اسی آلے پر، تیار | |
| `shell_status_model_not_loaded` | Language model: on this device, loads on first use | زبان کا ماڈل: اسی آلے پر، پہلی بار استعمال پر لوڈ ہوگا | |
| `shell_status_model_absent` | Language model: model file not installed | زبان کا ماڈل: ماڈل فائل انسٹال نہیں | |
| `shell_status_model_engine_absent` | Language model: engine not included in this build | زبان کا ماڈل: یہ انجن اس بلڈ میں شامل نہیں | |
| `shell_status_model_unavailable` | Language model: unavailable | زبان کا ماڈل: دستیاب نہیں | |
| `shell_status_knowledge` | Knowledge: %1$s sections, available offline | معلومات: %1$s حصے، آف لائن دستیاب | |
| `shell_status_knowledge_unavailable` | Knowledge: not loaded | معلومات: لوڈ نہیں | |
| `shell_vehicle_unavailable` | Vehicle data is not connected. | گاڑی کا ڈیٹا منسلک نہیں۔ | |
| `shell_status_vehicle_connected` | Vehicle: connected | گاڑی: منسلک | |
| `shell_reply_sources_separator` | "; " | "؛ " | |
| _OBD-UI plan P1–P4 (2026-10-10), `ui-analytics/values-ur` and `aaos-shell/values-ur`:_ | | | |
| `shell_nav_live` | Live | براہِ راست | |
| `shell_nav_diagnostics` | Diagnostics | تشخیص | |
| `shell_nav_trips` | Trips | سفر | |
| `analytics_status_live` | Live | براہِ راست | same word as `shell_nav_live`; confirm it reads as "live data" on a chip |
| `analytics_status_simulated` | Simulated | مصنوعی | |
| `analytics_status_current` | Current | موجودہ | |
| `analytics_status_stale` | Stale | پرانا | |
| `analytics_status_waiting` | Waiting | انتظار | matches `shell_a11y_state_confirmation` |
| `analytics_status_unavailable` | Unavailable | دستیاب نہیں | |
| `analytics_status_unsupported` | Not available to this app | اس ایپ کو دستیاب نہیں | |
| `analytics_gauges` | Gauges | گیجز | |
| `analytics_all_signals` | All signals | تمام سگنلز | |
| `analytics_glance` | At a glance | ایک نظر میں | |
| `analytics_gauge_beyond_scale` | Beyond the gauge scale | گیج کے پیمانے سے باہر | |
| `analytics_signals_summary` | %1$d of %2$d known signals available to this app | %2$d معلوم سگنلز میں سے %1$d اس ایپ کو دستیاب ہیں | |
| `analytics_recent_trips` | Recent trips | حالیہ سفر | |
| `analytics_trips_none` | No completed trips yet | ابھی کوئی مکمل سفر نہیں | |
| `analytics_speed_kph` | %1$s km/h | %1$s کلومیٹر فی گھنٹہ | |
| `analytics_diagnostics` | Diagnostic trouble codes | تشخیصی خرابی کوڈز | suggest خرابی کے تشخیصی کوڈز |
| `analytics_dtc_none` | No codes stored | کوئی کوڈ درج نہیں | was محفوظ (also reads "safe") |
| `analytics_dtc_not_available` | Diagnostic codes are not available from this vehicle interface. | اس گاڑی کے انٹرفیس سے تشخیصی کوڈز دستیاب نہیں۔ | |
| `analytics_dtc_no_source` | No diagnostics source is connected. | کوئی تشخیصی ذریعہ منسلک نہیں۔ | |
| `analytics_dtc_demo` | Demo code — not a real diagnosis | ڈیمو کوڈ — حقیقی تشخیص نہیں | |
| `analytics_dtc_system_powertrain` | Powertrain | پاور ٹرین | |
| `analytics_dtc_system_body` | Body | باڈی | |
| `analytics_dtc_system_chassis` | Chassis | چیسیس | matches `analytics_category_chassis` |
| `analytics_dtc_system_network` | Network | نیٹ ورک | |
| `analytics_dtc_manufacturer` | Manufacturer-specific | مینوفیکچرر کا مخصوص | suggest مینوفیکچرر کے لیے مخصوص |
| `analytics_dtc_generic` | Generic | عمومی | |
| `analytics_dtc_meaning_hint` | Code meanings are not included. Ask the copilot how a code is structured. | کوڈز کے معنی شامل نہیں۔ کوڈ کی ساخت کے بارے میں معاون سے پوچھیں۔ | |
| `analytics_list_separator` | ", " | "، " | |
| `analytics_dtc_kind` | %1$s · %2$s | %1$s · %2$s | |
| `analytics_trip_headline` | %1$s · %2$s | %1$s · %2$s | |
| `analytics_trip_score_line` | Driving score %1$s · %2$s | ڈرائیونگ اسکور %1$s · %2$s | |
| _Vehicle warnings (2026-10-11), `ui-analytics/values-ur`:_ | | | |
| `analytics_warnings` | Vehicle warnings | گاڑی کی وارننگز | |
| `analytics_warnings_no_signals` | This vehicle offers no warning signals to this app. | یہ گاڑی اس ایپ کو کوئی وارننگ سگنل فراہم نہیں کرتی۔ | |
| `analytics_warning_fuel_low` | Low-fuel warning | ایندھن کم ہونے کی وارننگ | |
| `analytics_warning_active` | Reported by the vehicle | گاڑی نے رپورٹ کی ہے | |
| `analytics_warning_clear` | Not reported | رپورٹ نہیں ہوئی | |
| `analytics_warning_unknown` | No current value | کوئی موجودہ قدر نہیں | |
| _Dashboard features (2026-10-11), `ui-analytics/values-ur` + `aaos-shell/values-ur`:_ | | | |
| `analytics_detail_back` | Back to all signals | تمام سگنلز پر واپس | |
| `analytics_detail_source_platform` | Source: the car's vehicle property service | ماخذ: گاڑی کی وہیکل پراپرٹی سروس | |
| `analytics_detail_source_simulated` | Source: the built-in drive simulator (demo data) | ماخذ: بلٹ اِن ڈرائیو سمیولیٹر (ڈیمو ڈیٹا) | |
| `analytics_detail_source_undeclared` | Source: not stated by this build | ماخذ: اس بلڈ نے نہیں بتایا | |
| `analytics_detail_window` | Last 5 minutes — min %1$s · average %2$s · max %3$s · readings: %4$d | آخری 5 منٹ — کم از کم %1$s · اوسط %2$s · زیادہ سے زیادہ %3$s · ریڈنگز: %4$d | |
| `analytics_detail_window_none` | No 5-minute history recorded for this signal yet. | اس سگنل کی ابھی 5 منٹ کی تاریخ ریکارڈ نہیں ہوئی۔ | |
| `analytics_report_title` | Health report | صحت کی رپورٹ | |
| `analytics_report_attention` | Needs attention | توجہ درکار ہے | |
| `analytics_report_review` | Some items need a look | کچھ چیزیں دیکھنے کی ضرورت ہے | |
| `analytics_report_nothing` | Nothing reported | کچھ رپورٹ نہیں ہوا | |
| `analytics_report_warnings_none_offered` | Vehicle warnings: none offered to this app | گاڑی کی وارننگز: اس ایپ کو کوئی فراہم نہیں | |
| `analytics_report_warnings` | Vehicle warnings reported: %1$d · warning signals offered: %2$d | رپورٹ شدہ گاڑی کی وارننگز: %1$d · فراہم کردہ وارننگ سگنلز: %2$d | |
| `analytics_report_codes` | Stored codes: %1$d | محفوظ کوڈز: %1$d | |
| `analytics_report_codes_unavailable` | Stored codes: not available from this vehicle interface | محفوظ کوڈز: اس گاڑی کے انٹرفیس سے دستیاب نہیں | |
| `analytics_report_signals` | Signals — current: %1$d · stale: %2$d · no value: %3$d | سگنلز — موجودہ: %1$d · پرانے: %2$d · بغیر قدر: %3$d | |
| `analytics_report_services` | Your services — overdue: %1$d · due soon: %2$d | آپ کی سروسز — تاخیر شدہ: %1$d · جلد واجب: %2$d | |
| `analytics_report_scope` | This report covers only what the car offers this app and your own service schedule. It is not a mechanical inspection. | یہ رپورٹ صرف اس پر مشتمل ہے جو گاڑی اس ایپ کو فراہم کرتی ہے اور آپ کا اپنا سروس شیڈول۔ یہ مکینیکل معائنہ نہیں ہے۔ | |
| `analytics_totals_header` | Trip computer | ٹرپ کمپیوٹر | |
| `analytics_totals_title` | Recorded trips: %1$d | ریکارڈ شدہ سفر: %1$d | |
| `analytics_totals_distance` | Total distance: %1$s km · trips with a distance: %2$d | کل فاصلہ: %1$s کلومیٹر · فاصلے والے سفر: %2$d | |
| `analytics_totals_distance_none` | Total distance: no trip distance recorded yet | کل فاصلہ: ابھی کسی سفر کا فاصلہ ریکارڈ نہیں ہوا | |
| `analytics_totals_time` | Total driving time: %1$s | کل ڈرائیونگ وقت: %1$s | |
| `analytics_totals_idle` | Total idle time: %1$s | کل آئیڈل وقت: %1$s | |
| `analytics_totals_score` | Average driving score: %1$s · scored trips: %2$d of %3$d | اوسط ڈرائیونگ اسکور: %1$s · اسکور شدہ سفر: %3$d میں سے %2$d | |
| `analytics_totals_score_none` | Average driving score: no scored trip yet | اوسط ڈرائیونگ اسکور: ابھی کوئی اسکور شدہ سفر نہیں | |
| `analytics_service_problem` | Service schedule problem: %1$s | سروس شیڈول کا مسئلہ: %1$s | |
| `analytics_service_odometer` | Current odometer from the car: %1$s km | گاڑی سے موجودہ اوڈومیٹر: %1$s کلومیٹر | |
| `analytics_service_odometer_none` | The car offers no current odometer reading, so distance-based items cannot be judged. | گاڑی موجودہ اوڈومیٹر ریڈنگ فراہم نہیں کرتی، اس لیے فاصلے پر مبنی آئٹمز کا اندازہ نہیں لگایا جا سکتا۔ | |
| `analytics_service_schedule` | Your service schedule | آپ کا سروس شیڈول | |
| `analytics_service_empty` | No service items yet. Add one below. | ابھی کوئی سروس آئٹم نہیں۔ نیچے شامل کریں۔ | |
| `analytics_service_own_intervals` | Intervals are the ones you enter. AuroCopilot has no manufacturer service schedule — check your owner's manual. | وقفے وہی ہیں جو آپ درج کرتے ہیں۔ AuroCopilot کے پاس مینوفیکچرر کا سروس شیڈول نہیں — اپنی گاڑی کا مینول دیکھیں۔ | |
| `analytics_service_history` | Service history | سروس کی تاریخ | |
| `analytics_service_history_empty` | No services logged yet. | ابھی کوئی سروس درج نہیں ہوئی۔ | |
| `analytics_service_record_km` | %1$s — %2$s at %3$s km | %1$s — %2$s، %3$s کلومیٹر پر | |
| `analytics_service_record` | %1$s — %2$s | %1$s — %2$s | |
| `analytics_service_overdue` | Overdue | تاخیر شدہ | |
| `analytics_service_due_soon` | Due soon | جلد واجب | |
| `analytics_service_ok` | Not due yet | ابھی واجب نہیں | |
| `analytics_service_unknown` | Cannot be judged yet | ابھی اندازہ نہیں لگایا جا سکتا | |
| `analytics_service_km_left` | Distance left: %1$s km | باقی فاصلہ: %1$s کلومیٹر | |
| `analytics_service_km_over` | Distance over: %1$s km | زائد فاصلہ: %1$s کلومیٹر | |
| `analytics_service_km_unknown` | Distance unknown — needs a current odometer reading and the odometer at the last service. | فاصلہ نامعلوم — موجودہ اوڈومیٹر ریڈنگ اور پچھلی سروس کے وقت کا اوڈومیٹر درکار ہے۔ | |
| `analytics_service_days_left` | Days left: %1$d | باقی دن: %1$d | |
| `analytics_service_days_over` | Days over: %1$d | زائد دن: %1$d | |
| `analytics_service_last` | Last service: %1$s | پچھلی سروس: %1$s | |
| `analytics_service_mark_done` | Mark done today | آج مکمل درج کریں | |
| `analytics_service_delete` | Remove | ہٹائیں | |
| `analytics_service_add_title` | Add a service item | سروس آئٹم شامل کریں | |
| `analytics_service_field_name` | Name, e.g. Oil change | نام، مثلاً تیل کی تبدیلی | |
| `analytics_service_field_km` | Every km | ہر کلومیٹر | |
| `analytics_service_field_months` | Every months | ہر مہینے | |
| `analytics_service_field_last_km` | Odometer at last service (km) | پچھلی سروس پر اوڈومیٹر (کلومیٹر) | |
| `analytics_service_add` | Add item | آئٹم شامل کریں | |
| `analytics_service_error_name` | Enter a name. | نام درج کریں۔ | |
| `analytics_service_error_name_long` | The name is too long (60 characters at most). | نام بہت لمبا ہے (زیادہ سے زیادہ 60 حروف)۔ | |
| `analytics_service_error_interval` | Enter a distance interval, a time interval, or both. | فاصلے کا وقفہ، وقت کا وقفہ، یا دونوں درج کریں۔ | |
| `analytics_service_error_km` | Enter the distance interval as a positive number of km. | فاصلے کا وقفہ کلومیٹر میں مثبت عدد کے طور پر درج کریں۔ | |
| `analytics_service_error_months` | Enter the time interval as a whole number of months (1 to 120). | وقت کا وقفہ مہینوں کے پورے عدد میں درج کریں (1 سے 120)۔ | |
| `analytics_service_error_last_km` | Enter the odometer as a number of km, or leave it empty. | اوڈومیٹر کلومیٹر میں عدد کے طور پر درج کریں، یا خالی چھوڑ دیں۔ | |
| `shell_nav_service` | Service | سروس | |
| `shell_service_unavailable` | The service schedule is not available in this session. | اس سیشن میں سروس شیڈول دستیاب نہیں۔ | |
| `analytics_report_service_due` | A service of yours is overdue | آپ کی ایک سروس میں تاخیر ہو گئی ہے | |
| `analytics_service_form_locked` | Adding service items is available while parked. | سروس آئٹمز گاڑی کھڑی ہونے پر شامل کیے جا سکتے ہیں۔ | |
| _Favourites and trip trends (2026-10-11), `ui-analytics/values-ur`:_ | | | |
| `analytics_pinned` | Pinned signals | پن کیے گئے سگنلز | |
| `analytics_pinned_absent` | Pinned but not available to this app: %1$d | پن کیے گئے مگر اس ایپ کو دستیاب نہیں: %1$d | |
| `analytics_pin` | Pin to the top of Live | براہِ راست اسکرین کے اوپر پن کریں | |
| `analytics_unpin` | Unpin | پن ہٹائیں | |
| `analytics_pin_too_many` | Pinned signals are full (maximum: %1$d). Unpin one first. | پن کیے گئے سگنلز مکمل ہیں (زیادہ سے زیادہ: %1$d)۔ پہلے ایک کا پن ہٹائیں۔ | |
| `analytics_pin_save_failed` | The pin could not be saved (%1$s). | پن محفوظ نہیں ہو سکا (%1$s)۔ | |
| `analytics_pin_load_problem` | Pinned signals could not be loaded: %1$s | پن کیے گئے سگنلز لوڈ نہیں ہو سکے: %1$s | |
| `analytics_trend_header` | Trip trends | سفر کے رجحانات | |
| `analytics_trend_score` | Score | اسکور | |
| `analytics_trend_distance` | Distance | فاصلہ | |
| `analytics_trend_fuel` | Fuel use | ایندھن کا استعمال | |
| `analytics_trend_energy` | Energy use | توانائی کا استعمال | |
| `analytics_trend_no_trips` | No completed trips recorded yet. | ابھی کوئی مکمل سفر ریکارڈ نہیں ہوا۔ | |
| `analytics_trend_axis` | Oldest trip on the left, newest on the right. A grey mark at the baseline means the trip has no value; a coloured line at the baseline means zero. | سب سے پرانا سفر بائیں طرف، تازہ ترین دائیں طرف۔ بنیادی لکیر پر سرمئی نشان کا مطلب ہے کہ اس سفر کی کوئی قدر نہیں؛ رنگین لکیر کا مطلب صفر ہے۔ | |
| `analytics_trend_range` | Lowest %1$s · highest %2$s · latest %3$s | کم ترین %1$s · زیادہ ترین %2$s · تازہ ترین %3$s | |
| `analytics_trend_coverage` | Trips with this figure: %1$d of %2$d | اس اعداد والے سفر: %2$d میں سے %1$d | |
| `analytics_trip_detail_back` | Back to trips | سفروں پر واپس | |
| `analytics_trip_detail_started` | Started %1$s | شروع %1$s | |
| `analytics_trip_detail_title` | Trip details | سفر کی تفصیلات | |
| `analytics_trend_no_value` | no value | کوئی قدر نہیں | |
| `analytics_trend_a11y` | %1$s per trip, oldest first: %2$s | ہر سفر کا %1$s، پرانے سے نئے: %2$s | |
| `analytics_unit_km` | km | کلومیٹر | |
| `analytics_unit_l_per_100km` | L/100km | لیٹر/100 کلومیٹر | |
| `analytics_unit_wh_per_km` | Wh/km | واٹ آور/کلومیٹر | |
| `analytics_store_unreadable` | the saved file could not be read; it is kept as a backup when you next save | محفوظ فائل پڑھی نہیں جا سکی؛ اگلی بار محفوظ کرنے پر اسے بیک اپ کے طور پر رکھا جائے گا | |
| `analytics_store_unsupported_version` | the saved file is from a different app version and was not read | محفوظ فائل ایپ کے کسی دوسرے ورژن کی ہے اور پڑھی نہیں گئی | |
| `analytics_store_entries_skipped` | some saved entries could not be read and were skipped | کچھ محفوظ اندراجات پڑھے نہیں جا سکے اور چھوڑ دیے گئے | |
| `analytics_service_save_failed` | The change could not be saved (%1$s). | تبدیلی محفوظ نہیں ہو سکی (%1$s)۔ | |
| `analytics_trips_parked_only` | Trip history is available while parked. | سفر کی تاریخ گاڑی کھڑی ہونے پر دستیاب ہے۔ | |
| `analytics_trips_file_unreadable` | the saved trips could not be read; the file is kept as a backup when the next trip is saved | محفوظ سفر پڑھے نہیں جا سکے؛ اگلا سفر محفوظ ہونے پر فائل بیک اپ کے طور پر رکھی جائے گی | |
| `analytics_trips_file_unsupported` | the saved trips are from a different app version and were not read | محفوظ سفر ایپ کے کسی دوسرے ورژن کے ہیں اور پڑھے نہیں گئے | |
| `analytics_trips_file_skipped` | some saved trips could not be read and were skipped | کچھ محفوظ سفر پڑھے نہیں جا سکے اور چھوڑ دیے گئے | |
| `analytics_trips_file_save_failed` | the last completed trip could not be saved | آخری مکمل سفر محفوظ نہیں ہو سکا | |
| `analytics_trips_file_problem` | the saved trips have a problem | محفوظ سفروں میں مسئلہ ہے | |
| _Fuel, range, oil and ignition labels (2026-10-12), `ui-analytics/values-ur`:_ | | | |
| `analytics_metric_range` | Range | باقی فاصلہ | |
| `analytics_metric_engine_oil_level` | Engine oil level | انجن آئل کی سطح | |
| `analytics_metric_fuel_rate` | Fuel use rate | ایندھن کے استعمال کی شرح | |
| `analytics_ignition_undefined` | Undefined | غیر متعین | |
| `analytics_ignition_lock` | Locked | لاک | |
| `analytics_ignition_off` | Off | بند | |
| `analytics_ignition_acc` | Accessory | ایکسیسری | |
| `analytics_ignition_on` | On | آن | |
| `analytics_ignition_start` | Starting | اسٹارٹ ہو رہا ہے | |
| `analytics_oil_critically_low` | Critically low | انتہائی کم | |
| `analytics_oil_low` | Low | کم | |
| `analytics_oil_normal` | Normal | معمول کے مطابق | |
| `analytics_oil_high` | High | زیادہ | |
| `analytics_oil_error` | Sensor error | سینسر کی خرابی | |
| `analytics_metric_gear` | Gear | گیئر | |
| `analytics_metric_ignition` | Ignition | اگنیشن | |
| `analytics_warning_oil_low` | Low engine oil | انجن آئل کم | |
| _Narrator code words (2026-10-12), `agent-analytics/AnalyticsRegisterTexts.kt`:_ | | | |
| narrator ignitionStates (romanUr / urScript) | undefined, locked, off, accessory, on, starting | ghair mutayyan, lock, band, accessory, on, start ho raha hai / غیر متعین، لاک، بند، ایکسیسری، آن، اسٹارٹ ہو رہا ہے | |
| narrator oilLevels (romanUr / urScript) | critically low, low, normal, high, a sensor error | intehai kam, kam, theek, zyada, sensor ki kharabi / انتہائی کم، کم، معمول کے مطابق، زیادہ، سینسر کی خرابی | |
| narrator unrecognisedCode (romanUr / urScript) | an unrecognised code {code} | na-maloom code {code} / نامعلوم کوڈ {code} | |
| _Voice rung (2026-10-17, ADR-088), `aaos-shell/values-ur` — not native-reviewed:_ | | | |
| `shell_mic_recognition_failed` | MIC — voice recognition is not available right now. Type your request instead. | مائیک — آواز کی شناخت ابھی دستیاب نہیں۔ اپنی درخواست ٹائپ کریں۔ | |
| _Drivers, activity, data and privacy (2026-10-17, ADR-089), `ui-analytics/values-ur` — not native-reviewed:_ | | | |
| `analytics_activity_title` | Activity | سرگرمی | |
| `analytics_activity_privacy` | Only what happened is kept, never what was said. Stored on this device only. | صرف یہ محفوظ ہوتا ہے کہ کیا ہوا، یہ کبھی نہیں کہ کیا کہا گیا۔ صرف اسی ڈیوائس پر محفوظ۔ | |
| `analytics_activity_empty` | No activity recorded yet. | ابھی کوئی سرگرمی درج نہیں۔ | |
| `analytics_activity_filter_all` | Everyone | سب | |
| `analytics_activity_unattributed` | No driver | کوئی ڈرائیور نہیں | |
| `analytics_activity_count` | Entries: %1$d | اندراجات: %1$d | |
| `analytics_activity_problem` | Activity log problem: %1$s | سرگرمی کے ریکارڈ میں مسئلہ: %1$s | |
| `analytics_activity_save_failed` | Activity could not be saved (%1$s). | سرگرمی محفوظ نہیں ہو سکی (%1$s)۔ | |
| `analytics_activity_kind_voice` | Voice request | آواز سے درخواست | |
| `analytics_activity_kind_text` | Typed request | لکھی ہوئی درخواست | |
| `analytics_activity_kind_trip` | Trip recorded | سفر درج ہوا | |
| `analytics_activity_kind_driver` | Driver switched | ڈرائیور تبدیل ہوا | |
| `analytics_activity_kind_pruned` | Old data removed (retention) | پرانا ڈیٹا ہٹایا گیا (مدت کے مطابق) | |
| `analytics_activity_kind_erased` | Data erased | ڈیٹا مٹا دیا گیا | |
| `analytics_activity_outcome_verified` | done and verified | مکمل اور تصدیق شدہ | |
| `analytics_activity_outcome_unverified` | ran, not confirmed | چلایا گیا، تصدیق نہیں ہوئی | |
| `analytics_activity_outcome_denied` | not allowed | اجازت نہیں | |
| `analytics_activity_outcome_answered` | answered | جواب دیا گیا | |
| `analytics_activity_outcome_confirm` | waiting for your confirmation | آپ کی تصدیق کا انتظار | |
| `analytics_activity_outcome_not_handled` | not handled | انجام نہیں دیا گیا | |
| `analytics_activity_subject_temperature` | Climate temperature | اے سی کا درجہ حرارت | |
| `analytics_activity_subject_hvac_power` | Climate on/off | اے سی آن/بند | |
| `analytics_activity_subject_fan` | Fan speed | پنکھے کی رفتار | |
| `analytics_activity_subject_volume` | Volume | آواز کی بلندی | |
| `analytics_activity_subject_state` | Vehicle state | گاڑی کی حالت | |
| `analytics_activity_subject_capabilities` | Vehicle features | گاڑی کی خصوصیات | |
| `analytics_activity_subject_hvac_state` | Climate state | اے سی کی حالت | |
| `analytics_activity_subject_audio_state` | Audio state | آڈیو کی حالت | |
| `analytics_activity_subject_analytics` | Trip and driving data | سفر اور ڈرائیونگ کا ڈیٹا | |
| `analytics_activity_subject_knowledge` | Knowledge answer | معلوماتی جواب | |
| `analytics_drivers_title` | Drivers | ڈرائیور | |
| `analytics_drivers_intro` | Profiles live on this device only. A profile sets the language; it never changes what the car is allowed to do. | پروفائل صرف اسی ڈیوائس پر رہتے ہیں۔ پروفائل زبان طے کرتا ہے؛ یہ کبھی نہیں بدلتا کہ گاڑی کو کیا کرنے کی اجازت ہے۔ | |
| `analytics_drivers_empty` | No driver profiles yet. Add one below. | ابھی کوئی ڈرائیور پروفائل نہیں۔ نیچے شامل کریں۔ | |
| `analytics_drivers_active` | Driving now | اب چلا رہے ہیں | |
| `analytics_drivers_select` | Switch to this driver | اس ڈرائیور پر جائیں | |
| `analytics_drivers_delete` | Delete profile | پروفائل حذف کریں | |
| `analytics_drivers_delete_note` | Deleting a profile also erases its activity. | پروفائل حذف کرنے سے اس کی سرگرمی بھی مٹ جاتی ہے۔ | |
| `analytics_drivers_add_title` | Add a driver | ڈرائیور شامل کریں | |
| `analytics_drivers_field_name` | Name | نام | |
| `analytics_drivers_language_en` | English | English | |
| `analytics_drivers_language_ur` | اردو | اردو | |
| `analytics_drivers_add` | Add driver | ڈرائیور شامل کریں | |
| `analytics_drivers_form_locked` | Adding and switching drivers is available while parked. | ڈرائیور شامل کرنا اور بدلنا گاڑی کھڑی ہونے پر دستیاب ہے۔ | |
| `analytics_drivers_refused_blank` | Enter a name. | نام درج کریں۔ | |
| `analytics_drivers_refused_long` | Use 30 characters or fewer. | 30 یا اس سے کم حروف استعمال کریں۔ | |
| `analytics_drivers_refused_taken` | A driver with this name already exists. | اس نام کا ڈرائیور پہلے سے موجود ہے۔ | |
| `analytics_drivers_refused_full` | This car already has the maximum of 8 drivers. | اس گاڑی میں پہلے ہی زیادہ سے زیادہ 8 ڈرائیور ہیں۔ | |
| `analytics_drivers_refused_unknown` | That driver no longer exists. | یہ ڈرائیور اب موجود نہیں۔ | |
| `analytics_drivers_problem` | Driver profiles problem: %1$s | ڈرائیور پروفائلز میں مسئلہ: %1$s | |
| `analytics_drivers_save_failed` | Driver profiles could not be saved (%1$s). | ڈرائیور پروفائلز محفوظ نہیں ہو سکے (%1$s)۔ | |
| `analytics_data_title` | Data and privacy | ڈیٹا اور رازداری | |
| `analytics_data_local` | Everything is stored on this device. Nothing is sent to the cloud. | سب کچھ اسی ڈیوائس پر محفوظ ہے۔ کچھ بھی کلاؤڈ پر نہیں بھیجا جاتا۔ | |
| `analytics_data_keep_trips` | Keep trips for | سفر اتنی دیر رکھیں | |
| `analytics_data_keep_activity` | Keep activity for | سرگرمی اتنی دیر رکھیں | |
| `analytics_data_keep_conversation` | Keep saved conversations for | محفوظ گفتگو اتنی دیر رکھیں | |
| `analytics_data_days` | %1$d days | %1$d دن | |
| `analytics_data_last_sweep` | Last cleanup removed: trips %1$d, activity %2$d, conversation turns %3$d. | آخری صفائی میں ہٹایا گیا: سفر %1$d، سرگرمی %2$d، گفتگو کے حصے %3$d۔ | |
| `analytics_data_last_sweep_none` | No cleanup has run yet since the app started. | ایپ شروع ہونے کے بعد ابھی کوئی صفائی نہیں ہوئی۔ | |
| `analytics_data_sweep_failed` | Cleanup could not reach every store (%1$s). | صفائی ہر ذخیرے تک نہیں پہنچ سکی (%1$s)۔ | |
| `analytics_data_paused` | Retention settings could not be read, so nothing is being removed. Choose your settings again. | مدت کی ترتیبات پڑھی نہیں جا سکیں، اس لیے کچھ نہیں ہٹایا جا رہا۔ اپنی ترتیبات دوبارہ منتخب کریں۔ | |
| `analytics_data_save_failed` | Retention settings could not be saved (%1$s). | مدت کی ترتیبات محفوظ نہیں ہو سکیں (%1$s)۔ | |
| `analytics_data_erase_trips` | Erase trip history | سفر کی تاریخ مٹائیں | |
| `analytics_data_erase_activity` | Erase activity | سرگرمی مٹائیں | |
| `analytics_data_erased` | Erased: %1$d | مٹائے گئے: %1$d | |
| _Shell rail (2026-10-17, ADR-089), `aaos-shell/values-ur` — not native-reviewed:_ | | | |
| `shell_nav_activity` | Activity | سرگرمی | |
| `shell_nav_drivers` | Drivers | ڈرائیور | |
| `shell_profiles_unavailable` | Driver profiles and activity are not available in this session. | اس سیشن میں ڈرائیور پروفائل اور سرگرمی دستیاب نہیں۔ | |
| `analytics_activity_outcome_verified_close` | done, close to what you asked (verified) | ہو گیا، آپ کی درخواست کے قریب (تصدیق شدہ) | |
| _Home overview (2026-10-17, ADR-090), `ui-analytics/values-ur` — not native-reviewed:_ | | | |
| `analytics_home_at_a_glance` | At a glance | ایک نظر میں | |
| `analytics_home_warnings` | Vehicle warnings | گاڑی کی وارننگز | |
| `analytics_home_warnings_none_offered` | This car offers this app no warning signals. | یہ گاڑی اس ایپ کو کوئی وارننگ سگنل نہیں دیتی۔ | |
| `analytics_home_warnings_reported` | Warnings reported by the vehicle: %1$d | گاڑی کی بتائی ہوئی وارننگز: %1$d | |
| `analytics_home_warnings_unknown` | Nothing reported, but some warning signals have no current value. | کچھ رپورٹ نہیں ہوا، مگر کچھ وارننگ سگنلز کی موجودہ قدر نہیں ہے۔ | |
| `analytics_home_warnings_nothing` | Nothing reported by the vehicle. | گاڑی نے کچھ رپورٹ نہیں کیا۔ | |
| `analytics_home_trip` | Trip | سفر | |
| `analytics_home_trip_none` | No trip recorded yet. | ابھی کوئی سفر درج نہیں ہوا۔ | |
| `analytics_home_activity` | Recent activity | حالیہ سرگرمی | |
| `analytics_home_activity_none` | Nothing yet. | ابھی کچھ نہیں۔ | |
| `analytics_home_open_live` | See all signals | تمام سگنل دیکھیں | |
| `analytics_home_open_diagnostics` | See diagnostics | تشخیص دیکھیں | |
| `analytics_home_open_trips` | See all trips | تمام سفر دیکھیں | |
| `analytics_home_open_activity` | See all activity | تمام سرگرمی دیکھیں | |
| `analytics_home_driver` | Driver: %1$s | ڈرائیور: %1$s | |
| `analytics_home_no_driver` | No driver selected | کوئی ڈرائیور منتخب نہیں | |
| `shell_nav_home` (ADR-090) | Home | جائزہ | |
| _OBD-II adapter (2026-10-17, ADR-091), `ui-analytics/values-ur` — not native-reviewed:_ | | | |
| `analytics_detail_source_obd` | Read from the car's OBD-II port through your adapter | آپ کے اڈاپٹر کے ذریعے گاڑی کے OBD-II پورٹ سے پڑھا گیا | |
| `analytics_dtc_obd_unreachable` | Your OBD-II adapter could not be reached. Check that it is plugged in and the car is on. | آپ کے OBD-II اڈاپٹر تک رسائی نہیں ہو سکی۔ دیکھیں کہ یہ لگا ہوا ہے اور گاڑی آن ہے۔ | |
| `analytics_dtc_obd_permission` | Allow Bluetooth so AuroCopilot can read codes from your adapter. | بلوٹوتھ کی اجازت دیں تاکہ AuroCopilot آپ کے اڈاپٹر سے کوڈ پڑھ سکے۔ | |
| `analytics_dtc_obd_no_response` | The car did not answer the code request. This does not mean no codes are stored. | گاڑی نے کوڈ کی درخواست کا جواب نہیں دیا۔ اس کا مطلب یہ نہیں کہ کوئی کوڈ محفوظ نہیں۔ | |
| `analytics_dtc_obd_unreadable` | The adapter's reply could not be read, so no codes are shown. | اڈاپٹر کا جواب پڑھا نہیں جا سکا، اس لیے کوئی کوڈ نہیں دکھایا گیا۔ | |
| `analytics_obd_title` | OBD-II adapter | OBD-II اڈاپٹر | |
| `analytics_obd_read_only` | Read-only: AuroCopilot reads stored codes and never clears them. | صرف پڑھنے کے لیے: AuroCopilot محفوظ کوڈ پڑھتا ہے اور انہیں کبھی صاف نہیں کرتا۔ | |
| `analytics_obd_bluetooth_unavailable` | This head unit has no Bluetooth available to the app. | اس ہیڈ یونٹ پر ایپ کے لیے بلوٹوتھ دستیاب نہیں۔ | |
| `analytics_obd_permission` | Bluetooth is needed to talk to an OBD-II adapter. | OBD-II اڈاپٹر سے بات کرنے کے لیے بلوٹوتھ ضروری ہے۔ | |
| `analytics_obd_allow` | Allow Bluetooth | بلوٹوتھ کی اجازت دیں | |
| `analytics_obd_choose` | Choose your adapter from the paired devices: | جوڑے گئے آلات میں سے اپنا اڈاپٹر چنیں: | |
| `analytics_obd_none_paired` | No paired devices. Pair your adapter in the car's Bluetooth settings first. | کوئی جوڑا گیا آلہ نہیں۔ پہلے گاڑی کی بلوٹوتھ ترتیبات میں اپنا اڈاپٹر جوڑیں۔ | |
| `analytics_obd_use` | Use this adapter | یہ اڈاپٹر استعمال کریں | |
| `analytics_obd_using` | Using: %1$s | استعمال میں: %1$s | |
| `analytics_obd_read_now` | Read codes now | ابھی کوڈ پڑھیں | |
| `analytics_obd_reading` | Reading codes… | کوڈ پڑھے جا رہے ہیں… | |
| `analytics_obd_forget` | Stop using this adapter | یہ اڈاپٹر استعمال کرنا بند کریں | |
| `analytics_obd_parked_only` | The adapter can be set up and read while parked. | اڈاپٹر گاڑی کھڑی ہونے پر ترتیب دیا اور پڑھا جا سکتا ہے۔ | |
| _OBD-II permanent denial (2026-10-17, ADR-091), `ui-analytics/values-ur` — not native-reviewed:_ | | | |
| `analytics_obd_permission_blocked` | Bluetooth was not allowed. Allow it for AuroCopilot in the app's system settings. | بلوٹوتھ کی اجازت نہیں دی گئی۔ ایپ کی سسٹم ترتیبات میں AuroCopilot کے لیے اجازت دیں۔ | |
| `analytics_obd_open_settings` | Open app settings | ایپ کی ترتیبات کھولیں | |
| _Number words folded to digits by `TextNormalizer` v2 (ADR-094, 2026-10-22), `agent/language/TextNormalizer.kt` — a WRONG entry here sets a wrong value on the car, so each row needs a native check. Roman-Urdu spellings are in the same file. Deliberately absent (also everyday words): دو (2, the verb), ایک (1, the article in "ایک بار"), نو (9, "no"), بیس (20, "bass"), اسی (80, "isi"), سو (100, "so"/sleep)._ | | | |
| number word (0) | 0 | صفر | |
| number word (3) | 3 | تین | |
| number word (4) | 4 | چار | |
| number word (5) | 5 | پانچ | |
| number word (6) | 6 | چھ / چھے | |
| number word (7) | 7 | سات | |
| number word (8) | 8 | آٹھ | |
| number word (10) | 10 | دس | |
| number word (11) | 11 | گیارہ | |
| number word (12) | 12 | بارہ | |
| number word (13) | 13 | تیرہ | |
| number word (14) | 14 | چودہ | |
| number word (15) | 15 | پندرہ | |
| number word (16) | 16 | سولہ | |
| number word (17) | 17 | سترہ | |
| number word (18) | 18 | اٹھارہ | |
| number word (19) | 19 | انیس | |
| number word (21) | 21 | اکیس | |
| number word (22) | 22 | بائیس | |
| number word (23) | 23 | تیئیس / تئیس | |
| number word (24) | 24 | چوبیس | |
| number word (25) | 25 | پچیس | |
| number word (26) | 26 | چھبیس | |
| number word (27) | 27 | ستائیس | |
| number word (28) | 28 | اٹھائیس | |
| number word (29) | 29 | انتیس | |
| number word (30) | 30 | تیس | |
| number word (40) | 40 | چالیس | |
| number word (50) | 50 | پچاس | |
| number word (60) | 60 | ساٹھ | |
| number word (70) | 70 | ستر | |
| number word (90) | 90 | نوے | |

_Reference verification of the number words (ADR-096, 2026-10-22): every Urdu-script entry above was cross-checked against three published references — Wikiversity "Urdu Numbers" (https://en.wikiversity.org/wiki/Urdu_Numbers), Ling "Urdu numbers" (https://ling-app.com/blog/urdu-numbers/) and the Rekhta dictionary (https://www.rekhtadictionary.com/meaning-of-chhabbiis). All three agree on the value of every word. Spelling variants they attest were added: چھببیس (26, both tables) beside Rekhta's چھبیس; Roman sifr, giarah/giara, taees/tayees, sataees, unnatees, navvay/navve. Diacritized forms (چَھّبِیس) now match. This is a reference check, NOT a native human review — the rows still want a native tick._

### Addendum (ADR-099, 2026-10-22)

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `shell_status_vehicle_obd` | گاڑی کا ڈیٹا: OBD-II اڈاپٹر سے | Vehicle data: from the OBD-II adapter | ☐ |

### Addendum (ADR-122, ADR-125, ADR-126, 2026-11-01)

Replies, and the word lists that decide whether a write may run. Not native-reviewed.

| Key | Urdu / Roman Urdu | English | Native tick |
|---|---|---|---|
| `VALUE_QUESTIONS` fan | پنکھا کس نمبر پر کروں؟ ایسے کہیے: fan speed 3 کر دو۔ / Pankha kis number par karun? Aise kahiye: "fan speed 3 kar do". | What number should the fan be? | |
| `VALUE_QUESTIONS` temperature | درجہ حرارت کس نمبر پر کروں؟ ایسے کہیے: درجہ حرارت 22 کر دو۔ / Temperature kis number par karun? Aise kahiye: "temperature 22 kar do". | What number should the temperature be? | |
| `VALUE_QUESTIONS` volume | آواز کس نمبر پر کروں؟ ایسے کہیے: آواز 30 کر دو۔ / Volume kis number par karun? Aise kahiye: "volume 30 kar do". | What number should the volume be? | |
| `NOTHING_CHANGED` | میں نے کچھ نہیں بدلا۔ تبدیلی کے لیے ایسے کہیے: fan speed 3 کر دو۔ / Maine kuch nahi badla. Tabdeeli ke liye aise kahiye: "fan speed 3 kar do". | I didn't change anything. | |
| number spellings | che, cheh, unnis, ikkis, chobis, chaubis, pachis, untis, tis, saath, assi, sau; اٹھارا, بائس, ستائس, اٹھائس; ون, ٹو, تھری, فور, فائیو, سکس, سیون | each grounds only its own value | |
| heard number | بائیز | 22, as whisper wrote it | |
| relative words | tez, ahista, halka, halki, halke, dheema, dheemi, dheere, kam, zyada, ziyada, barha, badha, ghata, upar, uper, oopar, neeche, neechay, niche, pura, puri; تیز, آہستہ, ہلکا, ہلکی, ہلکے, دھیما, دھیمی, دھیرے, کم, زیادہ, بڑھا, گھٹا, اوپر, نیچے, پورا, پوری, آدھا, آدھی, درمیانی, فل, اپ, ہائی, میڈیم, سلو, فاسٹ | license the model to choose | |
| off words | band, bandh, bund, khamosh; آف, بند, خاموش, میوٹ, روک | value 0 only | |
| negations and conditions | mat, na, nahi, nahin, nhi, agar; مت, نہ, نہیں, اگر | write nothing | |
| delays and counts | baad, der, minat, ghanta, ghante, baar, bar, dafa, martaba; بعد, دیر, منٹ, سیکنڈ, گھنٹہ, گھنٹے, بار, دفعہ, مرتبہ | write nothing | |
| question words | kya, kia, kitna, kaisa, kaise, kyun, kab, kahan, kaun, konsa; کیا, کتنا, کیسا, کیسے, کیوں, کب, کہاں, کون, کونسا | write nothing, unless polite | |

### Addendum (ADR-128, your car, 2026-11-02)

Every string the card adds (35). Not native-reviewed. The custody line says "کلید" for "key": please check it.

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `analytics_car_compare` | ناپی گئی کھپت والا آخری سفر: %1$s لیٹر فی 100 کلومیٹر۔ آپ کے درج کردہ عدد کے مقابلے میں: %2$s لیٹر فی 100 کلومیٹر۔ | Last trip with measured fuel use: %1$s L/100 km. Compared with the figure you entered: %2$s L/100 km. | |
| `analytics_car_compare_no_trip` | آپ کے درج کردہ عدد سے موازنے کے لیے فیول کی کوئی ناپی گئی کھپت نہیں۔ | No measured fuel use to compare with the figure you entered. | |
| `analytics_car_consumption` | حوالہ کھپت، آپ کا عدد: %1$s لیٹر فی 100 کلومیٹر | Reference consumption, your figure: %1$s L/100 km | |
| `analytics_car_consumption_not_set` | حوالہ کھپت: درج نہیں | Reference consumption: not set | |
| `analytics_car_delete` | یہ تفصیلات حذف کریں | Delete these details | |
| `analytics_car_delete_failed` | گاڑی کی تفصیلات حذف نہیں ہو سکیں (%1$s)۔ وہ ابھی اسی ڈیوائس پر موجود ہیں۔ | Your car's details could not be deleted (%1$s). They are still on this device. | |
| `analytics_car_engine` | انجن: %1$d سی سی | Engine: %1$d cc | |
| `analytics_car_field_consumption` | حوالہ کھپت لیٹر فی 100 کلومیٹر میں (اختیاری) | Reference consumption in L/100 km (optional) | |
| `analytics_car_field_engine` | انجن کا سائز سی سی میں (اختیاری) | Engine size in cc (optional) | |
| `analytics_car_field_make` | کمپنی | Make | |
| `analytics_car_field_model` | ماڈل | Model | |
| `analytics_car_field_tank` | فیول ٹینک لیٹر میں (اختیاری) | Fuel tank in litres (optional) | |
| `analytics_car_field_year` | ماڈل کا سال (اختیاری) | Model year (optional) | |
| `analytics_car_form_locked` | گاڑی کی تفصیلات صرف پارک حالت میں بدلی جا سکتی ہیں۔ | Editing your car's details is available while parked. | |
| `analytics_car_intro` | آپ کی گاڑی کی تفصیلات وہی ہیں جو آپ نے درج کیں۔ ایپ کسی گاڑی کے اعداد ساتھ نہیں لاتی اور آپ کی طرف سے کچھ نہیں بھرتی۔ | The details of your car are what you entered. The app ships no figures for any car, and fills nothing in for you. | |
| `analytics_car_litres_car_gauge` | باقی فیول: گاڑی کا اپنا گیج دیکھیں۔ | Fuel left: see the car's own gauge. | |
| `analytics_car_litres_left` | باقی فیول: تقریباً %1$d لیٹر، فیول گیج اور آپ کے درج کردہ ٹینک سے (%2$s) | Fuel left: about %1$d L, from the fuel gauge and the tank size you entered (%2$s) | |
| `analytics_car_litres_no_reading` | باقی فیول: فیول کی کوئی تازہ ریڈنگ نہیں۔ | Fuel left: no current fuel reading. | |
| `analytics_car_litres_no_tank` | باقی لیٹر دیکھنے کے لیے اپنے ٹینک کا سائز درج کریں۔ | Enter your tank size to see the litres left. | |
| `analytics_car_none` | کوئی گاڑی درج نہیں۔ | No car set. | |
| `analytics_car_other` | دیگر | Other | |
| `analytics_car_problem` | گاڑی کی تفصیلات میں مسئلہ ہے: %1$s | There is a problem with your car's details: %1$s | |
| `analytics_car_refused_consumption` | کھپت 1 سے 60 لیٹر فی 100 کلومیٹر کے درمیان لکھیں، یا خالی چھوڑ دیں۔ | Enter the consumption as L/100 km from 1 to 60, or leave it empty. | |
| `analytics_car_refused_engine` | انجن کا سائز 50 سے 10000 سی سی کے درمیان پورے عدد میں لکھیں، یا خالی چھوڑ دیں۔ | Enter the engine size as whole cc from 50 to 10000, or leave it empty. | |
| `analytics_car_refused_name` | کمپنی اور ماڈل زیادہ سے زیادہ 40 حروف کے ہوں۔ | The make and model are at most 40 characters each. | |
| `analytics_car_refused_no_car` | کوئی گاڑی چنیں، یا اس کی کمپنی اور ماڈل درج کریں۔ | Choose a car, or enter its make and model. | |
| `analytics_car_refused_tank` | ٹینک کا سائز 5 سے 250 لیٹر کے درمیان لکھیں، یا خالی چھوڑ دیں۔ | Enter the tank size as litres from 5 to 250, or leave it empty. | |
| `analytics_car_refused_year` | ماڈل کا سال 1950 سے 2100 کے درمیان پورے عدد میں لکھیں، یا خالی چھوڑ دیں۔ | Enter the model year as a whole number from 1950 to 2100, or leave it empty. | |
| `analytics_car_save` | محفوظ کریں | Save | |
| `analytics_car_save_failed` | گاڑی کی تفصیلات محفوظ نہیں ہو سکیں (%1$s)۔ | Your car's details could not be saved (%1$s). | |
| `analytics_car_tank` | فیول ٹینک، آپ کا عدد: %1$s لیٹر | Fuel tank, your figure: %1$s L | |
| `analytics_car_tank_not_set` | فیول ٹینک: درج نہیں | Fuel tank: not set | |
| `analytics_car_title` | آپ کی گاڑی | Your car | |
| `analytics_car_year` | ماڈل کا سال: %1$d | Model year: %1$d | |
| `shell_your_car_custody_unavailable` | گاڑی کی تفصیلات محفوظ نہیں کی جاتیں، کیونکہ اس ڈیوائس پر ان کے لیے محفوظ کلید اسٹور نہیں۔ | Your car's details are not kept, because this device has no secure key store for them. | |

### Addendum (ADR-134, 2026-11-06)

A status line, and the word lists that decide whether a question is answered with no model. Not native-reviewed.

| Key | Urdu / Roman Urdu | English | Native tick |
|---|---|---|---|
| `shell_status_model_not_enough_memory` | زبان کا ماڈل: لوڈ نہیں ہوا، ڈیوائس کی خالی میموری (RAM) کافی نہیں۔ طے شدہ کمانڈز اور حالت کے سوالوں کو اس کی ضرورت نہیں۔ | Language model: not loaded, not enough free device memory (RAM). Closed commands and state questions don't need it. | ☐ |
| state question words | kya, kia, kitna, kitni, kitne, kis, batao, bataen, bataiye, bata, dikhao; کیا, کتنا, کتنی, کتنے, کس, بتاؤ, بتائیں, بتایئے, بتا, دکھاؤ, دکھائیں | a question about a state | ☐ |
| check verbs | check kar, karo, kardo, karen; چیک کر, کرو, کریں, کردو | only after "check" | ☐ |
| state words | halat; حالت | state, status | ☐ |
| state fillers | ka, ki, ke, ko, pe, par, mein, hai, hain, abhi, band, chal, raha, rahi, raftar; کی, کا, کے, کو, پر, میں, ہے, ہیں, ابھی, آن, آف, بند, چل, رہا, رہی, رفتار, سپیڈ, اسپیڈ | carry no meaning the read could get wrong | ☐ |
| things to read | pankha, pankhe, pankhay, awaz, awaaz, gaari, gari; پنکھا, پنکھے, فین, آواز, والیوم, کلائمیٹ, گاڑی, ٹمپریچر, تمپریچر, تمپریٹر, ٹیمپریٹر | climate, audio, the car | ☐ |
| "kia" | kia | also "did": "AC band kia" reads the climate | ☐ |

**Sentences to check (ADR-134).** For each, does a native speaker mean what the app does? Tick, or write what it should do.

| Said | What the app does now | Native tick |
|---|---|---|
| hvac ka state batao | reads the climate | ☐ |
| fan speed kitni hai | reads the climate (fan included) | ☐ |
| pankhe ki raftar kitni hai | reads the climate | ☐ |
| temperature kya hai | reads the cabin temperature, not the weather | ☐ |
| AC chal raha hai? | reads the climate | ☐ |
| kya AC band hai | reads the climate | ☐ |
| AC band kia | reads the climate, though "kia" may mean "did" (as in "I turned it off") | ☐ |
| volume kitni hai | reads the audio | ☐ |
| audio volume check karo | reads the audio | ☐ |
| gaari ki halat batao | reads the whole car's current state, not its health or faults | ☐ |
| آواز کتنی ہے | reads the audio | ☐ |
| درجہ حرارت کتنا ہے | reads the cabin temperature | ☐ |
| کیا اے سی چل رہا ہے | reads the climate | ☐ |
| hvac کی حالت بتاؤ | reads the climate | ☐ |
| AC band hai (no question word) | goes to the model: a statement, not a question | ☐ |
| meri side ka temperature kya hai | goes to the model: a zone the read-out does not name | ☐ |

### Addendum (ADR-141, 2026-11-09)

The driving-data screen: how long saved readings stay. Not native-reviewed.

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `analytics_driving_data_off_kept` | بند: اب کچھ نیا محفوظ نہیں ہوگا۔ جو پہلے محفوظ ہوا وہ پرانا ہونے پر خود مٹ جائے گا۔ رکھنے کے دن: %1$d۔ مٹانے کا بٹن اسے ابھی ہٹا دیتا ہے۔ | Off: nothing new is kept. What was kept is deleted as it ages. Days kept: N. Erase removes it now. | ☐ |
| `analytics_driving_signal_title` | کچھ ریڈنگز کم وقت کے لیے رکھیں | Keep some readings for less time | ☐ |
| `analytics_driving_signal_explain` | ہر حد محفوظ ڈرائیونگ ڈیٹا میں سے صرف یہی ریڈنگز اگلی صفائی میں ہٹاتی ہے (ایپ کھلنے پر اور ہر 6 گھنٹے بعد)۔ اگر اوپر والی مدت کم ہو تو وہی لاگو ہوگی۔ سفر کے خلاصے نہیں بدلتے۔ | Each limit removes only those readings from the saved driving data, at the next cleanup (when the app starts, and every 6 hours). If the period above is shorter, it applies instead. Trip summaries do not change. | ☐ |
| `analytics_driving_signal_same` | اوپر والی مدت | Same as above | ☐ |
| `analytics_driving_signal_movement` | رفتار، گیئر اور فاصلہ | Speed, gear and distance | ☐ |
| `analytics_driving_signal_engine` | انجن اور پیڈل | Engine and pedals | ☐ |
| `analytics_driving_signal_fuel` | ایندھن، چارج اور رینج | Fuel, charge and range | ☐ |
| `analytics_driving_signal_cabin` | اے سی اور آواز | Climate and audio | ☐ |
| `analytics_driving_signal_other` | باقی سب | Everything else | ☐ |
| `analytics_data_last_sweep_signals` | اپنی حد سے پرانی ریڈنگز ہٹا دی گئیں۔ بدلے گئے منٹ: %1$d۔ | Readings past their own limit were removed. Minutes changed: N. | ☐ |
| `analytics_data_sweep_signals_unreadable` | کچھ ریڈنگز ہٹائی نہیں جا سکیں۔ نہ کھلنے والے منٹ: %1$d۔ یہ اوپر والی مدت ختم ہونے پر مٹ جائیں گے۔ | Some readings could not be removed. Minutes that could not be opened: %1$d. They go when the period above ends. | ☐ |
| `analytics_data_sweep_clock_hold` | خودکار صفائی رکی ہوئی ہے کیونکہ اس ڈیوائس کی تاریخ کی تصدیق نہیں ہو سکی۔ دکھائی گئی تاریخ: %1$s۔ تاریخ کی تصدیق تک خودکار طور پر کچھ نہیں مٹے گا۔ | Automatic cleanup is paused because this device's date could not be confirmed. Date shown: %1$s. Nothing is cleaned up automatically until the date is confirmed. | ☐ |
| `analytics_data_sweep_clock_confirm` | یہ تاریخ درست ہے | This date is correct | ☐ |

### ADR-142 trip insights (2026-11-18, agent-written, not native-reviewed)

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `analytics_kpi_trips` | سفر | Trips | ☐ |
| `analytics_kpi_trips_sub` | مکمل اور ریکارڈ شدہ | Completed and recorded | ☐ |
| `analytics_kpi_distance` | فاصلہ | Distance | ☐ |
| `analytics_kpi_distance_sub` | فاصلے والے سفر: %2$d میں سے %1$d | Trips with a distance: %1$d of %2$d | ☐ |
| `analytics_kpi_time` | ڈرائیونگ کا وقت | Driving time | ☐ |
| `analytics_kpi_time_sub` | وقت والے سفر: %2$d میں سے %1$d | Trips with a time: %1$d of %2$d | ☐ |
| `analytics_kpi_score` | اوسط اسکور | Average score | ☐ |
| `analytics_kpi_score_sub` | اسکور والے سفر: %2$d میں سے %1$d | Scored trips: %1$d of %2$d | ☐ |
| `analytics_kpi_none` | ابھی کوئی عدد ریکارڈ نہیں ہوا | No figure recorded yet | ☐ |
| `analytics_daily_header` | روزانہ فاصلہ | Distance per day | ☐ |
| `analytics_daily_caption` | پچھلے 7 دن، اس دن کے حساب سے جس دن سفر شروع ہوا۔ دائرے کا مطلب ہے کہ اس دن کوئی سفر ریکارڈ نہیں ہوا، 0 کلومیٹر نہیں؛ ٹوٹی لکیر کا مطلب ہے بغیر فاصلے کے سفر۔ | Last 7 days, by the day each trip started. A ring means no trip was recorded that day, not 0 km; a dashed mark means trips with no distance. | ☐ |
| `analytics_daily_week` | ان 7 دنوں میں: %1$s کلومیٹر · سفر والے دن: %3$d میں سے %2$d | These 7 days: %1$s km · days with a trip: %2$d of %3$d | ☐ |
| `analytics_daily_week_none` | ان 7 دنوں میں کسی سفر کا فاصلہ ریکارڈ نہیں ہوا۔ | No trip distance recorded in these 7 days. | ☐ |
| `analytics_daily_partial` | * اس دن کچھ سفروں کا فاصلہ ریکارڈ نہیں ہوا؛ بار باقی سفر دکھاتا ہے۔ | * Some trips that day had no distance; the bar shows the others. | ☐ |
| `analytics_daily_no_trip` | کوئی سفر ریکارڈ نہیں ہوا | no trip recorded | ☐ |
| `analytics_daily_no_figure` | بغیر فاصلے کے سفر | trips with no distance | ☐ |
| `analytics_daily_a11y` | روزانہ فاصلہ، پرانے سے نئے تک: %1$s | Distance per day, oldest first: %1$s | ☐ |
| `analytics_split_header` | چلتے ہوئے اور رکے ہوئے | Moving and idle | ☐ |
| `analytics_split_idle_share` | رکا ہوا | idle | ☐ |
| `analytics_split_moving` | چلتے ہوئے: %1$s | Moving: %1$s | ☐ |
| `analytics_split_idle` | رکا ہوا: %1$s | Idle: %1$s | ☐ |
| `analytics_split_coverage` | دونوں اعداد والے سفر: %2$d میں سے %1$d | Trips with both figures: %1$d of %2$d | ☐ |
| `analytics_split_skipped` | چھوڑ دیے گئے، جن کے اوقات میل نہیں کھاتے: %1$d | Left out, times that do not add up: %1$d | ☐ |
| `analytics_split_none` | ابھی کسی سفر نے اپنا وقت اور رکنے کا وقت دونوں ریکارڈ نہیں کیے۔ | No trip has recorded both its time and its idle time yet. | ☐ |
| `analytics_split_a11y` | چلتے ہوئے %1$s، رکا ہوا %2$s، رکنے کا حصہ %3$s فیصد | Moving %1$s, idle %2$s, idle share %3$s percent | ☐ |
| `analytics_habits_header` | ڈرائیونگ کی عادات | Driving habits | ☐ |
| `analytics_habits_per_100` | فی 100 کلومیٹر | per 100 km | ☐ |
| `analytics_habits_counted` | گنتی: %2$s کلومیٹر میں %1$d | Counted: %1$d in %2$s km | ☐ |
| `analytics_habits_short` | فی 100 کلومیٹر کی شرح %1$s کلومیٹر کے ریکارڈ شدہ سفر کے بعد دکھائی دے گی۔ اب تک: %2$s کلومیٹر۔ | Rates per 100 km appear after %1$s km of recorded trips. So far: %2$s km. | ☐ |
| `analytics_habits_coverage` | فاصلے اور دونوں گنتیوں والے سفر: %2$d میں سے %1$d | Trips with a distance and both counts: %1$d of %2$d | ☐ |
| `analytics_habits_none` | ابھی کسی سفر نے اپنا فاصلہ اور اچانک بریک اور رفتار کی گنتی ریکارڈ نہیں کی۔ | No trip has recorded its distance and its hard braking and acceleration counts yet. | ☐ |
| `analytics_trend_axis_line` | سب سے پرانا سفر بائیں طرف، تازہ ترین دائیں طرف۔ لکیر میں وقفہ اور بنیادی لکیر پر سرمئی دائرے کا مطلب ہے کہ اس سفر کی کوئی قدر نہیں۔ | Oldest trip on the left, newest on the right. A break in the line and a grey ring at the baseline mean the trip has no value. | ☐ |
| `analytics_split_zero` | دونوں اعداد والے سفروں کا کل وقت صفر ہے۔ | The trips with both figures add up to no time. | ☐ |
| `analytics_split_percent` | %1$d%% | %1$d%% | ☐ |
| `analytics_daily_a11y_day` | %1$s %2$s | %1$s %2$s | ☐ |
| `analytics_daily_a11y_km` | %1$s %2$s | %1$s %2$s | ☐ |

### ADR-143 Copilot screen (2026-11-18, agent-written, not native-reviewed)

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `shell_confirm_set_temperature` | تصدیق کریں: درجہ حرارت %1$s کر دیں | Confirm: set the temperature to %1$s | ☐ |
| `shell_confirm_set_fan` | تصدیق کریں: پنکھے کی رفتار %1$s کر دیں | Confirm: set the fan speed to %1$s | ☐ |
| `shell_confirm_set_volume` | تصدیق کریں: آواز %1$s کر دیں | Confirm: set the volume to %1$s | ☐ |
| `shell_confirm_climate_on` | تصدیق کریں: اے سی آن کر دیں | Confirm: turn the climate on | ☐ |
| `shell_confirm_climate_off` | تصدیق کریں: اے سی بند کر دیں | Confirm: turn the climate off | ☐ |

### ADR-146 driving patterns (2026-11-21, agent-written, not native-reviewed)

| Key | Urdu | English | Native tick |
|---|---|---|---|
| `analytics_unit_kmh` | کلومیٹر فی گھنٹہ | km/h | ☐ |
| `analytics_unit_rpm` | آر پی ایم | rpm | ☐ |
| `analytics_patterns_header` | ڈرائیونگ کے انداز | Driving patterns | ☐ |
| `analytics_patterns_rpm_title` | انجن کی رفتار اور گاڑی کی رفتار | Engine speed and road speed | ☐ |
| `analytics_patterns_rpm_none` | ابھی جوڑی والی ریڈنگز کافی نہیں: انجن چلا کر کچھ دیر گاڑی چلائیں۔ | Not enough paired readings yet: drive for a while with the engine running. | ☐ |
| `analytics_patterns_rpm_axes` | افقی: گاڑی کی رفتار %1$s میں · عمودی: انجن کی رفتار %2$s میں | Across: road speed in %1$s · up: engine speed in %2$s | ☐ |
| `analytics_patterns_rpm_caption` | ہر نقطہ رفتار کی ایک ریڈنگ ہے جس کے %1$s سیکنڈ کے اندر انجن کی رفتار ریکارڈ ہوئی۔ نقطے: %2$d · بغیر جوڑی کی ریڈنگز: %3$d · ریورس، نہیں دکھائی گئیں: %4$d | Each dot is a speed reading with the engine speed recorded within %1$s s of it. Dots: %2$d · speed readings without one: %3$d · in reverse, not shown: %4$d | ☐ |
| `analytics_patterns_rpm_a11y` | انجن کی رفتار بمقابلہ گاڑی کی رفتار، جوڑی والی ریڈنگز: %1$d | Engine speed against road speed, paired readings: %1$d | ☐ |
| `analytics_patterns_bands_title` | ہر رفتار پر وقت | Time at each speed | ☐ |
| `analytics_patterns_bands_none` | ابھی رفتار کی ریڈنگز کافی نہیں۔ | Not enough speed readings held yet. | ☐ |
| `analytics_patterns_bands_value` | %1$d%% · %2$s | %1$d%% · %2$s | ☐ |
| `analytics_patterns_bands_caption` | ایپ کے پاس موجود تازہ ترین ریڈنگز سے: %1$s گنا گیا، %2$s کے دوران۔ ریڈنگز میں وقفہ زیادہ سے زیادہ %3$d سیکنڈ گنا جاتا ہے؛ ریورس، نہیں دکھایا گیا: %4$s۔ | From the most recent readings the app holds: %1$s counted, spanning %2$s. A gap in the readings counts at most %3$d s; reverse, not shown: %4$s. | ☐ |
| `analytics_patterns_band_stopped` | رکی ہوئی | Stopped | ☐ |
| `analytics_patterns_band_range` | %1$d سے %2$d کلومیٹر فی گھنٹہ | %1$d–%2$d km/h | ☐ |
| `analytics_patterns_band_over` | %1$d کلومیٹر فی گھنٹہ سے زیادہ | Over %1$d km/h | ☐ |

### ADR-150 wake word (2026-11-22, agent-written, not native-reviewed)

| Key | Urdu | English | Reviewed |
|---|---|---|---|
| `shell_wake_word_switch` | ویک ورڈ: “Hey Copilot” کہیں | Wake word: say “Hey Copilot” | ☐ |
| `shell_wake_word_switch_a11y` | ایپ کھلی ہو تو “Hey Copilot” سنیں | Listen for “Hey Copilot” while the app is open | ☐ |
| `shell_wake_word_off` | بند۔ جب تک آپ مائیک نہ دبائیں، کچھ نہیں سنا جا رہا۔ | Off. Nothing is listening until you press the mic. | ☐ |
| `shell_wake_word_listening` | “Hey Copilot” سنا جا رہا ہے، صرف اسی ڈیوائس پر۔ کچھ ریکارڈ یا بھیجا نہیں جاتا۔ | Listening for “Hey Copilot”, on this device only. Nothing is recorded or sent. | ☐ |
| `shell_wake_word_paused` | جب میں آپ کو سن رہا ہوں یا جواب دے رہا ہوں تو رکا ہوا ہے۔ | Paused while I listen to you or answer. | ☐ |
| `shell_wake_word_needs_mic` | مائیک کی اجازت درکار ہے۔ اجازت دینے کے لیے ایک بار مائیک دبائیں۔ | Needs microphone permission. Press the mic once to allow it. | ☐ |
| `shell_wake_word_no_model` | ویک ورڈ ماڈل اس ڈیوائس پر نہیں (%1$s)۔ مائیک کا بٹن پھر بھی کام کرتا ہے۔ | The wake-word model is not on this device (%1$s). The mic button still works. | ☐ |
| `shell_wake_word_failed` | ویک ورڈ رک گیا: %1$s۔ مائیک کا بٹن پھر بھی کام کرتا ہے۔ | The wake word stopped: %1$s. The mic button still works. | ☐ |
| `shell_wake_word_heard` | “Hey Copilot” سنا۔ سن رہا ہوں… | Heard “Hey Copilot”. Listening… | ☐ |
| `shell_wake_word_voice_unavailable` | اس ڈیوائس پر آواز سے بات دستیاب نہیں، اس لیے ویک ورڈ بند ہے۔ لکھ کر بات پھر بھی ہو سکتی ہے۔ | Voice input is not available on this device, so the wake word is off. Typing still works. | ☐ |

### ACR-R1 relative commands (2026-12-21, agent-written, not native-reviewed)

`TurnResponder.AT_LIMIT`: the reply when a relative command is already at the end of the range. `{v}` is the value the
vehicle reported. The parser's word tables (`RelativeCommandParser`: directions, softeners, the verb rule for Urdu
direction words) are not native-reviewed either.

| Key | Urdu / Roman Urdu | English | Reviewed |
|---|---|---|---|
| `AT_LIMIT` volume, highest | آواز پہلے ہی سب سے زیادہ، {v}، پر ہے۔ کچھ نہیں بدلا۔ / Volume pehle hi sab se zyada, {v}, par hai. Kuch nahi badla. | The volume is already at its highest, {v}. Nothing changed. | ☐ |
| `AT_LIMIT` volume, lowest | آواز پہلے ہی سب سے کم، {v}، پر ہے۔ کچھ نہیں بدلا۔ / Volume pehle hi sab se kam, {v}, par hai. Kuch nahi badla. | The volume is already at its lowest, {v}. Nothing changed. | ☐ |
| `AT_LIMIT` fan, highest | پنکھا پہلے ہی سب سے تیز، {v}، پر ہے۔ کچھ نہیں بدلا۔ / Pankha pehle hi sab se tez, {v}, par hai. Kuch nahi badla. | The fan is already at its highest speed, {v}. Nothing changed. | ☐ |
| `AT_LIMIT` fan, lowest | پنکھا پہلے ہی سب سے کم، {v}، پر ہے۔ کچھ نہیں بدلا۔ / Pankha pehle hi sab se kam, {v}, par hai. Kuch nahi badla. | The fan is already at its lowest speed, {v}. Nothing changed. | ☐ |
| `AT_LIMIT` temperature, highest | درجہ حرارت پہلے ہی سب سے زیادہ، {v} ڈگری، پر ہے۔ کچھ نہیں بدلا۔ / Temperature pehle hi sab se zyada, {v} degree, par hai. Kuch nahi badla. | The temperature is already at its highest, {v} degrees. Nothing changed. | ☐ |
| `AT_LIMIT` temperature, lowest | درجہ حرارت پہلے ہی سب سے کم، {v} ڈگری، پر ہے۔ کچھ نہیں بدلا۔ / Temperature pehle hi sab se kam, {v} degree, par hai. Kuch nahi badla. | The temperature is already at its lowest, {v} degrees. Nothing changed. | ☐ |

### ADR-155 spoken "jee" asks again (2026-12-24, agent-written, not native-reviewed)

`TurnResponder.CONFIRM_AGAIN`: the reply when a spoken answer to "say yes or no" was only "jee" (the recognizer may have
dropped a "nahin"). Nothing has changed; the same question stays open.

| Key | Urdu / Roman Urdu | English | Reviewed |
|---|---|---|---|
| `CONFIRM_AGAIN` | صرف "جی" سنائی دیا۔ ابھی کچھ نہیں بدلا۔ "جی ہاں" یا "نہیں" کہیے۔ / Sirf "ji" sunai diya. Abhi kuch nahi badla. "Ji haan" ya "nahin" kahiye. | I only heard "jee". Nothing has changed yet. Please say "yes" or "no". | ☐ |

## 2026-12-29 — UI audit fixes

| Key | Urdu / Roman Urdu | English | Reviewed |
|---|---|---|---|
| `shell_status_model_absent` | زبان کا ماڈل: ماڈل فائل انسٹال نہیں۔ انسٹال کرنے والے سے کہیں کہ اسے شامل کرے۔ طے شدہ کمانڈز اس کے بغیر بھی چلتی ہیں۔ | Language model: model file not installed. Ask the installer to add it. Fixed commands work without it. |  |
| `shell_status_knowledge_unavailable` | معلومات: لوڈ نہیں۔ ایپ بند کر کے دوبارہ کھولیں۔ | Knowledge: not loaded. Close the app and open it again. |  |
| `shell_vehicle_unavailable` | گاڑی کا ڈیٹا منسلک نہیں۔ رابطے کی حالت سسٹم کے صفحے پر دیکھیں۔ | Vehicle data is not connected. The System page shows the state of the connection. |  |
| `analytics_drivers_active` | موجودہ ڈرائیور | Active driver |  |

## 2027-01-01 — Home and menu redesign (agent-written, not native-reviewed)

| Key | Urdu | English | Reviewed |
|---|---|---|---|
| `shell_nav_car` | گاڑی | Car | ☐ |
| `shell_nav_more` | مزید | More | ☐ |
| `shell_driving_mode_driving` | گاڑی چل رہی ہے۔ ٹائپنگ بند ہے، مائیک استعمال کریں۔ | Driving. Typing is locked, use the mic. | ☐ |
| `shell_driving_mode_unknown` | گاڑی کی حالت معلوم نہیں۔ ٹائپنگ بند ہے۔ | Driving state unknown. Typing is locked. | ☐ |
| `shell_data_info_only` | صرف معلومات، گاڑی کا ڈیٹا دستیاب نہیں | Info only, no vehicle data | ☐ |
| `analytics_scene_outside` | باہر | Outside | ☐ |
| `analytics_scene_cabin` | کیبن کا ہدف | Cabin set to (the temperature asked for) | ☐ |
| `analytics_home_warnings_reported` | گاڑی نے رپورٹ کیا: %1$s | The vehicle reports: (names) | ☐ |
| `analytics_scene_engine` | انجن | Engine | ☐ |
| `analytics_scene_fuel` | ایندھن | Fuel | ☐ |
| `analytics_scene_battery` | بیٹری | Battery | ☐ |
| `analytics_scene_no_vehicle` | یہ ورژن گاڑی سے منسلک نہیں، اس لیے گاڑی اندھیری ہے۔ | This build is not connected to a vehicle, so the car stays dark. | ☐ |

## 2027-01-01 — Copilot redesign (ADR-166; agent-written, not native-reviewed)

| Key | Urdu | English | Reviewed |
|---|---|---|---|
| `shell_language_auto` | جواب آپ کی زبان میں | Answers in your language | ☐ |
| `shell_language_en` | جواب انگریزی میں | Answers in English | ☐ |
| `shell_language_roman_ur` | جواب رومن اردو میں | Answers in Roman Urdu | ☐ |
| `shell_language_ur` | جواب اردو میں | Answers in Urdu | ☐ |
| `shell_language_mixed` | جواب اردو اور انگریزی میں | Answers in mixed Urdu and English | ☐ |
| `shell_verify_confirmation` | آپ کا جواب چاہیے | Needs your answer | ☐ |
| `shell_turn_dismiss_short` | ہٹائیں | Dismiss | ☐ |
| `shell_presence_failed` | ایک درخواست ناکام ہوئی | A request failed | ☐ |
| `shell_presence_no_result` | دکھانے کو کوئی نتیجہ نہیں | No result to show | ☐ |

In 15 more strings only the dash after the first word became a colon: `shell_verify_read_on`, `shell_verify_read_off`, `shell_verify_denied_permission_not_granted`, `shell_verify_denied_privileged_install`, `shell_verify_denied_state_unknown`, `shell_verify_denied_permission_not_declared`, `shell_verify_denied_capability_absent`, `shell_verify_denied_value_out_of_range`, `shell_verify_read`, `shell_mic_error`, `shell_mic_no_speech`, `shell_mic_recognition_failed`, `shell_mic_voice_unavailable`, `shell_mic_permission_denied`, `shell_mic_permission_blocked`.

## 2027-01-01 — Car pages (ADR-167; agent-written, not native-reviewed)

| Key | Urdu | English | Reviewed |
|---|---|---|---|
| `analytics_metric_hvac_temperature` | مقررہ درجہ حرارت | Set temperature | ☐ |
| `analytics_other_signals` | باقی سگنلز | Other signals | ☐ |
| `analytics_report_stale_names` | حال میں نہیں پڑھے گئے: %1$s | Not read recently: %1$s | ☐ |
| `analytics_report_missing_names` | کوئی قدر نہیں: %1$s | No value: %1$s | ☐ |
| `analytics_service_more` | %1$s کے مزید اختیارات | More for %1$s | ☐ |
| `analytics_service_remove_title` | %1$s ہٹا دیں؟ | Remove %1$s? | ☐ |
| `analytics_service_remove_text` | اس کا شیڈول اس ایپ سے مٹ جائے گا۔ جو سروسز درج ہو چکی ہیں وہ ریکارڈ میں رہیں گی۔ | Its schedule is deleted from this app. Services already logged stay in the history. | ☐ |
| `analytics_service_keep` | رہنے دیں | Keep it | ☐ |

## 2027-01-02 — Trips, System, Drivers and Activity (ADR-168; agent-written, not native-reviewed)

| Key | Urdu | English | Reviewed |
|---|---|---|---|
| `analytics_drivers_delete_title` | %1$s کا پروفائل مٹا دیں؟ | Delete %1$s's profile? | ☐ |
| `analytics_drivers_delete_note` | پروفائل حذف کرنے سے اس کی سرگرمی بھی مٹ جاتی ہے۔ یہ واپس نہیں آ سکتا۔ | Deleting a profile also erases its activity. This cannot be undone. | ☐ |
| `analytics_data_erase_trips_title` | سفر کا پورا ریکارڈ مٹا دیں؟ | Erase the whole trip history? | ☐ |
| `analytics_data_erase_trips_text` | ہر محفوظ سفر اس ڈیوائس سے مٹ جائے گا۔ یہ واپس نہیں آ سکتا۔ | Every recorded trip is deleted from this device. This cannot be undone. | ☐ |
| `analytics_data_erase_activity_title` | سرگرمی کی فہرست مٹا دیں؟ | Erase the activity list? | ☐ |
| `analytics_data_erase_activity_text` | ہر اندراج اس ڈیوائس سے مٹ جائے گا۔ یہ واپس نہیں آ سکتا۔ | Every entry is deleted from this device. This cannot be undone. | ☐ |
| `analytics_driving_data_erase_title` | ڈرائیونگ کا سارا ڈیٹا مٹا دیں؟ | Erase all driving data? | ☐ |
| `analytics_driving_data_erase_text` | ہر محفوظ ریڈنگ اس ڈیوائس سے مٹ جائے گی۔ جو فائلیں آپ نکال چکے ہیں وہ رہیں گی۔ یہ واپس نہیں آ سکتا۔ | Every kept reading is deleted from this device. Files you already exported stay. This cannot be undone. | ☐ |
| `analytics_car_delete_title` | اپنی گاڑی کی تفصیلات مٹا دیں؟ | Delete your car's details? | ☐ |
| `analytics_car_delete_text` | یہ اس ڈیوائس سے مٹ جائیں گی۔ آپ دوبارہ درج کر سکتے ہیں۔ | They are deleted from this device. You can enter them again. | ☐ |
| `analytics_data_shorter_title` | مدت کم کر کے %1$s کر دیں؟ | Shorten to %1$s? | ☐ |
| `analytics_data_shorter_text` | اس سے پرانا سب کچھ ابھی اس ڈیوائس سے مٹ جائے گا۔ یہ واپس نہیں آ سکتا۔ | Everything older than that is deleted from this device now. This cannot be undone. | ☐ |
| `analytics_data_shorter_action` | کم کریں | Shorten | ☐ |
| `shell_agent_graph_show` | دکھائیں | Show | ☐ |
| `shell_agent_graph_hide` | چھپائیں | Hide | ☐ |
