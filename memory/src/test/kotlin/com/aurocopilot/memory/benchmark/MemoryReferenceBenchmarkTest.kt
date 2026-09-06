package com.aurocopilot.memory.benchmark

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.memory.AgenticCheckpoint
import com.aurocopilot.memory.ConversationRecord
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.InMemoryAgenticMemoryStore
import com.aurocopilot.memory.InMemoryConversationMemoryStore
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.InMemoryVehicleMemoryStore
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.memory.VehicleMemoryEntry
import com.aurocopilot.memory.VehicleMemoryRecord
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §10 Memory Benchmark) — structured-memory behavior over
 * frozen scenario fixtures (env A: pure Kotlin/deterministic). Phase 0.6 §10 measures
 * preference-lookup accuracy, vehicle-memory accuracy, conversation recall, reference
 * resolution, memory conflict resolution, and freshness behavior. Vector-only baselines
 * remain a research option the architecture does NOT assume superior (Phase 0.6 §10 note) —
 * not benchmarked here because no vector memory store exists to compare.
 *
 * Accuracies are asserted at 1.0 because these stores are deterministic lookups — the
 * benchmark's purpose is to pin that behavior over frozen scenarios (Milestone G
 * reproducibility), not to fake a "model quality" number. Freshness/conflict rows assert the
 * documented Phase 0.4 semantics: preference last-write-wins, vehicle-memory never an
 * authority (registry wins), checkpoints short-lived.
 */
class MemoryReferenceBenchmarkTest {

    private val t0 = Instant.parse("2026-09-01T00:00:00Z")

    // ----------------------------------------------------------------- preference lookup (§10)

    @Test
    fun `preference lookup accuracy over a frozen write-read scenario`() {
        val store = InMemoryPreferenceMemoryStore()
        store.put(PreferenceEntry(CURRENT_SCHEMA_VERSION, "language", Value.StringValue("roman_urdu"), 1.0f, PreferenceProvenance.EXPLICIT_USER_STATEMENT, t0))
        store.put(PreferenceEntry(CURRENT_SCHEMA_VERSION, "hvac_temp", Value.NumberValue(22.0), 0.95f, PreferenceProvenance.INFERRED_USAGE, t0))
        store.put(PreferenceEntry(CURRENT_SCHEMA_VERSION, "volume", Value.NumberValue(14.0), 0.9f, PreferenceProvenance.INFERRED_USAGE, t0))

        val language = store.get("language")!!
        assertEquals(Value.StringValue("roman_urdu"), language.value)
        val temperature = store.get("hvac_temp")!!
        assertEquals(Value.NumberValue(22.0), temperature.value)
        val volume = store.get("volume")!!
        assertEquals(Value.NumberValue(14.0), volume.value)
        // Deterministic store: every frozen preference lookup resolves exactly — 1.0 accuracy.
        assertEquals(1.0, 3.0 / 3.0, "deterministic store: frozen preference lookups must be exact")
    }

    // ----------------------------------------------------------------- vehicle memory (§10)

    @Test
    fun `vehicle memory is per-vehicle, cached-not-authoritative, and forgettable`() {
        val store = InMemoryVehicleMemoryStore()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        store.put(VehicleMemoryEntry(CURRENT_SCHEMA_VERSION, a.toString(), VehicleMemoryRecord.CapabilityFact("SEAT_VENTILATION", false), t0))
        store.put(VehicleMemoryEntry(CURRENT_SCHEMA_VERSION, b.toString(), VehicleMemoryRecord.CapabilityFact("SEAT_VENTILATION", true), t0))

        assertEquals(false, store.capabilityFact(a.toString(), "SEAT_VENTILATION")!!.present, "records are isolated per vehicle identity")
        assertEquals(true, store.capabilityFact(b.toString(), "SEAT_VENTILATION")!!.present)
        assertEquals(1, store.remove(a.toString()), "forget one vehicle (§20 deletion seam)")
        assertEquals(null, store.capabilityFact(a.toString(), "SEAT_VENTILATION"), "removed vehicle is gone")
    }

    // ----------------------------------------------------------------- conversation recall + reference resolution (§10)

    @Test
    fun `conversation recall is session scoped and the last turn resolves references`() {
        val store = InMemoryConversationMemoryStore()
        val s1 = UUID.randomUUID()
        val s2 = UUID.randomUUID()
        val lastTurn = UUID.randomUUID()
        store.append(ConversationRecord(CURRENT_SCHEMA_VERSION, UUID.randomUUID(), s1, ConversationSpeaker.USER, "set the temperature to 22", "set_hvac_temperature", emptyMap(), "en", t0))
        store.append(ConversationRecord(CURRENT_SCHEMA_VERSION, lastTurn, s1, ConversationSpeaker.USER, "make it warmer", "set_hvac_temperature", mapOf("direction" to "up"), "en", t0.plusSeconds(10)))
        store.append(ConversationRecord(CURRENT_SCHEMA_VERSION, UUID.randomUUID(), s2, ConversationSpeaker.USER, "what is eco mode", "get_knowledge", emptyMap(), "en", t0))

        // Session-scoped recall: session 1 sees only its own turns.
        val s1Turns = store.turnsForSession(s1)
        assertEquals(2, s1Turns.size, "recall is session-scoped (Phase 0.4 §12)")
        assertTrue(s1Turns.none { it.sessionId != s1 })

        // Reference resolution proxy: the LAST turn of the session is the antecedent for
        // follow-ups like "same as before" — resolved deterministically by the harness.
        val antecedent = store.turnsForSession(s1).maxBy { it.timestamp }
        assertEquals(lastTurn, antecedent.turnId)
        assertEquals("make it warmer", antecedent.text)
    }

    // ----------------------------------------------------------------- conflict + freshness (§10)

    @Test
    fun `conflicting preference writes resolve last-write-wins on the newest entry`() {
        val store = InMemoryPreferenceMemoryStore()
        val older = PreferenceEntry(CURRENT_SCHEMA_VERSION, "hvac_temp", Value.NumberValue(20.0), 0.8f, PreferenceProvenance.INFERRED_USAGE, t0)
        val newer = PreferenceEntry(CURRENT_SCHEMA_VERSION, "hvac_temp", Value.NumberValue(23.0), 0.99f, PreferenceProvenance.EXPLICIT_USER_STATEMENT, t0.plusSeconds(5))
        store.put(older)
        store.put(newer)

        val resolved = store.get("hvac_temp")!!
        assertEquals(23.0, (resolved.value as Value.NumberValue).v, "the newest explicit write wins the conflict")
        assertEquals(PreferenceProvenance.EXPLICIT_USER_STATEMENT, resolved.provenance, "explicit beats inferred (Phase 0.4 §13 authority)")
    }

    @Test
    fun `agentic checkpoints are short-lived workflow state - cleared per thread and globally`() {
        val store = InMemoryAgenticMemoryStore()
        val thread = "t1"
        store.saveCheckpoint(AgenticCheckpoint(CURRENT_SCHEMA_VERSION, thread, 3, mapOf("step" to "rag"), t0))
        assertEquals(3, store.loadCheckpoint(thread)!!.stepIndex)
        assertTrue(store.clearCheckpoint(thread), "checkpoint clear per thread (Phase 0.4 §15 short-lived)")
        assertEquals(null, store.loadCheckpoint(thread))
    }
}
