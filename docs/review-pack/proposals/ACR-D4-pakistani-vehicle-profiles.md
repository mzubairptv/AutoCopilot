# ACR-D4 — Vehicle profiles for Pakistani cars, filled in or confirmed by the driver

**Status:** ACCEPTED under the owner's standing instruction to auto-approve ACRs, 2026-11-02; implemented in ADR-128, narrowed as recorded there (no service intervals, VIN or field sources; fuel litres on OBD only).
**Owner decisions applied:**
- Civic, City, Corolla, Yaris, Alto, Cultus and Swift;
- fuel tank, reference consumption and service intervals, as data the user fills in or confirms;
- unknown values are left empty, and no figures are invented.

## Change

1. **`VehicleProfile` in `:domain-analytics`:**
   ```text
   VehicleProfile {
     schemaVersion: Int
     profileId: UUID
     make: String            // closed list below, or "Other"
     model: String           // closed list below, or free text under "Other"
     modelYear: Int?
     engineCc: Int?
     fuelTankLitres: Double?            // null = unknown
     referenceConsumptionLPer100Km: Double?
     oilChangeIntervalKm: Int?
     oilChangeIntervalMonths: Int?
     airFilterIntervalKm: Int?
     vin: String?                       // only from ACR-D2, only when the driver confirmed it
     fieldSources: Map<field, FieldSource>   // DRIVER_ENTERED | DRIVER_CONFIRMED | FROM_CAR (VIN)
   }
   ```
   Every numeric field is nullable. A null is shown as "not set" and never replaced by a default.
2. **The shipped catalog is make/model names only:**
   - Honda Civic, Honda City, Toyota Corolla, Toyota Yaris, Suzuki Alto, Suzuki Cultus, Suzuki Swift,
     plus "Other".
   - **It ships with every figure empty.** The figures differ by generation, engine and market, and
     the project has no verified source for them, so it does not invent any.
   - A later rung may add figures only with a cited source per figure (owner's manual page or
     manufacturer sheet), and even then the driver must confirm each one before it is used. Until
     then the driver types them in.
3. **The profile is used only where a figure is set:**
   - **Fuel percentage on OBD:** litres = % × fuelTankLitres. "Litres left" is shown only when the
     tank size is set.
   - **The efficiency metric** (review pack: "efficiency is always unavailable") is compared with
     `referenceConsumptionLPer100Km` only when set, and is worded as "compared with the figure you
     entered".
   - **Service reminders:** "oil change due in ≈ N km" uses the odometer (or accumulated trip
     distance on OBD, labelled as such) and the interval. Reminders are informational, never alerts
     while driving (UX-restricted).
4. **Storage.** Profiles live beside the driver roster (ADR-089), in the sealed activity-log custody,
   one per vehicle scope. Deleting the vehicle profile deletes them.
5. **Surface.** A cockpit "Your car" card, editable only while parked (the driving-mode lock). Each
   field shows its source. The knowledge bundle is unchanged: the profile is driver data, not
   manual text.

## Frozen boundaries touched

- **Memory and data posture** (Phase 0.4 vehicle memory / Phase 0.5 privacy): a new persisted,
  driver-authored store.
- **Analytics derivation.** Efficiency and fuel volume gain a driver-supplied reference; a
  derivation that uses driver-entered numbers must say so.
- **No tool catalog change.** Reading the profile through `query_vehicle_analytics` would need new
  closed kinds, and that is ACR-M1's mechanism, not this one.

## Tests it adds or changes

- `VehicleProfileTest`:
  - every numeric field can be null;
  - a null is never defaulted;
  - `fieldSources` is required for every non-null field;
  - schemaVersion is checked.
- `ShippedCatalogTest` is the structural guard: every shipped model has every figure null, so a
  figure added without a source fails the build.
- `FuelLitresTest`: litres only when the tank is set, otherwise "not set", never an estimate.
- `ServiceReminderTest`: due and overdue cases, no interval means no reminder, and the trip-distance
  fallback is labelled.
- `EfficiencyReferenceTest`: the comparison only when the reference is set, with the wording pinned.
- `ProfileEraseTest`: deleting the profile removes the sealed file.

## Risks

- **Drivers entering wrong figures.** Every derived statement names the figure as theirs.
- **Model ambiguity** (the Civic and Corolla generations differ widely). The model year and engine
  fields are optional, and nothing depends on them.
- **Pressure to pre-fill figures.** The shipped-catalog guard test makes any pre-filled figure a
  deliberate change that must carry its source.
