package us.easyconnect.pcremote.controller.model

/*
 * The virtual-controller layout model. Its on-disk JSON form is LayoutJson.kt;
 * the format is documented in docs/CONTROLLER_LAYOUTS.md.
 */

/** A left/right pair on a gamepad: sticks and triggers. */
enum class Side(val wire: String) { LEFT("L"), RIGHT("R") }

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

enum class MouseBtn(val wire: String, val label: String, val short: String) {
    LEFT("L", "Left click", "LMB"),
    RIGHT("R", "Right click", "RMB"),
    MIDDLE("M", "Middle click", "MMB"),
    BACK("X1", "Back (side button)", "M4"),
    FORWARD("X2", "Forward (side button)", "M5"),
}

/** Gamepad buttons. The enum name is the wire name the server understands. */
enum class PadBtn(val label: String, val short: String) {
    A("A  ·  ✕ Cross", "A"),
    B("B  ·  ○ Circle", "B"),
    X("X  ·  □ Square", "X"),
    Y("Y  ·  △ Triangle", "Y"),
    LB("LB  ·  L1", "LB"),
    RB("RB  ·  R1", "RB"),
    BACK("Back  ·  Select", "Back"),
    START("Start", "Start"),
    GUIDE("Guide  ·  PS", "Guide"),
    L3("L3  (left stick click)", "L3"),
    R3("R3  (right stick click)", "R3"),
    DPAD_UP("D-pad up", "D↑"),
    DPAD_DOWN("D-pad down", "D↓"),
    DPAD_LEFT("D-pad left", "D←"),
    DPAD_RIGHT("D-pad right", "D→"),
}

/** What pressing something does on the PC. */
sealed interface Action {
    data object None : Action

    /** One key, or a combination such as Ctrl+C: pressed in order, released in reverse. */
    data class Keys(val keys: List<String>) : Action

    data class Mouse(val button: MouseBtn) : Action

    /** Scrolls once, then keeps scrolling while held. */
    data class Scroll(val direction: ScrollDirection) : Action

    data class Pad(val button: PadBtn) : Action

    /** A gamepad's analog trigger (L2/R2). */
    data class PadTrigger(val side: Side) : Action

    /** Compact text for a control's face. */
    val short: String
        get() = when (this) {
            None -> ""
            is Keys -> keys.joinToString("+") { KeyCatalog.short(it) }
            is Mouse -> button.short
            is Scroll -> when (direction) {
                ScrollDirection.UP -> "Wheel↑"
                ScrollDirection.DOWN -> "Wheel↓"
                ScrollDirection.LEFT -> "Wheel←"
                ScrollDirection.RIGHT -> "Wheel→"
            }
            is Pad -> button.short
            is PadTrigger -> if (side == Side.LEFT) "LT" else "RT"
        }

    /** Full sentence-case description for the editor. */
    val description: String
        get() = when (this) {
            None -> "Nothing"
            is Keys -> "Key: " + keys.joinToString(" + ") { KeyCatalog.label(it) }
            is Mouse -> "Mouse: ${button.label}"
            is Scroll -> "Mouse wheel ${direction.name.lowercase()}"
            is Pad -> "Gamepad: ${button.label}"
            is PadTrigger -> "Gamepad: ${if (side == Side.LEFT) "left trigger (L2)" else "right trigger (R2)"}"
        }
}

/** What a joystick drives. */
sealed interface StickMode {
    /** An analog gamepad stick. */
    data class Gamepad(val side: Side) : StickMode

    /** Moves the mouse pointer; further from centre = faster. */
    data class Mouse(val speed: Float = 1f) : StickMode

    /** Four actions pressed by direction (diagonals press two), e.g. WASD. */
    data class Directions(
        val up: Action,
        val down: Action,
        val left: Action,
        val right: Action,
    ) : StickMode {
        companion object {
            private fun key(k: String) = Action.Keys(listOf(k))

            val WASD = Directions(key("W"), key("S"), key("A"), key("D"))
            val ARROWS = Directions(key("UP"), key("DOWN"), key("LEFT"), key("RIGHT"))
            val DPAD = Directions(
                Action.Pad(PadBtn.DPAD_UP), Action.Pad(PadBtn.DPAD_DOWN),
                Action.Pad(PadBtn.DPAD_LEFT), Action.Pad(PadBtn.DPAD_RIGHT),
            )
        }
    }
}

/** What swiping on a touchpad does. */
sealed interface PadMode {
    /** Like a laptop touchpad: swipe moves the mouse, two fingers scroll. */
    data object Mouse : PadMode

    /** Swipe speed deflects a gamepad stick (typically the camera stick). */
    data class Gamepad(val side: Side) : PadMode
}

sealed interface ControlSpec {
    /** @param toggle tap once to hold the action, tap again to let go. */
    data class Button(val action: Action = Action.None, val toggle: Boolean = false) : ControlSpec

    /** @param deadzone fraction of the travel around the centre that is ignored. */
    data class Joystick(
        val mode: StickMode = StickMode.Gamepad(Side.LEFT),
        val deadzone: Float = 0.12f,
    ) : ControlSpec

    data class Touchpad(
        val mode: PadMode = PadMode.Mouse,
        val sensitivity: Float = 1.5f,
        val tap: Action = Action.Mouse(MouseBtn.LEFT),
    ) : ControlSpec

    /**
     * @param analog for a gamepad trigger action, the finger's height on the
     *   control sets how far the trigger is pulled; otherwise a touch is a full pull.
     */
    data class Trigger(
        val action: Action = Action.PadTrigger(Side.LEFT),
        val analog: Boolean = true,
    ) : ControlSpec
}

/** Which screen edge a control's [Control.x] is measured from. */
enum class Anchor { LEFT, CENTER, RIGHT }

enum class Shape { CIRCLE, ROUNDED }

/**
 * One on-screen control.
 *
 * Geometry is device independent and survives different aspect ratios. The
 * *unit* is the screen's shorter side (its height in landscape).
 *  - [x]: horizontal distance of the control's centre from its [anchor], in
 *    units — inward from the left or right edge, or signed from the middle.
 *  - [y]: vertical centre as a fraction (0..1) of the screen height.
 *  - [width] / [height]: size in units, so circles stay circles.
 */
data class Control(
    val id: String,
    val label: String = "",
    val anchor: Anchor = Anchor.LEFT,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val shape: Shape = Shape.CIRCLE,
    /** 0xRRGGBB. */
    val color: Int = DEFAULT_COLOR,
    val opacity: Float = 0.85f,
    val spec: ControlSpec,
) {
    /** Every action this control can fire. */
    fun actions(): List<Action> = when (val s = spec) {
        is ControlSpec.Button -> listOf(s.action)
        is ControlSpec.Trigger -> listOf(s.action)
        is ControlSpec.Touchpad -> if (s.mode is PadMode.Mouse) listOf(s.tap) else emptyList()
        is ControlSpec.Joystick -> (s.mode as? StickMode.Directions)
            ?.let { listOf(it.up, it.down, it.left, it.right) } ?: emptyList()
    }

    val usesGamepad: Boolean
        get() = actions().any { it is Action.Pad || it is Action.PadTrigger } ||
            (spec as? ControlSpec.Joystick)?.mode is StickMode.Gamepad ||
            (spec as? ControlSpec.Touchpad)?.mode is PadMode.Gamepad

    /** True if this control needs a server that understands KD/KU and X1/X2. */
    val usesKeys: Boolean
        get() = actions().any {
            it is Action.Keys ||
                (it is Action.Mouse && (it.button == MouseBtn.BACK || it.button == MouseBtn.FORWARD))
        }

    companion object {
        const val DEFAULT_COLOR = 0x6C8CFF
        const val MIN_SIZE = 0.06f
        const val MAX_WIDTH = 2.4f
        const val MAX_HEIGHT = 1.0f
        const val MAX_X = 4f
    }
}

enum class Orientation { LANDSCAPE, PORTRAIT }

data class ControllerLayout(
    val id: String,
    val name: String,
    val orientation: Orientation = Orientation.LANDSCAPE,
    /** Drawing order: later entries are on top. */
    val controls: List<Control> = emptyList(),
    /** Shipped with the app: read-only, edit a copy instead. Not stored in the file. */
    val builtIn: Boolean = false,
    /** A base64 JPEG or PNG drawn behind the controls, scaled to fill the screen. */
    val background: String? = null,
) {
    val usesGamepad: Boolean get() = controls.any { it.usesGamepad }
    val usesKeys: Boolean get() = controls.any { it.usesKeys }
}
