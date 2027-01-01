package com.aurocopilot.aaos

/**
 * ADR-165: the rail's five buttons. Ten 76 dp items never fitted a real window, so half of them were hidden below the
 * fold. The pages that belong together are tabs inside one button; each page keeps its [ShellDestination] and its tag.
 */
internal enum class ShellSection(val pages: List<ShellDestination>) {
    COPILOT(listOf(ShellDestination.COPILOT)),
    HOME(listOf(ShellDestination.HOME)),
    CAR(listOf(ShellDestination.LIVE, ShellDestination.GRAPHS, ShellDestination.DIAGNOSTICS, ShellDestination.SERVICE)),
    TRIPS(listOf(ShellDestination.TRIPS)),
    MORE(listOf(ShellDestination.SYSTEM, ShellDestination.DRIVERS, ShellDestination.ACTIVITY)),
}

internal fun sectionOf(page: ShellDestination): ShellSection = ShellSection.entries.first { page in it.pages }

/** Where a rail button leads: the page last open in that section, else its first. */
internal fun sectionTarget(section: ShellSection, lastPages: Map<ShellSection, ShellDestination>): ShellDestination =
    lastPages[section]?.takeIf { it in section.pages } ?: section.pages.first()

/** A one-page section keeps its page's tag, so the flows that open Home or Trips are unchanged. */
internal fun sectionTestTag(section: ShellSection): String =
    section.pages.singleOrNull()?.let(::navItemTestTag) ?: "nav-section-${section.name.lowercase()}"

internal fun sectionLabel(section: ShellSection): LabelSpec = when (section) {
    ShellSection.CAR -> LabelSpec(R.string.shell_nav_car)
    ShellSection.MORE -> LabelSpec(R.string.shell_nav_more)
    ShellSection.COPILOT, ShellSection.HOME, ShellSection.TRIPS -> destinationLabel(section.pages.single())
}
