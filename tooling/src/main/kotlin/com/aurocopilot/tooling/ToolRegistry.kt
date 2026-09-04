package com.aurocopilot.tooling

import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Tool

/**
 * L5 Tool Registry (Phase 0.2 Part 4 / roadmap §20): the single source of truth for which
 * tools exist. Deliberately deterministic and fail-closed:
 *
 *  - an unknown tool name yields `null` — every caller must treat `null` as
 *    "no tool matched -> reject the Intent" (spec §1, state REJECTED);
 *  - a [SafetyClassification.SAFETY_CRITICAL] tool is refused AT REGISTRATION (ADR-008:
 *    no catalog entry may ever exist for a safety-critical operation; its presence anywhere
 *    at runtime is itself a defect, spec §7);
 *  - duplicate tool names are refused — the catalog is the single source of truth per name.
 */
class ToolRegistry(initial: List<Tool> = MvpToolCatalog.ALL) {

    private val byName = LinkedHashMap<String, Tool>()

    init {
        for (tool in initial) {
            register(tool)
        }
    }

    /**
     * Registers [tool]. Rejects SAFETY_CRITICAL classifications outright (ADR-008) and
     * duplicate names (single source of truth per tool name).
     */
    fun register(tool: Tool) {
        check(tool.safetyClassification != SafetyClassification.SAFETY_CRITICAL) {
            "ToolRegistry: refusing to register '${tool.name}' — a SAFETY_CRITICAL tool " +
                "catalog entry must never exist (ADR-008 / contract spec §3.1, §7)"
        }
        check(tool.name !in byName) {
            "ToolRegistry: duplicate tool name '${tool.name}' — the catalog is the single " +
                "source of truth per tool name"
        }
        byName[tool.name] = tool
    }

    /** Unknown name -> `null` (fail-closed; callers reject the Intent, never guess). */
    fun lookup(toolName: String): Tool? = byName[toolName]

    fun isKnown(toolName: String): Boolean = lookup(toolName) != null

    val all: List<Tool>
        get() = byName.values.toList()
}
