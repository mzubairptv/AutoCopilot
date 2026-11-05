# ADR-052: Production-readiness pass P7 — the model gets a config seam, a device-capable transport, a real voice, and a real permission derivation

> **D4 amended by ADR-132 (ACR-G1, 2026-11-04):** SIGNATURE_PRIVILEGED is no longer "not runtime-derivable".
> `checkPermission` reports whether this install holds the permission, which is what policy asks.

- **Status:** Accepted (2026-09-26). **Rung P7 of the production-readiness pass** (the planned
  ADR-052 scope, extended with the honest-permission seam).
- **Introduced by:** four findings from the pass's audit, all verified in the tree:
  1. **No way to point the shell at a real model.** `DemoSlmScripts.standard()` was the
     production path; the real engine existed only behind JVM-eval opt-ins, and rung 27's
     device attempt failed honestly (`java.net.http.HttpClient` absent on Android) with the
     device-capable transport written, JVM-verified, and **parked**.
  2. **The shell never bound platform TTS** — `bindGraph` passed no `platformTts`, so replies
     were text-only even though the rung-25 binding existed and was device-proven.
  3. **`ShellPermissionState.granted()` returned `true` unconditionally** — the P1 record had
     narrowed its scope to the car-capability gate and called it sound *because CarService
     re-enforces*, but the chain's own policy gate was asserting grants the package may not
     hold, turning a permission problem into an opaque access error.
  4. **The mic gate had proven the pattern**: derive the platform fact, never assume it.
- **Does NOT need an ACR.** No frozen boundary moves: `SlmBinding` is `:app`-internal
  configuration vocabulary (provider selection is composition-root territory by freeze
  principle 10, which is where this whole rung lives); `LlamaServerInferenceDeviceCapable` is
  a new `:app` engine adapter beside its twins — the ADR-041 precedent for engine bindings in
  the composition root; the graph parameters are additive and trailing (ADR-039 D5 rule); the
  permission state is a shell-internal class. No module edge, dependency set or wire shape
  moves.
- **Amends:** ADR-029 D4 / ADR-046 (the parked device-capable transport lands), ADR-041 D5
  (platform TTS reaches the shell), ADR-048 D6 (the stand-in's scope is discharged, not just
  narrowed).

## Decisions

### D1 — The config seam is a CLOSED enum of transports, and the explicit override still wins

`SlmBinding { FAKE, LLAMA_SERVER_DEVICE, LLAMA_SERVER_JVM }` — transports, not models; the
model identity stays `[LlamaServerInference].MODEL_ID` and changes only through the scorecard
process. An explicit `slmOverride` object beats the enum (a caller that named a transport
named its engine precisely); the fake stays the default of every deterministic rung
byte-for-byte; a selection whose server is not running fails closed at the first turn with the
structured AI_ERROR — the same posture an opted-in engine has always had, so no new failure
shape is invented.

### D2 — The device-capable transport is a separate class sharing the versioned constants

`LlamaServerInferenceDeviceCapable` speaks the identical request (same model id, preamble,
grammar, `temperature = 0.0`, `json_schema`) over `HttpURLConnection` — the transport the
streaming twin already proved present on the API-35 image. Deliberately NOT a transport switch
inside `LlamaServerInference`: the JVM-verified deterministic path stays byte-identical, and
the two transports' differing failure shapes stay stated per class (the ADR-042 D2 reasoning).
A wiring test pins that the device class shares the versioned constants and carries no
`java.net.http` field — the rung-27 finding, made structurally unrepeatable.

### D3 — Platform TTS reaches the shell through a factory-only binding, with a construction-time refusal for the half-specified form

`platformTtsFactory` (plus a required-with-factory `platformTtsWorkDirectory`) is the additive
path for a caller that owns the Context; the explicit `PlatformTtsBinding` still wins. The
graph never invents a work directory — the init `require` fails a factory-without-directory at
construction (the ADR-042 D2 half-bound posture, applied to TTS). The voice session's ternary
consumes the resolved binding, so the fixture/default behaviour is unchanged for every rung
that passes nothing.

### D4 — The car-capability permission gate derives from the platform, with a closed protection table

`PlatformShellPermissionState` reads a closed `CarPermissionProtection` table keyed by the
manifest's three declared car permissions: NORMAL → granted by construction; DANGEROUS →
derived from the package's actual grant (`checkPermission`, the same derivation shape P1 used
for RECORD_AUDIO, because it is the same kind of fact); SIGNATURE_PRIVILEGED → not
runtime-derivable, so the answer is "not grantable here" and a denial surfaces as policy DENIED
with a reason instead of an opaque CarService access error. An id outside the table answers
from the recorded dev-rung posture (true; CarService re-enforces) — the table is narrow
because the manifest is narrow. CarService remains the real enforcement point; what changed is
that the chain's own gate stopped asserting grants the package may not hold.

## Results

- JVM gate unchanged plus 5 (`SlmBindingWiringTest`); `:app` and `:aaos-shell` compile green;
  instrumented suite not re-run (RAM-gated).
- **Not claimed** — no device run of the new transport (a running llama-server on-device is
  the next device pass's work); no TTS audio proof (the rung-25/27 proofs cover the binding's
  behaviour; the shell's wiring is compile-proven); no model-quality claim of any kind. No
  frozen boundary, wire shape, module edge or dependency set moved — **no ACR**.
