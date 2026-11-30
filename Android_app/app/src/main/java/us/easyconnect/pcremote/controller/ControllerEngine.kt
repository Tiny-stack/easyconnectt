package us.easyconnect.pcremote.controller

import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.Bounds
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.PadMode
import us.easyconnect.pcremote.controller.model.Screen
import us.easyconnect.pcremote.controller.model.ScrollDirection
import us.easyconnect.pcremote.controller.model.StickMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The live behaviour of a layout: multi-touch pointers in, PC input out.
 *
 * Every pointer is owned by the control it first touched until it lifts, except
 * for buttons: a finger can roll from one straight onto another, and a finger
 * that lands between two neighbouring buttons holds both. Plain Kotlin
 * with no Android types, so it is unit tested on the JVM. Not thread safe —
 * call it from the UI thread.
 *
 * @param touchSlop pixels a finger may wander and still count as a tap.
 */
class ControllerEngine(
    private val output: ActionOutput,
    private val touchSlop: Float,
    private val invertScroll: () -> Boolean = { false },
) {
    private var controls: List<Control> = emptyList()
    private var screen = Screen(1f, 1f)

    /** @param held what the finger drives: one control, or two chorded buttons. */
    private class Pointer(var held: List<Control>, var x: Float, var y: Float) {
        val control get() = held.first()
    }

    private val pointers = LinkedHashMap<Long, Pointer>()
    private val latched = HashSet<String>()
    private val knobs = HashMap<String, Pair<Float, Float>>()
    private val levels = HashMap<String, Float>()
    private val pads = HashMap<String, Pad>()
    private val releases = ArrayList<Pair<String, Long>>()
    private var momentaryCount = 0
    private var lastTick = 0L

    // Sub-pixel remainder of joystick-driven mouse movement.
    private var mouseX = 0f
    private var mouseY = 0f

    private class Sample(val time: Long, val dx: Float, val dy: Float)

    private class Pad(val startTime: Long) {
        var travel = 0f
        var multi = false
        var accX = 0f
        var accY = 0f
        var scrollX = 0f
        var scrollY = 0f
        val samples = ArrayDeque<Sample>()
    }

    fun configure(controls: List<Control>, screen: Screen) {
        if (controls == this.controls && screen == this.screen) return
        releaseAll()
        this.controls = controls
        this.screen = screen
    }

    // --- state for drawing ---------------------------------------------------

    fun isActive(id: String) = id in latched || owners(id) > 0

    /** Joystick knob offset, each axis -1..1. */
    fun knob(id: String): Pair<Float, Float> = knobs[id] ?: (0f to 0f)

    /** Trigger pull, 0..1. */
    fun level(id: String): Float = levels[id] ?: 0f

    /** True while [tick] must keep being called. */
    val needsTick: Boolean
        get() = output.needsTick || releases.isNotEmpty() ||
            pointers.values.any { (it.control.spec as? ControlSpec.Joystick)?.mode is StickMode.Mouse } ||
            pads.values.any { it.samples.isNotEmpty() }

    // --- pointer events ------------------------------------------------------

    /** @return true if the finger landed on a control (and now drives it). */
    fun pointerDown(id: Long, x: Float, y: Float, now: Long): Boolean {
        if (id in pointers) return false
        val under = hit(x, y)
        val targets = if (under != null) listOf(under) else chord(x, y)
        val control = targets.firstOrNull() ?: return false
        val others = owners(control.id)
        val pointer = Pointer(targets, x, y)
        when (val spec = control.spec) {
            is ControlSpec.Button -> {
                if (spec.toggle) {
                    pointers[id] = pointer
                    if (latched.remove(control.id)) {
                        output.release(control.id)
                    } else {
                        latched.add(control.id)
                        output.press(control.id, spec.action, now)
                    }
                } else {
                    val fresh = targets.filter { owners(it.id) == 0 }
                    pointers[id] = pointer
                    fresh.forEach { press(it, now) }
                }
            }

            is ControlSpec.Joystick -> {
                if (others > 0) return false // one thumb per stick
                if (spec.mode is StickMode.Mouse && !needsTick) lastTick = now
                pointers[id] = pointer
                updateStick(control, spec, x, y, now)
            }

            is ControlSpec.Touchpad -> {
                pointers[id] = pointer
                if (others == 0) {
                    pads[control.id] = Pad(now)
                } else {
                    pads[control.id]?.multi = true
                }
            }

            is ControlSpec.Trigger -> {
                pointers[id] = pointer
                updateTrigger(control, spec, y, now)
            }
        }
        return true
    }

    fun pointerMove(id: Long, x: Float, y: Float, now: Long) {
        val p = pointers[id] ?: return
        val dx = x - p.x
        val dy = y - p.y
        if (dx == 0f && dy == 0f) return
        p.x = x
        p.y = y
        val control = p.control
        when (val spec = control.spec) {
            is ControlSpec.Button -> rollOver(p, spec, now)
            is ControlSpec.Joystick -> updateStick(control, spec, x, y, now)
            is ControlSpec.Touchpad -> movePad(control, spec, id, dx, dy, now)
            is ControlSpec.Trigger -> updateTrigger(control, spec, y, now)
        }
    }

    fun pointerUp(id: Long, now: Long) {
        val p = pointers.remove(id) ?: return
        val control = p.control
        val remaining = owners(control.id)
        when (val spec = control.spec) {
            is ControlSpec.Button -> if (!spec.toggle) releaseUnowned(p.held)

            is ControlSpec.Joystick -> {
                knobs.remove(control.id)
                when (val mode = spec.mode) {
                    is StickMode.Gamepad -> output.stick(control.id, mode.side, 0f, 0f)
                    is StickMode.Mouse -> {
                        mouseX = 0f
                        mouseY = 0f
                    }
                    is StickMode.Directions ->
                        DIRECTIONS.forEach { output.release("${control.id}:$it") }
                }
            }

            is ControlSpec.Touchpad -> {
                if (remaining > 0) return
                val pad = pads.remove(control.id) ?: return
                when (val mode = spec.mode) {
                    PadMode.Mouse ->
                        if (!pad.multi && pad.travel <= touchSlop && now - pad.startTime <= TAP_MS) {
                            momentary(spec.tap, now)
                        }
                    is PadMode.Gamepad -> output.stick(control.id, mode.side, 0f, 0f)
                }
            }

            is ControlSpec.Trigger -> if (remaining == 0) {
                levels.remove(control.id)
                releaseTrigger(control, spec)
            }
        }
    }

    /** Advances time-based behaviour; call about once per frame while [needsTick]. */
    fun tick(now: Long) {
        val dt = (now - lastTick).coerceIn(0L, MAX_TICK_MS) / 1000f
        lastTick = now

        val due = releases.filter { now >= it.second }
        releases.removeAll(due.toSet())
        due.forEach { output.release(it.first) }
        output.tick(now)

        pointers.values.forEach { p ->
            val mode = (p.control.spec as? ControlSpec.Joystick)?.mode as? StickMode.Mouse
                ?: return@forEach
            val (kx, ky) = knob(p.control.id)
            val deadzone = (p.control.spec as ControlSpec.Joystick).deadzone
            val (x, y) = applyDeadzone(kx, ky, deadzone)
            val magnitude = hypot(x, y)
            if (magnitude <= 0f) return@forEach
            // A gentle curve: fine aim near the centre, full speed at the rim.
            val speed = MOUSE_SPEED * mode.speed * magnitude.pow(0.6f) * dt
            mouseX += x * speed
            mouseY += y * speed
            val mx = mouseX.toInt()
            val my = mouseY.toInt()
            output.move(mx, my)
            mouseX -= mx
            mouseY -= my
        }

        controls.forEach { c ->
            val spec = c.spec as? ControlSpec.Touchpad ?: return@forEach
            val mode = spec.mode as? PadMode.Gamepad ?: return@forEach
            val pad = pads[c.id] ?: return@forEach
            if (pad.samples.isNotEmpty()) deflectFromSwipe(c, spec, mode, pad, now)
        }
    }

    /** Lifts every finger and lets go of everything, including latched buttons. */
    fun releaseAll() {
        clearTouches()
        output.releaseAll()
    }

    /** Like [releaseAll] but sends nothing — use when the connection has gone. */
    fun reset() {
        clearTouches()
        output.clear()
    }

    private fun clearTouches() {
        pointers.clear()
        latched.clear()
        knobs.clear()
        levels.clear()
        pads.clear()
        releases.clear()
        mouseX = 0f
        mouseY = 0f
    }

    // --- per control ---------------------------------------------------------

    private fun hit(x: Float, y: Float): Control? =
        controls.lastOrNull { screen.bounds(it).contains(x, y, it.shape) }

    private fun owners(controlId: String) =
        pointers.values.count { p -> p.held.any { it.id == controlId } }

    /**
     * The two buttons a finger between them presses together: both within
     * [CHORD_REACH] of it. Empty unless there are two such buttons.
     */
    private fun chord(x: Float, y: Float): List<Control> {
        val reach = CHORD_REACH * screen.unit
        val near = controls
            .filter { (it.spec as? ControlSpec.Button)?.toggle == false }
            .map { it to screen.bounds(it).distanceTo(x, y, it.shape) }
            .filter { it.second <= reach }
            .sortedBy { it.second }
        return if (near.size < 2) emptyList() else near.take(2).map { it.first }
    }

    /**
     * A finger sliding onto a button moves the press to it. The space between
     * buttons changes nothing, so a slide never starts a chord.
     */
    private fun rollOver(p: Pointer, from: ControlSpec.Button, now: Long) {
        if (from.toggle) return
        val target = hit(p.x, p.y) ?: return // off into empty space: keep holding
        if ((target.spec as? ControlSpec.Button)?.toggle != false) return
        val old = p.held
        val alreadyHeld = owners(target.id) > 0
        p.held = listOf(target)
        if (!alreadyHeld) press(target, now)
        releaseUnowned(old)
    }

    private fun press(button: Control, now: Long) {
        val spec = button.spec as? ControlSpec.Button ?: return
        output.press(button.id, spec.action, now)
    }

    private fun releaseUnowned(buttons: List<Control>) {
        buttons.forEach { if (owners(it.id) == 0) output.release(it.id) }
    }

    private fun updateStick(
        control: Control,
        spec: ControlSpec.Joystick,
        x: Float,
        y: Float,
        now: Long,
    ) {
        val b = screen.bounds(control)
        val radius = min(b.width, b.height) / 2
        var nx = (x - b.centerX) / radius
        var ny = (y - b.centerY) / radius
        val magnitude = hypot(nx, ny)
        if (magnitude > 1f) {
            nx /= magnitude
            ny /= magnitude
        }
        knobs[control.id] = nx to ny
        when (val mode = spec.mode) {
            is StickMode.Gamepad -> {
                val (ax, ay) = applyDeadzone(nx, ny, spec.deadzone)
                output.stick(control.id, mode.side, ax, ay)
            }
            is StickMode.Mouse -> Unit // moved by tick()
            is StickMode.Directions -> updateDirections(control.id, mode, nx, ny, spec.deadzone, now)
        }
    }

    private fun updateDirections(
        id: String,
        mode: StickMode.Directions,
        x: Float,
        y: Float,
        deadzone: Float,
        now: Long,
    ) {
        val magnitude = hypot(x, y)
        val engaged = magnitude > max(deadzone, MIN_DIRECTION_DEADZONE)
        // Eight 45° sectors: a direction is on when within 67.5° of its axis.
        val edge = magnitude * SECTOR
        fun set(name: String, action: Action, on: Boolean) {
            val source = "$id:$name"
            if (on && engaged) output.press(source, action, now) else output.release(source)
        }
        // Release the opposite side first so e.g. A and D never overlap.
        val states = listOf(
            Triple("up", mode.up, -y > edge),
            Triple("down", mode.down, y > edge),
            Triple("left", mode.left, -x > edge),
            Triple("right", mode.right, x > edge),
        )
        states.sortedBy { it.third && engaged }.forEach { set(it.first, it.second, it.third) }
    }

    private fun movePad(
        control: Control,
        spec: ControlSpec.Touchpad,
        pointerId: Long,
        dx: Float,
        dy: Float,
        now: Long,
    ) {
        val pad = pads[control.id] ?: return
        val first = pointers.entries.firstOrNull { it.value.control.id == control.id }?.key
        when (val mode = spec.mode) {
            PadMode.Mouse -> {
                if (pad.multi) {
                    val fingers = max(1, owners(control.id))
                    pad.scrollX += dx / fingers
                    pad.scrollY += dy / fingers
                    val sign = if (invertScroll()) -1 else 1
                    val ticksY = (pad.scrollY / SCROLL_STEP).toInt()
                    if (ticksY != 0) {
                        output.scroll(ScrollDirection.DOWN, ticksY * sign)
                        pad.scrollY -= ticksY * SCROLL_STEP
                    }
                    val ticksX = (pad.scrollX / SCROLL_STEP).toInt()
                    if (ticksX != 0) {
                        output.scroll(ScrollDirection.RIGHT, ticksX * sign)
                        pad.scrollX -= ticksX * SCROLL_STEP
                    }
                } else {
                    pad.travel += abs(dx) + abs(dy)
                    if (pad.travel <= touchSlop) return // don't let a tap nudge the cursor
                    pad.accX += dx * spec.sensitivity
                    pad.accY += dy * spec.sensitivity
                    val mx = pad.accX.toInt()
                    val my = pad.accY.toInt()
                    output.move(mx, my)
                    pad.accX -= mx
                    pad.accY -= my
                }
            }

            is PadMode.Gamepad -> {
                if (pointerId != first) return
                if (pad.samples.isEmpty()) lastTick = now
                pad.samples.addLast(Sample(now, dx, dy))
                deflectFromSwipe(control, spec, mode, pad, now)
            }
        }
    }

    /** Stick deflection proportional to swipe speed over the last few frames. */
    private fun deflectFromSwipe(
        control: Control,
        spec: ControlSpec.Touchpad,
        mode: PadMode.Gamepad,
        pad: Pad,
        now: Long,
    ) {
        while (pad.samples.isNotEmpty() && now - pad.samples.first().time >= SWIPE_WINDOW_MS) {
            pad.samples.removeFirst()
        }
        var dx = 0f
        var dy = 0f
        pad.samples.forEach { dx += it.dx; dy += it.dy }
        // Full deflection at 1.5 screen units per second, scaled by sensitivity.
        val scale = spec.sensitivity / (1.5f * screen.unit * SWIPE_WINDOW_MS / 1000f)
        var x = dx * scale
        var y = dy * scale
        val magnitude = hypot(x, y)
        if (magnitude > 1f) {
            x /= magnitude
            y /= magnitude
        }
        output.stick(control.id, mode.side, x, y)
    }

    private fun updateTrigger(control: Control, spec: ControlSpec.Trigger, y: Float, now: Long) {
        val action = spec.action
        if (spec.analog && action is Action.PadTrigger) {
            val value = triggerValue(screen.bounds(control), y)
            levels[control.id] = value
            output.trigger(control.id, action.side, value)
        } else {
            levels[control.id] = 1f
            output.press(control.id, action, now)
        }
    }

    private fun releaseTrigger(control: Control, spec: ControlSpec.Trigger) {
        val action = spec.action
        if (spec.analog && action is Action.PadTrigger) {
            output.trigger(control.id, action.side, 0f)
        } else {
            output.release(control.id)
        }
    }

    /** Presses and shortly releases — long enough for a game polling per frame. */
    private fun momentary(action: Action, now: Long) {
        if (action == Action.None) return
        val source = "tap#${momentaryCount++}"
        output.press(source, action, now)
        releases.add(source to now + TAP_HOLD_MS)
    }

    companion object {
        /** How close, in screen units, a finger must be to each button of a chord. */
        const val CHORD_REACH = 0.055f
        const val TAP_MS = 250L
        const val TAP_HOLD_MS = 50L
        const val SWIPE_WINDOW_MS = 50L
        const val SCROLL_STEP = 32f
        const val MOUSE_SPEED = 1100f // mouse counts per second at full deflection
        private const val MAX_TICK_MS = 50L
        private const val MIN_DIRECTION_DEADZONE = 0.25f
        private const val SECTOR = 0.3827f // sin 22.5°
        private val DIRECTIONS = listOf("up", "down", "left", "right")

        /** How far an analog trigger is pulled: fills from the bottom up. */
        fun triggerValue(b: Bounds, y: Float): Float =
            (((b.bottom - y) / b.height - 0.1f) / 0.75f).coerceIn(0f, 1f)

        /** Radial deadzone, rescaled so output still starts at 0 and reaches 1. */
        fun applyDeadzone(x: Float, y: Float, deadzone: Float): Pair<Float, Float> {
            val magnitude = hypot(x, y)
            if (magnitude <= deadzone || magnitude == 0f) return 0f to 0f
            val scaled = (min(magnitude, 1f) - deadzone) / (1f - deadzone)
            return x / magnitude * scaled to y / magnitude * scaled
        }
    }
}
