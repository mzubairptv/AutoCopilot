---
type: policy
title: گاڑی کا ڈیٹا کہاں سے آتا ہے
description: آرو کوپائلٹ کا گاڑی کا ڈیٹا کہاں سے آتا ہے، او بی ڈی اڈاپٹر کی ضرورت کیوں نہیں، اور پرانی یا غائب قدروں پر لیبل کیسے لگتا ہے۔
tags: [data source, obd, obd-ii, او بی ڈی, اڈاپٹر, نقلی, سمیولیٹڈ, ڈیمو, پرانا, غائب]
timestamp: 2026-10-27
language: UR
trust_level: project_authored
source: AuroCopilot repository (agent-translated from vehicle/data-origin, not native-reviewed)
source_ref: vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/aaos/AaosVehicleAdapterFactory.kt; vehicle-integration/src/main/kotlin/com/aurocopilot/vehicleintegration/ScriptedDriveVehicleAdapter.kt
vehicle_scope: generic
safety_critical: false
version: 1
---

# گاڑی کا ڈیٹا کہاں سے آتا ہے

## ڈیٹا کا ذریعہ

آرو کوپائلٹ گاڑی کی قدریں اینڈرائیڈ آٹوموٹو کی وہیکل پراپرٹی سروس سے پڑھتا ہے۔ ایمولیٹر پر یہ سروس ایمولیٹر
کی اپنی نقلی گاڑی ہوتی ہے، اصل کار نہیں۔

## نقلی ڈیٹا

آرو کوپائلٹ کا مظاہرے والا بلڈ اس کے بجائے اپنا بلٹ اِن ڈرائیو سمیولیٹر استعمال کر سکتا ہے: دس منٹ کی ایک
مقررہ، بار بار چلنے والی ڈرائیو جس میں رفتار، فاصلہ، ایندھن اور انجن کی قدریں یکساں ہوتی ہیں۔ ایسے بلڈ پر
اسکرین ہمیشہ SIMULATED DATA کا لیبل دکھاتی ہے، اور سفر اور تجزیے کے جواب بتاتے ہیں کہ ڈیٹا نقلی ہے۔ کوئی
نقلی قدر اصل گاڑی سے نہیں آتی۔

## او بی ڈی اڈاپٹر کی ضرورت نہیں

آرو کوپائلٹ OBD-II اڈاپٹر نہ استعمال کرتا ہے نہ اسے اس کی ضرورت ہے۔ ہر اسکرین اس کے بغیر کام کرتی ہے۔

## لیبل

جو قدریں پرانی، دستیاب نہیں یا سپورٹ نہیں، ان پر نشان لگایا جاتا ہے۔ کسی غائب قدر کی جگہ کبھی اندازہ نہیں رکھا جاتا۔
