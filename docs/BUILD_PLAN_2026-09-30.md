# Build plan — 2026-09-30 (revised 22:03, same day)

**Status: CONSUMED (2026-10-04).** Its subject rungs landed as **ADR-068** (the found-in-tree
Urdu/bind-hardening pass, finished under user direction exactly as this plan's §3 deferred to the
user) and **ADR-069** (the review deltas closing the ADR-049 caveat). The plan's F1–F4 findings
were dispositioned by those records. Kept as the record of what was found and why blanket
optimization was refused — superseded by `REVIEW_AND_FEATURE_PLAN_2026-10-04.md` for the
review/cleanup/feature pass. The original status line follows.

**Status: PLAN ONLY. No code was changed to produce this revision, and none should be until
the blocker in §4 is resolved.**

Requested: "Optimize the current application by addressing all existing (frontend, backend, AI,
integrations) issues and improving the overall UI/UX … audit the codebase … resolve each one …
refine the layout, visual consistency, responsiveness, accessibility, and interaction flow across
all screens … preserving the existing core functionality. Make a build plan first."

This supersedes the morning draft of the same file. The facts below were re-checked at 22:03,
not carried forward: `HEAD` is still `0abb880`, the ladder still ends at ADR-067, and the
uncommitted diff is still the same ten files (+326 / −53) plus the same untracked test.

## 0. What this request actually is, and why it cannot be executed as written

The request describes a web application: a frontend, a backend, an API boundary, integrations,
and multiple screens. **This repository is not that.** It is a frozen, fully-local Android
Automotive platform — a Kotlin/Gradle multi-module build (`:domain`, `:tooling`, `:agent`,
`:memory`, `:rag`, `:voice`, `:vehicle-integration`, `:safety`, `:ui`, `:app`, `:aaos-shell`)
whose "frontend" is one Compose-for-Automotive surface, whose "backend" is an in-process
deterministic pipeline, and whose "AI" is a bound local SLM (`gemma-2-2b-it` via llama-server)
that is **measured, not selected**.

Three facts make a blanket "fix everything" pass unsafe here, and each is a standing rule of
this repo rather than a preference:

1. **The architecture is frozen.** `docs/architecture/**` is binding text. A change to a frozen
   boundary needs an Architecture Change Record accepted by a human. A visual pass that quietly
   moves a decision (what the driver sees, what a refusal says, which direction text lays out)
   is exactly the kind of change the freeze exists to stop.
2. **Work lands one rung at a time, each with its own ADR, and closes on a guardian audit.**
   Sprint N = roadmap §(18+N); past the roadmap, each rung is its own ADR in `docs/adr/`.
   "Resolve each issue found" in one pass collapses the implement → test → guardian separation
   that the repo's own `AGENTS.md` says is the point.
3. **The UI has measured constraints, and earlier drafts were refuted by them.** P3 (ADR-050)
   installed a layout-regression guard with per-state floors in dp (launch 235.46, mic-card
   127.86, confirmation 99.21). Port 2 (ADR-064) then had **two drafts refuted by that guard**:
   a badge on its own row cost +31dp and pushed three states under their floors, and collapsed
   the conversation list to zero height — reintroducing a defect a previous rung had removed.
   Any UI change here is guilty until a device run says otherwise, and a device run needs the
   emulator, which does not co-fit with a model on this 7.4 GB host.

So this document does not propose to "optimize the application." It records what was found,
what is already in flight, and the only work that could legitimately be planned.

## 1. Audit method and its limits

Read-only, re-run at 22:03 rather than trusted from the morning draft. `GETTING_STARTED.md` §1
ladder (through Port 3b / ADR-067), `git log`, `git status`, `git diff` on the uncommitted
tree, and the relevant ADR results sections (ADR-064 D4, ADR-067).

**Not done, and not claimed:** no `./gradlew test` run, no emulator, no llama-server probe, no
guardian pass. A plan that reported "issues found" from a test run it did not run would be
fabricating evidence, which this repo treats as a defect.

## 2. Findings

### F1 — The request does not name a rung, and the ladder has no open one

The ladder is closed through rung 29 (ADR-065) and the port ladder through Port 3b (ADR-067,
`0abb880`). There is no ADR-068, no rung 30, and no recorded "scene 16." The phrase does not
occur anywhere in the tree except this file. The nearest real thing is **Sprint 16 (ADR-029)**,
the AAOS shell rung — which landed long ago and has since been amended by ADR-048 through
ADR-067. Treating "scene#16" as licence to rework that surface would reopen a closed rung
without an ACR.

### F2 — There is already uncommitted work in the tree, and it is not mine

Ten modified files (+326 / −53) plus one untracked test, unchanged since the morning check,
touching four modules:

| Area | Files | What the diff actually does |
|---|---|---|
| Shell theme | `Type.kt`, `Theme.kt`, `ChromeLanguage.kt`, `AuroCopilotScreen.kt` | A Nastaliq line-height adjustment (`URDU_LINE_HEIGHT_SCALE = 1.6`) applied in two places: the whole type scale under UR chrome, and a reply whose direction resolved RTL. Both SET the height from the Latin baseline so they cannot compound. |
| Shell copy | `values-ur/strings.xml` | Urdu string changes (not reviewed line by line). |
| Device proof | `DrivingStateDeviceTest.kt` | +56 lines in an instrumented test. |
| Reply wording | `agent/.../TurnResponder.kt` + 2 test files | Roman-Urdu and Urdu-script reply text rewritten, with the tests updated to match. |
| Demo scripts | `app/.../DemoSlmScripts.kt` | +174 lines. This file feeds the §28 demo transcript, which is a **committed, scored artifact** (16/16). |

This is coherent, in-progress work — it has its own test (`UrduTypographyTest.kt`, untracked)
and it cites ADR-049 D4 correctly. It also has **no ADR of its own**, no ladder row, and no
record of a device run. The layout floors were measured under English chrome; the diff's own
comment claims EN metrics are untouched so the floors stay valid, which is an argument, not a
measurement. The reply-text rewrite is the sharper risk: `TurnResponder` wording backs
committed, scored artifacts, and changing it without a re-score silently invalidates them.

**I will not stage, commit, extend, or revert any of it.** Another writer is live in this
tree, and the repo's own standing hazard note says to re-check `git status` immediately before
staging and to hash the tree. Clobbering it would destroy work I cannot reconstruct.

### F3 — The standing, already-recorded gaps (not new discoveries)

These are named in the ladder rows themselves. Listing them is not finding them; they are owed
work with owners and reasons, and none of them is a bug a UI pass can close:

- **Declared-refusal floor 0/8** on the bound model (ADR-047). Prompt text was measured and
  refuted as a mechanism (ADR-034 D6). The remaining lever is SFT, whose numbers arrive from a
  Colab run, not from this machine. No swap claim is licensed until they do.
- **No device run for Port 3b.** ADR-067 states plainly that the longer denial badge was not
  re-measured against the layout floors, so whether it wraps is unknown. That is the single
  most concrete UI risk currently on record, and it belongs to that rung's author to discharge.
- **Gear-transition stimulus is `SecurityException`-gated** on this host's `user`-build AVD
  (ADR-062/063/064). The discharge route is a userdebug/AOSP image, which is a host decision.
- **Urdu translations are not reviewed by a native speaker** (ADR-049, restated by later rows).
  F2's diff makes this worse, not better: it rewrites both reply registers without that review.
- **ASR/TTS/VAD model selection stays benchmark-gated.** P9 (ADR-058) built the bench; no
  candidate has been run.

### F4 — What a generic optimization pass does not apply to

A web-style audit assumes a service with an HTTP boundary, a database, auth, and a web client.
None of those exist here: there is no server to add `/health` to, no CORS to configure, no JWT
to store, and retrofitting one would violate the offline guarantee (Phase 0 §20) outright. This
platform's tools are a frozen vehicle catalog exercised through a verified, fail-closed chain;
wrapping it in a new integration surface would be a new product, not a fix.

## 3. Decisions (mostly refusals, and each one is the point)

| Decision | Choice | Why |
|---|---|---|
| Project structure | Unchanged. Modules stay as frozen. | Feature-first layering is already how this repo is cut, and re-cutting it is an ACR. |
| API client | None. | There is no network API. The SLM transport is a build fact (ADR-060), loopback only. |
| Auth | None. | Identity is the Android permission model plus the policy engine, both frozen. |
| Real-time | Unchanged. | Driving state is already a `StateFlow` (ADR-063); turn phase is live activity state (ADR-051). Polling would be a regression. |
| Error handling | Unchanged. | Fail-closed with stated errors is the existing contract (ADR-037). A generic handler would hide the thing the surface exists to show. |
| UI/UX pass | Not scheduled. | The last two visual drafts were refuted by the layout guard (ADR-064 D4). A third, unmeasured, would repeat that. |

## 4. The only work I would actually schedule — and only on your say-so

Each item is one rung, in this order, each with its own ADR, its own pre-stated ship rule, and
a guardian pass. None of them starts while F2's diff is still dirty.

1. **Identify the owner of the dirty tree.** Ten files are mid-edit with no ADR. Before
   anything else, confirm whether that work is yours in another session. If it is, it needs an
   ADR and a device re-measure before it lands, because it changes reply wording
   (`TurnResponder`) and the §28 demo scripts — both of which back committed, scored artifacts.
2. **Discharge ADR-067's named gap.** Re-run `LayoutRegressionDeviceTest` on the image and
   record whether the longer denial badge holds the floors. This is the one UI question the
   repo itself says is open, and it is a measurement, not a redesign.
3. **Nothing else on the UI until those two are done.** A responsiveness/consistency pass over
   a surface whose last two visual drafts were refuted by its own guard, without a device,
   would produce exactly the kind of unmeasured claim this repo's ADRs exist to prevent.

Explicitly **not** scheduled, because each would either reopen a closed decision or assert
something unmeasured: a new theme, a layout reflow, an accessibility rewrite (P3 already did
this, with `contentDescription` separate from visible text), any change to refusal behaviour,
any model swap, and any new module.

## 5. What I need from you to go further

One line settles it. Either name the rung you actually want (an ADR number, or a specific
recorded gap from §2), or tell me the dirty tree is mine to finish — in which case the first
deliverable is an ADR for it, not code.
