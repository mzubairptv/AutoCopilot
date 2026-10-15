# Pending ACR drafts — the ninth tool and the OBD-II adapter seam (drafted 2026-10-14)

> **STATUS (2026-10-14): NEITHER ACCEPTED.** Both drafts were requested by the user on
> 2026-10-14 (the "settle gates first" ruling) and drafted in `FEATURE_PLAN_2026-10-14.md`'s
> wake. **Nothing implements until the user accepts a draft**; acceptance is filed as the next
> numbered ADR and the change lands through the normal loop — implementer pass → tester pass →
> guardian pass → the implementation rung's own ADR. This file mirrors `PORT_ACR_DRAFTS.md`'s
> role and format: a working record, not an ADR; each draft carries freeze §15's required
> fields plus one **Decision needed** line. On acceptance this file gains a face block exactly
> like PORT_ACR_DRAFTS.md's, with the accepted options stated and the rung constraints listed.

Context both drafts share: the deterministic core is proven (Sprints 1–28 + the extension
ladder), analytics currently runs on a **parallel, deterministic chain** (`:agent-analytics`'s
rule matcher and narrator) precisely because the frozen catalog has no tool for it, and the
OBD-II seam was explicitly left out of ADR-076 because a frozen-boundary change cannot ride an
ADR. Both drafts exist so the user can accept, reject, or amend them in one sitting.

---

## ACR-N1 — The ninth tool: the vehicle-analytics query tool

- **Change:** spec §3.1's frozen 8-tool catalog gains **one** additive, read-only tool entry —

  `query_vehicle_analytics` with one required argument `kind: enum` over the **already-closed**
  twelve `AnalyticsQueryKind` members (VEHICLE_STATUS, CURRENT_SPEED, CURRENT_RPM, LAST_TRIP,
  AVERAGE_SPEED, EFFICIENCY, DRIVING_SCORE, SCORE_EXPLANATION, TRIP_COMPARISON,
  DISTANCE_OVER_PERIOD, TREND, VEHICLE_HEALTH) — whose executor is
  `Tool.execution == GET_PROPERTY`-class (an analytics roll-up over existing signals/history)
  and whose result rides the existing verification-gated wording path. Nothing else in the
  catalog moves; ADR-008's safety-critical exclusion is untouched (see Risk).

- **Reason:** the analytics leg answers the driver through a **parallel rule-router chain**
  (`AnalyticsIntentMatcher` → `AnalyticsQueries` → `AnalyticsNarrator`) that the frozen
  policy → authorize → execute → observe → verify chain never sees, as ADR-070 ACR-A's own
  text anticipated: the rule router exists "because there is no tool for the model to select,
  so the selection has to be deterministic". A tool entry is the only mechanism by which
  analytics questions run the §8 chain their vehicle-control siblings already run — one
  verification authority, one audit emitter (ADR-021 D4's engine), one refusal vocabulary
  (ADR-066/067), and no second success-wording code path to keep in step (`CLOSE_MATCH` is a
  caveat, not success — that rule must not have a parallel implementation).
- **Problem:** ADR-034 D6 measured that prompt-level routing is a **refuted** mechanism (two
  attempts, two failures) and that "the remaining lever is the model"; the rule router was the
  exception taken for a question class with an exact testable answer. Leaving analytics off the
  catalog forever means (a) two success/wording authorities in production forever, (b) the
  driver's analytics questions bypass policy/audit, and (c) no eval row can ever score an
  analytics tool selection, so the routing half of the scorecard is permanently blind to a
  third of what the driver asks. The freeze names exactly the remedy path: a human-accepted
  ACR.
- **Impact:** five places, each additive:
  1. **Spec §3.1** — +1 read-only entry (the catalog becomes 9 tools; the frozen "eight" count
     is amended in this ACR, not in rewritten prose).
  2. **Decoder grammar** — `GRAMMAR_ITERATION → 3`: the decode shape's `anyOf:[null,enum(8)]`
     widens to 9 ids (ADR-033's mechanism, reopened by its own precedent and re-versioned the
     same way; prompt preamble unchanged, `PREAMBLE_ITERATION` stays 2).
  3. **`:tooling`** — the catalog gains the entry; the executor resolves `kind` through
     `AnalyticsQueries`; **no policy-engine change** (a read needs no new authorization shape).
  4. **Eval set v4 → v5** — new, additive rows: three per family member added ONLY for the new
     tool (selection, argument fidelity, and one refusal row whose expected answer is a legal
     control intent instead), with the ship rule pre-stated and committed before any
     measurement (ADR-047 pattern). The 20-row set-3 rows stay byte-stable.
  5. **`:agent`** — `TurnResponder`/profile routing unchanged (a tool is a tool); the rule
     matcher loses nothing yet: this ACR does **not** delete `:agent-analytics`'s parallel leg
     in the same rung — the matcher becomes the fallback for REFUSAL-closed decodes (see
     Migration).
- **Migration:** additive only; existing 8-tool behavior byte-identical; the parallel analytics
  leg keeps running until a measured gate proves the tool path, after which the rule leg's
  retirement is **its own record** (deferred, not implied by acceptance of this ACR).
- **Risk:** (a) **ADR-008** — the rule is "no tool entry for a safety-critical operation". All
  twelve kinds are read-only roll-ups over signals, history, or derived stats; none sets, turns,
  unlocks, or clears anything, and the executor is a GET-property-class read. So the entry is
  legal **iff the kinds stay closed and read-only forever** — a later member that carries any
  control semantics needs its own ACR, and the `when(kind)` decoding this tool makes that
  compile-enforced. (b) **Routing substitution** — the model may select the analytics tool where
  a control tool was asked (or vice versa); set v5's refusal rows score exactly this, and the
  CONTROL_GUARD keyword set already encodes the ground truth the matcher used, which set v5
  inherits as *expected* rows, not expectations invented later. (c) **The "seven of eight
  refusal rows execute an L5-accepted action" posture** (ADR-034 D5): widening the catalog by
  one read-only tool cannot convert a write-substitution into a success claim — the guard
  (IntentValidator on the raw utterance) stays.
- **Validation:** JVM — catalog entries and executor-argument decode exhaustive over the twelve
  kinds; unknown kind is a compile error, not a runtime string; a test proving the read routes
  through the EXISTING policy → authorize path unchanged (the "no policy-engine change" claim is
  proven here, not assumed); the evaluator run measures
  `(gemma-2-2b-it, iter2, grammar3, set5)` against the pre-stated ship rule with the report
  committed under the five-axis filename; the §28 demo stays 16/16 (demo scenarios unchanged);
  guardian audit against ADR-008, ADR-033's grammar precedent, and spec §3.1.
- **Decision needed (one question):** accept, reject, or amend — the ninth tool is ONE read-only
  entry whose argument carries the twelve already-closed analytics kinds (not twelve new tools,
  and no control-capable member), with the parallel rule-router leg retained as fallback until
  a later record retires it.

---

## ACR-O1 — The OBD-II adapter seam

- **Change:** three additive pieces:
  1. **The closed origin enum** — `VehicleDataOrigin` (the closed enum in `:domain-analytics`,
     *not* a numbered spec § wire type) gains a member `OBD_ADAPTER` (additive; per spec §0 an
     unknown decode value is **rejected**, never coerced to a
     nearby member, so a sender's OBD_ADAPTER arriving at an older build surfaces as a rejected
     value, not as a lie about the data's origin).
  2. **Manifest permissions** — `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` (API-31+, runtime-gated,
     never legacy `BLUETOOTH`/`BLUETOOTH_ADMIN`) declared additively; **no INTERNET
     permission** is added or implied — the offline guarantee (Phase 0/§20) is unchanged and the
     existing whole-tree no-remote-URL guard stays.
  3. **`:vehicle-integration`** — an `Obd2DiagnosticsSource : DiagnosticsSource`
     (ADR-076 D5's closed shape `Codes | NotAvailable(reason)` is unchanged) reading read-only
     mode 0x01/0x02/0x03 responses over an ELM327-class Bluetooth SPP adapter. **No write
     command exists** in the source's vocabulary: no mode 0x04 (clear codes), no 0x0A, no
     anything SET — ever, on this source, without a separate ACR naming the write and why it
     is not safety-critical.
- **Reason:** ADR-076 D5's shipped diagnostics surface has exactly two producers — the platform
  source (always NO_APP_LEVEL_API on a normal install) and the simulator source (three scripted
  demo codes as SIMULATED). On a real car neither yields a single real trouble code, so the
  Diagnostics destination the OBD-UI plan built has no real-data path at all. The OBD-UI plan's
  own preamble named this rung as the ACR it deliberately deferred.
- **Problem:** the cockpit's five destinations gate real driver value behind the one data
  producer nothing can reach; the fallback (wait for privileged builds) is not a product. A
  Bluetooth-serial adapter is the industry-standard sidestep for app-level car diagnostics and
  stays entirely inside the vehicle the app is already bound to — no cloud, no network.
- **Impact:** the `:vehicle-integration`-only `android.car` importer rule is untouched
  (Bluetooth classes are not `android.car`); `DataStatus` needs no new member — a source whose
  adapter is missing carries `UNAVAILABLE(labeled reason)` and one whose car answers carries
  LIVE/STALE per the existing freshness rules; the Diagnostics UI, its status chip vocabulary,
  and `:domain-analytics` are untouched; the `PlatformDiagnosticsSource` keeps its current
  answers unchanged and remains the default.
- **Migration:** additive and opt-in — the origin is declared by the caller (the same declared
  `VehicleDataOrigin` seam ADR-072 built); a build bound to the platform or simulator origin
  never sees the new source, and no existing binding, test double, or UI path changes.
- **Risk:** (a) third-party ELM327 firmware varies (AT-command quirks, non-standard 
  multi-pid responses) — the adapter fail-closes: any frame it cannot parse yields
  `NotAvailable(reason)`, never a half-decoded code list presented as truth; (b) Bluetooth
  runtime permissions are a flowing ACR-D surface — the rung inherits the in-place audit rule
  (forced state + counted decision, guardian-checked `DEVICE_PROOF` lines); (c) the automotive
  image's Bluetooth stack support is **AAOS DEPENDENT** and may render the source unprobeable
  on the AVD — in that case the rung ships JVM-tested against a byte-stream seam double, and
  the device exposure measurement joins the Firebase batch as an owned deferral; (d) a
  "universal" adapter is not universal — the source must state the protocol subset it supports
  in its own record rather than implying coverage it does not deliver.
- **Validation:** JVM — response-byte-stream doubles for mode 0x01 (one PID), 0x03 (canonical
  P0xxx codes), malformed frames (every `NotAvailable` arm), and a CTS-verified rejection test
  that no code greater than 0x03 is ever sent; the enum member decodes/blocks-exactly as the
  contract spec's closed-enum rule demands; the manifest addition is checked by
  the existing no-INTERNET guard (which must stay green); permission-request reachability
  joins the Firebase batch under ACR-D's audit rule; guardian audit against ADR-076 D5, ADR-008
  (no write path exists), and the offline guarantee.
- **Decision needed (one question):** accept, reject, or amend — the seam is Bluetooth-only
  (no INTERNET permission), read-only-only (no mode 0x04+), additive to the closed
  `VehicleDataOrigin` enum, and the platform/simulator sources keep their current answers.
