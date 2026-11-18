# Copilot screen (ADR-143), host renders, 2026-11-18

Robolectric and Roborazzi, from `CopilotScreenHostTest` in `:aaos-shell` — the first host renders of this surface. The screen
is composed in the shell's own theme and chrome language:

- `copilot_welcome.png` — first launch: the status row and the welcome card.
- `copilot_conversation.png` — two verified commands and a sourced answer; one status row of pills.
- `copilot_confirmation.png` — a write waiting for the driver's yes: the prompt in words, Yes filled, No outlined.
- `copilot_driving.png` — driving: the field and Send are not rendered, and the mode pill says why.
- `copilot_urdu.png` — Urdu chrome with an Urdu reply, right to left.
- `copilot_in_flight_simulated.png` — simulated data and a turn in flight.
- `copilot_compact.png` — a 720 dp window: the compact input row of ADR-103.
- `copilot_narrow_driving_simulated.png` — a 600 dp window while driving on simulated data with a close-match verdict:
  the pills wrap whole onto three lines and no word is cut.

They are not an AAOS display: a 1240x680 dp window (and 720x600 and 600x560 dp ones) with no rail, no system bars and no CockpitScreen
around it, and no car service. The measured layout floors (`LayoutRegressionDeviceTest`) are device proofs and were not
run for this rung. The conversations are fixtures, not turns the app produced.
