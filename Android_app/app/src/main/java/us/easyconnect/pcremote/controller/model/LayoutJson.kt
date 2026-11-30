package us.easyconnect.pcremote.controller.model

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Thrown with a user-readable message when a layout file can't be used. */
class LayoutFormatException(message: String) : Exception(message)

/**
 * Layout ⇄ JSON (format documented in docs/CONTROLLER_LAYOUTS.md).
 *
 * Files can be hand edited and imported from anywhere, so reading is strict
 * about structure (unknown types fail with a message) and forgiving about
 * numbers (they're clamped into range).
 */
object LayoutJson {

    const val FORMAT = "pcremote-layout"
    const val VERSION = 1
    const val MAX_CONTROLS = 100
    /** Longest base64 background image a file may carry. */
    const val MAX_BACKGROUND_CHARS = 1_500_000
    private const val MAX_TEXT = 60

    // --- writing -------------------------------------------------------------

    fun encode(layout: ControllerLayout): String = JSONObject()
        .put("format", FORMAT)
        .put("version", VERSION)
        .put("id", layout.id)
        .put("name", layout.name)
        .put("orientation", layout.orientation.json())
        .put("controls", JSONArray().apply { layout.controls.forEach { put(encodeControl(it)) } })
        .apply { layout.background?.let { put("background", it) } }
        .toString(2)

    private fun encodeControl(c: Control): JSONObject {
        val o = JSONObject()
            .put("id", c.id)
            .put(
                "type",
                when (c.spec) {
                    is ControlSpec.Button -> "button"
                    is ControlSpec.Joystick -> "joystick"
                    is ControlSpec.Touchpad -> "touchpad"
                    is ControlSpec.Trigger -> "trigger"
                },
            )
            .put("label", c.label)
            .put("anchor", c.anchor.json())
            .put("x", round(c.x))
            .put("y", round(c.y))
            .put("width", round(c.width))
            .put("height", round(c.height))
            .put("shape", c.shape.json())
            .put("color", "#%06X".format(c.color and 0xFFFFFF))
            .put("opacity", round(c.opacity))
        when (val s = c.spec) {
            is ControlSpec.Button -> o
                .put("action", encodeAction(s.action))
                .put("toggle", s.toggle)

            is ControlSpec.Joystick -> {
                o.put("deadzone", round(s.deadzone))
                when (val m = s.mode) {
                    is StickMode.Gamepad -> o.put("mode", "gamepad").put("side", m.side.wire)
                    is StickMode.Mouse -> o.put("mode", "mouse").put("speed", round(m.speed))
                    is StickMode.Directions -> o.put("mode", "directions")
                        .put("up", encodeAction(m.up))
                        .put("down", encodeAction(m.down))
                        .put("left", encodeAction(m.left))
                        .put("right", encodeAction(m.right))
                }
            }

            is ControlSpec.Touchpad -> {
                o.put("sensitivity", round(s.sensitivity))
                when (val m = s.mode) {
                    PadMode.Mouse -> o.put("mode", "mouse").put("tap", encodeAction(s.tap))
                    is PadMode.Gamepad -> o.put("mode", "gamepad").put("side", m.side.wire)
                }
            }

            is ControlSpec.Trigger -> o
                .put("action", encodeAction(s.action))
                .put("analog", s.analog)
        }
        return o
    }

    private fun encodeAction(a: Action): JSONObject {
        val o = JSONObject()
        return when (a) {
            Action.None -> o.put("type", "none")
            is Action.Keys -> o.put("type", "key").put("keys", JSONArray(a.keys))
            is Action.Mouse -> o.put("type", "mouse_button").put("button", a.button.wire)
            is Action.Scroll -> o.put("type", "mouse_scroll").put("direction", a.direction.json())
            is Action.Pad -> o.put("type", "gamepad_button").put("button", a.button.name)
            is Action.PadTrigger -> o.put("type", "gamepad_trigger").put("side", a.side.wire)
        }
    }

    // --- reading -------------------------------------------------------------

    fun decode(text: String, builtIn: Boolean = false): ControllerLayout {
        try {
            val o = JSONObject(text)
            if (o.optString("format") != FORMAT) {
                throw LayoutFormatException("Not a PC Remote layout file")
            }
            val version = o.optInt("version", 0)
            if (version !in 1..VERSION) {
                throw LayoutFormatException("Layout version $version needs a newer app")
            }
            val array = o.getJSONArray("controls")
            if (array.length() > MAX_CONTROLS) {
                throw LayoutFormatException("Too many controls (max $MAX_CONTROLS)")
            }
            val seen = HashSet<String>()
            val controls = (0 until array.length()).map { i ->
                var c = decodeControl(array.getJSONObject(i))
                // Ids key the live input state, so they must be unique.
                var n = i
                while (!seen.add(c.id)) c = c.copy(id = "${c.id}-${n++}")
                c
            }
            return ControllerLayout(
                id = o.optString("id").take(MAX_TEXT),
                name = o.optString("name").trim().take(MAX_TEXT).ifEmpty { "Untitled layout" },
                orientation = enumOf(o.optString("orientation", "landscape"), "orientation"),
                controls = controls,
                builtIn = builtIn,
                background = background(o),
            )
        } catch (e: JSONException) {
            throw LayoutFormatException("Damaged layout file: ${e.message}")
        } catch (_: StackOverflowError) { // absurdly deep nesting
            throw LayoutFormatException("Damaged layout file")
        }
    }

    private fun decodeControl(o: JSONObject): Control {
        val spec = when (val type = o.getString("type")) {
            "button" -> ControlSpec.Button(
                action = decodeAction(o.optJSONObject("action")),
                toggle = o.optBoolean("toggle", false),
            )

            "joystick" -> ControlSpec.Joystick(
                mode = when (val mode = o.getString("mode")) {
                    "gamepad" -> StickMode.Gamepad(side(o))
                    "mouse" -> StickMode.Mouse(number(o, "speed", 1f, 0.2f, 4f))
                    "directions" -> StickMode.Directions(
                        up = decodeAction(o.optJSONObject("up")),
                        down = decodeAction(o.optJSONObject("down")),
                        left = decodeAction(o.optJSONObject("left")),
                        right = decodeAction(o.optJSONObject("right")),
                    )
                    else -> throw LayoutFormatException("Unknown joystick mode '$mode'")
                },
                deadzone = number(o, "deadzone", 0.12f, 0f, 0.6f),
            )

            "touchpad" -> ControlSpec.Touchpad(
                mode = when (val mode = o.optString("mode", "mouse")) {
                    "mouse" -> PadMode.Mouse
                    "gamepad" -> PadMode.Gamepad(side(o))
                    else -> throw LayoutFormatException("Unknown touchpad mode '$mode'")
                },
                sensitivity = number(o, "sensitivity", 1.5f, 0.2f, 5f),
                tap = decodeAction(o.optJSONObject("tap")),
            )

            "trigger" -> ControlSpec.Trigger(
                action = decodeAction(o.optJSONObject("action")),
                analog = o.optBoolean("analog", true),
            )

            else -> throw LayoutFormatException("Unknown control type '$type'")
        }
        val color = o.optString("color").removePrefix("#")
            .takeIf { it.length == 6 }?.toIntOrNull(16) ?: Control.DEFAULT_COLOR
        return Control(
            id = o.getString("id").take(MAX_TEXT),
            label = o.optString("label").take(MAX_TEXT),
            anchor = enumOf(o.optString("anchor", "left"), "anchor"),
            x = number(o, "x", 0f, -Control.MAX_X, Control.MAX_X),
            y = number(o, "y", 0.5f, 0f, 1f),
            width = number(o, "width", 0.15f, Control.MIN_SIZE, Control.MAX_WIDTH),
            height = number(o, "height", 0.15f, Control.MIN_SIZE, Control.MAX_HEIGHT),
            shape = enumOf(o.optString("shape", "circle"), "shape"),
            color = color,
            opacity = number(o, "opacity", 0.85f, 0.15f, 1f),
            spec = spec,
        )
    }

    private fun decodeAction(o: JSONObject?): Action {
        if (o == null) return Action.None
        return when (val type = o.getString("type")) {
            "none" -> Action.None
            "key" -> {
                val array = o.getJSONArray("keys")
                val keys = (0 until array.length()).map { array.getString(it) }
                keys.firstOrNull { !KeyCatalog.isKnown(it) }?.let {
                    throw LayoutFormatException("Unknown key '$it'")
                }
                if (keys.isEmpty()) Action.None else Action.Keys(keys.distinct())
            }
            "mouse_button" -> {
                val wire = o.getString("button")
                Action.Mouse(
                    MouseBtn.entries.firstOrNull { it.wire == wire }
                        ?: throw LayoutFormatException("Unknown mouse button '$wire'"),
                )
            }
            "mouse_scroll" -> Action.Scroll(enumOf(o.getString("direction"), "scroll direction"))
            "gamepad_button" -> {
                val name = o.getString("button")
                Action.Pad(
                    PadBtn.entries.firstOrNull { it.name == name }
                        ?: throw LayoutFormatException("Unknown gamepad button '$name'"),
                )
            }
            "gamepad_trigger" -> Action.PadTrigger(side(o))
            else -> throw LayoutFormatException("Unknown action type '$type'")
        }
    }

    private fun background(o: JSONObject): String? {
        if (o.isNull("background")) return null
        val data = o.getString("background")
        if (data.length > MAX_BACKGROUND_CHARS) {
            throw LayoutFormatException("The background image is too large")
        }
        if (!data.all { it in BASE64 }) {
            throw LayoutFormatException("The background image isn't valid base64")
        }
        return data.ifEmpty { null }
    }

    private val BASE64 =
        (('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('+', '/', '=')).toHashSet()

    private fun side(o: JSONObject): Side {
        val wire = o.optString("side", "L")
        return Side.entries.firstOrNull { it.wire == wire }
            ?: throw LayoutFormatException("Unknown side '$wire'")
    }

    private fun number(o: JSONObject, key: String, default: Float, min: Float, max: Float): Float {
        val v = o.optDouble(key, default.toDouble()).toFloat()
        return if (v.isFinite()) v.coerceIn(min, max) else default
    }

    private inline fun <reified T : Enum<T>> enumOf(value: String, what: String): T =
        enumValues<T>().firstOrNull { it.name.equals(value, ignoreCase = true) }
            ?: throw LayoutFormatException("Unknown $what '$value'")

    private fun Enum<*>.json() = name.lowercase()

    /** Four decimals is well under a pixel and keeps the files readable. */
    private fun round(v: Float): Double = Math.round(v * 10_000.0) / 10_000.0
}
