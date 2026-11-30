package us.easyconnect.pcremote.controller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.KeyCatalog
import us.easyconnect.pcremote.controller.model.MouseBtn
import us.easyconnect.pcremote.controller.model.PadBtn
import us.easyconnect.pcremote.controller.model.ScrollDirection
import us.easyconnect.pcremote.controller.model.Side

/**
 * A large scrolling dialog. Phones in landscape are too short for a standard
 * alert dialog to be comfortable.
 */
@Composable
fun EditorDialog(
    title: String,
    onDismiss: () -> Unit,
    dismissLabel: String = "Done",
    header: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize(0.94f),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp,
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text(dismissLabel) }
                }
                header()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = content)
            }
        }
    }
}

private val TABS = listOf("Keyboard", "Mouse", "Gamepad")

/** Chooses what a control does: a key or key combination, mouse or gamepad action. */
@Composable
fun ActionPicker(title: String, onPick: (Action) -> Unit, onDismiss: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    // Modifiers switched on to be combined with the next key tapped.
    var modifiers by remember { mutableStateOf(emptyList<String>()) }

    EditorDialog(
        title = title,
        onDismiss = onDismiss,
        dismissLabel = "Cancel",
        header = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TABS.forEachIndexed { i, name ->
                    FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(name) })
                }
                TextButton(onClick = { onPick(Action.None) }) { Text("Nothing") }
            }
        },
    ) {
        when (tab) {
            0 -> {
                GroupTitle("Combine with (optional)")
                Choices {
                    // The first four are the left-hand modifiers.
                    KeyCatalog.modifiers.take(4).forEach { m ->
                        FilterChip(
                            selected = m.name in modifiers,
                            onClick = {
                                modifiers = if (m.name in modifiers) modifiers - m.name else modifiers + m.name
                            },
                            label = { Text("${m.short} +") },
                        )
                    }
                }
                KeyCatalog.groups.forEach { group ->
                    GroupTitle(group.title)
                    Choices {
                        group.keys.forEach { key ->
                            Choice(if (group.title.startsWith("Media")) key.label else key.short) {
                                onPick(Action.Keys((modifiers + key.name).distinct()))
                            }
                        }
                    }
                }
            }

            1 -> {
                GroupTitle("Buttons")
                Choices { MouseBtn.entries.forEach { b -> Choice(b.label) { onPick(Action.Mouse(b)) } } }
                GroupTitle("Wheel (repeats while held)")
                Choices {
                    ScrollDirection.entries.forEach { d ->
                        Choice("Scroll ${d.name.lowercase()}") { onPick(Action.Scroll(d)) }
                    }
                }
            }

            else -> {
                GroupTitle("Buttons")
                Choices { PadBtn.entries.forEach { b -> Choice(b.label) { onPick(Action.Pad(b)) } } }
                GroupTitle("Triggers")
                Choices {
                    Choice("LT  ·  L2") { onPick(Action.PadTrigger(Side.LEFT)) }
                    Choice("RT  ·  R2") { onPick(Action.PadTrigger(Side.RIGHT)) }
                }
                Text(
                    "Gamepad actions need a Linux PC server.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun Choices(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) { content() }
}

@Composable
private fun Choice(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(label) }
}
