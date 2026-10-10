# ADR-075: Review-plan phase 6 — the cockpit frame, cited knowledge answers on screen, a System status surface, and four audit fixes

- **Status:** Accepted (2026-10-10, user decision "build the UI, no tap controls; layout floors
  re-measured in the device window", filed with the user's direction to complete the plan).
  Implemented in commit `dd051d3`; guardian verdict CLEAR TO PROCEED (F1–F3, F5, N1–N3 fixed before commit). **ADR-recordable, not an
  ACR**: no module edge, dependency, manifest, spec wire shape, tool entry, policy or
  authorization path moved; no on-screen vehicle command (J-3 stays an ACR question).
- **D1 — Cockpit frame.** A left rail (Copilot / Vehicle / System, 76 dp targets) around the
  EXISTING conversation surface, which is unchanged and the launch destination. Vehicle = the
  analytics dashboard at full height; System = a status card (vehicle link + DECLARED data origin,
  driving mode, model status, knowledge section count) plus the existing §20 memory card and the
  language toggle. Destination is retained-session state.
- **D2 — The lock owns navigation (amends ADR-064's surface table, additively).**
  `DrivingSurfaceLock.navigation` (PARKED only). While restrictive the rail is not offered and the
  conversation surface is shown; it is also shown whenever something needs the driver to ACT (a pending
  confirmation, a turn failure, a recoverable memory or bind error — sticky, non-actionable facts
  such as a past write failure do not pin it, guardian N1), and the rail is not offered while
  forced, so a tap can never be ignored — so ADR-064 D2/D3's always-present items
  (mic, §13.2 controls, stated failures, the badge) are never on a destination the driver is not
  seeing. Vehicle and System carry the badge and, on a SIMULATED build, the simulated-data chip
  (ADR-072 D6). The dashboard stays reachable while moving through the conversation surface's
  inline toggle, as before.
- **D3 — Citations.** `UiReply.sources` (an L1 display field, default empty) carries a knowledge
  answer's cited `Concept › Section` titles; the shell renders a localized "Source: …" line (the
  separator is a resource) only when sources exist. **Limit:** spoken (push-to-talk) turns carry no
  sources — `VoiceTurnOutcome` has no knowledge field; their answers are not cited on screen.
- **D4 — Status honesty.** A closed `:app` `ModelStatus` (seven distinct resources — an absent model
  never reads as a working one); `availability()` is lock-free; the status is snapshot state; an
  undeclared origin reads "connected", never "from the car"; the section count appears only when the
  knowledge leg is bound.
- **D5 — Audit fixes.** I-11 (`CarPermissionProtection` gains CAR_ENERGY, CAR_POWERTRAIN,
  CAR_ENGINE_DETAILED; a test requires a tier for every manifest car permission); I-12 (an unknown
  stored register is skipped, never coerced to EN); I-15 (no analytics toggle without a dashboard);
  I-17 (a localized distance resource).
- **Owed (device window, guardian F4), in order:** `LayoutRegressionDeviceTest` (all four states —
  the 168 dp rail narrows the conversation surface, and the confirmation and expanded-memory floors
  have thin headroom; a failing floor changes the layout, never the floor), `DrivingModeSurfaceDeviceTest`,
  `ConfirmationPressDeviceTest`, `ChromeLanguageDeviceTest` (RTL rail), `AccessibilityDeviceTest`,
  `AnalyticsDashboardDeviceTest`, `PushToTalkDeviceTest`, `ShellOnDeviceProofTest`,
  `DemoTranscriptDeviceTest`, and the new `CockpitDeviceTest` (forces PARKED via the mode seam; covers the locked arm). Also AAOS DEPENDENT: re-confirm the
  CAR_POWERTRAIN tier on the image (if it is `normal`, the shell is only more restrictive).
- **DATA REQUIRED:** the new Urdu strings are on the native-review sheet addendum, outside ADR-069.
