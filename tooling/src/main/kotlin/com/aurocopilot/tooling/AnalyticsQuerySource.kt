package com.aurocopilot.tooling

import com.aurocopilot.domain.Language

/**
 * ACR-N1 (the accepted ninth tool): the seam the `query_vehicle_analytics` read executes
 * through. The catalog entry and the policy path live in `:tooling`, but the analytics
 * *answers* live in `:agent-analytics` (`AnalyticsQueries` + the narrator) — and no
 * `:tooling`→`:agent-analytics` edge may exist (agent-analytics already depends on tooling;
 * the other way round is the Part 27 dependency rule). So the implementation is bound at the
 * composition root, exactly like the [VehicleAdapter] and [PermissionState] ports above and
 * the GroupReadExecutor seam (ADR-023 D1): `:tooling` names the port, `:app` binds it.
 *
 * ONE wording authority: the implementation renders through the SAME narrator the rule leg
 * uses — its own one rule ("no number was computed by the narrator") carries over, and the
 * unavailability case arrives as STATED text, never a fabricated figure or a zero.
 */
fun interface AnalyticsQuerySource {

    /**
     * The deterministic analytics answer for [kind] — one of
     * [MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS]'s twelve closed ids, already enforced
     * closed by the L5 validator before a ToolCall existed, and re-verified by the
     * implementation (an unknown id fails the read, never guesses a sibling).
     *
     * [language] is the request's register (voice LangID or the validated decode); `null`
     * means none was supplied — the same never-coerced-to-EN posture the turn path takes.
     */
    fun answer(kind: String, language: Language?): AnalyticsQueryAnswer

    /**
     * ADR-094: the same answer, with the tool call's id so any sensor denial the answer meets is
     * audited under it. Defaults to [answer] for sources that audit nothing.
     */
    fun answer(kind: String, language: Language?, correlationId: java.util.UUID): AnalyticsQueryAnswer =
        answer(kind, language)
}

/**
 * One executor-side analytics answer: the kind that was asked and the rendered reply. Text
 * only — the executor's read family carries one [com.aurocopilot.domain.Value], and the
 * structured fact list the analytics leg produces surfaces through the analytics turn
 * outcome, not through the tool result (process-internal DTO, never a wire object, no
 * `schemaVersion` — the [com.aurocopilot.domain.DenyReason] precedent, ADR-015's scope).
 */
data class AnalyticsQueryAnswer(
    val kind: String,
    val text: String,
)
