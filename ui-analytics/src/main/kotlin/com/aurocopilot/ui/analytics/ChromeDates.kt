package com.aurocopilot.ui.analytics

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** One way to write a date on every page (UI audit F03, F12): in the app's own language, read observably, never the JVM default. */
@Composable
internal fun chromeDateTime(at: Instant, zone: ZoneId): String = dateTimeText(at, zone, chromeLocale())

/**
 * In Urdu the clock ("3:23 PM") is kept left to right and the whole stamp apart from what follows it: without the two
 * isolates the "PM" moved past the time and joined a driver's Latin name.
 */
internal fun dateTimeText(at: Instant, zone: ZoneId, locale: Locale): String {
    if (locale.language != "ur") {
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(zone).format(at)
    }
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone).format(at)
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone).format(at)
    return "$RIGHT_TO_LEFT_ISOLATE$date $LEFT_TO_RIGHT_ISOLATE$clock$END_ISOLATE$END_ISOLATE"
}

private const val LEFT_TO_RIGHT_ISOLATE = '\u2066'
private const val RIGHT_TO_LEFT_ISOLATE = '\u2067'
private const val END_ISOLATE = '\u2069'

@Composable
internal fun chromeDate(date: LocalDate): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(chromeLocale()).format(date)

/** "Jan 1"; with the year when it is not this year's. */
@Composable
internal fun chromeShortDate(date: LocalDate, today: LocalDate): String {
    if (date.year != today.year) return chromeDate(date)
    val locale = chromeLocale()
    return DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMM"), locale).format(date)
}

@Composable
private fun chromeLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
