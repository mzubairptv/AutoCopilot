---
type: index
title: AuroCopilot knowledge bundle
description: Entry point of the local knowledge base AuroCopilot answers from — what it covers and how it is maintained.
tags: [bundle, help]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: knowledge/okf/index.md
vehicle_scope: generic
safety_critical: false
version: 1
---

# AuroCopilot knowledge bundle

This bundle is an [Open Knowledge Format](https://agentic-ai.readthedocs.io/en/latest/Standards/open-knowledge-format/)
(OKF v0.1) directory: one Markdown file per concept, YAML frontmatter, ordinary Markdown links.
It is compiled at build time into the app's offline knowledge asset; nothing is fetched at runtime.

## What it covers

- [App features](/app/features.md), [supported commands](/app/commands.md),
  [languages and voice](/app/voice-and-languages.md), [offline operation and privacy](/app/offline-and-privacy.md)
- [Vehicle data fields](/vehicle/data-fields.md), [vehicle controls](/vehicle/controls.md),
  [where vehicle data comes from](/vehicle/data-origin.md), [data status labels and gauges](/vehicle/data-status.md)
- [Trip metrics](/analytics/trip-metrics.md) and the [driving score](/analytics/driving-score.md)
- [Diagnostic trouble code structure](/diagnostics/dtc-structure.md)
- [Warning lights](/warnings/warning-lights.md) and [general maintenance](/maintenance/general.md)

## Content rules

- Facts about AuroCopilot itself cite the source file they describe (`source_ref`).
- General automotive content is marked `curated_technical` and names its source.
- No manufacturer-specific value (pressures, fluids, intervals, code meanings) is included without an
  authoritative source. When the bundle does not know, AuroCopilot says so rather than guessing.
