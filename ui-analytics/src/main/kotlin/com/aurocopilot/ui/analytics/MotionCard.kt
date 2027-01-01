package com.aurocopilot.ui.analytics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.analytics.MotionCalibration
import com.aurocopilot.domain.analytics.MotionReport
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.MotionSettingsBook
import com.aurocopilot.domain.analytics.MotionSpeedSource
import com.aurocopilot.domain.analytics.RoadRoughness
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.drivingSurfaceLockFor
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

const val MOTION_CARD_TEST_TAG: String = "motion-card"

/**
 * ACR-D3 (ADR-120): the device's motion and the driver's speeding measure — context only. It states
 * what is not measured (no sensor, still calibrating, no limit, GPS not accurate enough) instead of
 * showing zeros, and says plainly that no position is read or kept. Settings follow the driving lock.
 *
 * [onGpsChoice] is the shell's: turning GPS on asks for the location permission first (it is never
 * asked before the driver chooses this), and [gpsPermissionDenied] states a refusal.
 */
@Composable
fun MotionCard(
    report: StateFlow<MotionReport>,
    settings: MotionSettingsBook,
    drivingMode: UxMode?,
    onGpsChoice: (Boolean) -> Unit,
    gpsPermissionDenied: Boolean,
    modifier: Modifier = Modifier,
) {
    val r by report.collectAsState()
    val s by settings.settings.collectAsState()
    val controls = drivingSurfaceLockFor(drivingMode ?: UxMode.UNKNOWN).textInput
    val scope = rememberCoroutineScope()
    val io = LocalStoreDispatcher.current

    FeatureCard(modifier.testTag(MOTION_CARD_TEST_TAG)) {
        Line(stringResource(R.string.analytics_motion_title), strong = true)
        Line(stringResource(R.string.analytics_motion_explain), muted = true)
        settings.loadProblem?.let { ProblemLine(stringResource(R.string.analytics_motion_settings_unreadable), "motion-settings-unreadable") }

        Line(
            stringResource(
                when (r.calibration) {
                    MotionCalibration.NO_SENSOR -> R.string.analytics_motion_no_sensor
                    MotionCalibration.WAITING_TO_PARK -> R.string.analytics_motion_calibrating_park
                    MotionCalibration.WAITING_FOR_STRAIGHT_ACCELERATION -> R.string.analytics_motion_calibrating_drive
                    MotionCalibration.CALIBRATED -> R.string.analytics_motion_calibrated
                },
            ),
            modifier = Modifier.testTag("motion-calibration"),
        )
        if (r.harshBraking != null && r.harshCornering != null) {
            Line(
                stringResource(R.string.analytics_motion_harsh, r.harshBraking!!, r.harshCornering!!),
                modifier = Modifier.testTag("motion-harsh"),
            )
            Line(stringResource(R.string.analytics_motion_harsh_note), muted = true)
        }
        Line(
            stringResource(
                when (r.roughness) {
                    null -> R.string.analytics_motion_road_unknown
                    RoadRoughness.SMOOTH -> R.string.analytics_motion_road_smooth
                    RoadRoughness.MODERATE -> R.string.analytics_motion_road_moderate
                    RoadRoughness.ROUGH -> R.string.analytics_motion_road_rough
                },
            ),
            modifier = Modifier.testTag("motion-road"),
        )
        val speeding = r.speedingSeconds
        Line(
            when {
                s.speedLimitKph == null -> stringResource(R.string.analytics_motion_no_limit)
                speeding == null -> stringResource(R.string.analytics_motion_no_speed)
                else -> pluralStringResource(
                    R.plurals.analytics_motion_speeding,
                    speeding.toInt(),
                    speeding.toInt(),
                    stringResource(if (r.speedSource == MotionSpeedSource.GPS) R.string.analytics_motion_source_gps else R.string.analytics_motion_source_vehicle),
                )
            },
            modifier = Modifier.testTag("motion-speeding"),
        )

        Line(stringResource(R.string.analytics_motion_limit))
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
            (listOf<Int?>(null) + MotionSettings.SPEED_LIMIT_CHOICES_KPH).forEach { limit ->
                ChoiceChip(
                    selected = s.speedLimitKph == limit,
                    enabled = controls,
                    onClick = { scope.launch(io) { settings.set(s.copy(speedLimitKph = limit)) } },
                    label = { Text(limit?.let { stringResource(R.string.analytics_motion_limit_kph, it) } ?: stringResource(R.string.analytics_motion_limit_off)) },
                    modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("motion-limit-${limit ?: "off"}"),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroSpacing.M)) {
            Text(stringResource(R.string.analytics_motion_gps), modifier = Modifier.weight(1f))
            Switch(
                checked = s.gpsForSpeed,
                enabled = controls,
                onCheckedChange = { onGpsChoice(it) },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("motion-gps"),
            )
        }
        if (gpsPermissionDenied) ProblemLine(stringResource(R.string.analytics_motion_gps_denied), "motion-gps-denied")
        if (s.gpsForSpeed && !gpsPermissionDenied && !r.gpsSpeedUsable) {
            Line(stringResource(R.string.analytics_motion_gps_inaccurate), muted = true, modifier = Modifier.testTag("motion-gps-inaccurate"))
        }
    }
}
