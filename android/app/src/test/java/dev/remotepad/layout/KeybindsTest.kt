package dev.remotepad.layout

import dev.remotepad.gamepad.GamepadController
import dev.remotepad.protocol.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeybindsTest {
    private val space = Keys.SPACE
    private val c = Keys.C
    private val w = Keys.A + ('W' - 'A')
    private val up = Keys.UP

    private fun button(label: String, vararg usages: Int) = Control(
        type = ControlType.Button, x = 0f, y = 0f, w = 0.1f, h = 0.1f, label = label,
        action = ButtonAction.Keys(usages.toList()),
    )

    @Test
    fun listsEveryKeyWithWhereItIsUsed() {
        val a = Layout(name = "A", controls = listOf(button("Jump", space), button("", Keys.LEFT_CTRL, c)))
        val b = Layout(
            name = "B",
            controls = listOf(
                button("Play", space),
                Control(type = ControlType.Stick, stick = StickMode.Wasd, x = 0f, y = 0f, w = 0.2f, h = 0.4f, label = "Move"),
            ),
        )
        val uses = keyUses(listOf(a, b))
        assertEquals(listOf("Jump", "Play"), uses[space]!!.map { it.where })
        assertEquals(listOf("A", "B"), uses[space]!!.map { it.layoutName })
        assertEquals("Ctrl+C", uses[c]!!.single().where)
        assertEquals("Move stick ↑", uses[w]!!.single().where)
    }

    @Test
    fun remapsInsideCombosAndKeepsOtherKeys() {
        val l = Layout(name = "L", controls = listOf(button("Copy", Keys.LEFT_CTRL, c), button("Jump", space)))
        val r = l.remapKey(c, Keys.V)
        assertEquals(ButtonAction.Keys(listOf(Keys.LEFT_CTRL, Keys.V)), r.controls[0].action)
        assertEquals(l.controls[1], r.controls[1]) // untouched
    }

    @Test
    fun wasdStickBecomesCustomZonesWithTheNewKey() {
        val stick = Control(type = ControlType.Stick, stick = StickMode.Wasd, x = 0f, y = 0f, w = 0.2f, h = 0.4f)
        val r = stick.remapKey(w, up)
        assertEquals(StickMode.Custom, r.stick)
        assertEquals(4, r.zones.size)
        // Pushing up now presses ↑ instead of W, and diagonals still press two keys.
        val t = ZoneTracker()
        assertEquals(setOf(up), t.update(0f, 0.8f, r.zones))
        assertEquals(setOf(up, Keys.A + ('D' - 'A')), ZoneTracker().update(0.6f, 0.6f, r.zones))
        // A stick that doesn't use the key is left alone.
        assertEquals(stick, stick.remapKey(Keys.F1, up))
    }

    @Test
    fun dpadsBecomeCustomKeys() {
        val pad = Control(type = ControlType.DPad, dpad = DPadMode.Arrows, x = 0f, y = 0f, w = 0.2f, h = 0.4f)
        val r = pad.remapKey(Keys.LEFT, Keys.A)
        assertEquals(DPadMode.Custom, r.dpad)
        assertEquals(DirKeys(Keys.UP, Keys.DOWN, Keys.A, Keys.RIGHT), r.dpadDirKeys())
        assertEquals(null, pad.copy(dpad = DPadMode.Gamepad).dpadDirKeys())
    }

    @Test
    fun customZonesRemap() {
        val stick = Control(
            type = ControlType.Stick, stick = StickMode.Custom, x = 0f, y = 0f, w = 0.2f, h = 0.4f,
            zones = StickPresets.all.first { it.first == "Walk / run" }.second(),
        )
        val r = stick.remapKey(Keys.LEFT_SHIFT, Keys.LEFT_CTRL)
        assertTrue(r.zones.none { Keys.LEFT_SHIFT in it.usages })
        assertEquals(4, r.zones.count { Keys.LEFT_CTRL in it.usages })
    }

    @Test
    fun analogTriggerMapping() {
        assertEquals(0f, triggerValue(0.03f), 1e-6f)
        assertEquals(1f, triggerValue(0.97f), 1e-6f)
        assertEquals(0.5f, triggerValue(0.5f), 1e-6f)
        assertEquals(0.75f, PullDirection.Down.fraction(0f, 75f, 10f, 100f), 1e-6f)
        assertEquals(0.25f, PullDirection.Up.fraction(0f, 75f, 10f, 100f), 1e-6f)
        assertEquals(0.2f, PullDirection.Left.fraction(80f, 0f, 100f, 10f), 1e-6f)
        val sent = mutableListOf<Int>()
        val pad = GamepadController { s, _ -> sent += s.lt }
        pad.setTriggerValue(left = true, value = 0.5f)
        assertEquals(128, pad.state.value.lt)
    }

    @Test
    fun newFieldsSurviveJsonAndOldLayoutsLoad() {
        val l = Layout(
            name = "t",
            controls = listOf(
                Control(type = ControlType.Trigger, x = 0f, y = 0f, w = 0.1f, h = 0.4f, leftTrigger = false, pull = PullDirection.Up, vibration = Vibration.Strong),
                Control(type = ControlType.DPad, dpad = DPadMode.Custom, dpadKeys = listOf(1, 2, 3, 4), x = 0f, y = 0f, w = 0.1f, h = 0.1f, vibrateOnRelease = true),
            ),
        )
        assertEquals(l, LayoutJson.decodeList(LayoutJson.encodeList(listOf(l))).single())
        val old = LayoutJson.decodeShared("""{"name":"old","controls":[{"type":"Button","x":0,"y":0,"w":0.1,"h":0.1}]}""")
        assertEquals(Vibration.Light, old.controls.single().vibration)
    }
}
