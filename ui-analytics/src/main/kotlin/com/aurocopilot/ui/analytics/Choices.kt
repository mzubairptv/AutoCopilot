package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.aurocopilot.ui.analytics.theme.AuroShape
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ADR-168: one look for "pick one of these" on every page, the pill the Graphs page already used. The chosen one is filled,
 * bold, and stated as selected to a screen reader.
 */
@Composable
internal fun ChoiceChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(AuroShape.MinTouchTarget / 2),
        color = if (selected) AuroColors.AccentContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = when {
            !enabled -> AuroColors.Outline
            selected -> AuroColors.OnSurface
            else -> AuroColors.OnSurfaceVariant
        },
        modifier = modifier.sizeIn(minWidth = AuroShape.MinTouchTarget, minHeight = AuroShape.MinTouchTarget).semantics { role = Role.RadioButton },
    ) {
        Box(Modifier.padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal), label)
        }
    }
}

/** [title] and [text] with the action and "Keep it". */
@Composable
internal fun AskFirstDialog(title: String, text: String, action: String, tag: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(onClick = { onDismiss(); onConfirm() }, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("$tag-confirm")) { Text(action) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("$tag-keep")) {
                Text(stringResource(R.string.analytics_service_keep))
            }
        },
    )
}

/**
 * Work the driver confirmed. It starts at once and leaving the page (or the car moving) does not cancel it: a promise to
 * erase that was quietly dropped would be worse than no button.
 */
internal fun CoroutineScope.launchConfirmed(block: suspend () -> Unit) {
    launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { block() } }
}

/** A button that erases something, and asks first. The question is not saved: after a restart it must be asked again. */
@Composable
internal fun AskFirstButton(action: String, title: String, text: String, tag: String, modifier: Modifier = Modifier, onConfirm: () -> Unit) {
    var asking by remember(tag) { mutableStateOf(false) }
    OutlinedButton(onClick = { asking = true }, modifier = modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(tag)) { Text(action) }
    if (asking) AskFirstDialog(title, text, action, tag, onConfirm, onDismiss = { asking = false })
}

/** The "more" button of one row, holding its one rare action, which asks first. */
@Composable
internal fun RowMoreMenu(name: String, action: String, title: String, text: String, tag: String, moreTag: String, onConfirm: () -> Unit) {
    var open by remember(moreTag) { mutableStateOf(false) }
    var asking by remember(moreTag) { mutableStateOf(false) }
    val more = stringResource(R.string.analytics_service_more, name)
    Box {
        OutlinedButton(
            onClick = { open = true },
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(AuroShape.MinTouchTarget).testTag(moreTag).semantics { contentDescription = more },
        ) { Text("⋯", style = MaterialTheme.typography.titleLarge, color = Color.Unspecified) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(action, style = MaterialTheme.typography.bodyMedium) },
                onClick = { open = false; asking = true },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag(tag),
            )
        }
    }
    if (asking) AskFirstDialog(title, text, action, tag, onConfirm, onDismiss = { asking = false })
}
