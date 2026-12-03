# Static checks (UI audit, 2026-12)

Generated from the source tree by a one-off script; numbers, not judgements.

## 1. Strings: English vs Urdu

| Module | EN | UR | missing in UR | UR same as EN | UR with no Urdu letters |
|---|---|---|---|---|---|
| aaos-shell | 215 | 215 | 0 | 5 | 3 |
| ui-analytics | 520 | 520 | 0 | 9 | 1 |

- `aaos-shell` `shell_app_name`: EN `AuroCopilot` / UR `AuroCopilot`
- `aaos-shell` `shell_brand`: EN `AuroCopilot` / UR `AuroCopilot`
- `aaos-shell` `shell_language_switch_to_en`: EN `English` / UR `English`
- `aaos-shell` `shell_language_switch_to_ur`: EN `اردو` / UR `اردو`
- `aaos-shell` `shell_suggest_5`: EN `آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟` / UR `آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟`
- `ui-analytics` `analytics_daily_a11y_day`: EN `%1$s %2$s` / UR `%1$s %2$s`
- `ui-analytics` `analytics_daily_a11y_km`: EN `%1$s %2$s` / UR `%1$s %2$s`
- `ui-analytics` `analytics_drivers_language_en`: EN `English` / UR `English`
- `ui-analytics` `analytics_drivers_language_ur`: EN `اردو` / UR `اردو`
- `ui-analytics` `analytics_dtc_kind`: EN `%1$s · %2$s` / UR `%1$s · %2$s`
- `ui-analytics` `analytics_patterns_bands_value`: EN `%1$d%% · %2$s` / UR `%1$d%% · %2$s`
- `ui-analytics` `analytics_service_record`: EN `%1$s — %2$s` / UR `%1$s — %2$s`
- `ui-analytics` `analytics_split_percent`: EN `%1$d%%` / UR `%1$d%%`
- `ui-analytics` `analytics_trip_headline`: EN `%1$s · %2$s` / UR `%1$s · %2$s`

## 2. Font sizes below 16 sp written in code

- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/DrivingPatternsSurfaces.kt:68` 11.sp: `val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 11.sp)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/GraphsSurface.kt:395` 11.sp: `val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 11.sp)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/GraphsSurface.kt:399` 12.sp: `val valueStyle = TextStyle(color = AuroColors.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/TripInsightsSurfaces.kt:200` 12.sp: `val axisStyle = TextStyle(color = AuroColors.OnSurfaceVariant, fontSize = 12.sp)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/TripInsightsSurfaces.kt:202` 12.sp: `val valueStyle = TextStyle(color = AuroColors.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/TripInsightsSurfaces.kt:281` 13.sp: `val smallStyle = TextStyle(color = AuroColors.OnSurfaceVariant, fontSize = 13.sp)`
- `ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/TripInsightsSurfaces.kt:370` 11.sp: `val labelStyle = TextStyle(color = AuroColors.Outline, fontSize = 11.sp)`

## 3. Colour literals outside the theme files

(none)

## 4. dp values in use (value: count)

0: 6, 1: 6, 1.5: 2, 2: 19, 2.5: 1, 3: 13, 4: 25, 4.5: 2, 5: 1, 6: 26, 7: 3, 8: 40, 9: 1, 10: 17, 12: 35, 13: 1, 14: 4, 16: 18, 17: 1, 18: 4, 20: 11, 22: 6, 24: 25, 28: 6, 30: 1, 34: 1, 36: 2, 38: 2, 40: 2, 44: 1, 48: 1, 56: 1, 60: 1, 72: 1, 76: 22, 80: 1, 88: 1, 96: 1, 120: 1, 132: 1, 140: 2, 150: 1, 160: 2, 168: 2, 180: 1, 190: 1, 220: 1, 260: 1, 600: 1, 760: 1, 783: 1, 900: 1

52 distinct values. Spacing tokens defined in AuroTokens: Xs 4, Xl 24 (see file for the rest).

## 5. Text contrast of token pairs (WCAG: 4.5 body, 3.0 large)

| text \ on | Background | Surface | SurfaceVariant | SurfaceRaised | AccentContainer |
|---|---|---|---|---|---|
| OnSurface | 16.4 | 15.2 | 13.8 | 12.0 | 10.5 |
| OnSurfaceVariant | 9.3 | 8.6 | 7.8 | 6.8 | 6.0 |
| Outline | 6.1 | 5.6 | 5.1 | 4.5 **<4.5** | 3.9 **<4.5** |
| Verified | 9.6 | 8.8 | 8.0 | 7.0 | 6.1 |
| Caveat | 9.9 | 9.1 | 8.3 | 7.2 | 6.3 |
| Error | 6.1 | 5.6 | 5.1 | 4.4 **<4.5** | 3.9 **<4.5** |
| Accent | 15.0 | 13.8 | 12.6 | 11.0 | 9.6 |
| StatusLive | 8.5 | 7.8 | 7.1 | 6.2 | 5.4 |
| StatusSimulated | 8.2 | 7.5 | 6.9 | 6.0 | 5.2 |
| StatusStale | 6.8 | 6.3 | 5.7 | 5.0 | 4.4 **<4.5** |
| Neutral | 4.4 **<4.5** | 4.1 **<4.5** | 3.7 **<4.5** | 3.2 **<4.5** | 2.8 **<4.5** |
| BrandStart | 11.1 | 10.2 | 9.3 | 8.1 | 7.1 |
