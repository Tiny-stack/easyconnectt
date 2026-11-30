package us.easyconnect.pcremote.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.MouseBtn
import us.easyconnect.pcremote.controller.model.PadBtn
import us.easyconnect.pcremote.controller.model.PadMode
import us.easyconnect.pcremote.controller.model.Screen
import us.easyconnect.pcremote.controller.model.ScrollDirection
import us.easyconnect.pcremote.controller.model.Shape
import us.easyconnect.pcremote.controller.model.Side
import us.easyconnect.pcremote.controller.model.StickMode

class ControllerEngineTest {

    private val sent = mutableListOf<String>()
    private var caps = setOf("input", "keys", "gamepad", "hscroll")
    private var invert = false
    private val engine = ControllerEngine(ActionOutput({ sent.add(it) }, { caps }), 10f) { invert }

    // A 2000x1000 screen: 1 unit = 1000 px, left-anchored x is simply px/1000.
    private val screen = Screen(2000f, 1000f)

    /** A 200x200 px control centred at (cx, cy) pixels. */
    private fun control(id: String, cx: Int, cy: Int, spec: ControlSpec, size: Float = 0.2f) = Control(
        id = id, x = cx / 1000f, y = cy / 1000f, width = size, height = size,
        shape = Shape.ROUNDED, spec = spec,
    )

    private fun load(vararg controls: Control) = engine.configure(controls.toList(), screen)
    private fun key(vararg k: String) = Action.Keys(k.toList())
    private fun button(a: Action, toggle: Boolean = false) = ControlSpec.Button(a, toggle)

    private fun expect(vararg lines: String) {
        assertEquals(lines.toList(), sent)
        sent.clear()
    }

    @Test fun buttonPressesAndReleases() {
        load(control("a", 200, 500, button(key("W"))))
        assertTrue(engine.pointerDown(1, 200f, 500f, 0))
        expect("KD W")
        engine.pointerUp(1, 10)
        expect("KU W")
    }

    @Test fun touchOutsideControlsDoesNothing() {
        load(control("a", 200, 500, button(key("W"))))
        assertFalse(engine.pointerDown(1, 900f, 100f, 0))
        engine.pointerMove(1, 200f, 500f, 1)
        engine.pointerUp(1, 2)
        expect()
    }

    @Test fun circleCornersAreNotHit() {
        load(control("a", 200, 500, button(key("W"))).copy(shape = Shape.CIRCLE))
        assertFalse(engine.pointerDown(1, 105f, 405f, 0))
        assertTrue(engine.pointerDown(2, 110f, 500f, 0))
    }

    @Test fun comboPressesInOrderAndReleasesReversed() {
        load(control("a", 200, 500, button(key("LCTRL", "LSHIFT", "ESC"))))
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerUp(1, 1)
        expect("KD LCTRL", "KD LSHIFT", "KD ESC", "KU ESC", "KU LSHIFT", "KU LCTRL")
    }

    @Test fun sharedKeyStaysDownUntilLastHolderLifts() {
        load(
            control("a", 200, 500, button(key("LSHIFT"))),
            control("b", 600, 500, button(key("LSHIFT", "W"))),
        )
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerDown(2, 600f, 500f, 0)
        expect("KD LSHIFT", "KD W")
        engine.pointerUp(1, 1)
        expect()
        engine.pointerUp(2, 2)
        expect("KU W", "KU LSHIFT")
    }

    @Test fun twoFingersOnOneButton() {
        load(control("a", 200, 500, button(key("W"))))
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerDown(2, 220f, 500f, 0)
        engine.pointerUp(1, 1)
        expect("KD W")
        engine.pointerUp(2, 2)
        expect("KU W")
    }

    @Test fun toggleButtonLatches() {
        load(control("a", 200, 500, button(key("LCTRL"), toggle = true)))
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerUp(1, 1)
        expect("KD LCTRL")
        assertTrue(engine.isActive("a"))
        engine.pointerDown(2, 200f, 500f, 2)
        engine.pointerUp(2, 3)
        expect("KU LCTRL")
        assertFalse(engine.isActive("a"))
    }

    @Test fun fingerRollsBetweenButtonsAndHoldsOverEmptySpace() {
        load(
            control("a", 200, 500, button(Action.Pad(PadBtn.A))),
            control("b", 400, 500, button(Action.Pad(PadBtn.B))),
        )
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerMove(1, 400f, 500f, 1)
        expect("GB A 1", "GB B 1", "GB A 0")
        engine.pointerMove(1, 900f, 900f, 2)
        expect()
        engine.pointerUp(1, 3)
        expect("GB B 0")
    }

    // Two 200 px buttons with a 60 px gap (x 300..360): reach is 55 px.
    private fun neighbours() = load(
        control("a", 200, 500, button(Action.Pad(PadBtn.A))),
        control("b", 460, 500, button(Action.Pad(PadBtn.X))),
    )

    @Test fun fingerBetweenTwoButtonsPressesBoth() {
        neighbours()
        assertTrue(engine.pointerDown(1, 330f, 500f, 0))
        expect("GB A 1", "GB X 1")
        assertTrue(engine.isActive("a") && engine.isActive("b"))
        engine.pointerUp(1, 1)
        expect("GB A 0", "GB X 0")
    }

    @Test fun slidingBetweenButtonsNeverChords() {
        neighbours()
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerMove(1, 330f, 500f, 1) // in the gap: still just A
        expect("GB A 1")
        engine.pointerMove(1, 460f, 500f, 2)
        expect("GB X 1", "GB A 0")
        engine.pointerUp(1, 3)
        expect("GB X 0")
    }

    @Test fun slidingOffAChordKeepsOnlyTheNewButton() {
        neighbours()
        engine.pointerDown(1, 330f, 500f, 0)
        expect("GB A 1", "GB X 1")
        engine.pointerMove(1, 340f, 500f, 1) // still in the gap: keep both
        expect()
        engine.pointerMove(1, 460f, 500f, 2)
        expect("GB A 0")
        engine.pointerUp(1, 3)
        expect("GB X 0")
    }

    @Test fun chordSharesButtonsWithOtherFingers() {
        neighbours()
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerDown(2, 330f, 500f, 1)
        expect("GB A 1", "GB X 1")
        engine.pointerUp(2, 2)
        expect("GB X 0")
        engine.pointerUp(1, 3)
        expect("GB A 0")
    }

    @Test fun nearOnlyOneButtonIsNotAPress() {
        load(control("a", 200, 500, button(key("W"))))
        assertFalse(engine.pointerDown(1, 330f, 500f, 0))
        expect()
    }

    @Test fun toggleButtonsAreNeverChorded() {
        load(
            control("a", 200, 500, button(key("W"))),
            control("b", 460, 500, button(key("S"), toggle = true)),
        )
        assertFalse(engine.pointerDown(1, 330f, 500f, 0))
        expect()
    }

    @Test fun topmostControlWins() {
        load(
            control("under", 300, 500, button(key("A"))),
            control("over", 300, 500, button(key("B"))),
        )
        engine.pointerDown(1, 300f, 500f, 0)
        expect("KD B")
    }

    @Test fun gamepadStickScalesClampsAndRecentres() {
        load(control("s", 500, 500, ControlSpec.Joystick(StickMode.Gamepad(Side.RIGHT), 0f)))
        engine.pointerDown(1, 500f, 500f, 0)
        expect()
        engine.pointerMove(1, 550f, 500f, 1) // half of the 100 px radius
        expect("GS R 16384 0")
        engine.pointerMove(1, 500f, 5000f, 2) // far outside: clamped to the rim, +y down
        expect("GS R 0 32767")
        assertEquals(0f to 1f, engine.knob("s"))
        engine.pointerUp(1, 3)
        expect("GS R 0 0")
    }

    @Test fun stickDeadzone() {
        load(control("s", 500, 500, ControlSpec.Joystick(StickMode.Gamepad(Side.LEFT), 0.2f)))
        engine.pointerDown(1, 515f, 500f, 0)
        expect()
        engine.pointerMove(1, 600f, 500f, 1)
        expect("GS L 32767 0")
    }

    @Test fun directionJoystickEightWays() {
        load(control("s", 500, 500, ControlSpec.Joystick(StickMode.Directions.WASD, 0.2f)))
        engine.pointerDown(1, 500f, 500f, 0)
        expect()
        engine.pointerMove(1, 500f, 410f, 1)
        expect("KD W")
        engine.pointerMove(1, 570f, 430f, 2) // up-right
        expect("KD D")
        engine.pointerMove(1, 590f, 500f, 3)
        expect("KU W")
        engine.pointerMove(1, 410f, 500f, 4) // flick to the other side: D up before A down
        expect("KU D", "KD A")
        engine.pointerMove(1, 500f, 505f, 5) // back to centre
        expect("KU A")
        engine.pointerMove(1, 500f, 600f, 6)
        engine.pointerUp(1, 7)
        expect("KD S", "KU S")
    }

    @Test fun secondFingerDoesNotStealJoystick() {
        load(control("s", 500, 500, ControlSpec.Joystick(StickMode.Gamepad(Side.LEFT), 0f)))
        engine.pointerDown(1, 600f, 500f, 0)
        sent.clear()
        assertFalse(engine.pointerDown(2, 400f, 500f, 1))
        engine.pointerUp(2, 2)
        expect()
    }

    @Test fun mouseJoystickMovesOverTime() {
        load(control("s", 500, 500, ControlSpec.Joystick(StickMode.Mouse(1f), 0f)))
        engine.pointerDown(1, 600f, 500f, 1000)
        assertTrue(engine.needsTick)
        repeat(10) { engine.tick(1000L + (it + 1) * 16) }
        val total = sent.sumOf { it.split(" ")[1].toInt() }
        assertTrue("moved $total", total in 170..177) // 1100 counts/s for 160 ms
        assertTrue(sent.all { it.endsWith(" 0") })
        sent.clear()
        engine.pointerUp(1, 1200)
        engine.tick(1216)
        expect()
        assertFalse(engine.needsTick)
    }

    private fun touchpad(mode: PadMode = PadMode.Mouse, tap: Action = Action.Mouse(MouseBtn.LEFT)) =
        control("t", 1000, 500, ControlSpec.Touchpad(mode, 2f, tap), size = 0.6f)

    @Test fun touchpadSwipeMovesMouseWithSensitivity() {
        load(touchpad())
        engine.pointerDown(1, 1000f, 500f, 0)
        engine.pointerMove(1, 1020f, 490f, 10)
        engine.pointerUp(1, 20)
        engine.tick(200)
        expect("M 40 -20")
    }

    @Test fun touchpadTapClicksThenReleases() {
        load(touchpad())
        engine.pointerDown(1, 1000f, 500f, 0)
        engine.pointerMove(1, 1003f, 500f, 10) // within slop: no cursor nudge
        engine.pointerUp(1, 80)
        expect("DN L")
        assertTrue(engine.needsTick)
        engine.tick(100)
        expect()
        engine.tick(140)
        expect("UP L")
        assertFalse(engine.needsTick)
    }

    @Test fun slowPressIsNotATap() {
        load(touchpad())
        engine.pointerDown(1, 1000f, 500f, 0)
        engine.pointerUp(1, 600)
        expect()
    }

    @Test fun touchpadTwoFingersScroll() {
        load(touchpad())
        engine.pointerDown(1, 900f, 500f, 0)
        engine.pointerDown(2, 1100f, 500f, 5)
        engine.pointerMove(1, 900f, 564f, 10)
        engine.pointerMove(2, 1100f, 564f, 11)
        expect("SC 1", "SC 1")
        engine.pointerUp(1, 20)
        engine.pointerUp(2, 25)
        expect() // not a tap, even though it was quick
        invert = true
        engine.pointerDown(1, 900f, 500f, 100)
        engine.pointerDown(2, 1100f, 500f, 100)
        engine.pointerMove(1, 900f, 564f, 110)
        expect("SC -1")
    }

    @Test fun touchpadStickFollowsSwipeSpeedThenRecentres() {
        load(touchpad(PadMode.Gamepad(Side.RIGHT)))
        engine.pointerDown(1, 1000f, 500f, 1000)
        engine.pointerMove(1, 1200f, 500f, 1010)
        expect("GS R 32767 0")
        assertTrue(engine.needsTick)
        engine.tick(1030)
        expect()
        engine.tick(1070) // finger stopped: window is empty
        expect("GS R 0 0")
        engine.pointerMove(1, 1190f, 500f, 1080)
        assertTrue(sent.single().startsWith("GS R -"))
        sent.clear()
        engine.pointerUp(1, 1090)
        expect("GS R 0 0")
    }

    private fun trigger(analog: Boolean, action: Action = Action.PadTrigger(Side.LEFT)) =
        control("lt", 500, 500, ControlSpec.Trigger(action, analog))

    @Test fun analogTriggerFollowsFingerHeight() {
        load(trigger(analog = true))
        engine.pointerDown(1, 500f, 595f, 0) // bottom edge: not pulled yet
        expect()
        engine.pointerMove(1, 500f, 505f, 1)
        expect("GT L 128") // halfway up the usable travel
        engine.pointerMove(1, 500f, 405f, 2)
        expect("GT L 255")
        engine.pointerUp(1, 3)
        expect("GT L 0")
    }

    @Test fun digitalTriggerAndKeyTrigger() {
        load(trigger(analog = false))
        engine.pointerDown(1, 500f, 595f, 0)
        engine.pointerUp(1, 1)
        expect("GT L 255", "GT L 0")
        load(trigger(analog = true, action = key("SPACE")))
        engine.pointerDown(1, 500f, 595f, 2)
        engine.pointerUp(1, 3)
        expect("KD SPACE", "KU SPACE")
    }

    @Test fun strongestTriggerSourceWins() {
        load(trigger(analog = true), control("b", 900, 500, button(Action.PadTrigger(Side.LEFT))))
        engine.pointerDown(1, 500f, 505f, 0)
        engine.pointerDown(2, 900f, 500f, 1)
        engine.pointerUp(2, 2)
        expect("GT L 128", "GT L 255", "GT L 128")
    }

    @Test fun scrollButtonRepeatsWhileHeld() {
        load(control("a", 200, 500, button(Action.Scroll(ScrollDirection.UP))))
        engine.pointerDown(1, 200f, 500f, 0)
        expect("SC -1")
        engine.tick(100)
        expect()
        engine.tick(360)
        engine.tick(460)
        expect("SC -1", "SC -1")
        engine.pointerUp(1, 470)
        engine.tick(900)
        expect()
    }

    @Test fun releaseAllLetsGoOfEverything() {
        load(
            control("a", 200, 500, button(key("W"), toggle = true)),
            control("s", 500, 500, ControlSpec.Joystick(StickMode.Gamepad(Side.LEFT), 0f)),
            control("m", 800, 500, button(Action.Mouse(MouseBtn.RIGHT))),
            control("lt", 1100, 500, ControlSpec.Trigger()),
        )
        engine.pointerDown(1, 200f, 500f, 0)
        engine.pointerUp(1, 1)
        engine.pointerDown(2, 600f, 500f, 2)
        engine.pointerDown(3, 800f, 500f, 3)
        engine.pointerDown(4, 1100f, 400f, 4)
        sent.clear()
        engine.releaseAll()
        assertEquals(setOf("KU W", "UP R", "GS L 0 0", "GT L 0"), sent.toSet())
        sent.clear()
        engine.releaseAll()
        engine.pointerUp(2, 5)
        expect()
    }

    @Test fun changingLayoutReleasesHeldInputs() {
        load(control("a", 200, 500, button(key("W"))))
        engine.pointerDown(1, 200f, 500f, 0)
        load(control("b", 200, 500, button(key("S"))))
        expect("KD W", "KU W")
    }

    @Test fun resetForgetsWithoutSending() {
        load(control("a", 200, 500, button(key("W"))))
        engine.pointerDown(1, 200f, 500f, 0)
        engine.reset()
        expect("KD W")
        engine.pointerDown(2, 200f, 500f, 1)
        expect("KD W") // the old hold doesn't suppress the new press
    }

    @Test fun oldServerGetsNothingItWouldMisread() {
        caps = setOf("input") // pre-controller server
        load(
            control("a", 200, 500, button(key("W"))),
            control("b", 500, 500, button(Action.Mouse(MouseBtn.BACK))),
            control("c", 800, 500, button(Action.Pad(PadBtn.A))),
            control("d", 1100, 500, button(Action.Scroll(ScrollDirection.LEFT))),
            control("e", 1400, 500, button(Action.Mouse(MouseBtn.LEFT))),
        )
        listOf(200f, 500f, 800f, 1100f, 1400f).forEachIndexed { i, x ->
            engine.pointerDown(i.toLong(), x, 500f, 0)
            engine.pointerUp(i.toLong(), 1)
        }
        expect("DN L", "UP L")
    }
}
