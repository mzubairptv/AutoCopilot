---
type: command
title: Supported commands
description: The eight vehicle tools AuroCopilot can use, with their allowed ranges and example phrasings.
tags: [commands, tools, climate, hvac, audio, volume, fan, temperature]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: tooling/src/main/kotlin/com/aurocopilot/tooling/MvpToolCatalog.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Supported commands

AuroCopilot has a fixed set of eight tools. It cannot use anything outside this list.

## Reading information

- **Vehicle capabilities** — which features the vehicle exposes.
- **Vehicle state** — the current values of the exposed features.
- **Climate state** — cabin temperature setting, climate power and fan speed.
- **Audio state** — the current audio volume, where the vehicle exposes it.

## Changing settings

- **Cabin temperature** — 16 to 30 degrees Celsius, for the driver, front passenger or all zones.
  Example: "set the temperature to 22", "temperature 22 pe set kar do".
- **Climate power** — turn the climate system on or off, per zone.
- **Fan speed** — level 0 to 7, per zone.
- **Audio volume** — 0 to 100, on the drive simulator only.

A value outside the allowed range is refused rather than adjusted. Some changes may ask you to confirm
first; answer "yes" or "no".

## How results are reported

After a change, AuroCopilot reads the value back. "Done" means the vehicle changed and reported the
requested value; temperature allows a small rounding difference, and the reply states the value the
vehicle reported. "No change needed" means it was already exactly at that value. If the vehicle reports
a value further off, even a close one, or nothing, AuroCopilot says the change could not be confirmed. See [vehicle controls](/vehicle/controls.md).
