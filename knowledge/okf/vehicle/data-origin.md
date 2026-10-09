---
type: policy
title: Where vehicle data comes from
description: Where AuroCopilot's vehicle data comes from, that no OBD-II adapter is needed, and how stale or missing values are labelled.
tags: [data source, obd, obd-ii, adapter, stale, unavailable, provenance]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosVehicleAdapterFactory.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Where vehicle data comes from

## Data source

AuroCopilot reads vehicle values from Android Automotive's vehicle property service. On an emulator,
that service is the emulator's own vehicle simulation, not a real car.

## No OBD-II adapter needed

AuroCopilot does not use or require an OBD-II adapter. Every screen works without one.

## Labels

Values are marked when they are stale, unavailable or not supported. A missing value is never
replaced with an estimate.
