---
type: feature
title: What AuroCopilot can do
description: The capabilities of the AuroCopilot in-car assistant and their limits.
tags: [features, help, capabilities]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: docs/FEATURES.md
vehicle_scope: generic
safety_critical: false
version: 1
---

# What AuroCopilot can do

AuroCopilot is a local, offline assistant for Android Automotive. It understands English, Roman Urdu,
Urdu script and mixed sentences.

## Vehicle commands

It can read the cabin climate and audio state and change cabin temperature, climate power, fan speed
and audio volume. See [supported commands](/app/commands.md). Every change is checked against the
vehicle afterwards: AuroCopilot only says a change succeeded when the vehicle reports the new value.

## Trip and driving information

It can answer questions about the current and recent trips — distance, duration, average and maximum
speed, idle time and the driving score — using only recorded data. See [trip metrics](/analytics/trip-metrics.md).

## Knowledge answers

It can answer questions from this local knowledge bundle and shows which document an answer came from.
If the bundle has nothing relevant, it says so.

## What it cannot do

- It cannot control lights, wipers, doors, windows, seats, driving functions or anything safety-related.
- It does not diagnose faults; it can explain what a diagnostic code's structure means.
- It never invents a measurement the vehicle did not provide.
