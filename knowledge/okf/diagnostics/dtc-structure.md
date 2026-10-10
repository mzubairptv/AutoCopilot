---
type: dtc
title: Diagnostic trouble code structure
description: How a five-character diagnostic trouble code (DTC) such as P0301 is put together, and what AuroCopilot can and cannot tell you about one.
tags: [dtc, trouble code, diagnostic, check engine, obd, p code, fault code]
timestamp: 2026-10-09
language: EN
trust_level: curated_technical
source: SAE J2012 / ISO 15031-6 code format (general structure only)
source_ref: SAE J2012 code-format convention, as commonly documented; no code definitions imported
vehicle_scope: generic
safety_critical: false
version: 1
---

# Diagnostic trouble code structure

A diagnostic trouble code has five characters, for example `P0301`.

## First character: system

- **P** — powertrain (engine, transmission)
- **B** — body
- **C** — chassis
- **U** — network and communication between control units

## Second character: who defined it

- **0** — a generic code, defined by the standard and shared across manufacturers.
- **1** — a manufacturer-specific code; its meaning depends on the vehicle maker.
- **2** and **3** — depend on the system letter. For powertrain (P) codes, P2 codes are generic and
  P3 codes are split between generic and manufacturer-specific ranges. For B, C and U codes, 2 is
  manufacturer-specific and 3 is reserved.

## Remaining three characters

The subsystem and the specific fault, within the range set by the first two characters.

## What AuroCopilot can tell you

AuroCopilot can explain the structure of a code. This bundle does not yet contain the meanings of
individual codes, because those must come from an authoritative source, and manufacturer-specific
codes differ between vehicles. For the meaning of a specific code, use the vehicle's service
information or a qualified technician.

## Where codes come from

Android Automotive does not give ordinary apps access to the vehicle's stored fault codes, so
AuroCopilot does not read codes from the vehicle. It can explain the structure of a code you read
elsewhere.
