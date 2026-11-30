package us.easyconnect.pcremote.controller.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import us.easyconnect.pcremote.controller.model.Bounds
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.PadMode
import us.easyconnect.pcremote.controller.model.Shape
import us.easyconnect.pcremote.controller.model.Side
import us.easyconnect.pcremote.controller.model.StickMode
import kotlin.math.max
import kotlin.math.min

/** The controller surface is always dark, whatever the phone theme. */
val ControllerBackground = Color(0xFF0E0F14)

fun controlColor(rgb: Int) = Color(0xFF000000.toInt() or rgb)

/** The user's label, or one derived from what the control does. */
fun Control.displayLabel(): String = label.ifBlank {
    when (val s = spec) {
        is ControlSpec.Button -> s.action.short.ifEmpty { "?" }
        is ControlSpec.Trigger -> s.action.short.ifEmpty { "?" }
        is ControlSpec.Joystick -> when (val m = s.mode) {
            is StickMode.Gamepad -> if (m.side == Side.LEFT) "L" else "R"
            is StickMode.Mouse -> "Mouse"
            is StickMode.Directions -> listOf(m.up, m.left, m.down, m.right)
                .joinToString("") { it.short }.take(6)
        }
        is ControlSpec.Touchpad -> when (val m = s.mode) {
            PadMode.Mouse -> "Touchpad"
            is PadMode.Gamepad -> if (m.side == Side.LEFT) "Left stick pad" else "Right stick pad"
        }
    }
}

/** One line describing the binding, shown under the label while editing. */
fun Control.bindingHint(): String = when (val s = spec) {
    is ControlSpec.Button -> s.action.short.ifEmpty { "not set" } + if (s.toggle) " (toggle)" else ""
    is ControlSpec.Trigger -> s.action.short.ifEmpty { "not set" }
    is ControlSpec.Joystick -> when (val m = s.mode) {
        is StickMode.Gamepad -> "${m.side.wire} stick"
        is StickMode.Mouse -> "mouse"
        is StickMode.Directions ->
            listOf(m.up, m.left, m.down, m.right).joinToString(" ") { it.short.ifEmpty { "–" } }
    }
    is ControlSpec.Touchpad -> when (val m = s.mode) {
        PadMode.Mouse -> "mouse"
        is PadMode.Gamepad -> "${m.side.wire} stick"
    }
}

/**
 * Draws one control.
 *
 * @param knob joystick deflection, each axis -1..1.
 * @param level trigger pull, 0..1.
 * @param hint extra caption (the editor shows bindings with it).
 */
fun DrawScope.drawControl(
    control: Control,
    bounds: Bounds,
    text: TextMeasurer,
    active: Boolean = false,
    knob: Pair<Float, Float> = 0f to 0f,
    level: Float = 0f,
    hint: String? = null,
) {
    val color = controlColor(control.color)
    val alpha = control.opacity
    val topLeft = Offset(bounds.left, bounds.top)
    val size = Size(bounds.width, bounds.height)
    val center = Offset(bounds.centerX, bounds.centerY)
    val stroke = Stroke(width = (min(bounds.width, bounds.height) * 0.025f).coerceIn(2f, 3.dp.toPx()))
    val corner = CornerRadius(min(bounds.width, bounds.height) * 0.22f)
    val isPad = control.spec is ControlSpec.Touchpad

    val fillAlpha = alpha * when {
        isPad -> if (active) 0.28f else 0.16f
        control.spec is ControlSpec.Button && active -> 0.85f
        else -> 0.22f
    }
    if (control.shape == Shape.CIRCLE) {
        drawOval(color.copy(alpha = fillAlpha), topLeft, size)
    } else {
        drawRoundRect(color.copy(alpha = fillAlpha), topLeft, size, corner)
    }

    if (control.spec is ControlSpec.Trigger && level > 0f) {
        val h = bounds.height * level
        val fillTop = Offset(bounds.left, bounds.bottom - h)
        drawRoundRect(color.copy(alpha = alpha * 0.75f), fillTop, Size(bounds.width, h), corner)
    }

    val outline = color.copy(alpha = alpha * if (active) 1f else 0.7f)
    if (control.shape == Shape.CIRCLE) {
        drawOval(outline, topLeft, size, style = stroke)
    } else {
        drawRoundRect(outline, topLeft, size, corner, style = stroke)
    }

    var labelCenter = center
    var labelBox = Size(bounds.width, bounds.height)
    if (control.spec is ControlSpec.Joystick) {
        val radius = min(bounds.width, bounds.height) / 2
        val knobRadius = radius * 0.46f
        val travel = radius - knobRadius * 0.55f
        labelCenter = center + Offset(knob.first * travel, knob.second * travel)
        labelBox = Size(knobRadius * 2, knobRadius * 2)
        drawCircle(color.copy(alpha = alpha * if (active) 0.85f else 0.45f), knobRadius, labelCenter)
        drawCircle(outline, knobRadius, labelCenter, style = stroke)
    }

    val label = control.displayLabel()
    // Fit by height, then shrink long labels to the width.
    val fontPx = min(
        // Single glyphs (✕ △ A ▲) have room to be bigger.
        labelBox.height * when {
            isPad -> 0.12f
            label.length == 1 -> 0.48f
            else -> 0.34f
        },
        labelBox.width * 1.3f / max(label.length, 2),
    )
    val textAlpha = alpha * if (isPad) 0.6f else 1f
    val caption = hint?.takeIf { it != label } // don't say the same thing twice
    val shift = if (caption != null) fontPx * 0.45f else 0f
    drawCentered(text, label, labelCenter - Offset(0f, shift), bounds.width, fontPx, Color.White.copy(alpha = textAlpha))
    if (caption != null) {
        val hintPx = (fontPx * 0.55f).coerceIn(14f, max(14f, 12.dp.toPx()))
        drawCentered(
            text, caption, labelCenter + Offset(0f, fontPx * 0.5f + hintPx * 0.3f),
            bounds.width, hintPx, Color(0xFFB9C2D6),
        )
    }
}

private fun DrawScope.drawCentered(
    measurer: TextMeasurer,
    value: String,
    center: Offset,
    maxWidth: Float,
    fontPx: Float,
    color: Color,
) {
    if (fontPx < 1f || maxWidth < 1f) return
    val layout = measurer.measure(
        text = value,
        style = TextStyle(
            color = color,
            fontSize = fontPx.toSp(),
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        ),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        constraints = Constraints(maxWidth = maxWidth.toInt().coerceAtLeast(1)),
    )
    drawText(layout, topLeft = center - Offset(layout.size.width / 2f, layout.size.height / 2f))
}
