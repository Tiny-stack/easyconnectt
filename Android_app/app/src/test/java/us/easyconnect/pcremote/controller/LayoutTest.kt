package us.easyconnect.pcremote.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.easyconnect.pcremote.controller.model.Action
import us.easyconnect.pcremote.controller.model.Anchor
import us.easyconnect.pcremote.controller.model.Bounds
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.model.CropArea
import us.easyconnect.pcremote.controller.model.KeyCatalog
import us.easyconnect.pcremote.controller.model.LayoutFormatException
import us.easyconnect.pcremote.controller.model.LayoutJson
import us.easyconnect.pcremote.controller.model.MouseBtn
import us.easyconnect.pcremote.controller.model.Orientation
import us.easyconnect.pcremote.controller.model.PadBtn
import us.easyconnect.pcremote.controller.model.PadMode
import us.easyconnect.pcremote.controller.model.Screen
import us.easyconnect.pcremote.controller.model.ScrollDirection
import us.easyconnect.pcremote.controller.model.Shape
import us.easyconnect.pcremote.controller.model.Side
import us.easyconnect.pcremote.controller.model.StickMode
import java.io.File
import kotlin.math.hypot

/** Layout files, storage and geometry. Unit tests run with the module as cwd. */
class LayoutTest {

    @get:Rule val temp = TemporaryFolder()

    private val assets = listOf("ps3", "xbox", "fps_keyboard_mouse")
        .map { File("src/main/assets/layouts/$it.json").readText() }

    /** One of every control type, mode and action. */
    private fun everything(): ControllerLayout {
        val specs = listOf(
            ControlSpec.Button(Action.Keys(listOf("LCTRL", "C")), toggle = true),
            ControlSpec.Button(Action.None),
            ControlSpec.Button(Action.Mouse(MouseBtn.FORWARD)),
            ControlSpec.Button(Action.Scroll(ScrollDirection.LEFT)),
            ControlSpec.Button(Action.Pad(PadBtn.DPAD_LEFT)),
            ControlSpec.Joystick(StickMode.Gamepad(Side.RIGHT), 0.25f),
            ControlSpec.Joystick(StickMode.Mouse(2.5f), 0f),
            ControlSpec.Joystick(StickMode.Directions.DPAD, 0.3f),
            ControlSpec.Touchpad(PadMode.Mouse, 3f, Action.Keys(listOf("E"))),
            ControlSpec.Touchpad(PadMode.Gamepad(Side.LEFT), 0.5f, Action.Mouse(MouseBtn.LEFT)),
            ControlSpec.Trigger(Action.PadTrigger(Side.RIGHT), analog = false),
        )
        return ControllerLayout(
            id = "abc",
            name = "All \"things\" ✕",
            orientation = Orientation.PORTRAIT,
            background = "/9j/4AAQ+abc==",
            controls = specs.mapIndexed { i, s ->
                Control(
                    id = "c$i", label = "L$i", anchor = Anchor.entries[i % 3], x = -0.25f, y = 0.75f,
                    width = 0.2f, height = 0.1f, shape = Shape.entries[i % 2], color = 0x00AB12,
                    opacity = 0.5f, spec = s,
                )
            },
        )
    }

    @Test fun jsonRoundTripKeepsEveryDetail() {
        val original = everything()
        val back = LayoutJson.decode(LayoutJson.encode(original))
        // A gamepad touchpad has no tap action, so it isn't stored.
        original.controls.zip(back.controls).forEach { (a, b) ->
            val spec = a.spec
            if (spec is ControlSpec.Touchpad && spec.mode is PadMode.Gamepad) {
                assertEquals(a.copy(spec = spec.copy(tap = Action.None)), b)
            } else {
                assertEquals(a, b)
            }
        }
        assertEquals(original.copy(controls = emptyList()), back.copy(controls = emptyList()))
        assertEquals(LayoutJson.encode(back), LayoutJson.encode(LayoutJson.decode(LayoutJson.encode(back))))
    }

    private fun file(controls: String, version: Int = 1) =
        """{"format":"pcremote-layout","version":$version,"id":"x","name":"n","controls":[$controls]}"""

    @Test fun badFilesAreRejectedWithAMessage() {
        val bad = listOf(
            "", "not json", "{}", file("", version = 2),
            file("""{"id":"a","type":"wheel"}"""),
            file("""{"id":"a"}"""),
            file("""{"id":"a","type":"button","action":{"type":"key","keys":["BANANA"]}}"""),
            file("""{"id":"a","type":"button","action":{"type":"gamepad_button","button":"Z"}}"""),
            file("""{"id":"a","type":"button","action":{"type":"shell"}}"""),
            file("""{"id":"a","type":"joystick","mode":"fly"}"""),
            file(List(101) { """{"id":"a$it","type":"button"}""" }.joinToString(",")),
        )
        bad.forEach { text ->
            val e = assertThrows(text.take(80), LayoutFormatException::class.java) { LayoutJson.decode(text) }
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test fun backgroundIsOptionalAndChecked() {
        fun with(value: String) =
            """{"format":"pcremote-layout","version":1,"id":"x","name":"n","controls":[],"background":$value}"""
        assertNull(LayoutJson.decode(file("")).background)
        assertNull(LayoutJson.decode(with("null")).background)
        assertNull(LayoutJson.decode(with("\"\"")).background)
        assertFalse(LayoutJson.encode(LayoutJson.decode(file(""))).contains("background"))
        val tooBig = "A".repeat(LayoutJson.MAX_BACKGROUND_CHARS + 1)
        for (bad in listOf("\"not base64!\"", "\"$tooBig\"")) {
            assertThrows(LayoutFormatException::class.java) { LayoutJson.decode(with(bad)) }
        }
    }

    @Test fun cropStartsCentredAndAsLargeAsFits() {
        val wide = CropArea(4000, 1000, aspect = 2f)
        assertEquals(listOf(1000f, 0f, 2000f, 1000f), listOf(wide.left, wide.top, wide.width, wide.height))
        val tall = CropArea(1000, 4000, aspect = 2f)
        assertEquals(listOf(0f, 1750f, 1000f, 500f), listOf(tall.left, tall.top, tall.width, tall.height))
    }

    @Test fun cropPansWithTheFingersAndStaysInside() {
        // Shown 1000 px wide, so one view pixel is two image pixels.
        val start = CropArea(4000, 1000, aspect = 2f)
        val moved = start.transformed(100f, 50f, 1f, 0f, 0f, 1000f)
        assertEquals(800f, moved.left, 0.01f) // dragging right reveals what's on the left
        assertEquals(0f, moved.top, 0.01f) // no room to move vertically
        assertEquals(0f, start.transformed(9999f, 0f, 1f, 0f, 0f, 1000f).left, 0.01f)
        assertEquals(2000f, start.transformed(-9999f, 0f, 1f, 0f, 0f, 1000f).left, 0.01f)
    }

    @Test fun cropZoomsAroundThePinchAndIsLimited() {
        val start = CropArea(4000, 1000, aspect = 2f)
        val zoomed = start.transformed(0f, 0f, 2f, 250f, 0f, 1000f)
        assertEquals(1000f, zoomed.width, 0.01f)
        // The image point under the pinch (2500) is still 250 view px right of centre.
        assertEquals(2500f, zoomed.centerX + 250f * zoomed.width / 1000f, 0.01f)
        assertEquals(CropArea.MAX_ZOOM, start.transformed(0f, 0f, 100f, 0f, 0f, 1000f).zoom)
        val out = zoomed.transformed(0f, 0f, 0.01f, -500f, 250f, 1000f)
        assertEquals(1f, out.zoom)
        assertTrue(out.left >= 0f && out.left + out.width <= 4000f)
        assertEquals(0f, out.top, 0.01f)
    }

    @Test fun cropOutputIsLimitedButNeverEnlarged() {
        assertEquals(1920 to 960, CropArea(4000, 3000, aspect = 2f).outputSize(1920))
        assertEquals(800 to 400, CropArea(800, 600, aspect = 2f).outputSize(1920))
    }

    @Test fun outOfRangeNumbersAreClampedAndDefaultsFilled() {
        val c = LayoutJson.decode(
            file("""{"id":"a","type":"button","x":999,"y":-3,"width":0,"height":50,"opacity":"NaN","color":"red"}"""),
        ).controls.single()
        assertEquals(Control.MAX_X, c.x)
        assertEquals(0f, c.y)
        assertEquals(Control.MIN_SIZE, c.width)
        assertEquals(Control.MAX_HEIGHT, c.height)
        assertEquals(0.85f, c.opacity)
        assertEquals(Control.DEFAULT_COLOR, c.color)
        assertEquals(ControlSpec.Button(), c.spec)
    }

    @Test fun duplicateControlIdsAreMadeUnique() {
        val c = LayoutJson.decode(
            file(List(3) { """{"id":"a","type":"button"}""" }.joinToString(",")),
        ).controls
        assertEquals(3, c.map { it.id }.toSet().size)
    }

    @Test fun builtInsParseAndFitEveryLandscapePhone() {
        val layouts = assets.map { LayoutJson.decode(it, builtIn = true) }
        assertEquals(3, layouts.map { it.id }.toSet().size)
        assertTrue(layouts[0].usesGamepad && !layouts[0].usesKeys)
        assertTrue(layouts[2].usesKeys && !layouts[2].usesGamepad)
        for (layout in layouts) {
            for (aspect in listOf(1.6f, 16f / 9, 2f, 20f / 9, 2.4f)) {
                val screen = Screen(1000 * aspect, 1000f)
                // The touchpad deliberately sits underneath other controls.
                val solid = layout.controls.filter { it.spec !is ControlSpec.Touchpad }
                layout.controls.forEach { c ->
                    val b = screen.bounds(c)
                    assertTrue(
                        "${layout.name}/${c.id} off screen at $aspect: $b",
                        b.left >= 0 && b.top >= 0 && b.right <= screen.width && b.bottom <= screen.height,
                    )
                }
                solid.forEachIndexed { i, a ->
                    solid.drop(i + 1).forEach { other ->
                        assertTrue(
                            "${layout.name}: ${a.id} overlaps ${other.id} at $aspect",
                            !overlap(screen, a, other),
                        )
                    }
                }
            }
        }
    }

    private fun overlap(s: Screen, a: Control, b: Control): Boolean {
        val p = s.bounds(a)
        val q = s.bounds(b)
        if (a.shape == Shape.CIRCLE && b.shape == Shape.CIRCLE) {
            return hypot(p.centerX - q.centerX, p.centerY - q.centerY) < (p.width + q.width) / 2
        }
        if (a.shape == Shape.CIRCLE) return circleHitsRect(p, q)
        if (b.shape == Shape.CIRCLE) return circleHitsRect(q, p)
        return p.left < q.right - 0.5f && q.left < p.right - 0.5f &&
            p.top < q.bottom - 0.5f && q.top < p.bottom - 0.5f
    }

    private fun circleHitsRect(circle: Bounds, rect: Bounds): Boolean {
        val x = circle.centerX.coerceIn(rect.left, rect.right)
        val y = circle.centerY.coerceIn(rect.top, rect.bottom)
        return hypot(circle.centerX - x, circle.centerY - y) < circle.width / 2
    }

    @Test fun ps3HasTheFullPad() {
        val actions = LayoutJson.decode(assets[0]).controls.flatMap { it.actions() }
        PadBtn.entries.forEach { assertTrue("$it", Action.Pad(it) in actions) }
        Side.entries.forEach { assertTrue(Action.PadTrigger(it) in actions) }
    }

    @Test fun movingReanchorsAndKeepsPosition() {
        val screen = Screen(2000f, 1000f)
        val c = Control(id = "a", x = 0.1f, y = 0.5f, width = 0.1f, height = 0.1f, spec = ControlSpec.Button())
        for ((x, anchor) in listOf(100f to Anchor.LEFT, 1000f to Anchor.CENTER, 1900f to Anchor.RIGHT)) {
            val moved = screen.moved(c, x, 250f)
            assertEquals(anchor, moved.anchor)
            assertEquals(x, screen.bounds(moved).centerX, 0.01f)
            assertEquals(250f, screen.bounds(moved).centerY, 0.01f)
        }
        // A right-hand control keeps its distance from the right edge on a wider phone.
        val right = screen.moved(c, 1900f, 250f)
        assertEquals(2300f, Screen(2400f, 1000f).bounds(right).centerX, 0.01f)
        assertEquals(2000f, screen.bounds(screen.moved(c, 9999f, -5f)).centerX, 0.01f)
    }

    /** The app's key names and the server's must be the same set. */
    @Test fun keyNamesMatchTheServer() {
        val java = File("../../PC_Server/src/main/java/com/easyconnect/pcserver/input/KeyCodes.java").readText()
        val server = buildSet {
            Regex("""add\("([A-Z0-9]+)",""").findAll(java).forEach { add(it.groupValues[1]) }
            Regex("""letters\("([A-Z]+)",""").findAll(java).forEach { m ->
                m.groupValues[1].forEach { add(it.toString()) }
            }
            (1..9).forEach { add("$it") }
            (1..10).forEach { add("F$it") }
            (0..9).forEach { add("NUM$it") }
        }
        assertEquals(server.sorted(), KeyCatalog.names.sorted())
    }

    private fun repo(dir: File = temp.root.resolve("layouts")) = LayoutRepository(dir) { assets }

    @Test fun saveReloadAndDelete() {
        val first = repo()
        val mine = first.copyOf(first.builtIns[0])
        assertEquals("PS3 Gamepad (copy)", mine.name)
        assertTrue(first.userLayouts.value.isEmpty()) // a copy isn't saved by itself
        first.save(mine)
        first.save(mine.copy(name = "Renamed"))
        val reloaded = repo()
        assertEquals(listOf("Renamed"), reloaded.userLayouts.value.map { it.name })
        assertEquals(mine.controls.size, reloaded.find(mine.id)!!.controls.size)
        reloaded.delete(mine.id)
        assertTrue(repo().userLayouts.value.isEmpty())
    }

    @Test fun builtInsCannotBeOverwrittenOrDeleted() {
        val r = repo()
        assertThrows(IllegalArgumentException::class.java) { r.save(r.builtIns[0]) }
        r.delete("builtin-ps3")
        assertEquals(3, r.builtIns.size)
    }

    @Test fun importNeverOverwritesAndRejectsGarbage() {
        val r = repo()
        val a = r.import(assets[0])
        val b = r.import(assets[0])
        assertNotEquals(a.id, b.id)
        assertEquals(listOf("PS3 Gamepad 2", "PS3 Gamepad 3"), r.userLayouts.value.map { it.name })
        // A hostile id in the file never becomes a path.
        val evil = r.import(file("").replace("\"x\"", "\"../../evil\""))
        assertTrue(temp.root.resolve("layouts/${evil.id}.json").isFile)
        assertThrows(IllegalArgumentException::class.java) { r.save(evil.copy(id = "../evil")) }
        assertThrows(LayoutFormatException::class.java) { r.import("{") }
        assertEquals(3, r.userLayouts.value.size)
    }

    @Test fun damagedFileIsSkipped() {
        val dir = temp.newFolder("l")
        dir.resolve("broken.json").writeText("{")
        dir.resolve("good.json").writeText(assets[0])
        assertEquals(listOf("good"), repo(dir).userLayouts.value.map { it.id })
    }
}
