package com.aurocopilot.aaos

import java.nio.file.Path

/** ADR-150: the default build has no wake-word engine; the card is not shown and nothing listens. */
internal object WakeWordEngines {
    const val AVAILABLE: Boolean = false

    fun create(@Suppress("UNUSED_PARAMETER") modelDirectory: Path): WakeEngineResult =
        WakeEngineResult.Missing("this build has no wake-word engine")
}
