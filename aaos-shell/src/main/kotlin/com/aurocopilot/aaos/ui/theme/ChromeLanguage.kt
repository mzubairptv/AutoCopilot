package com.aurocopilot.aaos.ui.theme

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.aurocopilot.domain.Language
import java.util.Locale

/**
 * P2 (ADR-049): the CHROME language — the language of the labels the shell itself draws
 * (buttons, badges, status lines), as a closed two-member set.
 *
 * This is a different question from [Language], which is the register the PIPELINE chose for a
 * turn's reply. A driver can read English chrome and still get an Urdu answer — the two are
 * independent, and the surface renders them independently (see [textDirectionFor]). Collapsing
 * them would make the chrome follow the reply, so a single Urdu reply would re-label the whole
 * interface.
 */
internal enum class ChromeLanguage(
    /** The BCP-47 tag whose resources this language renders from. */
    val languageTag: String,
    /** The chrome's own reading direction. */
    val layoutDirection: LayoutDirection,
) {
    EN("en", LayoutDirection.Ltr),
    UR("ur", LayoutDirection.Rtl),
    ;

    companion object {
        /**
         * The default, and a deliberate choice rather than a fallback: EN, NOT the device locale.
         *
         * Following the system locale is the friendlier-looking option and was rejected for two
         * reasons. The device proofs assert the RENDERED wording (rung 22's convention: the
         * harness duplicates what renders, so a wording change fails the test) — a system-locale
         * default would make those assertions depend on the AVD's settings rather than on the
         * code. And the toggle persists, so a driver who wants Urdu sets it once; a default that
         * silently varied by device would make "what does this build show?" unanswerable from the
         * repository. Stated here because "it defaulted to English" is otherwise indistinguishable
         * from "nobody thought about it".
         */
        val DEFAULT = EN

        /** Parses a persisted name, failing back to [DEFAULT] for anything unrecognised. */
        fun fromNameOrNull(name: String?): ChromeLanguage? =
            entries.firstOrNull { it.name == name }
    }
}

/**
 * Where the chrome language is remembered.
 *
 * Deliberately NOT `PreferenceMemoryStore`. That store is a §20 CONSENT scope and every scope
 * defaults to REVOKED (Phase 0.5 §20 + the fail-closed invariant), which is exactly right for
 * "may this app record what the driver said" and exactly wrong for "which language is the
 * interface in". Routing the chrome language through it would either reset the interface every
 * launch — a bug, not a policy — or require a consent scope to default to granted, which would
 * weaken the one thing §20 exists to guarantee. So the chrome language gets its own tiny store
 * with no consent semantics at all: it governs a display preference, and there is nothing to
 * consent to.
 */
internal interface ChromeLanguageStore {
    fun read(): ChromeLanguage
    fun write(language: ChromeLanguage)
}

/**
 * The production store: one `SharedPreferences` key in the app's private storage. Dependency-free
 * on purpose — `SharedPreferences` is a platform API, so this adds no library and no module edge.
 */
internal class SharedPreferencesChromeLanguageStore(context: Context) : ChromeLanguageStore {

    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(): ChromeLanguage =
        ChromeLanguage.fromNameOrNull(preferences.getString(KEY_CHROME_LANGUAGE, null))
            ?: ChromeLanguage.DEFAULT

    override fun write(language: ChromeLanguage) {
        preferences.edit { putString(KEY_CHROME_LANGUAGE, language.name) }
    }

    private companion object {
        const val PREFERENCES_NAME = "aurocopilot.chrome"
        const val KEY_CHROME_LANGUAGE = "chrome_language"
    }
}

/**
 * An in-memory store, for hosts that have no durable preference area (and for tests). Reads back
 * what it was given, and defaults exactly as the production store does — so a host using this one
 * cannot present a different default than the device.
 */
internal class InMemoryChromeLanguageStore(
    private var language: ChromeLanguage = ChromeLanguage.DEFAULT,
) : ChromeLanguageStore {
    override fun read(): ChromeLanguage = language
    override fun write(language: ChromeLanguage) {
        this.language = language
    }
}

/**
 * The reading direction of ONE TURN'S TEXT, derived from the register the pipeline chose for it.
 *
 * This is the second, independent direction question, and separating it from the chrome's is the
 * part that is easy to get wrong: **an Urdu-script reply renders right-to-left even under English
 * chrome**, because the reply is Urdu text and RTL is a property of the text, not of the interface
 * around it. Before this rung `Language.UR_SCRIPT` existed and the conversation cards rendered it
 * left-to-right, which is not a cosmetic defect — Urdu is unreadable that way for anything longer
 * than a word.
 *
 * [Language.MIXED] maps to [TurnDirection.AUTO] rather than guessing: a mixed turn contains both
 * scripts, so the correct direction is whatever the text itself declares. Choosing a direction
 * for it here would be inventing a fact about content this function has not seen.
 */
internal enum class TurnDirection { LTR, RTL, AUTO }

/** The reading direction of a turn's text, from the language it is written in — not from the chrome language. */
internal fun textDirectionFor(language: Language): TurnDirection = when (language) {
    Language.UR_SCRIPT -> TurnDirection.RTL
    Language.EN -> TurnDirection.LTR
    // Roman Urdu is Urdu written in Latin script: its reading direction is left-to-right. This is
    // the mapping most likely to be got wrong by assuming "Urdu means RTL".
    Language.ROMAN_UR -> TurnDirection.LTR
    Language.MIXED -> TurnDirection.AUTO
}

/** The Compose direction a turn's text renders in, or null for [TurnDirection.AUTO]. */
internal fun layoutDirectionFor(direction: TurnDirection): LayoutDirection? = when (direction) {
    TurnDirection.LTR -> LayoutDirection.Ltr
    TurnDirection.RTL -> LayoutDirection.Rtl
    TurnDirection.AUTO -> null
}

/**
 * B3: the active chrome language as composition state, read by [AuroCopilotTheme] to pick
 * the type scale (Nastaliq line heights under UR chrome). Provided by
 * [ChromeLanguageProvider] — the same provider that already localises the Context — so there
 * is exactly ONE place the chrome language enters composition.
 */
internal val LocalChromeLanguage: ProvidableCompositionLocal<ChromeLanguage> =
    compositionLocalOf { ChromeLanguage.DEFAULT }

/**
 * Applies the chrome language to everything composed inside it: the RESOURCES resolve from a
 * locale-adjusted [Context], and the chrome's own layout direction follows the language.
 *
 * Providing a localised `Context` is what makes `stringResource` return Urdu — it reads
 * `LocalContext.current.resources` — and doing it here rather than at each call site means a
 * label added later cannot forget to localise. The `remember` key is the language, so the
 * context is rebuilt only when the driver actually switches.
 */
@Composable
internal fun ChromeLanguageProvider(
    language: ChromeLanguage,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val locale = Locale.forLanguageTag(language.languageTag)
    val currentConfig = LocalConfiguration.current
    val localized = remember(language, locale, currentConfig) {
        val configuration = Configuration(currentConfig)
        configuration.setLocale(locale)
        context.createConfigurationContext(configuration)
    }
    CompositionLocalProvider(
        LocalContext provides localized,
        // UI audit F03: dates and day names are formatted from this, so it must carry the chrome's language too.
        LocalConfiguration provides localized.resources.configuration,
        LocalLayoutDirection provides language.layoutDirection,
        LocalChromeLanguage provides language,
        content = content,
    )
}
