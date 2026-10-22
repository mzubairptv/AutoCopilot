# Generic AI-Powered Android Automotive Platform
## Technical Feasibility & Architecture Report — Phase 0

**Status:** Research report only. No application code, no fabricated APIs.
**Target:** Real-world AAOS vehicles. **Current dev environment:** Android Studio + AAOS Emulator, zero physical hardware.

---

## 0. How to read this report

Every section below is written to answer one question first: **is this real, or is this aspirational?** Where a capability is confirmed against current AOSP/Android source, it's marked ✅. Where it depends on an OEM decision outside your control, it's marked 🔒. Where it's a design choice you're free to make, it's marked 🛠️. Sources are listed at the end — nothing here is fabricated or guessed at the API-signature level.

---

## 1. Exact Interpretation of the Product

You are building a **three-layer, OEM-independent AI automotive platform**:

1. **AI Application Layer** — a local-first conversational assistant (Urdu/English/Roman Urdu/code-switch), with tool-calling, RAG, and memory, that reasons about a car in terms of abstract *capabilities* rather than any one vehicle's implementation.
2. **Vehicle Abstraction Layer (VAL)** — a stable internal contract (`VehicleCapability`, `VehicleAdapter`) that the AI talks to, regardless of what's underneath.
3. **Vehicle-Specific Integration Layer** — swappable adapters (`MockVehicleAdapter` today, `AAOSVehicleAdapter` and eventually `OEMVehicleAdapter` later) that do the real, platform-specific work.

The product is **not** "install on any car and control everything." It is closer to: *a portable AI co-pilot brain that can be wired into whatever a given vehicle's platform actually exposes, and that degrades gracefully — via `UNSUPPORTED_CAPABILITY` — when it doesn't.* That framing is what makes the architecture honest and durable, and it's the correct one to keep.

---

## 2. Feasibility Snapshot

| Capability | Without OEM cooperation, on a real AAOS car | Notes |
|---|---|---|
| Read static vehicle info (make/model/basic config) | ✅ Yes — `CAR_INFO`, protection level **normal**, auto-granted at install | No user prompt needed |
| Read speed, gear/powertrain state, driving state, pedals | ✅ Likely — protection level **dangerous**, runtime-grantable like camera/location | Google has been actively *expanding* this "3P" (third-party) read permission group in recent AOSP releases |
| Read HVAC/seat/door/window *state* | 🔒 Mixed — many of these sit behind **signature\|privileged** | Depends on exact property; must check per-property protection level |
| **Write** HVAC temperature/fan/AC | 🔒 No — `CONTROL_CAR_CLIMATE` is **signature\|privileged** | Requires OEM allowlisting or priv-app signing |
| **Write** doors, windows, seats, airbags, ADAS settings | 🔒 No — all **signature\|privileged** or higher | By design — these are safety/liability sensitive |
| Media, navigation, parking, EV-charging, IoT apps | ✅ Yes — via **Android for Cars App Library**, normal Play Store distribution | This is Google's actual sanctioned third-party path into the car |
| Full voice control of vehicle functions (become "the" car assistant) | 🔒 No, unless designated **Voice Interaction Assistant (VIA)** by the OEM | This is the real production path — see §15 |
| Everything above, in the AAOS emulator with Mock/fake VHAL | ✅ Yes, all of it | Because the fake VHAL grants whatever you configure — see §5, §14 |

**One-line summary:** *Reading* a meaningful set of non-sensitive properties is realistically achievable as a normal, Play-Store-distributed app. *Writing* to comfort/climate/body systems, and becoming the primary voice assistant for the car, is **gated by the OEM** — either through privileged-permission allowlisting or through being selected as the vehicle's Voice Interaction Assistant. There is no publicly documented way around this on a commercial, non-rooted AAOS vehicle, and there shouldn't be — it exists for safety and liability reasons.

---

## 3. The Ten Feasibility Questions, Answered Directly

**Q1 — Can a third-party AAOS app control HVAC on a real AAOS vehicle?**
Not through normal Play Store distribution. `CONTROL_CAR_CLIMATE` is a `signature|privileged` permission — the OS will not grant it unless the app is either signed with the device's platform key or explicitly allowlisted by the OEM in `/etc/permissions/privapp-permissions-*.xml`. A sideloaded or Play-installed third-party APK cannot self-grant this.

**Q2 — Which vehicle properties are accessible through public APIs?**
Properties under protection level `normal` (e.g. static `CAR_INFO`) are auto-granted. Properties under `dangerous` (e.g. `PERMISSION_SPEED`, `CAR_POWERTRAIN` for gear, driving state, pedal position) can be requested at runtime the same way apps request camera or location — no OEM allowlisting needed, just a user consent dialog. AOSP has recently been adding more of these "3P" (third-party) read permissions, so this surface is *growing*, not fixed.
> Amended 2026-10-22 (ADR-095): `CAR_POWERTRAIN` is **normal**, not dangerous, in AOSP's car-service manifest (android13–15, main).

**Q3 — Which require privileged/system permissions?**
Essentially all **write/control** operations on comfort and body systems (HVAC, doors, windows, seat position, airbags), plus reading of some higher-sensitivity data (e.g. detailed engine diagnostics), sit behind `signature|privileged`. These require OEM sign-off — there is no application-side workaround.

**Q4 — Which capabilities are OEM-specific?**
Anything expressed as a **vendor property** (custom CAN signals mapped by the OEM into VHAL) rather than a standard AOSP `VehiclePropertyIds` entry: ambient lighting scenes, seat massage, proprietary drive modes, brand-specific diagnostics. These are undocumented outside the OEM and must be discovered per-vehicle if you ever get OEM access.

**Q5 — Can the app be distributed normally, or does deployment require OEM/system integration?**
Split answer: the *AI + read-only/comfort-info + media/navigation/POI* slice of the product can be a normal Play Store AAOS app. The *"control HVAC/lights by voice" slice* cannot ship that way — it requires either (a) OEM privileged allowlisting, (b) being installed as a system app on an OEM's build, or (c) being selected as that vehicle's Voice Interaction Assistant.

**Q6 — Can the same APK work across multiple AAOS vehicles?**
For the non-privileged slice, yes — that's the entire point of building against `VehiclePropertyIds` and querying `CarPropertyManager.getCarPropertyConfig()` for support before use, rather than hardcoding per-vehicle logic. For the privileged/vendor slice, no — availability and vendor extensions differ per OEM, which is exactly why your capability-abstraction design (§6) matters: the same APK adapts its behavior based on what each vehicle's VHAL reports as supported.

**Q7 — What happens on Android-based infotainment that is NOT AAOS?**
Nothing vehicle-related. A phone running Android Auto (projection) or a generic Android tablet bolted into a dash has no `android.car` package, no `CarPropertyManager`, and no VHAL underneath it. Any "vehicle control" on such systems comes from proprietary aftermarket hardware/SDKs that are not portable and not part of AOSP.

**Q8 — Can this architecture theoretically support non-AAOS vehicles in the future?**
Yes, by construction — that's what the `VehicleAdapter` interface is for. A future `OBD2VehicleAdapter` could read (rarely write) generic diagnostic data over an OBD-II/CAN dongle on non-AAOS cars. This is a fundamentally more limited integration (mostly read-only, no standardized comfort control), and should be treated as its own adapter type with its own, much lower, capability ceiling — not marketed as equivalent to AAOS integration.

**Q9 — What is possible without custom hardware?**
All of Layers 1 and 2, the entire AI/voice/RAG/local-SLM stack, and a fully functional `AAOSVehicleAdapter` running against the AAOS Emulator's built-in fake VHAL (which is genuinely the same reference VHAL code path used in real builds, just with an in-memory backing store instead of a CAN bus). Everything in the MVP (§21) is achievable this way.

**Q10 — What requires cooperation from the vehicle manufacturer?**
Privileged permission allowlisting, priv-app signing/placement, vendor property documentation, Google Automotive Services (GAS) app certification for climate/body-control app categories, and — for the "AI actually drives the car experience" vision — being designated the vehicle's Voice Interaction Assistant.

---

## 4. AAOS Architecture (Grounded)

```
┌─────────────────────────────────────────────┐
│              Your AI Application             │  ← Layer 1 (this project's core IP)
├─────────────────────────────────────────────┤
│      android.car (Car API) framework          │
│  Car, CarPropertyManager, CarSensorManager,   │
│  Android for Cars App Library (CAL)           │
├─────────────────────────────────────────────┤
│                CarService                     │  system service; owns permission
│  (system-level Android service)               │  checks + routes requests to VHAL
├─────────────────────────────────────────────┤
│         Vehicle HAL (VHAL) — AIDL             │
│  DefaultVehicleHal (generic logic, shared)    │
│  + IVehicleHardware (device/vendor-specific)  │
├─────────────────────────────────────────────┤
│   Real: CAN bus / vehicle ECUs                │  ← does not exist on your dev machine
│   Dev:  FakeVehicleHardware (in-memory map)   │  ← this is what you'll build against
└─────────────────────────────────────────────┘
```

Key facts worth internalizing:
- `CarService` is the single system-level chokepoint that enforces permission checks before anything reaches VHAL — this is *good*, it's the OS-level equivalent of the "Safety/Policy Engine" you already specified in §Safety.
- The **same** `DefaultVehicleHal` code that ships on real cars is what the AAOS Emulator uses, paired with `FakeVehicleHardware` instead of a real hardware backend. This is why hardware-free development is legitimate, not a toy simplification: you are writing against the real interface, just with a simulated backend.

---

## 5. VHAL Architecture

The AIDL VHAL reference implementation (in AOSP's `hardware/interfaces/automotive/vehicle/aidl/impl`) is a two-layer design:

- **`DefaultVehicleHal`** — generic logic common to every VHAL: input validation, duplicate-ID checks, async request/response bookkeeping, large-parcelable (de)serialization. You never touch this.
- **`IVehicleHardware`** — the swap point. The reference implementation of this interface is **`FakeVehicleHardware`**, which is explicitly documented as intended to run on an emulator with no hardware dependency: it simulates the hardware layer by storing all properties in an in-memory map. On a real vehicle, an OEM/vendor supplies their own `IVehicleHardware` implementation that actually talks to CAN/ECUs.

This maps *exactly* onto the `MockVehicleAdapter` → `AAOSVehicleAdapter` → `RealVehicleAdapter` progression you specified — the AOSP team already solved the same problem, one layer down, and you should mirror their pattern rather than inventing a parallel one. Properties are typed and identified via `VehiclePropertyIds` (system properties, standardized) or vendor-defined custom IDs (opaque, OEM-only).

**Testing today:** the emulator exposes a "Car Settings / Car data → Vhal properties" panel (and "Car sensor data" panel) where you can directly edit speed, gear, HVAC values, etc., and a running app immediately sees the change via `CarPropertyManager` callbacks — this is your entire dev-loop for Phase 3 without any hardware.

---

## 6. Generic Vehicle Abstraction Layer

Your original capability schema and adapter interface are sound; here they are tightened to reflect real protection-level semantics, which matters because "supported" and "grantable-by-this-app" are two different booleans on a real vehicle.

```json
{
  "id": "hvac.temperature",
  "category": "HVAC",
  "readable": true,
  "writable": true,
  "supported": true,
  "protectionLevel": "signature|privileged",
  "safetyLevel": "NON_CRITICAL",
  "grantableToThisApp": false,
  "dataType": "float",
  "unit": "celsius",
  "source": "system"
}
```

The added fields are not cosmetic:
- `protectionLevel` — what Android says this property requires (`normal` / `dangerous` / `signature|privileged`).
- `grantableToThisApp` — computed at runtime: normal → always true; dangerous → true if the user has granted it; signature|privileged → true only if this build is OEM-allowlisted/system-signed. This is the field your AI's "capability checker" actually gates on.
  > Amended 2026-10-22 (ADR-095): normal → true iff the install declares/holds the permission (contract spec §4).
- `source` — `system` (standardized `VehiclePropertyIds`) vs `vendor` (OEM-specific, opaque).

```text
VehicleAdapter
  getCapabilities(): List<VehicleCapability>       // union of "exists on this vehicle" + "grantable to us"
  getProperty(id): PropertyValue
  setProperty(id, value): CommandResult             // must pass through Safety/Policy Engine first
  subscribeToProperty(id): Flow<PropertyValue>
  executeCommand(cmd): CommandResult
  getVehicleState(): VehicleStateSnapshot
```

Implementations, in order of how much of them you can build today:
- `MockVehicleAdapter` — pure Kotlin, no dependency on `android.car` at all; drives unit tests and UI dev.
- `AAOSVehicleAdapter` — real `android.car`/`CarPropertyManager` calls, run against the AAOS Emulator's fake VHAL. This *is* real integration code, just pointed at a simulated backend — it will need zero rewriting for a real car, only new adapter *instances*.
- `OEMVehicleAdapter` — design the interface now, implement later, only if/when you have OEM access. Do not fabricate its internals.

The AI layer only ever talks to `VehicleCapability` + `VehicleAdapter`. It never sees "AAOS" or "Mock" — exactly as you specified.

---

## 7. AI Application Architecture (Layer 1)

```
User speech/text (EN/UR/Roman-UR, mixed)
        │
   Conversation Manager  ── local memory, user preferences
        │
   Local SLM  → structured Intent (JSON, tool-call schema)
        │
   Intent Validator  ── schema check, capability existence check
        │
   Safety / Policy Engine  ── safetyLevel gate, rate limits, confirmation prompts
        │
   Capability Checker  ── grantableToThisApp? supported-on-this-vehicle?
        │
   Vehicle Command  → VehicleAdapter.setProperty()/executeCommand()
        │
   Vehicle API / VHAL → Vehicle (or Fake VHAL in dev)
```

The AI **never** emits a raw vehicle command — only a structured `Intent` (e.g. `SET_HVAC_TEMPERATURE {zone, celsius}`). Every downstream stage can reject it. This means the LLM's job is narrow and well-scoped: intent classification + slot filling + natural-language response generation, not "decide what the car does." That narrowness is also what makes a *small* local model realistic here (§9) — you are not asking a 1–3B model to do open-ended reasoning about vehicle safety, you're asking it to map "AC 22 pe kar do" to a typed struct.

---

## 8. Voice Architecture

```
Microphone → VAD → Wake word (optional) → Streaming ASR → Language ID
     → Local SLM (intent + tool calling) → Response text
     → Local TTS → Speaker
```

Grounded facts on the local voice stack:
- **sherpa-onnx** (k2-fsa) is a real, actively maintained, MIT/Apache-licensed toolkit offering offline streaming ASR, TTS, VAD, wake-word, speaker ID, and language ID on Android/arm64, with Kotlin/Java bindings and prebuilt Android libraries. This is your strongest ASR/TTS backbone candidate — it's not a toy, it's used in shipping products.
- **Whisper** (and distilled/quantized variants runnable via sherpa-onnx or whisper.cpp) includes Urdu among its ~99 trained languages, but quality on Urdu/Roman-Urdu/code-switched Pakistani speech is not guaranteed out of the box and needs your own evaluation set (§10).
- **Meta's MMS project** ships dedicated Urdu ASR and TTS checkpoints (`facebook/mms-tts-urd-script_arabic` and companion ASR models) as part of its 1,107-language release, and is directly loadable/usable through sherpa-onnx-compatible pipelines or `transformers`. This is a concrete, non-fabricated option for Urdu specifically, though MMS-TTS is CC-BY-NC licensed — check that against your intended distribution model (§17).
- No mainstream toolkit has a purpose-built **Roman Urdu** or **Urdu/English code-switch** model out of the box — this is a genuine research gap you'll need to close yourselves, most practically via fine-tuning/adapter-tuning a base multilingual ASR/LLM on a code-switch dataset you build (§10, §12).

---

## 9. Local SLM Options — What to Actually Benchmark

Do not pick one before running your own numbers on target hardware (an AAOS head unit's SoC, or its emulator-equivalent). Current (2026) real, actively-referenced Android inference stacks:

| Framework | Model format | Emulator (x86_64) support | Notes |
|---|---|---|---|
| **llama.cpp** | GGUF | Yes (CPU) | Broadest model/hardware compatibility, largest community, direct GGUF loading, no compile step |
| **MLC LLM** | TVM-compiled | **No documented emulator support** | Best raw on-device perf via ahead-of-time compilation per target chip, but that compilation-per-device workflow conflicts with your no-hardware-yet constraint |
| **ExecuTorch** | PyTorch `.pte` | Partial | Meta-backed, broad hardware delegate coverage, PyTorch-native export pipeline |
| **LiteRT-LM (MediaPipe successor)** | `.litertlm` | **Yes (CPU)** | Google DeepMind; single Gradle dependency; supports Gemma/Qwen/Phi/Llama families; easiest integration |
| **AICore / Gemini Nano** | OS-managed | No | Only ships Google's own model, no custom weights — not usable for a custom Urdu-tuned SLM |

**Recommendation for Phase 4 baseline (to validate, not assume):** start with **llama.cpp** or **LiteRT-LM** specifically *because* both run on the x86_64 AAOS Emulator today without a hardware-specific compile step — this matches your hardware-free constraint directly. Treat MLC LLM and ExecuTorch as later-phase options once you have real target hardware to compile against.

Candidate small models to trial (1–4B range, quantized): Qwen2.5/3 (0.5B–3B) — currently the strongest small multilingual base for South-Asian-language transfer — plus Gemma and Phi-family small variants. Evaluate on intent-classification + tool-calling accuracy, not general chat quality; that's the only metric that matters for this product.

---

## 10. Urdu / Roman Urdu / Code-Switching Strategy

1. **ASR/TTS base:** MMS (Urdu-native checkpoints exist) and/or Whisper-family (Urdu included, broader general-purpose robustness) via sherpa-onnx.
2. **Roman Urdu is the hard problem**, not Urdu script — no dedicated public checkpoint exists. Practical approach: normalize Roman Urdu input at the text layer (transliterate to Urdu script or to a canonical romanization before it reaches the SLM) rather than expecting the ASR model to natively "understand" it — ASR only needs to transcribe the *sounds*, which Urdu/Hindi-adjacent acoustic models already do reasonably; it's the *downstream text* that needs normalization/mapping logic.
3. **Code-switching** (e.g. "AC 22 pe kar do") is best handled at the **SLM intent-extraction stage**, not the ASR stage — this is exactly why your architecture already puts Language ID *after* ASR and *before* the SLM: let ASR output raw mixed text, let the SLM (prompted or fine-tuned) do the semantic mapping.
4. Build the **evaluation dataset first** (Phase 0/8 prerequisite), before touching TTS/ASR model choice — you cannot benchmark "is this good enough for Pakistani in-car speech" without it, and every step after this depends on having it.

---

## 11. RAG Strategy

Your own instinct here is correct and worth restating as a hard rule: **RAG answers questions about knowledge; the VehicleAdapter answers questions about state.** "What does this warning light mean?" → RAG over an automotive knowledge base. "What's the current cabin temperature?" → direct `getProperty()` call, RAG never involved. A router step (rule-based is fine initially; classifier only if needed) should sit in front of the SLM to make this split explicit rather than letting the model guess per-turn.

Local RAG components to evaluate (all viable Android-side or pre-computed at build time): a small on-device embedding model for dense retrieval, BM25/lexical for exact command-name matches, a lightweight reranker, and metadata filtering by capability category — this is standard modern hybrid RAG, nothing exotic required for a corpus this scoped (app docs + supported commands + general automotive troubleshooting text).

---

## 12. Fine-Tuning Strategy

Sequence, as you specified, and it's the right order — do not skip ahead:

1. Base SLM + prompting only.
2. + structured output constraints (JSON schema / grammar-constrained decoding).
3. + tool-calling.
4. + RAG.
5. **Only then** measure: where does the baseline fail? Usually it's (a) Roman Urdu/code-switch intent accuracy, (b) terse, in-car-appropriate response length. Fine-tune (or LoRA-adapt) *specifically* against those measured gaps, on your own Urdu/Roman-Urdu/code-switch eval set — not a general fine-tune "to make it better at Urdu" in the abstract.

---

## 13. Hardware-Free Development Strategy

This is the constraint that shapes almost every other decision above, and it holds up under scrutiny:

- **AAOS Emulator** (via Android Studio's AVD Manager, "Automotive" system images) runs the real AAOS framework + `android.car` + `CarService` + the real reference VHAL, backed by `FakeVehicleHardware`. You are not developing against a fake API surface — you're developing against the production API surface with a swapped-out bottom layer.
- Emulator "Car data" / "Vhal properties" panels let you manually drive property values (speed, gear, HVAC, etc.) to exercise your app end-to-end.
- Local AI/voice/RAG stack runs entirely on the emulator's CPU (or your dev machine) — no vehicle involvement at all for Layers 1–2.
- The one thing the emulator **cannot** validate: real CAN-bus timing/latency, vendor property behavior, and privileged-permission allowlisting mechanics (since you control the emulator's own permission config, which isn't representative of a locked-down commercial build). Keep that gap explicit in your test plan, not silently assumed away.

---

## 14. AAOS Emulator Strategy

Concretely, for Phase 1–3:
1. Android Studio → SDK Manager → install an "Automotive" system image (x86_64, matches your hardware-free constraint and matches llama.cpp/LiteRT-LM emulator support from §9).
2. Create an AVD with that image; it boots the real AAOS launcher/UI.
3. Build against `android.car` (add `useLibrary("android.car")` to Gradle), request `dangerous`-level permissions at runtime the normal Android way, and use the emulator's Vhal/sensor-data panels to simulate every scenario in your capability schema.
4. For anything `signature|privileged` (HVAC control, etc.) that you want to exercise in dev even though a real Play Store build couldn't get it: you can self-sign as a `priv-app` on a **locally built AOSP/emulator image** and allowlist yourself in your own `privapp-permissions-*.xml` — this is legitimate for development/testing, but explicitly document in your repo that this path does not exist on a locked commercial vehicle, so it's never mistaken for a production deployment strategy.

---

## 15. Real Vehicle Deployment Strategy

There are exactly two realistic non-fabricated paths to real control on a commercial AAOS vehicle, and they should be presented to any stakeholder honestly, in this order:

1. **Read-only / comfort-info / media-navigation-POI product**, shipped as a normal AAOS Play Store app using `normal` + `dangerous` permissions and the Android for Cars App Library. No OEM relationship required. This is your realistic, shippable-today ceiling without a partnership.
2. **Full voice-controlled comfort/climate assistant**, which requires the OEM to designate your app as (or allow it to act as) the vehicle's **Voice Interaction Assistant (VIA)** — AOSP explicitly documents that VIAs can be granted vehicle-function control (HVAC, seats, interior lights) via `CarPropertyManager`, *provided the OEM configures the privileged-permission allowlist accordingly*. This is the real productionization path for the vision in your spec — not a generic Play Store listing, but a formal OEM integration/certification relationship (similar in spirit to how Google Assistant or, more recently, Gemini has been integrated into GM/Volvo/Polestar/Honda built-in systems).

Anything claiming a third route ("root the head unit," "sideload with elevated permissions," etc.) either requires a device already in developer/unlocked mode (rare and non-scalable on consumer vehicles) or does not actually grant `signature|privileged` permissions — sideloading changes *how* an APK reaches the device, not *what* permissions Android grants it. Treat any such claim you encounter in blog posts/marketplaces with real skepticism.

---

## 16. GitHub Repositories to Study (seed list for `REPOSITORY_RESEARCH.md`)

| Repository | What to learn from it | Reuse risk |
|---|---|---|
| `hardware/interfaces` (AOSP, `automotive/vehicle/aidl/impl`) | The actual `DefaultVehicleHal` + `FakeVehicleHardware` reference implementation — this is the ground truth for §5 | AOSP source, Apache 2.0 — safe to study/reference, not to blindly vendor without understanding build integration |
| `packages/services/Car` (AOSP) | Real `AndroidManifest.xml` permission declarations (protection levels) referenced throughout this report | Same as above |
| `nkh-lab/car-api-hello-world` | Minimal working example of `CarPropertyManager` across all three protection levels, plus how permission errors actually surface at runtime | Small, MIT-style sample — safe to study |
| `mkett/android-car-gear-example` | Minimal single-property example (gear), including exact emulator steps to test it | Small sample — safe to study |
| `aesteve-rh/vhal_emulator`, `remotivelabs/remotivelabs-android-vhal` | Alternative approaches to driving VHAL values programmatically (useful for automated testing/CI instead of manual emulator UI clicks) | Check license per-repo before vendoring |
| `k2-fsa/sherpa-onnx` | Your ASR/TTS/VAD backbone candidate — Android build scripts, Kotlin bindings, prebuilt libs | Apache 2.0 — safe, actively maintained |
| `facebook/mms-tts-urd-script_arabic` and sibling MMS repos (Hugging Face) | Concrete Urdu ASR/TTS model checkpoints | **CC-BY-NC** — non-commercial only; flag this explicitly before any commercial use decision |
| `ggml-org/llama.cpp` | Local SLM inference engine candidate | MIT — safe |
| Google's `Android for Cars App Library` samples (developer.android.com/design/ui/cars) | The actually-sanctioned third-party app path (navigation/POI/IoT templates) | Official Google samples — safe to study |

Maintain this table (with License / Maintenance / Integration difficulty / Security concerns columns added per your original spec) as a living `REPOSITORY_RESEARCH.md`, updated every phase — don't try to fill it out completely now.

---

## 17. Licensing Analysis (first pass — not legal advice)

- **AOSP/Android source** (VHAL, Car API, Car App Library): Apache 2.0 — permissive, safe for both open and commercial use, attribution required.
- **llama.cpp, sherpa-onnx**: MIT/Apache-family — permissive.
- **Meta MMS models**: the TTS checkpoints are explicitly **CC-BY-NC** — this blocks commercial use of those specific weights as-is. If commercial deployment is the eventual goal, budget time to evaluate a permissively-licensed alternative (e.g. Piper-based Urdu voices, or your own fine-tune from a permissive base) rather than assuming MMS is a drop-in production choice.
- Any GitHub sample repo without an explicit license file should be treated as "look, don't copy" — do not vendor code from unlicensed repos into a product you intend to ship or open-source.
- Maintain `THIRD_PARTY_LICENSES.md` incrementally as each dependency is actually added, not retroactively.

---

## 18. Security Architecture

- The AI process should run with the **minimum** Android/`android.car` permission set it actually needs at any given time — request `dangerous` permissions lazily, per-feature, not all at app start.
- Treat every LLM-generated `Intent` as **untrusted input** to the rest of the pipeline, exactly like you'd treat user input from a web form — the Intent Validator (§7) is a real security boundary, not a formality, because prompt injection via voice/RAG content is a realistic attack surface for a tool-calling LLM.
- Local RAG corpus and local memory should be treated as sensitive user data (location patterns, driving habits, preferences) — encrypt at rest, and be explicit in your privacy documentation about what's stored on-device vs (never, per your own requirement) sent to any cloud service.
- If you ever do get privileged/vendor VHAL access, that boundary (Layer 3) is your highest-value attack surface — the AOSP `Vehicle system isolation` documentation (source: `source.android.com`) is worth a full read before writing any real adapter code, not just this summary.

---

## 19. Safety Architecture

Your original pipeline is correct; the one addition worth making explicit is that the **Capability Checker must fail closed**: if a property's `grantableToThisApp` or `supported` flag is unknown/unavailable for any reason (stale cache, mid-registration, emulator glitch), the default behavior is `UNSUPPORTED_CAPABILITY`, never "try anyway." The excluded safety-critical categories in your spec (steering, brakes, accelerator, gear selection, autonomous driving, emergency systems, immobilization) map directly onto Android's own ADAS permission group, which is itself already gated at `signature|privileged` with dedicated `PERMISSION_CONTROL_ADAS_SETTINGS` — so your product-level exclusion and the platform's own access-control model reinforce each other, which is a good sign your scoping is realistic, not overly conservative.

---

## 20. Development Roadmap (refined)

Your Phase 0–10 structure is sound; the refinements below are grounded corrections, not restructuring:

- **Phase 0 (Research)** — largely satisfied by this report; remaining open item is building the Urdu/Roman-Urdu/code-switch evaluation dataset, which should start now since everything in Phase 8 depends on it.
- **Phase 1 (AAOS Foundation)** — target the **x86_64** Automotive emulator image specifically, to keep local-SLM framework choice (§9) compatible.
- **Phase 2 (Vehicle Abstraction)** — implement the capability schema with the `protectionLevel`/`grantableToThisApp`/`source` fields from §6 from day one; retrofitting them later touches every call site.
- **Phase 3 (Mock Vehicle)** — build `MockVehicleAdapter` as pure Kotlin with zero `android.car` dependency (fast unit tests), *and* start `AAOSVehicleAdapter` against the emulator's fake VHAL in parallel rather than sequentially — they're not actually blocking each other.
- **Phase 4 (AI Assistant)** — baseline with llama.cpp or LiteRT-LM (§9) specifically for emulator compatibility.
- **Phase 5–8** — unchanged in structure; Phase 8 (Urdu) is where the code-switch evaluation dataset from Phase 0 gets used for real.
- **Phase 9 (Fine-tuning)** — gate explicitly on §12's "measure the baseline gap first" rule.
- **Phase 10 (Real Vehicle Compatibility)** — reframe as "identify and approach a candidate OEM partner (or their VIA program) for the privileged/vendor slice," since that's the actual bottleneck per §15, not a further engineering task.

---

## 21. MVP

Fully buildable with zero hardware, zero OEM relationship:

- AAOS Emulator app shell with automotive-appropriate UI.
- `VehicleCapability`/`VehicleAdapter` abstraction with `MockVehicleAdapter` + `AAOSVehicleAdapter` (against fake VHAL).
- Local SLM (llama.cpp or LiteRT-LM) doing intent classification + structured tool calling for a small, real capability set: HVAC temperature (simulated write), speed/gear (real `dangerous`-tier read), media playback control.
- Local ASR/TTS (sherpa-onnx) for English + Urdu, text-only fallback for Roman Urdu/code-switch until Phase 8.
- Safety/Policy Engine enforcing the fail-closed rule from §19.
- A visible, honest `UNSUPPORTED_CAPABILITY` UX path — this is a feature to demo, not an edge case to hide, since it's core to the product's honesty.

## 22. Long-Term Research Goals

- Roman Urdu / code-switch ASR normalization as a potentially open-source-able contribution in its own right — this gap is real and not just a "your project" problem.
- Formal OEM/VIA partnership exploration (§15) as the actual unlock for the full vehicle-control vision.
- Non-AAOS adapter research (OBD-II/CAN dongle path, §Q8) as a lower-priority, lower-ceiling parallel track, not a substitute for AAOS integration.
- Periodic re-benchmarking of local SLM/inference frameworks (§9) — this space is moving quickly (note how much changed even within 2026 across llama.cpp/ExecuTorch/LiteRT-LM/MLC LLM) and a framework choice made in Phase 4 should be revisited before any real hardware target is locked in.

---

## References

Primary/official sources used in this report:
- `source.android.com` — VHAL reference implementation, privileged permission allowlisting, vehicle system isolation, ADAS/automotive location-bypass policy, voice interaction guide (VIA vehicle-function control).
- `developer.android.com` — `Car`, `CarPropertyManager`, `VehiclePropertyIds` class references (protection levels); Android for Cars App Library (CAL) design docs.
- `android.googlesource.com/platform/packages/services/Car` — real `AndroidManifest.xml` permission declarations (`CAR_INFO` normal, `CAR_SPEED`/pedals/driving-state dangerous, `CONTROL_CAR_CLIMATE`/mock-VHAL signature\|privileged).
- `android.googlesource.com/platform/hardware/interfaces` — AIDL VHAL reference implementation (`DefaultVehicleHal`, `FakeVehicleHardware`, GRPC/cuttlefish variant).
- GitHub: `k2-fsa/sherpa-onnx`, `ggml-org/llama.cpp`, `nkh-lab/car-api-hello-world`, `mkett/android-car-gear-example`, `remotivelabs/remotivelabs-android-vhal`, `aesteve-rh/vhal_emulator`.
- Hugging Face: `facebook/mms-tts-urd-script_arabic`, `facebook/mms-tts` (1,107-language coverage), MMS paper (arXiv 2305.13516).
- Framework benchmarking: ExecuTorch evaluation paper (arXiv 2605.08195), on-device LLM Android framework comparison (arXiv 2604.24636), cactuscompute.com framework comparison pages (2026).
- Market/OEM adoption: Google/GM "Gemini in Cars" 2026 rollout coverage, AAOS OEM-partner lists (Polestar, Volvo, GM, Renault, Honda, and others) — used only for the "who ships AAOS today" context in §2, not for any API claims.

*No API, permission name, or class signature in this report was invented — every one is traceable to an AOSP source file, official Android documentation page, or a real, linkable open-source repository.*
