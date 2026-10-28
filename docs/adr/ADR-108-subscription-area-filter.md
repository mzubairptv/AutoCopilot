# ADR-108 — A property subscription delivers only its binding's own area

**Status:** accepted 2026-10-28 (Phase 1, step 1a; review-pack finding).
**Kind:** ADR, bug fix inside `:vehicle-integration`. No frozen boundary moves: no wire type, no
catalog entry, no new dependency.

## Problem

`CarPropertyManager.registerCallback(callback, propertyId, rate)` subscribes the whole PROPERTY.
CarService then delivers the change of EVERY area of that property on the one callback.
`AaosVehicleAdapter.subscribeToProperty` read `value.getValue()` and ignored `value.areaId`. So on a
car with per-seat HVAC, the passenger seat's temperature (area 0x0004) went into the driver-side
binding's flow (area 0x0001). It was also published as a `HVAC_TEMPERATURE_CONTROL` `VehicleEvent`.
The dashboard and any event-driven reader would then take the passenger's value as the driver's.
Another area's non-AVAILABLE status was also reported as this capability's subscription error.

`getProperty` and verification read-back were already correct, because they pass `binding.areaId`.

## Decision

`onChangeEvent` returns at once when `value.areaId != binding.areaId`. This happens before the status
check, so another area's status is not this capability's error. Global properties report area 0 and
bind `AaosAreaIds.GLOBAL` = 0, so they are unchanged. `onErrorEvent` is unchanged: reporting an error
for the property is the fail-closed direction.

## Tests

- New: `AaosVehicleAdapterTest` "another seat's temperature change neither updates nor verifies the
  driver-side value". The passenger-side 18 °C change and a passenger-side UNAVAILABLE status leave
  the flow at 22. They emit no event and no subscription error, and the driver-side read stays 22.
  A driver-side 24 °C change still flows.
- Without the fix the test fails: `expected NumberValue(22.0) but was NumberValue(18.0)`.
- `:vehicle-integration:test`: 214 tests, 0 failures. No pinned test changed.

## Evidence level

JVM against `FakeCarPropertyManager`. This is not emulator-verified: the emulator's FakeVehicleHardware
exposes one HVAC area, so the device tests cannot show two areas.
