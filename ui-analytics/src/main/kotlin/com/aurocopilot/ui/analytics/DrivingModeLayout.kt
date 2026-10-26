package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.ui.analytics.theme.LocalAuroMotion
import com.aurocopilot.ui.analytics.theme.drivingModeColor
import com.aurocopilot.ui.drivingSurfaceLockFor

/**
 * Driving-mode-aware wrapper for the analytics dashboard (post-Sprint-27 extension rung).
 *
 * Uses `:ui`'s canonical [drivingSurfaceLockFor] mapping — the SAME function the shell's own
 * controls use (ADR-064) — instead of a second copy that could drift. The dashboard is
 * glanceable (ADR-029 D4), so its cards render in every mode; what the mode changes is the
 * banner and any COMPLEX interaction (the dashboard's only interactive section — none in
 * this rung — would be gated by `drivingSurfaceLockFor(mode).textInput`).
 *
 * UNKNOWN locks exactly like DRIVING (fail-closed: an unmeasured mode is never presented as
 * a parked car).
 */
@Composable
fun DrivingModeLayout(
    drivingMode: UxMode,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val lock = drivingSurfaceLockFor(drivingMode)
    // Redesign rung (ADR-102): values may ease only while parked; see LocalAuroMotion.
    CompositionLocalProvider(LocalAuroMotion provides liveShowsFullView(drivingMode)) {
        Column(
            // Sprint 30 device pass: the dashboard is taller than any single screen — the
            // overview, metrics, trips, charts, insights and health sections stacked well past
            // the automotive 792dp window, and with no scrollable container in the tree the
            // lower sections were simply unreachable (measured on emulator-5554, 2026-10-03).
            // The scroll lives HERE, on the wrapper every dashboard section renders inside, so
            // a section added later cannot reintroduce the defect.
            modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!lock.textInput) {
                DrivingModeBanner(drivingMode)
            }
            content()
        }
    }
}

@Composable
private fun DrivingModeBanner(drivingMode: UxMode) {
    val labelRes = when (drivingMode) {
        UxMode.DRIVING -> R.string.analytics_mode_driving
        UxMode.UNKNOWN -> R.string.analytics_mode_unknown
        UxMode.PARKED -> R.string.analytics_mode_parked
    }
    val descriptionRes = when (drivingMode) {
        UxMode.DRIVING -> R.string.analytics_mode_locked_driving
        UxMode.UNKNOWN -> R.string.analytics_mode_locked_unknown
        UxMode.PARKED -> null
    }
    val accent = drivingModeColor(drivingMode)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.10f)),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(accent, CircleShape),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = accent,
                )
                descriptionRes?.let { description ->
                    Text(
                        text = stringResource(description),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
