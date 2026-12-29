# ADR-163 — A number about another part of the car changes no setting

**Status:** accepted 2026-12-29 by the owner ("yes"). **Kind:** ACR (freeze §15). **Amends:** ADR-093 (what grounds a write).

## Problem

A number alone grounds a fan, volume or temperature write when no known device is named. That is what makes "make it 24" work. A device the app
does not know was not noticed, so if the model picked the wrong tool, "drive at speed 80" set the volume to 80, "put the car in gear 3" the
fan to 3 and "speed 20 kar do" the temperature to 20. Shown with a scripted model (ADR-162, "Still open"); not seen from a real one, and not
yet tried on one.

## Change

When the sentence names another part of the car (`OTHER_CAR_WORDS` in `IntentValidator`: speed, gear, brake, engine, tyre, seat, radio and the
like, in English, Roman Urdu and Urdu), a number alone no longer counts and the reply asks for a clearer request. A setting that is named is
not affected: "fan speed 3 kar do" and "set the fan to 3 while I drive" work as before.

## Cost

- "Speed 3 kar do", meant for the fan, now gets a question: the fan has to be named.
- "It is too hot to drive, make it 22" gets a question too, because "drive" is on the list.

## Limits

- The list is closed. A word it misses leaves the old rule. The stricter form, accepting a bare number only when every other word is known,
  would close that and would also question many ordinary sentences; it was not taken.
- "Gaari" and "car" are not on the list, because "gaari 22 pe kar do" means the cabin.
- "Engine temperature 22" names a temperature, so this rule does not stop it.

## Measured

A model that writes exactly the number that was said, on each of the three settings: 13 sentences about other parts of the car, 39 attempts,
none reached a setting; 6 ordinary commands still did. Host tests: tooling 198, agent 386, voice 66, app 446, all pass.

In CI on commit f23fbf1 no command was lost (figures in ADR-162). These 13 sentences have been tried only with the scripted model: the
guardrail set v1 was written before them and is not edited after a run, so a v2 is needed to try them on the real ones.
