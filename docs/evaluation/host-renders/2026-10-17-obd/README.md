# Host renders — the OBD-II adapter card (ADR-091, 2026-10-17)

Captured by Roborazzi from `ObdAdapterCardHostTest` (Robolectric, JVM) in the shell's colour scheme.
Not an AAOS display, no Bluetooth, no car: the card's states are driven by test data.

- `obd_choose.png` — paired devices by name, each with "Use this adapter"; the read-only promise first.
- `obd_chosen.png` — the chosen adapter, "Read codes now" and "Stop using this adapter". No clear-codes control exists.
