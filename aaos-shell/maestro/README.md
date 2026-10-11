# Maestro flows for the AAOS shell (OBD-UI plan P6)

**Status: written, not run.** No Android device or emulator was attached when these were authored
(Maestro MCP `list_devices` reported only `chromium`). A flow counts as verified only after
`maestro test` (or the Maestro MCP `run` tool) passes it against a real `device_id`.

The flows address the shell's Compose test tags, which the cockpit root exposes as resource ids
(`testTagsAsResourceId`, pinned by `CockpitTokensTest`). Text matches are used only where no tag
exists (the input field, Send) and assume English chrome.

| Flow | Build | Asserts |
|---|---|---|
| `01_launch.yaml` | any | conversation surface appears |
| `02_rail_parked.yaml` | any | every destination reachable while parked; no rail otherwise |
| `03_simulated_chip.yaml` | `-Paaos.vehicleSource=SIMULATED` | simulated chip + statuses on every vehicle surface, demo codes labelled |
| `04_platform_statuses.yaml` | default (PLATFORM) | no simulated label; unsupported signals listed; codes stated unavailable |
| `05_knowledge_cited.yaml` | any | typed knowledge question shows a "Source:" line |
| `06_unscripted_fake.yaml` | default (demo model) | an unscripted phrase never gets success wording |
| `07_urdu_rtl.yaml` | any | Urdu chrome relabels the rail (screenshot for the RTL check) |
| `08_low_fuel_warning.yaml` | `-Paaos.vehicleSource=SIMULATED -Paaos.simScenario=LOW_FUEL` | the vehicle-raised low-fuel warning appears on Diagnostics, marked simulated |

Run (device already connected): `maestro test aaos-shell/maestro --include-tags=parked`.
Parked flows need the image to report PARKED (plan V-1).
