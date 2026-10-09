---
type: help
title: Languages and voice input
description: Which languages AuroCopilot understands and how the microphone works.
tags: [voice, microphone, urdu, roman urdu, language, push to talk]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: aaos-shell/src/main/kotlin/com/aurocopilot/aaos/MicPermission.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Languages and voice input

## Languages

AuroCopilot understands English, Roman Urdu, Urdu script and sentences that mix them. It replies in
the register you used. The screen language can be switched between English and Urdu with the
language button.

## Microphone

Press the microphone button and speak. The app needs the microphone permission; if it was denied,
the screen shows how to grant it in system settings. If no speech is heard, the app says so instead
of guessing what you meant.

## While driving

While the vehicle is moving, typing is disabled and voice is the way to give commands.
