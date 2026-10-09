---
type: data_field
title: Vehicle data fields
description: The vehicle signals AuroCopilot can show, their units, and why some may be missing.
tags: [telemetry, speed, rpm, fuel, gear, ignition, temperature, sensors, unavailable]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: vehicle-integration-analytics/src/main/kotlin/com/aurocopilot/vehicleintegration/analytics/AdapterVehicleDataProvider.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Vehicle data fields

AuroCopilot reads signals through Android Automotive's vehicle property service. It shows a signal
only when the vehicle exposes it and the app is allowed to read it.

## Signals

- **Vehicle speed** — from `PERF_VEHICLE_SPEED`, delivered in metres per second and displayed in km/h.
- **Engine RPM** — from `ENGINE_RPM`.
- **Fuel level** — from `FUEL_LEVEL`.
- **Gear** — from `GEAR_SELECTION`.
- **Ignition state** — from `IGNITION_STATE`.
- **Outside temperature**, **cabin temperature setting**, **climate power**, **fan speed** and **audio volume**.
- Engine coolant temperature, engine load and throttle position are listed by the app but are shown
  only if the vehicle provides them.

## Why a signal can be missing

- **Not supported** — the vehicle does not expose the signal at all.
- **Not permitted** — the signal needs a permission this app does not hold. Some powertrain and engine
  signals require a permission only manufacturer-installed apps can receive.
- **Unavailable** — the vehicle exposes the signal but returned no value this time.
- **Stale** — the last value is old; the screen marks it.

AuroCopilot never fills a missing signal with an estimate. See [where vehicle data comes from](/vehicle/data-origin.md).
