---
type: control
title: Vehicle controls
description: Which vehicle settings AuroCopilot can change, how a change is confirmed, and which controls it does not have.
tags: [controls, climate, fan, volume, lights, wipers, unsupported, verification]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: tooling/src/main/kotlin/com/aurocopilot/tooling/CommandExecutor.kt
vehicle_scope: generic
safety_critical: false
version: 2
---

# Vehicle controls

## Controls AuroCopilot has

Cabin temperature, climate power, fan speed and audio volume — each only when the vehicle exposes it
and the app is permitted to change it. Ranges are listed in [supported commands](/app/commands.md).

## How a change happens

Each request is checked against policy and permissions, sent to the vehicle, and then read back.
Success is reported only when the read-back value matches the request. A value within a small
tolerance of the request is reported as "close to" the requested value, not as an exact match. If the
vehicle refuses, does not answer, or reports a different value, AuroCopilot says so and does not
claim success.

## On a simulated build

When AuroCopilot runs on its drive simulator, a change updates the simulated vehicle only, and the
screen shows a SIMULATED DATA label throughout.

## Controls AuroCopilot does not have

Lights, wipers, doors, locks, windows, mirrors, seats, driving modes and any safety-related function.
These are not available through voice or text, by design.
