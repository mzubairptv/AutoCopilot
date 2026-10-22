# ADR-096 — Urdu number words verified against published references; diacritized and variant spellings

**Date:** 2026-10-22
**Status:** ACCEPTED. Implemented and tested; the guardian returned **CLEAR TO PROCEED**, and its
finding was fixed.
**Decision source:** the user asked to solve the native-Urdu check of ADR-094's number words. With
no native speaker available, they chose reference verification ("Verify against references").
**Amends:** ADR-094 D3 (`TextNormalizer` v2 → v3).

## Decisions

- **D1 — every Urdu-script number word checked against three published references:**
  - Wikiversity, "Urdu Numbers" (https://en.wikiversity.org/wiki/Urdu_Numbers);
  - Ling, "Urdu numbers" (https://ling-app.com/blog/urdu-numbers/);
  - the Rekhta dictionary (https://www.rekhtadictionary.com/meaning-of-chhabbiis).

  The three agree on the value of every word in the table. No entry was wrong.
- **D2 — attested variants added.**
  - Urdu script: چھببیس (26), which both tables spell this way, alongside Rekhta's چھبیس.
  - Roman Urdu: sifr, giarah/giara, taees/tayees, sataees, unnatees, navvay/navve.

  None is an English word or a common Roman-Urdu non-number word (guardian check).
- **D3 — diacritized words match.**
  - Combining marks (zabar, zer, pesh, shadda) are allowed **between** letters, as dictionaries
    print them (چَھّبِیس). The match is looked up with its marks removed.
  - Marks are **not** allowed after the last letter: a trailing mark still means a longer word
    (ADR-094's boundary rule). The guardian found that the first draft broke this, so that
    decomposed "در بارۂ" ("regarding") folded to 12 and would have grounded an invented value in
    ADR-093's gate. It is fixed, tested and mutation-checked.
  - Linear-time pattern; no backtracking risk (guardian measured).
- **D4 — `TextNormalizer.VERSION` 2 → 3.** The matching behaviour changed, and the owed set-5
  measurement is labelled by version.

## What this is not

A reference check, **not a native human review**. The review sheet says so, and its rows still want a
native speaker's tick. ADR-094's exclusions stand (ایک, نو, بیس, دو, اسی, سو and the Roman
homographs).

## Gates

- `:agent` test suite: **243 / 0** (TextNormalizerTest 16 / 0).
- Mutation check: restoring the trailing-mark pattern fails the new test.
- The full multi-module gate was not run this rung (host memory; the user asked to skip full runs).
  Nothing outside `:agent` changed.
