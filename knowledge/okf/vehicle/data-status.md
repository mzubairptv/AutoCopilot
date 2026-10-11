---
type: help
title: Data status labels and gauges
description: What the Live, Simulated, Current, Stale, Waiting, Unavailable and Not available to this app labels mean, and how the gauges on the Live screen are drawn.
tags: [warning, low fuel, status, label, live, simulated, stale, waiting, unavailable, not available, gauge, dial, scale, beyond scale]
timestamp: 2026-10-10
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/DataStatus.kt; ui-analytics/src/main/kotlin/com/aurocopilot/ui/analytics/GaugeModel.kt
vehicle_scope: generic
safety_critical: false
version: 2
---

# Data status labels and gauges

Every value on the Live, Diagnostics and Trips screens carries a status label in words, so its
meaning never depends on colour alone.

## Status labels

A status label tells you what a value can mean. There are three labels for a recent value and four
for a value that is old, missing or not offered.

### Live, Simulated and Current labels

- **Live** — a recent value read from the car's vehicle property service.
- **Simulated** — a recent value from the built-in drive simulator on a demonstration build. It is
  not a measurement.
- **Current** — a recent value whose source the app was not told. It is not described as coming
  from the car.

### Stale label

The last value is more than five minutes old. It was true when read, and may not be true now.

### Waiting label

The car publishes this signal, but no value has arrived yet.

### Unavailable label

The car publishes this signal, but the read failed or the value is not available right now.

### Not available to this app label

The signal is not offered to AuroCopilot: either the car does not publish it, or the app is not
allowed to read it. It is listed so its absence is visible, and it is never shown as zero.

## Gauges

The Live screen draws a dial or bar only for speed, engine speed, coolant temperature, and values
measured in percent, such as fuel level. Every other signal is shown as a number in a tile.

The dial's range is a drawing scale, not a normal operating range for your vehicle: speed is drawn
up to 240 km/h, engine speed up to 8000 rpm, coolant temperature up to 150 °C, and percentages from
0 to 100. No warning band is drawn. A value outside the scale is still printed exactly, and the
gauge says it is beyond the scale.

## Vehicle warnings

The Diagnostics screen lists only warnings the car itself reports. Today that is the low-fuel
warning, when the car offers it to the app. AuroCopilot never decides on its own that a value is
too high or too low. If the car offers no warning signal, the screen says so instead of saying
there are no warnings. A warning that has not been read recently is shown as having no current
value. On a demonstration build, the simulated car raises its low-fuel warning below 15 percent
fuel, and that warning is marked as simulated.

## While driving

The Live, Diagnostics and Trips screens are offered only while the car is parked. While it is
moving, or its driving state is not known, the conversation screen is shown.
