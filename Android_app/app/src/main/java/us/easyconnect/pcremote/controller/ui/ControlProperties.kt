package us.easyconnect.pcremote.controller.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.PadMode
import us.easyconnect.pcremote.controller.model.Shape
import us.easyconnect.pcremote.controller.model.Side
import us.easyconnect.pcremote.controller.model.StickMode
import kotlin.math.min

private val PALETTE = listOf(
    Control.DEFAULT_COLOR, 0x3DDC97, 0xFF6B6B, 0xFFC542, 0xE57BD0, 0x43C6E8, 0x9AA0AE, 0x3A4260,
)

/** An action row waiting for the picker: its title and where the choice goes. */
private class Pick(val title: String, val apply: (Action) -> Unit)

/** Everything editable about one control. Changes apply as they're made. */
@Composable
fun ControlProperties(
    control: Control,
    onChange: (Control) -> Unit,
    onToFront: () -> Unit,
    onToBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pick by remember { mutableStateOf<Pick?>(null) }
    val spec = control.spec
    fun update(newSpec: ControlSpec) = onChange(control.copy(spec = newSpec))

    val title = when (spec) {
        is ControlSpec.Button -> "Button"
        is ControlSpec.Joystick -> "Joystick"
        is ControlSpec.Touchpad -> "Touchpad"
        is ControlSpec.Trigger -> "Trigger"
    }

    EditorDialog(title = title, onDismiss = onDismiss) {
        OutlinedTextField(
            value = control.label,
            onValueChange = { onChange(control.copy(label = it.take(20))) },
            label = { Text("Label (empty = automatic)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        when (spec) {
            is ControlSpec.Button -> {
                ActionRow("When pressed", spec.action) {
                    pick = Pick("What should this button do?") { update(spec.copy(action = it)) }
                }
                SwitchRow("Toggle", "Tap to hold, tap again to release", spec.toggle) {
                    update(spec.copy(toggle = it))
                }
            }

            is ControlSpec.Joystick -> JoystickSettings(spec, ::update) { pick = it }

            is ControlSpec.Touchpad -> {
                Section("Swiping controls")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Mouse", spec.mode == PadMode.Mouse) { update(spec.copy(mode = PadMode.Mouse)) }
                    Chip("Gamepad stick", spec.mode is PadMode.Gamepad) {
                        if (spec.mode !is PadMode.Gamepad) update(spec.copy(mode = PadMode.Gamepad(Side.RIGHT)))
                    }
                }
                val mode = spec.mode
                if (mode is PadMode.Gamepad) {
                    SideChips(mode.side) { update(spec.copy(mode = PadMode.Gamepad(it))) }
                }
                SliderRow("Sensitivity", spec.sensitivity, 0.2f..5f, "%.1f×") {
                    update(spec.copy(sensitivity = it))
                }
                if (mode == PadMode.Mouse) {
                    ActionRow("When tapped", spec.tap) {
                        pick = Pick("What should a tap do?") { update(spec.copy(tap = it)) }
                    }
                    Hint("Two fingers scroll.")
                }
            }

            is ControlSpec.Trigger -> {
                ActionRow("When pulled", spec.action) {
                    pick = Pick("What should this trigger do?") { update(spec.copy(action = it)) }
                }
                if (spec.action is Action.PadTrigger) {
                    SwitchRow(
                        "Analog",
                        "Slide up to pull further; off = a touch pulls fully",
                        spec.analog,
                    ) { update(spec.copy(analog = it)) }
                }
            }
        }

        Section("Size")
        val unit = "%.2f"
        if (control.aspectLocked) {
            val ratio = control.height / control.width
            // Rounding can put this a hair under MIN_SIZE for the tallest shapes.
            val maxWidth = min(1f, Control.MAX_HEIGHT / ratio).coerceAtLeast(Control.MIN_SIZE)
            SliderRow("Size", control.width, Control.MIN_SIZE..maxWidth, unit) {
                onChange(control.copy(width = it, height = (it * ratio).coerceAtLeast(Control.MIN_SIZE)))
            }
        } else {
            SliderRow("Width", control.width, Control.MIN_SIZE..Control.MAX_WIDTH, unit) {
                onChange(control.copy(width = it))
            }
            SliderRow("Height", control.height, Control.MIN_SIZE..Control.MAX_HEIGHT, unit) {
                onChange(control.copy(height = it))
            }
        }

        Section("Appearance")
        if (spec !is ControlSpec.Joystick) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Round", control.shape == Shape.CIRCLE) {
                    // A round control starts out as a true circle.
                    val side = min(control.width, control.height)
                    onChange(control.copy(shape = Shape.CIRCLE, width = side, height = side))
                }
                Chip("Rectangle", control.shape == Shape.ROUNDED) {
                    onChange(control.copy(shape = Shape.ROUNDED))
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            PALETTE.forEach { rgb ->
                Box(
                    Modifier
                        .size(36.dp)
                        .background(controlColor(rgb), CircleShape)
                        .border(
                            width = if (rgb == control.color) 3.dp else 0.dp,
                            color = if (rgb == control.color) Color.White else Color.Transparent,
                            shape = CircleShape,
                        )
                        .clickable { onChange(control.copy(color = rgb)) },
                )
            }
        }
        SliderRow("Opacity", control.opacity, 0.15f..1f, "%.2f") { onChange(control.copy(opacity = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onToFront) { Text("Bring to front") }
            OutlinedButton(onClick = onToBack) { Text("Send to back") }
        }
    }

    pick?.let { p ->
        ActionPicker(
            title = p.title,
            onPick = {
                p.apply(it)
                pick = null
            },
            onDismiss = { pick = null },
        )
    }
}

@Composable
private fun JoystickSettings(
    spec: ControlSpec.Joystick,
    update: (ControlSpec) -> Unit,
    pick: (Pick) -> Unit,
) {
    val mode = spec.mode
    fun set(m: StickMode) = update(spec.copy(mode = m))

    Section("Joystick controls")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Gamepad stick", mode is StickMode.Gamepad) {
            if (mode !is StickMode.Gamepad) set(StickMode.Gamepad(Side.LEFT))
        }
        Chip("Mouse", mode is StickMode.Mouse) {
            if (mode !is StickMode.Mouse) set(StickMode.Mouse())
        }
        Chip("Keys / buttons", mode is StickMode.Directions) {
            if (mode !is StickMode.Directions) set(StickMode.Directions.WASD)
        }
    }
    when (mode) {
        is StickMode.Gamepad -> SideChips(mode.side) { set(StickMode.Gamepad(it)) }
        is StickMode.Mouse ->
            SliderRow("Pointer speed", mode.speed, 0.2f..4f, "%.1f×") { set(StickMode.Mouse(it)) }
        is StickMode.Directions -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("WASD", mode == StickMode.Directions.WASD) { set(StickMode.Directions.WASD) }
                Chip("Arrows", mode == StickMode.Directions.ARROWS) { set(StickMode.Directions.ARROWS) }
                Chip("D-pad", mode == StickMode.Directions.DPAD) { set(StickMode.Directions.DPAD) }
            }
            ActionRow("Up", mode.up) { pick(Pick("Joystick up") { set(mode.copy(up = it)) }) }
            ActionRow("Down", mode.down) { pick(Pick("Joystick down") { set(mode.copy(down = it)) }) }
            ActionRow("Left", mode.left) { pick(Pick("Joystick left") { set(mode.copy(left = it)) }) }
            ActionRow("Right", mode.right) { pick(Pick("Joystick right") { set(mode.copy(right = it)) }) }
        }
    }
    SliderRow("Dead zone", spec.deadzone, 0f..0.6f, "%.2f") { update(spec.copy(deadzone = it)) }
}

@Composable
private fun Section(text: String) {
    Text(
        text,
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun SideChips(side: Side, onPick: (Side) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Left stick", side == Side.LEFT) { onPick(Side.LEFT) }
        Chip("Right stick", side == Side.RIGHT) { onPick(Side.RIGHT) }
    }
}

@Composable
private fun ActionRow(title: String, action: Action, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Hint(action.description)
        }
        OutlinedButton(onClick = onClick) { Text("Change") }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Hint(subtitle)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: String,
    onChange: (Float) -> Unit,
) {
    Text("$title: ${String.format(format, value)}", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
}
