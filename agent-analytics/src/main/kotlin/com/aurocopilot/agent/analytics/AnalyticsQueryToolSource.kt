package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language
import com.aurocopilot.tooling.AnalyticsQueryAnswer
import com.aurocopilot.tooling.AnalyticsQuerySource

/**
 * ACR-N1's executor-side implementation: the `:tooling` [AnalyticsQuerySource] port bound at
 * the composition root, resolving the (already validated-closed, re-verified here) kind id
 * against the closed enum and rendering through the SAME narrator the rule leg uses — one
 * wording authority, as the accepted ACR demands. An unknown kind id REFUSES here rather
 * than guessing a sibling (spec §0).
 */
class AnalyticsQueryToolSource(private val narrator: AnalyticsNarrator) : AnalyticsQuerySource {
    override fun answer(kind: String, language: Language?): AnalyticsQueryAnswer {
        val member = AnalyticsQueryKind.entries.firstOrNull { it.name == kind }
            ?: throw IllegalArgumentException(
                "unknown analytics query kind '$kind' — the closed twelve rejected it (ACR-N1)"
            )
        return AnalyticsQueryAnswer(kind = kind, text = narrator.answerKind(member, language).text)
    }

    override fun answer(kind: String, language: Language?, correlationId: java.util.UUID): AnalyticsQueryAnswer {
        val member = AnalyticsQueryKind.entries.firstOrNull { it.name == kind }
            ?: throw IllegalArgumentException(
                "unknown analytics query kind '$kind' — the closed twelve rejected it (ACR-N1)"
            )
        return AnalyticsQueryAnswer(kind = kind, text = narrator.answerKind(member, language, correlationId).text)
    }
}
