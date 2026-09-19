# ADR-040: At-rest encryption becomes real — AES-256-GCM behind the frozen seam, key beside the data, and what that does not protect

- **Status:** Accepted (2026-09-19)
- **Introduced by:** ADR-036 **D7** — rung 24 of the extension ladder: *"a real cipher behind
  `AtRestEncryptionProvider`, wired into the Sprint-20 durable path; the fail-open placeholder stops
  being a production binding"*, with the pure-JVM half landing first and the Android Keystore binding
  deferrable to rung 27 under D3.
- **Resolves:** Phase 0.5 §21's `OPEN — EXPERIMENT REQUIRED` item for the **cipher** and the
  **pure-JVM key source**. The Keystore custody binding and the OEM constraints remain open, and this
  record says so in D6 rather than implying the item is fully closed.
- **Amends:** ADR-036 (rung 24 marked LANDED; see D7). Nothing renumbered.
- **Does NOT need an ACR — and that was the rung's headline risk.** ADR-036 D12 names rung 24 as a
  likely frozen-boundary case (*"key management binding"*). It turned out not to be one. D3 records
  why, and puts the ACR that *would* have been filed on the record.
- **Source:** this record

## Background

### The gap was worse than "encryption is not implemented"

`PlaintextPlaceholderEncryptionProvider` returns its input unchanged. Its own KDoc is the warning and
Sprint 24's guard test keeps the name honest — but naming a hole does not close it, and the hole had a
second half that mattered more: **nothing in the repository had ever written a byte through that port
at all.** The Sprint-20 durable stores were the first thing to persist real user data, and they went
straight to `FileMemoryStorage`. So the port was pinned, tested, documented and *unused*, and the
question "is the driver's memory encrypted at rest" had no code behind it either way.

### The two modules that had to meet, and could not see each other

`:safety` owns the encryption port (L6). `:memory` owns the storage seam (L4 memory half). Part 27
makes them mutually invisible:

- `:memory` depends on `:domain` only;
- nothing depends on `:safety` except the `:tooling`/`:domain` callers and the vehicle-domain
  command-creation path.

Neither may name the other's type, so *somewhere* had to join them, and every place that could is
constrained. `:app` is the composition root — the one module that sees both — but Part 27 calls it
"thin entry point, DI wiring, nothing else". That combination is the rung's real design problem, and
D3 is the answer.

### What the rung was explicitly required to produce

ADR-036 D7 adds two conditions to the ordinary evidence bar: the rung's ADR **must state what is not
protected**, and it **must not describe the Sprint-20 snapshots as encrypted until a test proves the
bytes on disk changed**. D6 and D5 below are those two conditions, and the byte-level proof is named
test by test in D7.

## Decisions

### D1 — The cipher is AES-256-GCM, framed, and every refusal path is a named failure

`AesGcmEncryptionProvider` (`:safety`) is AES-256-GCM through `Cipher.getInstance("AES/GCM/NoPadding")`,
a fresh 12-byte `SecureRandom` nonce per call, 128-bit tag, and a self-describing frame:

```text
[ "AS" | version 1 | 12-byte nonce | ciphertext ++ 16-byte tag ]
```

**Why AEAD rather than encrypt-then-MAC.** GCM delivers confidentiality and integrity as one
primitive, so there is no ordering to get wrong and no way for a caller to ship the first half
without the second. Integrity is the half that matters most for stored memory: a payload that
decrypts to *something* is worse than one that refuses, because tampered history would be presented
to the driver as their own words.

**Why the magic and version are not decoration.** They make a **plaintext** payload — a snapshot
written before this rung, or a file from another tool — fail with a message that names the actual
problem, instead of an authentication failure indistinguishable from tampering. That is the
difference between telling a driver *"this car's stored memory predates encryption; erasing it will
clear that"* and telling them *"your memory was modified"*. A message that cannot tell those apart is
a message that trains users to ignore it.

Each refusal is therefore a distinct, tested failure: unframed payload, unknown framing version,
truncated payload, failed authentication, and a key of the wrong length. The 10 freeze-blocker smells
include *"one generic error for every failure"*, and an at-rest error path is exactly where a single
"could not read memory" would be most costly.

### D2 — Key custody is a separate port, pure-JVM today, hardware-backed at rung 27

`AtRestKeySource` splits custody from cryptography, with `FileKeySource` as the pure-JVM
implementation: 32 bytes from `SecureRandom` on first use, persisted, re-read and re-validated on
every construction, owner-only permissions applied where the filesystem has a POSIX view and reported
via `permissionsEnforced` where it does not.

The split is not ceremony. Cipher choice is settled here and is not expected to move; **custody has a
pure-JVM answer now and a hardware-backed answer later**, and keeping them apart means the Android
Keystore binding (rung 27) changes nothing about how bytes are protected. That is freeze principle 10
("every major provider remains replaceable") applied to the one provider whose replacement is already
foreseeable.

The port's contract is deliberately hostile to degradation: a short, empty or default key is a
thrown error, never a warning, because a degraded key is a fail-open in the same class as returning
plaintext. A key file that exists but is not 32 bytes long stops construction rather than being used.

### D3 — The Part 27 gap is bridged by a seam and a two-line adapter, NOT by widening an edge

This is the decision ADR-036 D12 flagged as an ACR candidate. **No ACR is needed, because no module
edge moves.**

- `:memory` declares `MemoryPayloadCodec` — its own **storage-framing** view of the operation (one
  payload in, one payload out), documented as such.
- `:app` carries `SafetyBackedMemoryPayloadCodec`, whose two bodies are one call each.

The alternative — moving `AtRestEncryptionProvider` into `:domain`, or letting `:memory` depend on
`:safety` — is a frozen-topology change and therefore an ACR under freeze §15. Both were rejected for
the same reason: **the cheaper option is available and legal.** Widening a layer edge to save a
six-line adapter would trade a build-graph guarantee for a convenience.

Two honest costs are accepted rather than hidden:

1. **Two interfaces of the same shape now exist** with different names. That is a real duplication,
   and the mitigation is that the adapter is trivial, both interfaces are two methods, and each has
   its own tests. If this ever becomes the more expensive option, the migration is already written
   out: an ACR relocating the port to `:domain` (change: move `AtRestEncryptionProvider` and
   `AtRestKeySource`; reason: one crypto vocabulary; impact: `:safety`, `:tooling`, `:app` imports;
   migration: mechanical; risk: low; validation: the existing `:safety` suite unchanged).
2. **`:app` holds the join**, which is a slightly larger "thin" composition root than Part 27's
   phrase suggests. It is still wiring — the join decides nothing about policy, storage, or
   cryptography — and the alternative is a boundary change.

### D4 — Decoration, not a new engine, and there is deliberately no plaintext mode

`EncryptingMemoryStorage` (`:memory`) wraps `MemoryStorage` and transforms on the way to the medium
and on the way back. The four durable stores are untouched and cannot tell the difference, because
`MemoryStorage` is byte-oriented by construction. Sealing therefore applies to **every** payload that
reaches the medium — all four logical stores, and any future one — rather than to the stores someone
remembered to wrap. That is the same argument `ConsentGatedMemoryStorage` makes for the §20 control,
and the two compose for the same reason: a policy applied by hand at each call site is a policy that
will eventually be missed at one.

Wiring order is innermost-first — **medium, then cipher, then policy** — because the two decorators
answer different questions ("what lands on disk" vs "may this be written at all") and neither needs to
know the other exists.

`AuroCopilotGraph` exposes **no flag to disable it.** A `memoryDirectory` is encrypted at rest, or
there is no durable directory. The reasoning is not that a flag would be difficult: it is that a
configuration option makes fail-open a *configuration mistake* instead of a build failure, and Phase
0.5 §21 is a requirement rather than a preference. A reviewer can therefore answer "is durable memory
encrypted" without knowing anything about the deployment.

**`clearMemoryDirectory` now deletes the key as well as the payloads** (ADR-037 D10's erase path).
Leaving the key behind would let anyone holding a copy of the erased directory read the next
generation of payloads sealed under it, which is the one outcome §20's erase must not produce. The
key therefore lives in the same directory as the data it protects, and one action removes both.

### D5 — The migration is an explicit erase, not a silent read-through

Enabling encryption makes payloads written before it **undecodable**, and the store's fail-closed
constructor (ADR-035 D5) turns that into a refusal to start, surfaced by the shell's existing
read-failure path with the erase-and-rebind offer (ADR-037 D10).

A read-through fallback — "if it does not authenticate, treat it as plaintext" — was rejected
outright: it cannot distinguish unencrypted data from data that failed authentication, which is
exactly the hole the cipher exists to close, and it would make tamper detection a suggestion. An
automatic re-seal migration was rejected for a related reason: deciding that arbitrary bytes are
pre-encryption snapshots is the same guess, just written once instead of per read.

The cost is stated plainly in D6: **a user upgrading across this rung loses stored memory, by
deliberate action.** For a pre-release platform that is acceptable and recorded; for a shipped
product it would need a versioned, authenticated migration path, and that is the honest bar for
anyone who later revisits this decision.

### D6 — WHAT IS NOT PROTECTED (ADR-036 D7's explicit requirement)

This is the section that decides whether the word "encrypted" may be used. It may, for one claim:
**the payloads this app writes to disk are not plaintext, and a copy of the store files alone does
not reveal their content.** Everything below remains true.

**The key sits beside the data.** Anyone who can read the device's filesystem gets the key and the
ciphertext in the same read. This defends against a copy of the data files alone — a backup, a
snapshot, a diagnostic dump, a misplaced directory, a readable flash image of the app directory — and
against casual inspection of the store files. It does **not** defend against an attacker with
filesystem access, a rooted or compromised device, another process running as the same user, memory
inspection of a running process, screen capture, or a keylogger. Closing that gap is the Keystore
binding (rung 27, non-exportable key).

**On this development host the key file's permissions are not enforced at all.** Windows has no POSIX
permission view, so `FileKeySource.permissionsEnforced` is `false` here and the mode is whatever the
filesystem gives it. The flag exists so this is a *reported* fact rather than an assumption; on a
POSIX host the mode is asserted owner-only by test.

**No key rotation, no per-store keys, no re-key path, no key derivation from a user secret or
biometric.** One key, all four stores, for the life of the directory.

**Deleted payloads are unlinked, not overwritten.** Flash storage and wear-levelling mean old blocks
may persist after a file is removed; §20's erase removes the app's *references* and now the key, so
the ciphertext is unrecoverable, but nothing here scrubs physical media.

**At-rest encryption says nothing about the in-session store.** While a persistence scope is revoked,
the in-session store still holds turns — that is ADR-037's documented design (its gate is on
*persistence*, not on holding) and this rung does not change it. Data in a running process's memory is
not at rest.

**No device proof.** Every proof in this record is JVM. The emulator/AVD path is unexercised for this
rung — the keystore, the filesystem and the app-private-directory semantics on a real device are
rung 27's business, and D3 of ADR-036 already carries that deferral.

**The §28 demo is unchanged and filesystem-free by default**, so it exercises none of this. The
default binding remains `InMemory*` (ADR-035 D6's discipline), which means the demo proves nothing
about encryption either way — including that it must be asserted directly, which D7 does.

### D7 — The evidence: what proves what

ADR-036 D7 required that the Sprint-20 snapshots not be *described* as encrypted until a test proves
the bytes changed. That test is
`MemoryEncryptionAtRestWiringTest.the bytes the app leaves on disk are not the driver's words`
(`:app`): it writes a turn through the composed graph and reads the actual file, asserting the
driver's sentence is absent **and** that the payload begins with the cipher's framing magic — the
second half matters, because "the text is not there" would also pass if the file were never written.

| Claim | Where it is proven |
|---|---|
| The medium never holds plaintext; read recovers exactly | `EncryptingMemoryStorageTest` (7) |
| Store semantics survive a codec in the path | `MemoryStoreConformanceTest` +4 encrypted variants |
| Round-trip, freshness, tamper, wrong key, truncation, unknown version, plaintext refusal, short key | `AesGcmEncryptionTest` (14) |
| Key persistence, malformed key, permission reporting, defensive copies | `AesGcmEncryptionTest` (same file) |
| The app's on-disk bytes are ciphertext; restart reads it back; erase removes key and data | `MemoryEncryptionAtRestWiringTest` (6) |
| A whole-file swap between two stores is refused | `MemoryEncryptionAtRestWiringTest` (swap case) |
| The placeholder, test doubles and a second cipher stay out of production | `AtRestEncryptionBindingTest` (4, `:testing`) |

**The swap case is worth naming separately, because it found the layer boundary.** Both payloads are
sealed under one key, so each is *valid ciphertext* for the other: AES-GCM authenticates that bytes
came from this key, not which store they belong to. What stops the swap is the snapshot header's
store binding (`MemorySnapshotCodec`, *"Snapshot belongs to logical store 'X', not 'Y'"*). The store
id is therefore deliberately **not** used as AEAD associated data — the layering already covers
location, the test proves it rather than assuming it, and adding AAD would change the codec signature
for a property that is already enforced one layer up. Recorded because "the cipher protects the file"
would otherwise be an overclaim about *which* attack it stops.

**The guard was verified by breaking it, not by watching it pass.** A temporary production class
implementing the port via the placeholder was added, the guard was run, and both assertions fired with
`file:line` and the offending declaration — then the probe was deleted. The first version of that
guard **failed for the wrong reason**: it flagged the composition root's own adapter for mentioning
the port as a *constructor parameter*, which is taking a cipher, not being one. The check is now
declaration-aware (comments and parenthesised groups stripped, then matched in supertype position),
and that correction is recorded because a guard that flags the correct implementation would have been
"fixed" by weakening it.

### D8 — Rung 24 landed; the ladder is amended, not renumbered

Rung 24 is marked LANDED in ADR-036 and nothing is renumbered. Rung 24 adds no user-visible
behaviour, so under ADR-036 D12 the §28 demo needs no extension: it stays at 16/16 and
filesystem-free by default.

## Files

**`:safety` — 1 modified, 2 new**
| File | |
|---|---|
| `src/main/…/AesGcmAtRestEncryption.kt` | **new** — `AtRestKeySource`, `FileKeySource`, `AesGcmEncryptionProvider`, `AtRestEncryptionException` |
| `src/test/…/AesGcmEncryptionTest.kt` | **new** (14) |
| `src/main/…/AtRestEncryption.kt` | unchanged — the placeholder keeps its name and its warning |

**`:memory` — 1 new, 2 test**
- `EncryptingMemoryStorage.kt` (new): `MemoryPayloadCodec`, `MemoryPayloadDecryptionException`,
  `EncryptingMemoryStorage`
- `EncryptingMemoryStorageTest.kt` (new, 7); `MemoryStoreConformanceTest.kt` (+4);
  `MemoryStorageTestDoubles.kt` (+`TestPayloadCodec`, `+ThrowingPayloadCodec`)

**`:app` — 1 new, 1 modified, 2 test**
- `engine/SafetyBackedMemoryPayloadCodec.kt` (new) — the Part 27 join
- `AuroCopilotGraph.kt` (modified) — the sealed binding, the key file name, the key deletion in
  `clearMemoryDirectory`
- `MemoryEncryptionAtRestWiringTest.kt` (new, 6); `MemoryDurabilityWiringTest.kt` and
  `MemoryWritePathWiringTest.kt` (modified — see Migration)

**`:testing` — 1 new:** `AtRestEncryptionBindingTest.kt` (4)

**Docs:** this record; `ADR_INDEX.md`; `ADR-036` (rung 24 + D7 amendment); `GETTING_STARTED.md` §1.

## Migration / Risk / Validation

### Migration

- **Enabling the durable rung now invalidates pre-encryption snapshots** (D5). The recovery is the
  existing explicit erase; no automatic migration is attempted.
- **`clearMemoryDirectory` additionally deletes the at-rest key.** Additive, strengthens §20, and the
  next bind mints a fresh key. Return value unchanged.
- **Two existing tests were corrected, not the code.** `MemoryDurabilityWiringTest` and
  `MemoryWritePathWiringTest` asserted on a raw directory listing to mean "which stores were written";
  the key file is in that directory and is not a store. Both now assert through
  `FileMemoryStorage(dir).stores()`, which says exactly what they meant, is immune to any future
  non-store file, and is the stronger claim — the payloads are *recoverable from* disk, not merely
  present on it.
- **No production caller needed a change** beyond the composition root: `:aaos-shell` names a
  directory and never a store, a file or a key (ADR-035's reasoning for that parameter shape).

### Risk

| Risk | Disposition |
|---|---|
| The placeholder survives into a release under another name | `AtRestEncryptionBindingTest` fails the build if any production source names it outside its own declaration file |
| A second cipher appears | Same guard: no `AtRestEncryptionProvider` implementation outside `:safety` |
| A test double (`TestPayloadCodec`, `ThrowingPayloadCodec`) is bound in production | Same guard — the worst outcome available, the shape of encryption with none of its properties |
| The composition root silently stops sealing | Guard asserts the binding, and `MemoryEncryptionAtRestWiringTest` proves it on real bytes; the guard fails first and points at the deletion |
| The key is lost while ciphertext remains | Fail-closed read → shell's read-failure surface → erase-and-rebind. Stored memory is lost; it is never presented as empty |
| Nonce reuse | Fresh `SecureRandom` nonce per seal, asserted by test (the failure is silent and total, so it is not assumed) |
| Key custody is weaker than it looks | D6 states it; `permissionsEnforced` reports it rather than assuming it |

### Validation

- `./gradlew test` — **923, 0 failures, 0 errors** (913 JVM + 10 `:aaos-shell`), measured on the final
  tree. Delta **+35** (888 → 923), reconciled against a static `@Test` count of the previous commit
  (888 static = 888 runtime at `78582b4`): `:safety` 15 → 29 (+14), `:memory` 91 → 102 (+11),
  `:testing` 17 → 21 (+4), `:app` 58 → 64 (+6).
- **A correction worth recording.** An intermediate full-suite run read 922, and the swap test was
  written *after* it. Publishing 922 would have been true of a tree that no longer existed, which is
  the same class of error as the 851/868 miscount ADR-037 corrected — so the suite was re-run rather
  than adjusted, and the static count was used to check the runtime one instead of the other way
  round.
- THE §28 demo — **16/16 scenarios**, unchanged, and filesystem-free by default.
- `sh tools/verify-setup.sh` — PASS after the final doc edit.

**Not claimed:** no Keystore or device-backed custody, no device proof of any kind (rung 27), no key
rotation, no migration path for pre-encryption data beyond erasure, no physical-media scrubbing, and
no protection against an attacker with filesystem access to this device. The `OPEN — EXPERIMENT
REQUIRED` item for cipher + pure-JVM key source is closed; the parts of §21 that remain open are named
in D6.
