# ADR-156 — A parked-only background video on the Copilot launch screen

**Status:** accepted 2026-12-25 by the owner ("yes approve ADR-156, build it and commit locally"). **Kind:** ADR. It
**amends ADR-102 D2**, which allowed motion only for values easing while parked. No module edge, dependency, permission,
manifest entry, wire field, tool-catalog entry or string changes.

## Context

- The owner wants a video background, made with Google Flow, on the Copilot launch screen behind the "what this car can
  do" card.
- ADR-102 permits motion only while the car is PARKED, and only as a value easing toward a new reading. A decorative loop
  is a new kind of motion, so it needs its own decision.

## Decision

- **D1. One decorative clip, one place.** `res/raw/copilot_backdrop.mp4` plays behind the launch card. It carries no
  information, has no sound and is hidden from TalkBack. No other surface gets video by this ADR.
- **D2. When it shows** is one pure function, `backdropMode`. HIDDEN unless all of these hold:
  - the **observed** `UxMode` is PARKED. DRIVING and UNKNOWN never show it, and bench mode (ADR-136) does not open it;
  - the graph has bound (no decoder beside the startup work) and no conversation is on screen;
  - no failed turn, memory problem or microphone problem is being stated;
  - neither the memory nor the analytics panel is open;
  - the device allows animations;
  - the window is no wider than 2.2:1. A shorter one (the on-screen keyboard) would lift the glow behind the status pills.
- **D3. It pauses**, keeping its frame, while a turn is in flight or a hands-free conversation runs, so the decoder does
  not compete with the on-device models. It also pauses when the window is not visible.
- **D4. Failure is the old screen.** An opaque cover in the background colour thins to 55 % only after the player reports
  `MEDIA_INFO_VIDEO_RENDERING_START`. A clip that cannot open or decode is released and logged; the driver sees the screen
  as it was before this ADR.
- **D5. Readable text.**
  - The launch card is 65 % solid only while a frame is showing (100 % otherwise). On the measured 893x554 dp AAOS pane it
    covers nearly all of the glow, so a solid card would hide the clip. Its words keep at least 4.5:1 over the clip's
    brightest pixel (tested); "Try saying" uses the stronger text colour there. The chips stay solid.
  - The mic status line, the one bare line that can sit on the glow, gets a dark plate drawn outside its bounds.
  - Nothing is measured differently: the clip is a sibling behind the column.
- **D6. Platform player.** `TextureView` and `android.media.MediaPlayer`, no player library. The decoder is held only while
  the surface exists.

## The clip

- Made by the owner in Google Flow, 2026-12-25 (8 s, 1280x720, 24 fps, H.264 with AAC). The prompt asked for an aurora low
  over a dark horizon, with no text, logos, people, cars or buildings.
- Processed with ffmpeg: the last 1.5 s cross-faded into the first 1.5 s (the clip's own ends did not match), the sound
  removed, and the green moved to teal because **green means "verified"** in this palette. Result: 6.5 s, 156 frames,
  1,003,774 bytes, SHA-256 `5b94a446b0d718a59a392658eea2c8bb5ebaf760efd9fb11cccdceae5b3c8565`.
- Loop seam: SSIM 0.9946 between the last and first frame; the worst ordinary step in the clip is 0.9927.
- A replacement clip needs its brightest pixel measured again (`CopilotBackdropTest`).

## Recorded, not fixed

- **Not seen on a device.** Playback, the fade, the loop's smoothness in `MediaPlayer`, and the CPU, GPU and memory cost are
  unmeasured. The emulator may decode in software.
- The layout floors (`LayoutRegressionDeviceTest`) were not re-run; the change adds nothing to the measured column.
- An INFO_ONLY build has no driving-state source, so it stays UNKNOWN and never shows the clip.
- The wake word's standby listening (ADR-150) does not pause the clip.
- The terms of the owner's Google Flow plan (use in an app, watermark) are the owner's to confirm. No visible watermark was
  seen in the sampled frames.

## Gates (2026-12-25)

- 14 new tests: 8 in `CopilotBackdropTest` (the whole D2/D3 rule, the crop, the contrast) and 6 in `CopilotScreenHostTest`.
- Mutation check: removing the parked-only line fails 3 of them; the file was restored byte for byte.
- JVM suite: **2651 tests, 0 failures, 3 skipped** (2637 + 14). The first full run was stopped by the host's memory pressure;
  the remaining modules and all of `:aaos-shell` were run after it, on the final code for `:aaos-shell`, the only module changed.
- Demo 16/16; debug and androidTest APKs assemble (the clip is stored uncompressed); `:aaos-shell:lintDebug` 0 errors and no
  new warning; `verify-setup.sh` PASS.
- Guardian audit: CLEAR TO PROCEED. Fixed from it before commit: the frame signal (it was `onSurfaceTextureUpdated`, which a
  resize also fires), an animation label the string guard rejects, no clip while the graph binds, and no clip behind a
  stated microphone problem.
