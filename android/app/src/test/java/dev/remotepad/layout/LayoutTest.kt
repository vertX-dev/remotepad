package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LayoutTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val events = mutableListOf<String>()
    private val sink = object : ControlSink {
        override fun key(usage: Int, pressed: Boolean) { events += "key %02x %s".format(usage, if (pressed) "↓" else "↑") }
        override fun mouseButton(button: MouseButton, pressed: Boolean) { events += "mouse $button $pressed" }
        override fun mouseMove(dx: Int, dy: Int) { events += "move $dx $dy" }
        override fun scroll(dx: Int, dy: Int) { events += "scroll $dx $dy" }
        override fun text(text: String) { events += "text $text" }
        override fun padButton(bit: Int, pressed: Boolean) { events += "pad $bit $pressed" }
        override fun padTrigger(left: Boolean, pressed: Boolean) { events += "trigger $left $pressed" }
        override fun padTriggerValue(left: Boolean, value: Float) { events += "trigger $left $value" }
        override fun padStick(left: Boolean, x: Float, y: Float) { events += "stick $left $x $y" }
        override fun padDpad(bits: Int) { events += "dpad $bits" }
    }

    @Test
    fun templatesSurviveJsonRoundTrip() {
        val layouts = Templates.all.map { it.second() }
        assertEquals(layouts, LayoutJson.decodeList(LayoutJson.encodeList(layouts)))
    }

    @Test
    fun templatesStayInsideTheScreen() {
        for (layout in Templates.all.map { it.second() }) for (c in layout.controls) {
            assertTrue("${layout.name}/${c.displayLabel()} x", c.x >= 0f && c.x + c.w <= 1.001f)
            assertTrue("${layout.name}/${c.displayLabel()} y", c.y >= 0f && c.y + c.h <= 1.001f)
        }
    }

    @Test
    fun sharedLayoutsGetFreshIds() {
        val original = Templates.shooter()
        val shared = LayoutJson.decodeShared(LayoutJson.encode(original))
        assertEquals(original.name, shared.name)
        assertNotEquals(original.id, shared.id)
        assertEquals(original.controls.map { it.copy(id = "") }, shared.controls.map { it.copy(id = "") })
        assertTrue(shared.controls.zip(original.controls).all { (a, b) -> a.id != b.id })
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val json = """{"name":"x","futureField":1,"controls":[{"type":"Button","x":0,"y":0,"w":0.1,"h":0.1,
            "action":{"kind":"keys","usages":[4]},"newThing":true}]}"""
        val l = LayoutJson.decodeShared(json)
        assertEquals(ButtonAction.Keys(listOf(4)), l.controls.single().action)
    }

    @Test
    fun storeSavesLoadsAndSeedsDefaults() {
        val file = File(tmp.root, "layouts.json")
        val store = LayoutStore(file)
        assertEquals(Templates.defaults().map { it.name }, store.load().map { it.name }) // nothing saved yet
        val mine = listOf(Templates.media().copy(name = "Mine"))
        store.save(mine)
        assertEquals(mine, LayoutStore(file).load())
        file.writeText("{ not json")
        assertEquals(Templates.defaults().map { it.name }, store.load().map { it.name })
        assertTrue(File(file.path + ".bad").exists())
    }

    @Test
    fun keyComboPressesInOrderAndReleasesInReverse() {
        val combo = ButtonAction.Keys(listOf(Keys.LEFT_CTRL, Keys.LEFT_SHIFT, Keys.A + ('T' - 'A')))
        applyAction(combo, true, sink)
        applyAction(combo, false, sink)
        assertEquals(listOf("key e0 ↓", "key e1 ↓", "key 17 ↓", "key 17 ↑", "key e1 ↑", "key e0 ↑"), events)
    }

    @Test
    fun otherActions() {
        applyAction(ButtonAction.Mouse(MouseButton.Right.wire), true, sink)
        applyAction(ButtonAction.Pad(Pad.A), true, sink)
        applyAction(ButtonAction.Trigger(left = false), true, sink)
        applyAction(ButtonAction.Text("gg"), true, sink)
        applyAction(ButtonAction.Text("gg"), false, sink) // no second typing on release
        assertEquals(listOf("mouse Right true", "pad ${Pad.A} true", "trigger false true", "text gg"), events)
    }

    @Test
    fun directionBitsToKeys() {
        val w = DirKeys.WASD
        assertEquals(setOf(w.up, w.right), dpadKeys(Pad.DPAD_UP or Pad.DPAD_RIGHT, w))
        assertEquals(setOf(Keys.UP, Keys.LEFT), dpadKeys(Pad.DPAD_UP or Pad.DPAD_LEFT, DirKeys.ARROWS))
        assertEquals(emptySet<Int>(), dpadKeys(0, w))
    }

    @Test
    fun heldKeysOnlySendChanges() {
        val held = HeldKeys(sink)
        val w = DirKeys.WASD
        held.set(setOf(w.up))
        held.set(setOf(w.up, w.right))
        held.set(setOf(w.right))
        held.releaseAll()
        assertEquals(listOf("key 1a ↓", "key 07 ↓", "key 1a ↑", "key 07 ↑"), events)
    }

    @Test
    fun mouseStickIsPreciseNearCenterAndKeepsRemainders() {
        val m = MouseStick()
        // Full right for 1 s in 100 frames = MAX_SPEED px; stick up = pointer up (negative y).
        var x = 0
        var y = 0
        repeat(100) { m.step(1f, 1f, 0.01f, 1f).let { (dx, dy) -> x += dx; y += dy } }
        assertEquals(MouseStick.MAX_SPEED_PX_PER_S.toInt(), x)
        assertEquals(-MouseStick.MAX_SPEED_PX_PER_S.toInt(), y)
        // Half deflection is a quarter of the speed.
        val half = MouseStick()
        var hx = 0
        repeat(100) { hx += half.step(0.5f, 0f, 0.01f, 1f).first }
        assertEquals((MouseStick.MAX_SPEED_PX_PER_S / 4).toInt(), hx)
    }

    @Test
    fun gamepadDetectionAndSnapping() {
        assertTrue(Templates.xbox().usesGamepad())
        assertFalse(Templates.shooter().usesGamepad())
        assertFalse(Templates.media().usesGamepad())
        assertEquals(0.25f, snap(0.26f, 0.05f), 1e-6f)
        assertEquals(0.3f, snap(0.28f, 0.05f), 1e-6f)
    }

    @Test
    fun labels() {
        val c = Control(type = ControlType.Button, x = 0f, y = 0f, w = 0.1f, h = 0.1f,
            action = ButtonAction.Keys(listOf(Keys.LEFT_CTRL, Keys.C)))
        assertEquals("Ctrl+C", c.displayLabel())
        assertEquals("Jump", c.copy(label = "Jump").displayLabel())
        assertEquals("A", c.copy(action = ButtonAction.Pad(Pad.A)).displayLabel())
    }
}
