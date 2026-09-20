package com.aurocopilot.aaos

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * P2 (ADR-049): a driver-facing label as a RESOURCE REFERENCE plus its arguments — the shape every
 * label function in this module returns now.
 *
 * ## Why this replaces the strings
 *
 * Before this rung the five label functions (`verificationBadgeLabel`, `pushToTalkStatusLabel`,
 * `confirmationPromptLabel`, `memoryErrorLabel`, `languageIndicatorLabel` — and, added by P1,
 * `micStatusLabel`/`micActionLabel`) were tested pure functions returning **English prose**, and
 * their 14 tests asserted that prose character for character. That made the tests *stronger-looking
 * and weaker*: they pinned wording, which is exactly the thing a bilingual surface has to change,
 * so every one of them would have had to be rewritten to notice that a translation had landed —
 * while the thing that actually mattered (does this label resolve from a resource at all?) was
 * asserted by nothing.
 *
 * A [LabelSpec] inverts that. The tests now assert `(id, args)`, which is a STRONGER claim than the
 * prose was: it says which resource a state renders from and what it interpolates, and it is
 * mechanically checkable in a way prose is not. It also makes "did every string get extracted?"
 * answerable by construction — a label that is still a Kotlin literal has no id to assert.
 *
 * ## The argument type
 *
 * [args] is `List<String>` and every placeholder in `res/values/strings.xml` is `%s`, including
 * counts. A spec's arguments are already-rendered text (a target value, an exception class name,
 * a tool name), and keeping one placeholder type means the JVM assertions are about identity and
 * arity rather than about `String`/`Int` overload resolution.
 *
 * ## Not supported, deliberately
 *
 * `<plurals>` and quantity strings. "Stored turns: 1" reads correctly in both locales here; a
 * genuine pluralisation need should extend this spec (a `quantity` field and a `pluralResource`
 * resolver) rather than be smuggled through as a pre-formatted string.
 */
internal data class LabelSpec(
    /** The `R.string` id this label resolves from. */
    @StringRes val id: Int,
    /** The format arguments, in placeholder order. Empty when the resource takes none. */
    val args: List<String> = emptyList(),
)

/**
 * Resolves a [LabelSpec] against the resources of the CURRENT composition — which is what makes
 * the chrome language work: [com.aurocopilot.aaos.ui.theme.ChromeLanguageProvider] supplies a
 * locale-adjusted `Context`, and this reads through it without knowing anything about languages.
 *
 * The empty-args branch is not an optimisation: `stringResource(id, *emptyArray())` would be
 * fine, but keeping the two calls distinct documents that a no-argument resource is the common
 * case and that passing args to one is a bug, not a no-op.
 */
@Composable
internal fun labelText(spec: LabelSpec): String =
    if (spec.args.isEmpty()) {
        stringResource(spec.id)
    } else {
        stringResource(spec.id, *spec.args.toTypedArray())
    }
