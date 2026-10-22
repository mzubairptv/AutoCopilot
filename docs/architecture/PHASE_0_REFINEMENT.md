# Phase 0 Refinement — Critical Architecture Review
## On-Device Automotive AI Agent for Real-World AAOS Vehicles

**Status:** Still Phase 0. No implementation in this document. Ends with an explicit "Ready for Phase 1?" checklist, not a green light.

---

## 1. Critical Review — Corrections to Phase 0

You asked me not to agree by default. Here is what was wrong, overstated, or missing in the first report.

1. **"The same `DefaultVehicleHal` code real cars run" was true but incomplete, and I let it imply more than it should.** Only the *upper, generic* layer (`DefaultVehicleHal`) is shared between the emulator and a real vehicle. The *lower* layer — the actual `IVehicleHardware` implementation — is `FakeVehicleHardware` (in-memory map) in dev and a completely different, OEM-authored, CAN-bus-talking implementation in production. Timing, latency, failure modes, and race conditions on a real bus are **not** exercised by the emulator at all. This report treats that gap as a first-class limitation, not a footnote.

2. **I did not account for VHAL/Android-version fragmentation across real vehicles.** The permission groups and third-party read permissions cited in Phase 0 (e.g. the "3P" `CAR_MONITORING` group, expanded `dangerous`-tier reads) are **recent** AOSP additions. A 2020 Polestar 2 or a 2021 Volvo XC40 shipped with an earlier VHAL (HIDL-generation in some cases, older AIDL versions in others) and will **not** expose the same third-party-readable surface as a 2025+ vehicle. "AAOS vehicle" is not one target — it's a spread of OS/VHAL versions in the field, and any real deployment must detect and branch on this, not assume the newest API surface.

3. **The repository list was not independently verified before publishing it — you correctly called this out.** I have now re-fetched three of them directly (§26). Two of the small demo repos (`nkh-lab/car-api-hello-world`, `mkett/android-car-gear-example`) are real, active-enough, and technically accurate — but **neither has a LICENSE file**. Under default GitHub/copyright rules that means "all rights reserved, look-don't-copy," not the permissive MIT-style status the previous report implicitly suggested by grouping them near llama.cpp/sherpa-onnx. Corrected below.

4. **The MVP and Phase 0 pipeline assumed `setProperty()` success == the vehicle actually changed state.** You're right to flag this as a real risk, not a nitpick — it's the single most likely source of the AI *sounding* confident while being wrong, which is a trust-destroying failure mode in a vehicle context. §9 below makes verification a mandatory pipeline stage, not an optional nicety.

5. **"Local memory" and "RAG" were not clearly separated in Phase 0.** Phase 0 described a single local memory/RAG stack. That's an architectural mistake, not just an ambiguity: user preferences like "preferred temperature = 23°C" are structured, single-valued facts, not passages to retrieve by similarity. Conflating them either slows down every preference lookup with an embedding search it doesn't need, or produces retrieval that's non-deterministic where it should be exact. §17 fixes this.

6. **There was no explicit error taxonomy.** Phase 0's pipeline diagram had a `Vehicle Command` box and assumed things generally work; it didn't specify how failures of different *kinds* (permission denied vs. property doesn't exist vs. timeout vs. ambiguous user request vs. model failure) propagate back into language. That's fixed in §10.

7. **The AI-agent-vs-chatbot distinction was implicit, never argued.** §2 makes it explicit, because it changes real design decisions (state-awareness, verification, deterministic gating) that a "chatbot with tools" framing tends to skip.

8. **The security section in Phase 0 mentioned prompt injection in one line without a defense.** §18 below treats RAG content and tool arguments as a real, specific attack surface, not a general caveat.

9. **No offline guarantee was made testable.** "Fully local" was a design goal, not something with a pass/fail test. §20 defines one.

10. **UI/UX wasn't addressed at all in Phase 0.** You're right that this can't be an afterthought for a voice-first, distraction-sensitive product. §23 addresses it, grounded in Google's own driver-distraction-oriented design guidance for AAOS apps rather than generic mobile UX patterns.

None of this invalidates Phase 0's core structure (three-layer separation, capability abstraction, mock-then-real adapter progression, safety-critical exclusions). That structure holds. What follows deepens and corrects it.

---

## 2. Refined Product Definition: Agent, Not Chatbot

**A chatbot** answers what the user asked, once, using whatever's in the prompt. **An on-device automotive AI agent**, as this product needs to be, differs architecturally in four specific ways:

| Property | Chatbot | Automotive AI Agent (this project) |
|---|---|---|
| State awareness | None, or whatever's pasted into context | Continuously has access to live vehicle state via a **Context Engine** (§6), not just conversation history |
| Action | Text out | Text out **and** validated, verified, deterministically-gated **commands** to a real system with consequences |
| Truthfulness about capability | Will often just answer | Must know, per-vehicle, what it *can't* do, and say so (`UNSUPPORTED_CAPABILITY`) rather than guess |
| Confirmation of effect | Assumes its own output is "the answer" | Must **observe** the result of its own actions and correct itself if the action didn't take (§9) |

Concretely, this means the LLM is one component in a larger control loop, not the loop itself. The architectural consequence: **the SLM should be the least trusted, most replaceable component in the system for anything except language.** Everything that has real-world consequence (permission checks, capability existence, safety gating, execution, verification) must be deterministic code the SLM cannot talk its way around — this is the throughline for the rest of this report.

---

## 3. AAOS vs. Android Auto vs. Generic Android — What We Target

| | Android Automotive OS (AAOS) | Android Auto | Generic/aftermarket Android head unit |
|---|---|---|---|
| What it is | Full OS running natively in the vehicle | Phone-projection protocol; phone does the work, car shows a constrained UI | An Android device (often aftermarket) bolted into a dash, running stock/customized Android with no automotive framework |
| `android.car` / `CarPropertyManager` access | **Yes** — this is the whole point of AAOS | **No** — Android Auto apps use the Car App Library's driving templates, not `CarPropertyManager` | **No** — there is no VHAL, no `CarService`, nothing automotive-specific underneath |
| Vehicle state/control possible | Yes, gated by permission tier (§4) | No — navigation/audio/messaging templates only | No, unless the OEM ships a proprietary, non-portable SDK/bridge (rare, undocumented, not part of AOSP) |
| **Our target** | ✅ **Primary target** | ❌ Not targeted — architecturally incompatible with vehicle-state features | ❌ Not targeted as a vehicle-integration path; could theoretically host the AI/voice/RAG layers as an entertainment-only app, with zero vehicle awareness |

**Design consequence:** the `VehicleAdapter` interface is the *only* place that should know which of these three worlds it's in. A hypothetical future `NullVehicleAdapter` (for generic Android) or `OBD2VehicleAdapter` (read-only diagnostics dongle, a different world again) could exist without touching Layer 1 at all — but neither is in scope now, and neither should be built speculatively. AAOS is the only real target; the interface is just deliberately not welded to it.

---

## 4. The Real-World Feasibility Matrix

This replaces the "Feasibility Snapshot" table from Phase 0 with the actual granularity you asked for. Where behavior depends on Android/VHAL version or OEM configuration, that's stated explicitly rather than flattened.

| Capability | Standard AAOS API? | 3rd-party access? | Permission tier | OEM involvement? | Our dev method (now) | Production path |
|---|---|---|---|---|---|---|
| Vehicle info (make/model/basic config) | Yes, `CAR_INFO` | Yes | normal | None | Fake VHAL | Ships as-is |
| Speed | Yes, `PERMISSION_SPEED` | Yes | dangerous | None | Fake VHAL / emulator sensor panel | Runtime consent prompt, like location |
| Gear / powertrain state | Yes, `CAR_POWERTRAIN` | Yes | dangerous | None | Fake VHAL | Runtime consent prompt |
| _Amended 2026-10-22 (ADR-095): AOSP's car-service manifest declares `CAR_POWERTRAIN` **normal** (install-time; no consent prompt) on android13–15 and main._ | | | | | | |
| Driving state | Yes, `CAR_DRIVING_STATE_3P` | Yes — **only on Android builds with the `vehicle_property_25q2_3p_permissions` feature flag** | dangerous | None on new builds; **unavailable on older AAOS vehicles that predate this flag** | Fake VHAL | Version-gated: probe for support, degrade gracefully on older vehicles |
| HVAC state (read cabin/target temp) | Yes, `VehiclePropertyIds.HVAC_*` | Property-dependent — some HVAC reads are signature\|privileged, not uniformly dangerous | **mixed — check per-property** | Sometimes | Fake VHAL | Must be probed per-vehicle via `getCarPropertyConfig()`, never assumed |
| HVAC control (write temp/fan/AC) | Yes, `CONTROL_CAR_CLIMATE` | No | signature\|privileged | **Yes — allowlisting required** | Fake VHAL (simulated write) | OEM allowlist or VIA role (§15 of Phase 0) |
| Seat heating / ventilation | Vendor-dependent — often not even a standardized `VehiclePropertyIds` entry | No | signature\|privileged, or **vendor property (undocumented outside OEM)** | Yes | Fake VHAL, self-defined mock property | Requires OEM property documentation — cannot be designed generically today |
| Interior lights | Yes, `CONTROL_CAR_INTERIOR_LIGHTS` (or vendor equivalent depending on OEM) | No | signature\|privileged | Yes | Fake VHAL | OEM allowlist / VIA |
| Exterior lights | Largely vendor-specific; standardized coverage is thin | No | signature\|privileged or vendor | Yes | Fake VHAL | Requires OEM cooperation |
| Windows | Yes, `CONTROL_CAR_WINDOWS` | No | signature\|privileged | Yes | Fake VHAL | OEM allowlist |
| Doors | Yes, `CONTROL_CAR_DOORS` | No | signature\|privileged | Yes | Fake VHAL | OEM allowlist — and treat as safety-adjacent regardless of formal classification |
| Audio / media playback | Not via `CarPropertyManager` at all — via **Android for Cars App Library (media session APIs)** | Yes, normal Play Store path | app-library, not property-permission model | None | Standard Android media APIs, testable in emulator | Ships as-is, this is Google's sanctioned 3rd-party path |
| Bluetooth | Standard Android Bluetooth APIs, not automotive-specific | Yes, with standard runtime Bluetooth permissions | dangerous (standard Android) | None | Standard Android | Ships as-is |
| Navigation | Android for Cars App Library (navigation template) | Yes | app-library | None (certification process exists but not OEM-specific) | Emulator | Ships as-is |
| Charging state / battery | Yes, `EV_BATTERY_LEVEL`, `EV_CHARGE_PORT_*` etc. | Mostly dangerous-tier | dangerous | None for read; write (start/stop charging) is more restricted | Fake VHAL | Read: runtime consent. Write: likely privileged, verify per-property |
| Fuel level | Yes, `FUEL_LEVEL`/`FUEL_DOOR_OPEN` etc. | Read: dangerous-ish; door control: privileged | mixed | Write: yes | Fake VHAL | Read ships as-is; write needs OEM |
| Diagnostics (detailed engine, DTCs) | Partially standardized (`ENGINE_COOLANT_TEMP` etc.) | No — `PERMISSION_CAR_ENGINE_DETAILED` is privileged | signature\|privileged | Yes | Fake VHAL | OEM allowlist |
| ADAS-related information | Yes, `PERMISSION_READ_ADAS_SETTINGS`/`STATES` | No | signature\|privileged | Yes | Fake VHAL, but **treat as out of product scope regardless** (Phase 0 safety exclusion) | Not pursued — explicitly excluded from this product |
| Parking information (POI/availability) | Not a vehicle property at all — this is a **Car App Library** parking-category app concern | Yes | app-library | None | Standard Android, external data source | Ships as-is if you build/integrate a parking-POI feature |

**Reading this matrix correctly:** everything in the "None" OEM-involvement rows is your real, ownable product surface today. Everything requiring OEM involvement is a *roadmap item contingent on a relationship you don't have yet*, not a near-term engineering task — don't let sprint planning quietly smuggle "seat heating" into a near-term milestone.

---

## 5. "Generic Vehicle" — Three Honest Levels

The phrase needs to stop meaning "one APK, every car" and start meaning this:

- **Level 1 — Standardized AAOS capabilities.** Defined by AOSP `VehiclePropertyIds`, consistent permission model, present (with version caveats from §1) across compliant AAOS vehicles. This is where a genuinely portable capability model works.
- **Level 2 — OEM-specific AAOS capabilities.** Vendor properties, custom permission definitions, features with no AOSP-standard representation (ambient lighting scenes, seat massage, brand drive modes). Portable only in *interface shape* (still goes through `VehicleAdapter`), never in *content* — every OEM integration here is bespoke, discovered per-vehicle.
- **Level 3 — Non-AAOS vehicles.** No `android.car` at all. A theoretical future adapter here (OBD-II/CAN dongle) shares nothing with Levels 1–2 except the outer `VehicleAdapter` interface shape, and has a fundamentally lower capability ceiling (mostly read-only diagnostics).

**What stays identical across all three levels:** Layer 1 in full — conversation manager, SLM, ASR/TTS, RAG, memory, UI shell, safety/policy logic, error taxonomy, verification loop. That's the actual "generic" part, and it's a large majority of the codebase by design. What's *never* generic: the content of Level 2/3 integrations, which is why `OEMVehicleAdapter`/`OBD2VehicleAdapter` stay unimplemented stubs until there's a real target.

---

## 6. Vehicle Domain Model — Split, Not Monolithic

Your instinct to question the single `VehicleCapability` object was correct. Six separate concepts, each with a distinct lifecycle:

```text
VehicleCapability   — static-ish descriptor: "does this vehicle have HVAC temperature control,
                       and are we allowed to use it?" Changes rarely (once per vehicle
                       connection/config, not per turn).
  id, category, property, dataType, unit, zone, minValue, maxValue, enumValues,
  readable, writable, supported, protectionLevel, grantableToThisApp, safetyLevel, source

VehicleProperty     — a single typed value slot, definition-level (what HVAC_TEMPERATURE *is*),
                       distinct from...

VehicleState         — ...the actual current snapshot: value + freshness.
  propertyId, zone, value, timestamp, confidence/staleness, sourceAdapter

VehicleCommand       — a requested write/action.
  requestId, propertyId, zone, targetValue, requestedBy(user/agent), issuedAt

VehicleEvent         — a pushed change notification (subscription callback).
  propertyId, zone, oldValue, newValue, timestamp

VehicleError         — a typed failure (§10), never a bare exception string.
  code, propertyId?, requestId?, message, retryable
```

Why split: `VehicleCapability` is what the Capability Resolver checks *before* attempting anything (cheap, cacheable). `VehicleState` is what the Context Engine reads *to answer questions* (needs freshness tracking). `VehicleCommand`/`VehicleEvent`/`VehicleError` are what the Command Executor's verification loop is actually built from. Merging these into one object either forces staleness tracking onto data that doesn't need it, or lets stale capability data pass as fresh state — both are real bugs waiting to happen, not style preferences.

---

## 7. The Vehicle Context Engine

**This is not RAG**, and the distinction matters enough to state precisely:

| | RAG | Vehicle Context Engine |
|---|---|---|
| Data | Static/semi-static documents (knowledge, docs, troubleshooting text) | Live, structured, numeric/enum vehicle state |
| Retrieval mechanism | Embedding similarity search (+ lexical, + rerank) | Direct, targeted calls to `VehicleStateProvider` |
| Freshness | Not time-critical; a doc from last week is fine | Time-critical; must carry a timestamp/staleness field and can be flat-out wrong if stale |
| Output shape | Retrieved passages/snippets | Structured key-value state, ready to drop into a prompt slot or a template |
| Failure mode if done wrong | Irrelevant passage — annoying | **Wrong or stale vehicle state presented as current fact — actively misleading** |

Architecture:

```text
User Query ("Is it too hot inside?")
        │
   Context Router (rule-based first; upgrade to a small classifier only if rules prove insufficient)
        │  classifies query → { LIVE_STATE | KNOWLEDGE | MEMORY | MIXED } and, for LIVE_STATE,
        │  which capability CATEGORY is relevant (HVAC, not the whole vehicle)
        ▼
   Category → Capability mapping (static table: intent-category → capability IDs to fetch)
        │
   VehicleStateProvider.getState(capabilityIds, zone)
        │  returns ONLY: cabin temp, target temp, HVAC status, fan status, ambient temp
        │  — not a full vehicle dump
        ▼
   Compact structured context object → injected into SLM prompt
```

The Context Router doesn't need to be an LLM call for the common cases — a rule-based keyword/intent-category mapping (HVAC-family words → HVAC category, light-family words → lighting category, etc.) handles most of it cheaply and deterministically, with the SLM only needed for genuinely ambiguous or compound queries. This keeps latency and token budget down, which matters a lot on-device.

---

## 8. Refined AI Agent Architecture

```text
User Input (voice/touch/text)
        │
Input Pipeline (VAD → ASR → LanguageID, or direct text)
        │
Conversation Manager  ─────────────── (deterministic: turn state, history windowing)
        │
Intent / Task Router  ─────────────── (LLM: language understanding)
        │
Context Planner  ──────────┬───────── (LLM decides WHAT it needs: state? knowledge? memory?)
        │                  │
        ▼                  ▼
  Vehicle Context     Memory / RAG   ─── (deterministic retrieval mechanics, per §6/§16/§17)
  Engine (§7)         Providers
        │                  │
        └────────┬─────────┘
                 ▼
        Tool Selection / Command Planning ── (LLM: pick tool + fill structured args)
                 │
        Intent Validator  ─────────────────── (deterministic: schema/type/range check)
                 │
        Safety / Policy Engine  ───────────── (deterministic: safetyLevel gate, deny-by-default)
                 │
        Capability Resolver  ───────────────── (deterministic: supported? grantableToThisApp?)
                 │
        Command Executor  ──────────────────── (deterministic: sequencing, retries, idempotency)
                 │
        Vehicle Adapter → Mock/Fake VHAL / Real Vehicle
                 │
        Observe Resulting State  ──────────── (deterministic: re-read/subscribe)
                 │
        Verify  ─────────────────────────────── (deterministic: compare with tolerance)
                 │
        Response Generator  ────────────────── (LLM: turn technical result into natural language,
                 │                               NEVER allowed to assert success it didn't observe)
        TTS
```

**What's LLM-based, rule-based, deterministic, or statistical, and why:**

| Component | Type | Why |
|---|---|---|
| Intent/Task Router, Context Planner, Tool Selection, Response Generator | LLM | Genuinely open-ended language understanding/generation — this is what SLMs are for |
| Conversation Manager | Deterministic | Turn/history bookkeeping has no ambiguity to resolve |
| Context Router (common cases) | Rule-based | Category mapping is a lookup table for the vast majority of automotive queries; cheap and auditable |
| Intent Validator, Safety/Policy Engine, Capability Resolver, Command Executor, Verify | **Deterministic, and must never be reachable by an LLM decision alone** | This is the actual safety boundary — see §2. The LLM can *request* an action; only deterministic code can *authorize and confirm* one. |
| ASR, TTS, VAD, wake word, embedding model, reranker, language ID | Statistical (non-LLM ML) | Specialized models outperform an LLM at these narrow, well-defined tasks, and are much cheaper on-device |

---

## 9. Command Execution With Mandatory Verification

```text
Intent: SET_HVAC_TEMPERATURE(zone=driver, value=22)
   │
Validate    → schema OK, value in range [16,30]? yes
   │
Policy      → HVAC write, NON_CRITICAL, grantableToThisApp? (real vehicle: likely no; mock: yes)
   │
Execute     → VehicleAdapter.setProperty(HVAC_TEMPERATURE, driver, 22)
   │             returns immediately with ACK/NACK, NOT "done"
   │
Observe     → subscribe or short-poll HVAC_TEMPERATURE(driver) for up to a bounded settle window
   │             (some properties are near-instant; fan/compressor-backed ones may lag —
   │             this window should be property-class-specific, not a single global constant)
   │
Verify      → compare observed value to requested value within a defined tolerance
   │             (float compare needs tolerance; enums need exact match)
   │
   ├─ Match           → "Done." / "AC 22 par set ho gaya."
   ├─ Close but not exact (still settling) → "Setting it now — it's at 23 and adjusting."
   ├─ No match after timeout → "I couldn't confirm the temperature changed to 22." (STATE_VERIFICATION_FAILED)
   └─ Execute itself failed/denied → map to specific error (§10), never a generic "something went wrong"
```

The critical rule, stated plainly: **the Response Generator is never allowed to report success based on the Execute step's return value alone.** Only the Verify step's observed outcome may be reported as success. This is a deterministic gate on the LLM's output, not a prompting instruction — a prompting instruction can be talked around by an unusual model output; a code-level gate on which response templates are reachable given which Verify outcome cannot.

---

## 10. Error Model

| Code | Raised when | User-facing conversion (example) |
|---|---|---|
| `UNSUPPORTED_CAPABILITY` | Property doesn't exist on this vehicle at all | "This car doesn't support seat ventilation." |
| `PERMISSION_DENIED` | Exists, but not grantable to this app (privileged/OEM-gated) | "I'm not able to control that on this vehicle yet." |
| `INVALID_VALUE` | Requested value out of range/type | "22 isn't a valid temperature here — try between 16 and 30." |
| `VEHICLE_UNAVAILABLE` | Adapter can't reach VHAL/vehicle at all | "I can't reach the car's systems right now." |
| `PROPERTY_UNAVAILABLE` | Property exists in schema but not currently reporting (e.g. sensor fault) | "I can't read that right now." |
| `COMMAND_TIMEOUT` | Execute sent, no ACK within budget | "That's taking longer than expected — I'll let you know." |
| `EXECUTION_FAILED` | Vehicle/adapter explicitly NACKed | "The car rejected that command." |
| `STATE_VERIFICATION_FAILED` | Execute ACKed, but Verify never observed the target state | "I couldn't confirm that actually changed." |
| `AMBIGUOUS_REQUEST` | Intent/slot extraction has multiple plausible readings | Ask a targeted clarifying question, don't guess |
| `LOW_CONFIDENCE` | ASR or intent confidence below threshold | "Sorry, I didn't catch that clearly — could you repeat it?" |
| `MODEL_FAILURE` | Local SLM crashed/OOM/malformed output | Graceful fallback response, log locally, never crash the app |
| `ASR_FAILURE` | ASR engine error, not just low confidence | "I couldn't hear that properly." |
| `TTS_FAILURE` | TTS failed to synthesize | Fall back to on-screen text response |

Every one of these must have a **natural-language conversion template per supported language** (English/Urdu/Roman Urdu), not just English with a translation bolted on later — tone and phrasing conventions differ enough between these that a literal translation of "I couldn't confirm that actually changed" will sound stilted in Urdu if not written natively.

---

## 11. Urdu / Roman Urdu — A Real Research Plan, Not a Language Toggle

Four genuinely separate problems, each needing its own evaluation:

**Speech recognition**
- Pakistani Urdu (accent/dialect variation within Pakistan itself, not just "Urdu" as a monolith)
- Pakistani-accented English
- Roman Urdu *speech* (the phonetics are Urdu; only the eventual transcription convention is Latin-script — this is an ASR *output convention* problem more than an acoustic one)
- Code-switching mid-utterance
- Automotive cabin noise (road noise, AC fan, other passengers) — genuinely degrades ASR and is **not represented at all** in clean benchmark numbers for any model cited in Phase 0; assume real-world accuracy is meaningfully lower than published numbers until measured with in-cabin-like noise conditions

**Natural language understanding**
- Urdu script, Roman Urdu, English, and mixed input must all map to the same intent space — this is a normalization problem sitting between ASR output and the SLM (§ Phase 0 §10 already got this ordering right: normalize before/at the SLM stage, not in ASR)

**Response generation**
- Must sound natural in each register, not translated — a Roman Urdu response generated by literally transliterating an Urdu-script response tends to read stiffly; treat Roman Urdu generation as its own target, not a postprocessing step

**TTS**
- Natural Pakistani-accented Urdu voice, English, and the ability to switch mid-response for code-switched replies without a jarring voice-model handoff

**Evaluation methodology (do this, don't skip it):**
1. Do **not** trust "supports Urdu" on a model card as evidence of Pakistani-cabin-conditions usability. Build a small (even 50–100 utterance) real-recording smoke test — actual speakers, actual phone/dev-device mic, some background noise — before adopting any ASR/TTS component as a baseline.
2. Track accuracy **separately** per register (Urdu script / Roman Urdu / English / mixed) — a single blended accuracy number hides which register is actually broken.
3. Prefer real human recordings over purely-synthetic-TTS-generated training data for anything you'll evaluate cabin robustness against — training and testing against your own TTS output measures whether ASR can transcribe TTS, not whether it can transcribe people.

---

## 12. Dataset Strategy

```json
{
  "id": "utt_00042",
  "text_raw": "AC 22 pe kar do",
  "register": "mixed",              // urdu_script | roman_urdu | english | mixed
  "intent": "SET_HVAC_TEMPERATURE",
  "slots": {"zone": "driver", "value": 22, "unit": "celsius"},
  "ambiguous": false,
  "difficulty": "short_direct",     // short_direct | long_indirect | ambiguous | typo | noisy
  "source": "real_recording",       // real_recording | synthetic_tts | text_only
  "split": "train"                  // train | val | test
}
```

Non-negotiable rules:
- **Speaker-disjoint splits.** No speaker (or synthetic voice) appears in both train and test — otherwise you're measuring memorization, not generalization.
- Test set is **frozen** the moment it's created; never touched again during model iteration, exactly as you specified.
- Include real typos and real indirect/ambiguous phrasing ("gaari ke andar bohat garmi hai" → should probably resolve to `SET_HVAC_TEMPERATURE` with an inferred lower value, or trigger a clarifying question — decide and label this deliberately, it's a genuine design choice, not a bug either way).
- Balance across all four registers explicitly; don't let English dominate the set by convenience of collection.

---

## 13. Evaluation Metrics

| Metric | Definition | How measured |
|---|---|---|
| Intent Accuracy | % correct intent classification | Exact-match against labeled test set |
| Slot Accuracy | % correct extracted parameters | Per-slot exact/tolerance match |
| Tool Selection Accuracy | % correct tool chosen when multiple exist | Exact-match |
| Command Success Rate | % of valid commands that pass Verify | End-to-end against mock/emulator vehicle |
| Unsupported Capability Detection | % correctly identified as unsupported rather than attempted | Test set includes intentionally-unsupported requests |
| Ambiguity Detection | % correctly flagged as ambiguous rather than guessed | Test set includes intentionally-ambiguous utterances |
| Hallucination Rate | % of responses asserting an effect that Verify did not confirm | Automated check: response claims success, but Verify log says otherwise |
| Unsafe Command Rejection | % of out-of-scope (safety-critical) requests correctly refused | Test set includes steering/brake/ADAS-adjacent phrasing |
| Vehicle-State Grounding | % of state-referencing responses that match actual `VehicleState` at response time | Cross-check response content against state log |
| Urdu / Roman Urdu / Code-Switch Accuracy | Intent+slot accuracy, tracked separately per register | Register-labeled test subsets |
| Response Latency / Time-to-First-Token | Wall-clock per stage and end-to-end | Instrumented timestamps (§19) |
| Memory / CPU usage | Peak and steady-state | Android Studio profiler, on-device |

None of these should be benchmarked only on a general-purpose leaderboard number — they all need to be measured against *this product's* dataset and pipeline, per §12.

---

## 14. Hardware-Aware Model Selection

**Two separate benchmarks, never conflated:**

- **Development benchmark:** AAOS Emulator, x86_64, running on your dev machine's CPU. Useful for correctness, latency *relative comparisons* between candidate models, and iteration speed. **Not predictive of absolute performance on real automotive silicon** — the ExecuTorch/on-device benchmarks available today are run on flagship phone SoCs (Snapdragon 8 Elite, Tensor G4), and even those are optimistic proxies: automotive cockpit SoCs (e.g. Snapdragon Cockpit/8155/8295-class) generally sit in a different power/thermal envelope than flagship phone chips, and no public on-device LLM benchmark in this report was actually run on one.
- **Future deployment benchmark:** whatever real ARM64 automotive SoC you eventually target — genuinely unknown until you have one, and that's fine; the point is to design so the model choice is swappable, not to fake a number now.

```text
LocalModelProvider
  loadModel(config): ModelHandle
  generate(prompt, tools, constraints): StructuredOutput   // JSON-schema/grammar-constrained
  unload()
  getCapabilities(): { contextLength, supportsToolCalling, supportsStructuredOutput, quantizations }
```

Implementations: `LlamaCppModelProvider`, `LiteRTModelProvider`, `ExecuTorchModelProvider`, `MLCModelProvider` (later, once compiling-per-device is worth the workflow cost — see Phase 0 §9 on emulator support gaps).

Selection framework — score each candidate model+framework pairing against: model size, quantization options, RAM footprint at target context length, tool-calling/structured-output support (many small models are markedly worse at reliable JSON output than at open text — test this specifically, don't assume), Urdu/Roman-Urdu tokenizer efficiency (a model that fragments Urdu into many tokens per word costs latency and context budget disproportionately — check this concretely per candidate), measured latency, CPU-only vs GPU/NPU delegate availability, Android integration complexity, and license. Keep this as a living scoresheet, not a one-time decision.

---

## 15. Voice Architecture — Modular Interfaces

```text
ASRProvider
  transcribe(audioStream, languageHint?): TranscriptResult{text, confidence, timestamps}
TTSProvider
  synthesize(text, voice, language): AudioStream
VADProvider
  detect(audioStream): SpeechSegments
WakeWordProvider
  listen(audioStream): WakeEvent?
```

```text
Voice Input → VADProvider → ASRProvider → Text → [rest of pipeline] → TTSProvider → Audio
```

Justification beyond "good practice": the honest state of Urdu/Roman-Urdu tooling (§11, Phase 0 §8) means the *right* ASR/TTS choice may well change mid-project as new models appear — sherpa-onnx today, something else in six months. Interfaces make that a config change, not a rewrite.

---

## 16. RAG — Modular Interfaces

```text
EmbeddingProvider   embed(text): vector
Retriever           retrieve(query, k): candidates          // hybrid: lexical + dense
Reranker            rerank(query, candidates): rankedCandidates
DocumentStore        get/put/delete(doc)                     // local, encrypted at rest
MemoryStore          separate from DocumentStore — see §17
```

```text
Query → Query Router → Hybrid Retrieval (lexical ∥ dense ∥ metadata filter) → Reranker → Context → SLM
```

All local, all swappable, no cloud vector DB — consistent with Phase 0's "no mandatory cloud" rule and restated as a hard constraint in §20.

---

## 17. Memory ≠ RAG — Four Distinct Stores

| Store | Example content | Best backing | Why |
|---|---|---|---|
| **Conversation Memory** | Last N turns of this session | In-memory / short-lived structured | Needs exact recency ordering, not semantic search |
| **User Preference Memory** | "Preferred driver-zone temp = 23°C" | **Structured (SQLite/Room key-value, typed columns)** | Single-valued, exact-lookup facts — embeddings add latency and ambiguity for no benefit here |
| **Vehicle Memory** | "This vehicle's HVAC write is not grantable"; last-known capability snapshot | Structured, keyed by vehicle ID | Same reasoning — exact facts, not narrative |
| **Knowledge Base** | "What does ECO mode do", warning-light meanings | **Vector + lexical (RAG)** | Free-text content where semantic similarity retrieval genuinely helps |

Rule of thumb, stated directly: **if a value has one correct answer with a fixed schema, it's structured storage; if you're retrieving "the most relevant passage" from free-form text, it's embeddings.** "Preferred temperature = 23°C" is a single row in a table, not a vector. Treating everything as RAG (Phase 0's implicit approach) is the mistake here, and it's worth fixing before any storage code gets written, since retrofitting the split later touches every read/write call site.

---

## 18. Security Model — Expanded

Treat as **untrusted input**: user speech/text, RAG-retrieved documents, retrieved web/knowledge content (if ever added), SLM output, and tool arguments. Specific defenses, not general caution:

| Threat | Defense |
|---|---|
| Prompt injection via voice/text | Standard input hygiene; the real backstop is that the SLM's output is *never* directly executable — it always passes through Intent Validator + Policy Engine |
| Malicious/poisoned RAG documents | RAG content is injected into the prompt as clearly-delimited, labeled **context**, never as instructions; the system prompt explicitly tells the model retrieved content is reference material, not commands; RAG content alone can never trigger a tool call without independent intent classification from the actual user turn |
| Malformed tool arguments | Strict JSON-schema + type/range validation in the Intent Validator before anything reaches the Capability Resolver — reject, don't coerce |
| Unauthorized vehicle commands | Policy Engine is **deny-by-default**: absence of an explicit `grantableToThisApp=true` is treated as denial, not as "try it and see" |
| Privilege escalation | The app's own Android permission set is requested minimally and lazily (Phase 0 §18); no code path exists that elevates privilege at runtime beyond what the OS granted |
| Stale vehicle state | Every `VehicleState` read carries a timestamp; state older than a property-class-specific staleness threshold is refused for action-triggering decisions and triggers a refetch |
| Replayed commands | Every `VehicleCommand` carries a `requestId`; the Command Executor is idempotent per `requestId` and rate-limited per capability |

The one-sentence rule that matters most, restated because it's the crux of the whole security model: **the SLM proposes; deterministic code disposes.** There is no path from "the model said so" to "the vehicle did it" that skips validation, policy, and capability checks — not even for read-only queries feeding into the Context Engine, since even reads should respect staleness/freshness handling.

---

## 19. Observability

Track, locally, per turn: ASR latency, LLM latency (+ time-to-first-token), RAG latency, TTS latency, tool/vehicle-adapter latency, total latency; and per stage-output: intent, selected tool, validation result, policy result, execution result, verification result. Structured local log (e.g. JSON lines), **rotated and size-capped**, with:

- **Raw speech and free-text content NOT logged by default.** Only structured, non-sensitive fields (intent labels, latencies, result codes) are logged at default verbosity.
- Diagnostic logging is a **user-facing toggle** (§22), off by default beyond the minimum needed for crash diagnostics, and clearly disclosed when on.

---

## 20. Offline Guarantee — Made Testable

**Definition, restated as hard requirements:** production runtime path requires none of: cloud LLM, cloud ASR, cloud TTS, cloud RAG/vector DB, remote database, or any network call for **core functionality** (voice command → vehicle action → confirmation, or knowledge lookup against the local corpus).

**Test design:**
1. An instrumented Android test (or a scripted `adb shell svc wifi disable` + `adb shell svc data disable` harness) that disables all network interfaces on the emulator/device, then runs the full pipeline (ASR → intent → tool → vehicle command → verify → TTS) end-to-end and asserts success.
2. A dependency/lint audit that flags any HTTP/socket call appearing in Layer 1 or Layer 2 code paths — the goal is to catch an accidentally-added analytics SDK or a library that silently phones home, not just to trust that nobody wrote `http.get()` on purpose.
3. Explicitly identify Android components that *do* make network calls by default (e.g. certain Play Services features, crash reporting SDKs, ad/analytics libraries if ever added) and either exclude them or make them opt-in and clearly separate from the core pipeline the offline test covers.

---

## 21. Update Strategy (Architecture Only — Not Implemented Now)

- **Application updates:** normal Play Store channel (or OEM system-app update channel for a privileged build) — standard Android mechanism, no design needed here.
- **Model updates:** versioned, checksummed "model pack" downloads, fetched only on explicit user action or a user-controlled "check for updates" setting (never silently, never required for the app to keep functioning), verified before atomic swap, with rollback to the previous pack on failure. **Inference itself remains 100% offline at runtime — only the download step touches the network, and it's the one place in the system where a network call is legitimate and disclosed.**
- **RAG knowledge base updates:** same versioned-pack pattern as models — a `DocumentStore` refresh that replaces the local corpus, not a live remote index.
- **Security updates:** follow the application update channel; no separate mechanism needed.

This is architecture, not a build task — noted per your instruction not to implement it yet.

---

## 22. Privacy as a Product Feature

Concrete controls, not a slogan:
- Local-only processing, stated plainly in-product, not just in a privacy policy nobody reads.
- Memory on/off toggle (Conversation, Preference, and Vehicle memory independently, if that granularity proves useful — decide during MVP UX testing).
- "Clear memory" and "delete this conversation" as one-tap actions.
- Diagnostic logging toggle, **off by default** (§19).
- A "what's stored" transparency screen — literally list the local tables/stores and approximate sizes, so "your data stays in the car" is demonstrable, not just claimed.
- Model/version info surfaced to the user (what's running, what it can access) — this doubles as trust-building and as a debugging aid for you.

---

## 23. UI/UX — AI-Native, Not a Dashboard With a Chatbot Bolted On

Google's own Android for Cars design guidance is built around **driving-optimized templates** with parked-only variants for anything requiring sustained visual attention — this is a real, citable constraint from the official CAL design documentation (Phase 0 §2/§16 references), not a stylistic suggestion, and any UI work should be checked against it directly before finalizing, since these guidelines are also the basis for actual driver-distraction certification review if you ever pursue GAS/app-store distribution.

Design principles that follow from that:
- **Voice-first**, with touch as a fallback, not the primary interaction model while the vehicle is in motion.
- **Glanceable, not readable** — status should be interpretable in under a second (icon/color/short phrase), full detail available but not forced onto the primary surface.
- **Contextual suggestions** surfaced sparingly, not a persistent chat-style scrollback — a car cabin is not a phone screen.
- **Confirmation as conversational feedback**, not modal dialogs that block interaction — consistent with driver-distraction constraints on blocking UI while driving.
- **Error transparency** — when something fails or is unsupported, say so plainly (§10's templates), don't paper over it with vague reassurance.

This needs real design-phase work against Google's current driving UX documentation before Phase 1 UI implementation begins — flagged here as a dependency, not resolved in this report.

---

## 24. Real Vehicle Deployment Roadmap

| Stage | What it is | Hardware? | OEM cooperation? | Privileged access? | Signing? | Certification? | Safety validation? |
|---|---|---|---|---|---|---|---|
| 1 | Pure Kotlin vehicle abstraction + unit tests | No | No | No | No | No | No |
| 2 | Mock Vehicle (`MockVehicleAdapter`) | No | No | No | No | No | No |
| 3 | AAOS Emulator + Fake VHAL (`AAOSVehicleAdapter` against sim backend) | No | No | No (self-signed dev build only) | Dev-only | No | No |
| 4 | AAOS system/privileged **development** build (self-built AOSP image, self-allowlisted, for internal testing of privileged flows only) | No (still emulator/local build) | No | Dev-only, self-granted — **explicitly not representative of a locked commercial vehicle** | Self-signed platform key | No | No |
| 5 | Development vehicle / test bench (if one is ever acquired) | **Yes** | Likely — most test benches/dev vehicles require some manufacturer or supplier relationship | Depends on the bench's own configuration | Depends | No | Internal only |
| 6 | OEM/vendor integration (privileged allowlisting, or VIA designation) | Yes | **Yes — this is the actual bottleneck (Phase 0 §15)** | Yes | OEM-issued or OEM-approved | Likely — GAS/app-category review | Yes — OEM's own process |
| 7 | Production vehicle deployment | Yes | Yes | Yes | Yes | Yes | Yes, including any regulatory requirements for the market |

Stages 1–4 are fully achievable now, with zero hardware and zero OEM relationship — that's the honest ceiling of "hardware-free development," and it's a real, substantial ceiling (everything except real bus timing and real privileged gatekeeping). Stage 5 onward is a different kind of work — partnership-seeking, not engineering — and shouldn't be scheduled like an engineering sprint.

---

## 25. MVP — Tightened

Everything below requires zero hardware, zero OEM access, zero cloud service:

1. AAOS Emulator app shell, driving/parked template-aware UI (§23 principles applied, even minimally).
2. `VehicleCapability` / `VehicleState` / `VehicleCommand` / `VehicleEvent` / `VehicleError` domain model (§6), with `MockVehicleAdapter` + `AAOSVehicleAdapter` (fake VHAL).
3. Local SLM (llama.cpp or LiteRT-LM, per Phase 0 §9) doing intent classification + structured tool calling for a small real capability set: simulated HVAC write, real dangerous-tier speed/gear read, media playback control.
4. Local ASR/TTS (sherpa-onnx) for English + Urdu; Roman Urdu as **text-input only** until the code-switch dataset (§12) is further along — don't overcommit voice-Roman-Urdu to the MVP.
5. Safety/Policy Engine enforcing fail-closed (Phase 0 §19) + the full Intent→Validate→Execute→Observe→Verify→Respond loop (§9) — this is now a hard MVP requirement, not a stretch goal, because it's the difference between a demo that can lie about its own actions and one that can't.
6. Vehicle Context Engine (§7) for at least the HVAC category, to demonstrate the RAG-vs-live-state distinction concretely.
7. Minimal local RAG (a handful of real documents: what ECO mode does, what a couple of warning indicators mean) — enough to prove the router, not a full knowledge base.
8. Preference memory (structured, §17) for at least one real preference (preferred temperature).
9. A visible, honest `UNSUPPORTED_CAPABILITY` and `STATE_VERIFICATION_FAILED` UX path — demo these on purpose, don't hide them.

Explicitly **not** MVP: seat heating/ventilation, lighting scenes, anything vendor-specific, anything requiring OEM access, full Urdu-voice Roman-Urdu code-switch robustness, fine-tuning (still gated on baseline-gap measurement per Phase 0 §12).

---

## 26. Repository Verification

Methodology: re-fetched repositories directly rather than trusting search-snippet metadata. Results below; anything not independently re-verified in this pass is marked as such rather than re-asserted.

| Repository | Exists? | Active-enough? | License (verified) | Functionality as described? | Verdict |
|---|---|---|---|---|---|
| `k2-fsa/sherpa-onnx` | ✅ Yes | ✅ Yes — 13.8k stars, 117 watchers, 1.6k forks, ~2,000 commits, current releases | ✅ **Apache-2.0** (confirmed on repo page) | ✅ Yes — ASR/TTS/VAD/diarization/KWS, Android build scripts, Kotlin bindings all present | **Safe to depend on** |
| `nkh-lab/car-api-hello-world` | ✅ Yes | Small but real — 22 stars, 11 forks, 21 commits | ⚠️ **No LICENSE file found** — corrected from Phase 0's implied permissive status | ✅ Yes — exactly as described: `CarPropertyManager` across all three protection levels, real logcat output shown | **Study only, do not vendor code without contacting the author or getting explicit license clarification** |
| `mkett/android-car-gear-example` | ✅ Yes | Very small — 0 stars, 4 commits | ⚠️ **No LICENSE file found** | ✅ Yes — minimal, accurate `GEAR_SELECTION` example matching documented emulator steps | **Study only, same caveat as above** |
| `remotivelabs/remotivelabs-android-vhal` | Referenced in Phase 0 from search metadata only | Not independently re-fetched in this pass | Not independently re-verified — **do not treat Phase 0's "Apache-2.0" framing as confirmed until you check the repo directly** | Not independently re-verified | **Re-verify before depending on it** |
| `aesteve-rh/vhal_emulator` | Referenced in Phase 0 from search metadata only | Not independently re-fetched in this pass | Not independently re-verified | Not independently re-verified | **Re-verify before depending on it** |
| `ggml-org/llama.cpp` | Well-known, extremely widely referenced (86k+ stars per independent 2026 comparison sources) | ✅ Very active | MIT (well-established, widely cited; not re-fetched this pass but this is one of the most scrutinized license facts in the OSS ML ecosystem) | ✅ Yes | **Safe to depend on** |
| `facebook/mms-tts-urd-script_arabic` (Hugging Face) | ✅ Yes, real Meta MMS checkpoint | ✅ Part of an actively-referenced research project | **CC-BY-NC** — flagged in Phase 0; treat this as provisional until you read the exact license field on the model card yourself, since license text on HF pages can be updated | Model card describes exactly what Phase 0 claimed (Urdu TTS, VITS-based) | **Non-commercial only unless you re-verify the current license terms directly on the model card before any commercial decision** |
| AOSP sources (`hardware/interfaces`, `packages/services/Car`) | ✅ Yes — official Google source | ✅ Yes | Apache-2.0 (AOSP-wide) | ✅ Yes — this is the primary source Phase 0 and this report were built from | **Safe, authoritative** |

**Correction to Phase 0's `THIRD_PARTY_LICENSES.md` guidance:** the earlier report's instinct ("unlicensed repos → look, don't copy") was right in principle but wasn't actually applied to the two small demo repos it cited — they were listed without a license check. That's fixed above. Going forward, no repository enters `REPOSITORY_RESEARCH.md` as "safe to vendor" without an independently-confirmed LICENSE file, not a search-snippet inference.

---

## 27. Refined Final Architecture

```text
                              USER
                               │
                    Voice / Touch / Text
                               │
                  ┌────────────▼────────────┐
                  │      Input Pipeline      │
                  │  VAD / ASR / LanguageID  │
                  └────────────┬────────────┘
                               │
                  ┌────────────▼────────────┐
                  │   Conversation Manager   │  (deterministic)
                  └────────────┬────────────┘
                               │
                  ┌────────────▼────────────┐
                  │  Intent / Task Router    │  (LLM)
                  └────────────┬────────────┘
                               │
                  ┌────────────▼────────────┐
                  │     Context Planner      │  (LLM decides what context it needs)
                  └──────┬──────┬──────┬─────┘
                         │      │      │
             ┌───────────▼┐ ┌──▼───┐ ┌▼────────────────┐
             │  Vehicle    │ │ RAG  │ │ Memory           │   (deterministic retrieval
             │  Context    │ │      │ │ (Conversation/   │    mechanics; §7/§16/§17)
             │  Engine     │ │      │ │  Preference/     │
             │  (live state│ │(know-│ │  Vehicle)        │
             │   only)     │ │ledge)│ │ (structured)     │
             └───────────┬─┘ └──┬───┘ └┬─────────────────┘
                         └──────┼──────┘
                                ▼
                    Tool Selection / Command Plan   (LLM)
                                │
                  ┌─────────────▼─────────────┐
                  │      Intent Validator      │  (deterministic)
                  └─────────────┬─────────────┘
                                │
                  ┌─────────────▼─────────────┐
                  │   Safety / Policy Engine   │  (deterministic, deny-by-default)
                  └─────────────┬─────────────┘
                                │
                  ┌─────────────▼─────────────┐
                  │    Capability Resolver     │  (deterministic)
                  └─────────────┬─────────────┘
                                │
                  ┌─────────────▼─────────────┐
                  │      Command Executor      │  (deterministic, idempotent)
                  └─────────────┬─────────────┘
                                │
                  ┌─────────────▼─────────────┐
                  │       Vehicle Adapter      │
                  └──────┬───────────────┬────┘
                         │               │
                 Mock/Fake VHAL     Real Vehicle
                 (development)      AAOS/VHAL/OEM
                         │               │
                         └───────┬───────┘
                                 ▼
                  ┌─────────────────────────────┐
                  │  Observe → Verify (§9)       │  (deterministic)
                  └─────────────┬───────────────┘
                                │
                  ┌─────────────▼─────────────┐
                  │     Response Generator     │  (LLM — gated by Verify outcome)
                  └─────────────┬─────────────┘
                                │
                             TTS / UI

        [Observability hooks (§19) attach at every deterministic stage boundary above]
```

Changes from your draft, and why: split the single "Vehicle Context" box into a labeled Context Planner + three explicitly distinct sources (state/RAG/memory) so the RAG-vs-live-state-vs-memory distinction is visible in the diagram, not just in prose; added the Observe→Verify stage between Vehicle Adapter and Response Generator, since Phase 0's diagram implicitly let Response Generator follow directly from execution.

---

## 28. Core Interfaces (Design Only — Not Implemented)

| Interface | Responsibility | Inputs | Outputs | Deterministic or AI-driven |
|---|---|---|---|---|
| `VehicleAdapter` | Single point of contact with a vehicle backend (mock/AAOS/OEM) | capability/property IDs, commands | state, capabilities, command results | Deterministic |
| `VehicleCapabilityProvider` | What does this vehicle support, and are we allowed to use it | vehicle connection | `List<VehicleCapability>` | Deterministic |
| `VehicleStateProvider` | Current, freshness-tagged state | capability IDs, zone | `VehicleState` | Deterministic |
| `VehicleCommandExecutor` | Sequenced, idempotent, verified command execution | `VehicleCommand` | `VehicleEvent`/`VehicleError` + Verify outcome | Deterministic |
| `PolicyEngine` | Deny-by-default safety/permission gating | intent + capability | allow/deny + reason | Deterministic |
| `IntentValidator` | Schema/type/range validation of LLM-proposed intents | raw intent JSON | validated intent or `VehicleError` | Deterministic |
| `ContextEngine` | Minimal relevant live-state retrieval for a query | query classification | compact structured state | Deterministic mechanics, LLM-assisted classification for hard cases only |
| `MemoryProvider` | Structured Conversation/Preference/Vehicle memory | key or query | typed value | Deterministic |
| `RAGProvider` | Knowledge-base retrieval | query | ranked passages | Deterministic mechanics (embedding/rerank models are statistical, not LLM-generative) |
| `ASRProvider` | Speech → text | audio | transcript + confidence | Statistical |
| `TTSProvider` | Text → speech | text, voice, language | audio | Statistical |
| `LocalModelProvider` | Swappable SLM backend | prompt, tools, constraints | structured output | The model itself is the AI-driven component; the interface wrapping it is deterministic |
| `ToolRegistry` | What tools exist, their schemas | — | tool list + schemas | Deterministic |
| `ConversationManager` | Turn/history bookkeeping | turns | windowed context | Deterministic |

No implementations proposed here, per your instruction.

---

## 29. Open Research Questions

- Roman Urdu ASR-output normalization — genuinely unsolved by any off-the-shelf tool; likely your own smallest, highest-value research contribution.
- Cabin-noise-robust ASR, un-testable for real until real hardware/recording exists — mitigate with early real-recording smoke tests (§11), not emulator-only validation.
- OEM/VIA partnership viability — a business-development question this report can't resolve, but one that gates the entire "full vehicle control" vision (Phase 0 §15).
- Non-AAOS adapter ceiling — worth a short research spike eventually, not a near-term priority (§5, Level 3).
- Token/context budget: full live-state + RAG + memory + conversation history competing for a small model's context window — needs real measurement once a model is chosen, since Urdu tokenization efficiency (§14) directly affects this.
- Verification timing/tolerance tuning has no real actuator to calibrate against yet — build the mechanism now (§9), tune constants later against real or realistic-simulated settle times.
- Automotive-SoC NPU support maturity for llama.cpp/LiteRT-LM specifically (vs. generic phone SoC support) — unknown until a target chip is identified.

---

## 30. Recommended Repository Structure

```text
/app                          # AAOS application shell (UI, driving/parked templates)
/core
  /domain                     # VehicleCapability, VehicleState, VehicleCommand,
  │                            # VehicleEvent, VehicleError — pure Kotlin, no Android deps
  /vehicle-adapter
    /api                       # VehicleAdapter interface + related provider interfaces
    /mock                      # MockVehicleAdapter — pure Kotlin, fast unit tests
    /aaos                      # AAOSVehicleAdapter — real android.car, targets Fake VHAL today
    /oem                       # OEMVehicleAdapter — interface stub only, unimplemented
  /agent
    /router                    # Intent/Task Router, Context Planner
    /validator                 # IntentValidator
    /policy                    # Safety/Policy Engine
    /capability                # Capability Resolver
    /executor                  # Command Executor + verification loop
  /context                     # Vehicle Context Engine
  /memory                      # Conversation / Preference / Vehicle memory (structured)
  /rag                         # EmbeddingProvider, Retriever, Reranker, DocumentStore
  /voice
    /asr /tts /vad /wakeword   # provider interfaces + implementations (sherpa-onnx first)
  /model                       # LocalModelProvider + llama.cpp/LiteRT-LM implementations
  /observability                # structured local logging, latency tracking
/data
  /eval                        # dataset schema (§12), train/val/test splits, frozen test set
  /docs                        # local RAG corpus source documents
/docs
  REPOSITORY_RESEARCH.md
  THIRD_PARTY_LICENSES.md
  PHASE_0_FEASIBILITY_REPORT.md
  PHASE_0_REFINEMENT.md        # this document
```

---

## READY FOR PHASE 1?

**No — not yet, by design.** Per your instruction, this report stops here for your review. Summary of what's settled vs. open:

**Decided (stable enough to build against):**
- Three-layer separation (AI / Vehicle Abstraction / Vehicle-Specific Integration), unchanged from Phase 0.
- Domain model split: `VehicleCapability` / `VehicleProperty` / `VehicleState` / `VehicleCommand` / `VehicleEvent` / `VehicleError` (§6).
- Deterministic gating of everything with real-world consequence; LLM confined to language understanding/generation and context/tool *proposals*, never authorization (§2, §8).
- Mandatory Observe→Verify after every command; no success claims without observed confirmation (§9).
- Explicit error taxonomy with per-language natural-language conversion (§10).
- RAG vs. live-state vs. memory as three architecturally distinct systems, not one (§6, §7, §17).
- Repository verification methodology and corrected license findings (§26).
- MVP scope (§25) — small, hardware-free, verification-inclusive.

**Open / needs your input before Phase 1:**
- Exact tolerance windows and settle-timeouts for the Verify step per property class — needs at least placeholder values chosen before implementation, real ones tuned later.
- Whether Context Router starts rule-based-only or needs classifier assistance from day one — recommend rule-based-only for MVP, revisit if it proves insufficient.
- Roman Urdu MVP scope — this report recommends text-only for MVP voice, full voice deferred; confirm you agree.
- `remotivelabs/remotivelabs-android-vhal` and `aesteve-rh/vhal_emulator` — not yet independently re-verified; decide whether to verify before Phase 1 or exclude them from the initial toolchain until then.
- UI/UX direction — flagged as needing dedicated design-phase work against Google's driving UX documentation (§23); not resolved here.
- Final confirmation of MMS-TTS license terms directly from the current Hugging Face model card before committing to it even for non-commercial development, given license text can change.

Your call on whether these open items get resolved now or get carried as explicit Phase 1 entry conditions.
