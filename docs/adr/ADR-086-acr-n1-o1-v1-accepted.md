# ADR-086 — ACR-N1, ACR-O1 and ACR-V1 accepted (acceptance record)

**Date:** 2026-10-17
**Status:** ACCEPTED (user decisions 2026-10-14 for N1/O1, 2026-10-17 for V1)
**Kind:** acceptance record — the ADR-070 precedent. Nothing is implemented by this record.
**Depends on:** `PENDING_ACR_DRAFTS_2026-10-14.md`, `FEATURE_PLAN_2026-10-14.md`

## Context

`docs/adr/PENDING_ACR_DRAFTS_2026-10-14.md` says its two drafts were accepted on 2026-10-14
and that the acceptance "is filed as the next numbered ADR (ADR-086, following the ADR-070
acceptance-record precedent)". That record was never filed; ADR-085 was the last number in the
tree. This ADR files it, and records one further ACR the user accepted on 2026-10-17.

## Decisions recorded

| ACR | What was accepted | Who / when | Implementing rung |
|---|---|---|---|
| **ACR-N1** | Spec §3.1 gains ONE additive read-only tool, `query_vehicle_analytics`, whose single required `kind` argument is the twelve already-closed `AnalyticsQueryKind` ids. Grammar iteration 2 → 3 (one id added to the `requestedTool` enum); prompt preamble unchanged (iteration 2); eval set 3 → 5 with three appended rows and a pre-stated ship rule; the rule-router leg stays as the fallback for refusal-closed decodes until a later record retires it. | User, 2026-10-14 (re-confirmed 2026-10-15) | R6 → ADR-087 |
| **ACR-O1** | `VehicleDataOrigin.OBD_ADAPTER`; runtime-gated `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` (never legacy `BLUETOOTH`/`BLUETOOTH_ADMIN`, never `INTERNET`); a read-only ELM327-class `Obd2DiagnosticsSource` (modes 0x01/0x02/0x03 only — no 0x04 clear, no write of any kind). Opt-in; the platform source stays the default. | User, 2026-10-14 | R7 (its own ADR) |
| **ACR-V1** | Real speech input through the Android platform's **on-device** `SpeechRecognizer` (`createOnDeviceSpeechRecognizer`, API 31+), selected as a new `AsrBinding` member. The manifest gains the `<queries>` intent filter for `android.speech.RecognitionService` that package visibility requires on API 30+. No new permission (RECORD_AUDIO is already declared and runtime-gated, ADR-048), no new library, no network: on-device mode only, and an image with no on-device recognizer is a STATED voice failure — never a fall-back to the scripted fixture or to a cloud recognizer. | User, 2026-10-17 ("Android on-device recognizer") | the voice rung (its own ADR) |

## Constraints carried by acceptance

- Each ACR lands through the normal loop (implement → test → guardian → its rung's ADR); any
  deviation from the accepted text needs its own record.
- ADR-008 is untouched by all three: no tool entry, source or binding controls a
  safety-critical function. ACR-N1's kinds stay closed and read-only forever.
- The offline guarantee (Phase 0 Refinement §20) is untouched: none of the three adds a network
  permission or a remote endpoint; the whole-tree no-remote-URL guard stays.
