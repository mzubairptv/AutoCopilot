# Copilot launch screen with the background clip (ADR-156), 2026-12-25

- `copilot_welcome_aaos_pane.png`: a Robolectric/Roborazzi host render from `CopilotScreenHostTest`, 893x554 dp (the
  measured AAOS Copilot pane). Robolectric decodes no video, so this is the opaque cover: the same picture the screen
  shows when the clip cannot play.
- `composite_welcome_aaos_pane.png`: **a composite, not a render.** A script put one frame of the shipped clip behind the
  render above, with the code's own opacities (55 % cover, 65 % card). It shows the intended look, not a running app.

Neither is an AAOS display. Playback, looping and the fade have not been seen on a device.
