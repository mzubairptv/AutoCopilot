---
type: metric
title: Trip metrics
description: How AuroCopilot defines a trip and calculates distance, duration, speeds, idle time and hard events.
tags: [trip, distance, duration, average speed, max speed, idle, acceleration, braking, analytics]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/DeterministicAnalyticsEngine.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Trip metrics

All trip numbers are calculated by fixed formulas from recorded speed samples. The assistant reports
them; it does not estimate them.

## What counts as a trip

There is no reliable ignition signal, so a trip is the period from the first sustained movement to the
following sustained stop.

## Distance

Trapezoidal integration of the speed samples over time. Gaps between samples longer than 10 seconds
are not integrated.

## Duration and speeds

- **Duration** — the length of the movement window.
- **Average speed** — distance divided by duration.
- **Maximum speed** — the highest speed sample, converted from m/s to km/h (× 3.6).

## Idle time

Seconds during the trip at or below 0.3 m/s.

## Hard acceleration and hard braking

For each pair of samples, acceleration = change in speed ÷ change in time. At or above 2.5 m/s² counts
as hard acceleration; at or below −2.5 m/s² as hard braking. Events of the same kind closer than
2 seconds apart count once.

## Fuel and energy efficiency

Shown only when the vehicle provides a fuel-rate or battery-power signal and enough samples exist.
See also the [driving score](/analytics/driving-score.md).
