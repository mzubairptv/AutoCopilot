# Features and screens

*Reviewed 2026-10-28. The full feature inventory, with every rung, is [`docs/FEATURES.md`](../FEATURES.md);
this document maps features to screens and evidence. Screenshots marked **viewed** were opened and
inspected in this pass; the others are listed from their folder README.*

*2027-01-02: the screens were redesigned (ADR-165 to ADR-168) and the pictures in `docs/media/` were replaced. The notes,
findings and **viewed** marks below still describe the screens of 2026-10-28. The rail now has five buttons, with the other
pages as tabs; every page is pictured in the [README](../../README.md#screens).*

## 1. Navigation

A left rail (`aaos-shell/.../CockpitScreen.kt:53`, `ShellDestination`) with ten destinations:

COPILOT, HOME, LIVE, GRAPHS, DIAGNOSTICS, TRIPS, SERVICE, ACTIVITY, DRIVERS, SYSTEM.

- The app launches on **Copilot**.
- **While driving or in an unknown driving state,** only the conversation screen is offered. Live,
  Diagnostics and Trips are parked-only, per ADR-064 and the bundle's `vehicle/data-status` "While
  driving" section.
- A header on each frame states the driving mode and the data origin (SIMULATED DATA in yellow).

## 2. Screen catalog

| Screen | Implementation | Screenshot evidence | Notes and findings |
|---|---|---|---|
| **Copilot: welcome** | `AuroCopilotScreen.kt` | [`docs/media/device_copilot-welcome.png`](../media/device_copilot-welcome.png) (**viewed**, AAOS emulator) | "What this car can do" lists climate, audio and vehicle reads with suggestion chips. **Finding:** it does not mention asking questions about the car or speaking Urdu, the two newest headline features. The header reads "no command yet" in lower case |
| **Copilot: verified command** | `AuroCopilotScreen.kt` (`TurnReply`, `VerificationBadge`) | [`device_copilot-turn.png`](../media/device_copilot-turn.png) (**viewed**) | Badge "VERIFIED — target true · observed true"; reply "Done — hvac power control set to true". **Finding:** raw capability ids and booleans are shown to the driver (built at `TurnResponder.kt:242`) |
| **Copilot: Urdu chrome** | same, `values-ur` | [`device_copilot-urdu.png`](../media/device_copilot-urdu.png) (**viewed**) | RTL layout, Urdu rail and input row. The badge still mixes "true" into Urdu text. An English request got an English reply, which is correct |
| **Copilot: driving** | `drivingSurfaceLockFor` (`:ui`) | [`device_copilot-driving.png`](../media/device_copilot-driving.png) (**viewed**) | "DRIVING — text input locked, use the mic". The field, Send and Memory are hidden; Mic, language and Analytics remain. Good glanceability |
| **Copilot: hands-free states** (Listening / Thinking / Speaking / Stop; ADR-105) | `AuroCopilotScreen.kt` (status line, mic glyph), `HandsFree.kt` | **No screenshot.** One emulator test asserts the "did not hear anything" end line (`PushToTalkDeviceTest`, CI run 40524185583) | Needs captures: listening, the Stop glyph, every end-state label in EN and UR |
| **Copilot: knowledge answer with sources** | `TurnReply` + `generatedSourcesLabel` | No dedicated capture | The label "Written on-device from: …" for model-written answers, "Source: …" for quotes |
| **Home** | `ui-analytics` home overview | [`device_page-home-en.png`](../media/device_page-home-en.png) (**viewed**); host renders `docs/evaluation/host-renders/2026-10-17-ui/home_overview_*.png` | Speed gauge, fuel, range, each with a "Simulated" status chip; "No driver selected" |
| **Live** | `ui-analytics` | [`device_page-live-en.png`](../media/device_page-live-en.png), [`live_gauges.gif`](../media/live_gauges.gif) | Gauges only for speed, rpm, coolant and percentages (bundle `vehicle/data-status`) |
| **Graphs** | `ui-analytics` (ADR-102) | [`device_graphs-stacked.png`](../media/device_graphs-stacked.png), [`graphs_overlay.png`](../media/graphs_overlay.png), GIFs | OBD-II-style time series |
| **Diagnostics** | `ui-analytics` | [`device_page-diagnostics-en.png`](../media/device_page-diagnostics-en.png); host renders `2026-10-11/`, `2026-10-12-fuel-range-oil/`, `2026-10-22-ev-status-units/` | Only vehicle-reported warnings; demo codes on SIMULATED builds |
| **Trips** | `ui-analytics` | [`device_page-trips-en.png`](../media/device_page-trips-en.png); `2026-10-11-trends/` | Trip computer, trends, score |
| **Service** | `ui-analytics` | [`cockpit_service_schedule.png`](../evaluation/host-renders/2026-10-11-dashboard/cockpit_service_schedule.png) (host) | No emulator capture found |
| **Activity / Drivers / Data privacy** | `ui-analytics` profiles (ADR-089) | `docs/evaluation/host-renders/2026-10-17-profiles/*.png`, `docs/media/activity_log.png`, `drivers_parked.png` | Host renders only |
| **System** (agent graph, memory, language, conversation mode) | `CockpitScreen.kt` + `AgentGraphCard.kt` + `AuroCopilotActivity.SystemControls` | [`device_system-agent-graph.png`](../media/device_system-agent-graph.png) (**viewed**) | **Finding, fixed in this pass:** the card said "live answers do not go through it yet", which has been false since ADR-104. The ADR-105 Voice/Text switch has no capture |
| **OBD adapter chooser** (head-unit build) | `ObdHeadUnit.kt`, `ObdBluetooth.kt` | `host-renders/2026-10-17-obd/obd_choose.png`, `obd_chosen.png` | Head-unit flavour only |

Also in [`docs/media/`](../media/): `device_demo.gif` (README footage, `suite=demo`) and `hero.svg`.

## 3. Feature → implementation → evidence

| Feature | Implementation | Tests | ADR |
|---|---|---|---|
| Verified comfort commands | `tooling/`, `CommandTurnProcessor.route`, `TurnResponder` | Many JVM suites, `ShellOnDeviceProofTest`, `ConfirmationPressDeviceTest` | ADR-017/022/027 |
| Spoken yes/no | `VoiceSession.runAsrTurn` → `processConfirmation` | `HandsFreeVoiceTest` (yes confirms → 24, no → unchanged) | ADR-105 D5 |
| Grounded chat | `agent/chat/*` | `GroundedChatTest`, `GroundedChatWiringTest`, `ChatEvalMain` + `chat_gate.py` | ADR-104 |
| Urdu chat | `knowledge/okf/ur/`, `UrduQueryBridge`, validator | `UrduChatTest`, `UrduQueryBridgeTest`, `KnowledgeAnswerEvalTest` v5, chat gate S4–S5/Q4–Q6 | ADR-106 |
| Explanation routing | `RagKnowledgeTurnLeg.isExplanationQuestion`, `runTurn:419` | `ExplanationRoutingTest` | ADR-107 D5 |
| Hands-free loop | `startHandsFreeConversation`, `HandsFreeConversation` | `HandsFreeConversationTest`, `HandsFreeLabelTest`, `PushToTalkDeviceTest` | ADR-105 |
| Live end-of-speech and noise floor | `SpeechEndpointer`, `AndroidAudioCapture` | `SpeechEndpointerTest`, `RealAudioEndpointingTest` | ADR-105/107 |
| Small talk | `agent/chat/SmallTalk.kt` | `GroundedChatTest` | ADR-104 D3 |
| Analytics and dashboard | `vehicle-integration-analytics`, `ui-analytics` | Host tests, Roborazzi, `AnalyticsDashboardDeviceTest`, `CockpitDeviceTest` | ADR-090–102 |

## 4. AAOS usability observations

- **Good:**
  - 76 dp touch targets (layout floors are enforced by `LayoutRegressionDeviceTest` and
    `CopilotScreenHostTest`).
  - Driving lock.
  - Status words never depend on colour alone.
  - The data origin is stated on every frame.
  - RTL in Urdu.
- **To improve:**
  - Engineer-speak replies and badges.
  - No visual evidence of the hands-free states.
  - The welcome card doesn't teach questions or Urdu.
  - Tapping Stop while the car is speaking lets the reply finish (barge-in isn't wired to Stop).
