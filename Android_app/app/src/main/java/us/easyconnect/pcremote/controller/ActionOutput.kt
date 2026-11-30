package us.easyconnect.pcremote.controller

import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.MouseBtn
import us.easyconnect.pcremote.controller.model.ScrollDirection
import us.easyconnect.pcremote.controller.model.Side
import us.easyconnect.pcremote.net.Protocol
import kotlin.math.roundToInt

/**
 * Turns "this source is pressing that" into protocol lines.
 *
 * A *source* is whatever on screen is holding something ("btn-jump",
 * "stick:up"). Several sources can hold the same key, button or axis at once;
 * the PC only hears about it when the combined state changes, so lifting one
 * finger never releases something another finger still holds.
 *
 * Anything the connected server can't do (by its capabilities) is dropped here.
 */
class ActionOutput(
    private val send: (String) -> Unit,
    private val caps: () -> Set<String>,
) {
    private val held = HashMap<String, Action>()
    private val keyCount = HashMap<String, Int>()
    private val mouseCount = HashMap<MouseBtn, Int>()
    private val padCount = HashMap<String, Int>()

    // Per-side analog contributions, and what was last sent.
    private val triggers = Side.entries.associateWith { HashMap<String, Float>() }
    private val sentTrigger = HashMap<Side, Int>()
    private val sticks = Side.entries.associateWith { HashMap<String, Pair<Float, Float>>() }
    private val sentStick = HashMap<Side, Pair<Int, Int>>()

    private val scrolling = HashMap<String, Repeat>()

    private class Repeat(val direction: ScrollDirection, var nextAt: Long)

    private val hasKeys get() = Protocol.CAP_KEYS in caps()
    private val hasGamepad get() = Protocol.CAP_GAMEPAD in caps()

    /** True while a held action needs [tick] to be called. */
    val needsTick: Boolean get() = scrolling.isNotEmpty()

    fun press(source: String, action: Action, now: Long) {
        if (source in held) return
        held[source] = action
        when (action) {
            Action.None -> Unit
            is Action.Keys -> if (hasKeys) {
                action.keys.forEach { k -> if (increment(keyCount, k)) send(Protocol.keyDown(k)) }
            }
            is Action.Mouse -> if (supports(action.button)) {
                if (increment(mouseCount, action.button)) send(Protocol.down(action.button.wire))
            }
            is Action.Scroll -> {
                scroll(action.direction, 1)
                scrolling[source] = Repeat(action.direction, now + SCROLL_DELAY_MS)
            }
            is Action.Pad -> if (hasGamepad) {
                val name = action.button.name
                if (increment(padCount, name)) send(Protocol.padButton(name, true))
            }
            is Action.PadTrigger -> trigger(source, action.side, 1f)
        }
    }

    fun release(source: String) {
        when (val action = held.remove(source) ?: return) {
            Action.None -> Unit
            is Action.Keys -> action.keys.asReversed().forEach { k ->
                if (decrement(keyCount, k)) send(Protocol.keyUp(k))
            }
            is Action.Mouse ->
                if (decrement(mouseCount, action.button)) send(Protocol.up(action.button.wire))
            is Action.Scroll -> scrolling.remove(source)
            is Action.Pad -> {
                val name = action.button.name
                if (decrement(padCount, name)) send(Protocol.padButton(name, false))
            }
            is Action.PadTrigger -> trigger(source, action.side, 0f)
        }
    }

    /** Sets how far [source] pulls a trigger, 0..1. The strongest source wins. */
    fun trigger(source: String, side: Side, value: Float) {
        if (!hasGamepad) return
        val sources = triggers.getValue(side)
        if (value > 0f) sources[source] = value.coerceAtMost(1f) else sources.remove(source)
        val out = ((sources.values.maxOrNull() ?: 0f) * TRIGGER_MAX).roundToInt()
        if (out != (sentTrigger[side] ?: 0)) {
            sentTrigger[side] = out
            send(Protocol.padTrigger(side.wire, out))
        }
    }

    /** Sets [source]'s deflection of a stick, each axis -1..1 with +y down. Sources add up. */
    fun stick(source: String, side: Side, x: Float, y: Float) {
        if (!hasGamepad) return
        val sources = sticks.getValue(side)
        if (x != 0f || y != 0f) sources[source] = x to y else sources.remove(source)
        var sx = 0f
        var sy = 0f
        sources.values.forEach { sx += it.first; sy += it.second }
        val out = axis(sx) to axis(sy)
        if (out != (sentStick[side] ?: (0 to 0))) {
            sentStick[side] = out
            send(Protocol.padStick(side.wire, out.first, out.second))
        }
    }

    fun move(dx: Int, dy: Int) {
        if (dx != 0 || dy != 0) send(Protocol.move(dx, dy))
    }

    /** Wheel ticks in a direction; horizontal needs the server's "hscroll". */
    fun scroll(direction: ScrollDirection, ticks: Int) {
        when (direction) {
            ScrollDirection.UP -> send(Protocol.scroll(-ticks))
            ScrollDirection.DOWN -> send(Protocol.scroll(ticks))
            ScrollDirection.LEFT -> if (Protocol.CAP_HSCROLL in caps()) send(Protocol.scrollH(-ticks))
            ScrollDirection.RIGHT -> if (Protocol.CAP_HSCROLL in caps()) send(Protocol.scrollH(ticks))
        }
    }

    fun tick(now: Long) {
        scrolling.values.forEach {
            if (now >= it.nextAt) {
                scroll(it.direction, 1)
                it.nextAt = now + SCROLL_REPEAT_MS
            }
        }
    }

    /** Lets go of everything this output is holding. */
    fun releaseAll() {
        held.keys.toList().forEach(::release)
        Side.entries.forEach { side ->
            triggers.getValue(side).keys.toList().forEach { trigger(it, side, 0f) }
            sticks.getValue(side).keys.toList().forEach { stick(it, side, 0f, 0f) }
        }
    }

    /** Forgets all state without sending: the connection that held it is gone. */
    fun clear() {
        held.clear()
        keyCount.clear()
        mouseCount.clear()
        padCount.clear()
        scrolling.clear()
        triggers.values.forEach { it.clear() }
        sticks.values.forEach { it.clear() }
        sentTrigger.clear()
        sentStick.clear()
    }

    private fun supports(button: MouseBtn) =
        // An older server would treat an unknown button name as a LEFT click.
        hasKeys || (button != MouseBtn.BACK && button != MouseBtn.FORWARD)

    /** @return true if this was the first holder. */
    private fun <K> increment(map: HashMap<K, Int>, key: K): Boolean {
        val n = (map[key] ?: 0) + 1
        map[key] = n
        return n == 1
    }

    /** @return true if that was the last holder. */
    private fun <K> decrement(map: HashMap<K, Int>, key: K): Boolean {
        val n = map[key] ?: return false
        if (n > 1) {
            map[key] = n - 1
            return false
        }
        map.remove(key)
        return true
    }

    private fun axis(v: Float) = (v.coerceIn(-1f, 1f) * STICK_MAX).roundToInt()

    companion object {
        const val STICK_MAX = 32767
        const val TRIGGER_MAX = 255
        const val SCROLL_DELAY_MS = 350L
        const val SCROLL_REPEAT_MS = 90L
    }
}
