---
type: policy
title: Offline operation and privacy
description: AuroCopilot runs entirely on the vehicle, stores nothing without consent, and sends nothing off the vehicle.
tags: [privacy, offline, memory, consent, data, encryption]
timestamp: 2026-10-09
language: EN
trust_level: project_authored
source: AuroCopilot repository
source_ref: memory/src/main/kotlin/com/aurocopilot/memory/MemoryPersistence.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# Offline operation and privacy

## Offline

AuroCopilot needs no internet connection and no account. Its language understanding, its knowledge
and its trip analytics all run on the vehicle. AuroCopilot works without the internet. Conversations and vehicle data are never sent anywhere.

## What is stored

Nothing is remembered between drives unless you allow it. The memory settings have separate switches
for conversation history, preferences and vehicle memory, and every switch starts off. Stored data is
encrypted on the device. Clearing conversation history works at any time, even with saving switched off.

## Trip history

Completed trips are kept in a local file on the device so trip comparisons can be shown.
