---
type: metric
title: Driving score
description: The components, formulas, weights and coverage of the AuroCopilot driving score.
tags: [driving score, score, smoothness, braking, consistency, idle, efficiency, coverage]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/DeterministicAnalyticsEngine.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Driving score

The driving score (0–100) is a weighted average of the components that had enough data. It is an
indicator of driving style from speed data only, not an assessment of safety.

## Components

- **Smooth acceleration** — 100 − 25 × hard accelerations per hour, clamped to 0–100.
- **Braking behaviour** — 100 − 25 × hard brakings per hour, clamped to 0–100.
- **Speed consistency** — 100 − (coefficient of variation of moving speed ÷ 0.35) × 50, clamped.
  Needs at least 3 moving samples.
- **Idle time** — 100 − 200 × (idle seconds ÷ trip seconds), clamped.
- **Efficiency** — 100 × (reference consumption ÷ actual consumption), clamped; only when a reference
  and a consumption signal exist.

Trips shorter than 60 seconds get no acceleration or braking component.

## Coverage

A component without data is left out rather than scored zero. Coverage is the share of the total weight
that had data, so a score built from part of the components is shown with its coverage. If no
component had data, there is no score and the reason is stated.
