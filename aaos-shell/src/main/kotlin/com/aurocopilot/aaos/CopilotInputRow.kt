package com.aurocopilot.aaos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroIcons

/**
 * ADR-166: the Copilot's input row, the same one line on every window.
 *
 * Parked it is the Mic, the field with Send inside it, and one "More" button. The language, Memory and Analytics toggles
 * live behind More at every width, where ADR-103 folded them only on a narrow one, so the field keeps the room. Driving it
 * is the Mic as wide as the row allows, then the language and the analytics toggles.
 *
 * Every button has a fixed size or its natural one and only the field (parked) or the Mic (driving) stretches, so nothing
 * in the row can be squeezed into a column of letters (the defect ADR-101 removed).
 */
internal data class MicControl(val running: Boolean, val enabled: Boolean, val description: String, val onPress: () -> Unit)

internal data class MoreControls(
    val chromeLanguage: ChromeLanguage,
    val onToggleChromeLanguage: () -> Unit,
    val memoryOffered: Boolean,
    val memoryExpanded: Boolean,
    val onToggleMemoryExpanded: () -> Unit,
    val analyticsOffered: Boolean,
    val analyticsExpanded: Boolean,
    val onToggleAnalyticsExpanded: () -> Unit,
)

/** The narrowest the text field may be: room for the "Ask the car…" hint and a few typed words (ADR-101). */
internal val INPUT_FIELD_MIN_WIDTH = 160.dp

private val TARGET = 76.dp

@Composable
internal fun ParkedInputRow(mic: MicControl, more: MoreControls, words: Boolean, input: String, onInput: (String) -> Unit, typingEnabled: Boolean, onSend: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        MicButton(mic, words, Modifier)
        Surface(Modifier.weight(1f), shape = RoundedCornerShape(38.dp), color = AuroColors.SurfaceRaised) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = input,
                    onValueChange = onInput,
                    modifier = Modifier.weight(1f).widthIn(min = INPUT_FIELD_MIN_WIDTH).heightIn(min = TARGET),
                    placeholder = { Text(labelText(LabelSpec(R.string.shell_input_hint)), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    singleLine = true,
                    enabled = typingEnabled,
                    shape = RoundedCornerShape(38.dp),
                    colors = TextFieldDefaults.colors(
                        unfocusedContainerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    // P5 (ADR-055): Enter submits, exactly as the button does.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                )
                val description = labelText(LabelSpec(R.string.shell_a11y_send))
                Button(
                    onClick = onSend,
                    enabled = typingEnabled,
                    // The Mic is the row's primary control until there is something typed to send.
                    colors = if (input.isBlank()) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
                    contentPadding = if (words) ButtonDefaults.ContentPadding else PaddingValues(0.dp),
                    modifier = Modifier.then(if (words) Modifier.heightIn(min = TARGET) else Modifier.size(TARGET)).semantics { contentDescription = description },
                ) {
                    Icon(AuroIcons.Send, contentDescription = null, modifier = Modifier.padding(end = if (words) 8.dp else 0.dp).size(if (words) 22.dp else 28.dp))
                    if (words) Text(labelText(LabelSpec(R.string.shell_send)))
                }
            }
        }
        MoreButton(more)
    }
}

/** ADR-064: what stays while the car moves, or while nobody knows whether it does. Memory is not offered here. */
@Composable
internal fun DrivingInputRow(mic: MicControl, more: MoreControls) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        MicButton(mic, words = true, Modifier.weight(1f))
        TonalToggle(languageLabel(more.chromeLanguage), LabelSpec(R.string.shell_a11y_language_toggle), more.onToggleChromeLanguage)
        if (more.analyticsOffered) {
            TonalToggle(LabelSpec(R.string.shell_analytics_toggle), analyticsToggleA11yLabel(more.analyticsExpanded), more.onToggleAnalyticsExpanded)
        }
    }
}

@Composable
private fun MicButton(mic: MicControl, words: Boolean, modifier: Modifier) {
    Button(
        onClick = mic.onPress,
        enabled = mic.enabled,
        contentPadding = if (words) ButtonDefaults.ContentPadding else PaddingValues(0.dp),
        modifier = modifier.then(if (words) Modifier.heightIn(min = TARGET) else Modifier.size(TARGET)).semantics { contentDescription = mic.description },
    ) {
        Icon(
            if (mic.running) AuroIcons.Stop else AuroIcons.Mic,
            contentDescription = null,
            modifier = Modifier.padding(end = if (words) 8.dp else 0.dp).size(if (words) 26.dp else 30.dp),
        )
        if (words) Text(labelText(LabelSpec(if (mic.running) R.string.shell_mic_stop else R.string.shell_mic)))
    }
}

@Composable
private fun TonalToggle(label: LabelSpec, spoken: LabelSpec, onClick: () -> Unit) {
    val description = labelText(spoken)
    Button(onClick = onClick, colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.heightIn(min = TARGET).semantics { contentDescription = description }) {
        Text(labelText(label), maxLines = 1)
    }
}

/** P2 (ADR-049): the language it switches TO, in that language's own script. */
private fun languageLabel(current: ChromeLanguage): LabelSpec =
    LabelSpec(if (current == ChromeLanguage.EN) R.string.shell_language_switch_to_ur else R.string.shell_language_switch_to_en)

/** ADR-103: the three secondary toggles behind one button, each with its own words, spoken name and 76 dp target. */
@Composable
private fun MoreButton(more: MoreControls) {
    var open by remember { mutableStateOf(false) }
    val description = labelText(LabelSpec(R.string.shell_a11y_more_controls))
    Box {
        Button(
            onClick = { open = true },
            colors = ButtonDefaults.filledTonalButtonColors(),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(TARGET).testTag(MORE_CONTROLS_TEST_TAG).semantics { contentDescription = description },
        ) {
            Icon(AuroIcons.More, contentDescription = null, modifier = Modifier.size(28.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MoreItem(languageLabel(more.chromeLanguage), LabelSpec(R.string.shell_a11y_language_toggle)) { open = false; more.onToggleChromeLanguage() }
            if (more.memoryOffered) {
                MoreItem(LabelSpec(R.string.shell_memory_toggle), memoryToggleA11yLabel(more.memoryExpanded)) { open = false; more.onToggleMemoryExpanded() }
            }
            if (more.analyticsOffered) {
                MoreItem(LabelSpec(R.string.shell_analytics_toggle), analyticsToggleA11yLabel(more.analyticsExpanded)) { open = false; more.onToggleAnalyticsExpanded() }
            }
        }
    }
}

@Composable
private fun MoreItem(label: LabelSpec, spoken: LabelSpec, onClick: () -> Unit) {
    val description = labelText(spoken)
    DropdownMenuItem(
        text = { Text(labelText(label), style = MaterialTheme.typography.titleMedium) },
        onClick = onClick,
        modifier = Modifier.heightIn(min = TARGET).semantics { contentDescription = description },
    )
}

/** ADR-103: the "More" button, for the device proofs. */
internal const val MORE_CONTROLS_TEST_TAG = "input-more-controls"
