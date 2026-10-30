# ACR-D2 — More OBD-II data: mode-01 PIDs, VIN (mode 09), pending codes (mode 07), adapter battery voltage (ATRV)

**Status:** ACCEPTED by the owner 2026-10-30; implemented in ADR-119 (the VIN is shown masked and not stored until ACR-D4).
**Owner decisions applied:** mode-01 PIDs 06–09, 0B, 0E, 0F, 10, 1F, 21, 33, 42, 5C, decoded only when
the car reports them supported; mode 09 VIN; mode 07 pending DTCs; ATRV battery voltage. Mode 04 stays
refused.

## Change

1. **New mode-01 PIDs in `ObdLiveVehicleAdapter.PIDS`** (SAE J1979 formulas). Each is polled only when
   the car's own PID-00/20/40/60 support mask lists it (the existing `discoverSupported` path).

   | PID | Capability id (new) | Bytes | Formula | Unit |
   |---|---|---|---|---|
   | 06 | SHORT_FUEL_TRIM_B1 | 1 | `b0 × 100/128 − 100` | % |
   | 07 | LONG_FUEL_TRIM_B1 | 1 | `b0 × 100/128 − 100` | % |
   | 08 | SHORT_FUEL_TRIM_B2 | 1 | same | % |
   | 09 | LONG_FUEL_TRIM_B2 | 1 | same | % |
   | 0B | INTAKE_MANIFOLD_PRESSURE | 1 | `b0` | kPa |
   | 0E | TIMING_ADVANCE | 1 | `b0/2 − 64` | ° before TDC |
   | 0F | INTAKE_AIR_TEMP | 1 | `b0 − 40` | °C |
   | 10 | MAF_AIR_FLOW | 2 | `(256·b0 + b1)/100` | g/s |
   | 1F | RUN_TIME_SINCE_START | 2 | `256·b0 + b1` | s |
   | 21 | DISTANCE_WITH_MIL_ON | 2 | `256·b0 + b1` | km |
   | 33 | BAROMETRIC_PRESSURE | 1 | `b0` | kPa |
   | 42 | CONTROL_MODULE_VOLTAGE | 2 | `(256·b0 + b1)/1000` | V |
   | 5C | ENGINE_OIL_TEMP | 1 | `b0 − 40` | °C |

   - **Support discovery:** PID 5C needs the PID-40 mask, which is already read. Nothing above 0x60
     is needed.
   - **Polling budget:** today's poll is "at most 8 requests per 1 s cycle". With up to 21 PIDs:
     - fast PIDs (0C, 0D, 11, 04) are polled every cycle;
     - every other PID is polled round-robin, one or two per cycle (≈ every 5–10 s);
     - 1F and 21 are polled once per minute.
2. **VIN (mode 09 PID 02).**
   - It is read once per connection after setup, through the same policed transport.
   - The ISO-TP multi-frame reply is reassembled with the existing `ObdReply.lines` + ISO-TP logic
     (ADR-110 / Mode03Decoder).
   - It is validated as 17 characters from `[A-HJ-NPR-Z0-9]`, with the check digit verified only
     where the world-manufacturer code region uses one. Anything else is "VIN not available", never
     a partial VIN.
   - It is shown masked by default (`MA3******…1234`) and stored only in the vehicle profile
     (ACR-D4) when the driver confirms it.
3. **Pending codes (mode 07).** These are the same decoder as mode 03 with response prefix `47`.
   They are shown separately from stored codes ("pending — not yet confirmed by the car"), and their
   fail-closed rules are identical (NO DATA is "no response", never "clean").
4. **ATRV.** The ELM327 measures the voltage at its own OBD pin 16 (`12.6V`). It is added to the
   AT allowlist as a read-only query and decoded as `ADAPTER_SUPPLY_VOLTAGE` (V). It is labelled
   "battery voltage at the OBD port (measured by the adapter)", because it is not the car's own
   reading.
5. **The allowlist (ACR-O1's hard line).**
   - `ObdCommandPolicy` gains exactly: mode `07` (no data bytes), mode `09` with PIDs `00` and `02`
     only, and `ATRV`.
   - Modes 01–03 are unchanged.
   - Mode `04` (clear codes) and every other mode stay refused before a byte is written, on both
     sides of the ADR-110 mirror and in the Bluetooth transport.
   - Every new capability is `writable = false`, `contextOnly = true`, `SAFETY_RESTRICTED`.

## Frozen boundaries touched

- **ACR-O1 (ADR-086/091)**, the read-only OBD command allowlist. Widening it is exactly what ACR-O1
  says needs its own ACR.
- **The capability vocabulary.** There are 13 + 1 new context-only capability ids and new analytics
  `MetricBindings`. No tool catalog entry and no write (ADR-008).
- **Privacy (Phase 0.5).** A VIN is a persistent identifier, hence the masking and confirm-to-store.

## Tests it adds or changes

- `PidDecoderTest`:
  - one golden reply per new PID, and boundary bytes (00, FF);
  - a wrong byte count is null.
- `SupportMaskTest`: an unsupported PID is never polled (asserted on the fake link's sent list).
- `VinDecoderTest`:
  - CAN multi-frame;
  - the pre-CAN 5-line form;
  - 16 or 18 characters, an I/O/Q character, or a missing frame → "not available".
- `Mode07Test`: the mode-03 decoder's suite with prefix 47.
- `AtrvTest`: `12.6V`, `?`, and garbage.
- `ObdCommandPolicyTest`: 07, 0902 and ATRV allowed; 04, 0904, 0A, 2E, 3E, 22F190 and `AT MA`
  refused.
- `ObdPolicyParityTest` (ADR-110): the command list is extended.
- `PollBudgetTest`: 21 supported PIDs never exceed 8 requests per cycle, and the fast PIDs are
  polled every cycle.
- Changed: `ObdLiveVehicleAdapterTest`'s PID-count pins.

## Risks

- **Slow adapters.** Some ELM327 clones fall behind at 8 requests/s, and more PIDs means staler
  values. The round-robin and `DEFAULT_MAX_SAMPLE_AGE` refusal keep stale values off screen.
- **ECUs that answer a supported PID with NO DATA.** These are handled as "no reading"; it is not
  an error.
- **VIN.** A clone that returns another car's cached VIN cannot be detected. The driver confirms it
  before it is stored.
- **ATRV is not the battery's terminal voltage.** It is labelled as measured by the adapter.
