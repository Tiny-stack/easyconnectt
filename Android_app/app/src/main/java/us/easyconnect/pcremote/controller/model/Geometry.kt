package us.easyconnect.pcremote.controller.model

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A control's on-screen rectangle in pixels. */
data class Bounds(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
    val centerX get() = left + width / 2
    val centerY get() = top + height / 2

    fun contains(px: Float, py: Float, shape: Shape): Boolean = when (shape) {
        Shape.ROUNDED -> px in left..right && py in top..bottom
        Shape.CIRCLE -> {
            val nx = (px - centerX) / (width / 2)
            val ny = (py - centerY) / (height / 2)
            nx * nx + ny * ny <= 1f
        }
    }

    /** How far outside the shape a point is, 0 inside. Approximate for ellipses. */
    fun distanceTo(px: Float, py: Float, shape: Shape): Float = when (shape) {
        Shape.ROUNDED -> hypot(
            max(0f, max(left - px, px - right)),
            max(0f, max(top - py, py - bottom)),
        )
        Shape.CIRCLE -> {
            val dx = px - centerX
            val dy = py - centerY
            val n = hypot(dx / (width / 2), dy / (height / 2))
            if (n <= 1f) 0f else hypot(dx, dy) * (1 - 1 / n)
        }
    }
}

/** Converts between the resolution-independent model and pixels (see [Control]). */
data class Screen(val width: Float, val height: Float) {
    val unit: Float get() = min(width, height)

    fun bounds(c: Control): Bounds {
        val cx = when (c.anchor) {
            Anchor.LEFT -> c.x * unit
            Anchor.CENTER -> width / 2 + c.x * unit
            Anchor.RIGHT -> width - c.x * unit
        }
        val w = c.width * unit
        val h = c.height * unit
        return Bounds(cx - w / 2, c.y * height - h / 2, w, h)
    }

    /**
     * Returns [c] with its centre at the pixel position (kept on screen),
     * re-anchored to whichever third of the screen it now sits in so it stays
     * put relative to that edge on other aspect ratios.
     */
    fun moved(c: Control, centerX: Float, centerY: Float): Control {
        val cx = centerX.coerceIn(0f, width)
        val cy = centerY.coerceIn(0f, height)
        val anchor = when {
            cx < width / 3 -> Anchor.LEFT
            cx > width * 2 / 3 -> Anchor.RIGHT
            else -> Anchor.CENTER
        }
        val x = when (anchor) {
            Anchor.LEFT -> cx / unit
            Anchor.CENTER -> (cx - width / 2) / unit
            Anchor.RIGHT -> (width - cx) / unit
        }
        return c.copy(anchor = anchor, x = x, y = cy / height)
    }
}
