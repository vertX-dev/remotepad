package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditingTest {
    @Test
    fun undoRedoWithMergedSteps() {
        val h = EditHistory("a")
        assertFalse(h.canUndo)
        h.change("b", now = 0)
        // A drag: many changes with one key, close together = one step.
        h.newStep()
        h.change("c1", key = "move", now = 100)
        h.change("c2", key = "move", now = 200)
        h.change("c3", key = "move", now = 300)
        assertEquals("c3", h.current)
        assertTrue(h.undo())
        assertEquals("b", h.current)
        assertTrue(h.undo())
        assertEquals("a", h.current)
        assertFalse(h.undo())
        assertTrue(h.redo())
        assertTrue(h.redo())
        assertEquals("c3", h.current)
        assertFalse(h.redo())
    }

    @Test
    fun newChangeClearsRedoAndPausesSplitSteps() {
        val h = EditHistory(0)
        h.change(1, key = "k", now = 0)
        h.change(2, key = "k", now = 5000) // too long after: its own step
        h.undo()
        assertEquals(1, h.current)
        h.change(9, now = 6000)
        assertFalse(h.canRedo)
        h.undo()
        assertEquals(1, h.current)
        h.change(1, now = 7000) // no-op change isn't a step
        h.undo()
        assertEquals(0, h.current)
    }

    @Test
    fun namedBindingsChangeTogetherAcrossLayouts() {
        fun jump(usage: Int) = Control(type = ControlType.Button, x = 0f, y = 0f, w = 0.1f, h = 0.1f, name = "Jump", action = ButtonAction.Keys(listOf(usage)))
        val stick = Control(
            type = ControlType.Stick, stick = StickMode.Custom, x = 0f, y = 0f, w = 0.2f, h = 0.4f,
            zones = StickPresets.wasd().mapIndexed { i, z -> if (i == 0) z.copy(name = "jump") else z },
        )
        val a = Layout(name = "A", controls = listOf(jump(Keys.SPACE)))
        val b = Layout(name = "B", controls = listOf(jump(Keys.SPACE), stick))
        val named = namedBindings(listOf(a, b))
        assertEquals(listOf("Jump"), named.keys.toList()) // case-insensitive grouping
        assertEquals(3, named["Jump"]!!.size)
        val nb = b.rebind("JUMP", listOf(Keys.C))
        assertEquals(ButtonAction.Keys(listOf(Keys.C)), nb.controls[0].action)
        assertEquals(listOf(Keys.C), nb.controls[1].zones[0].usages)
        assertEquals(stick.zones[1], nb.controls[1].zones[1]) // other zones untouched
        assertEquals("Jump", Control(type = ControlType.Button, x = 0f, y = 0f, w = 0f, h = 0f, label = "Space!", name = "Jump",
            action = ButtonAction.Keys(listOf(Keys.SPACE))).usedKeys().single().second)
    }

    @Test
    fun gyroAxesAndMapping() {
        // Landscape (rotation 90): screen x = -device y, screen y = device x.
        assertEquals(Triple(-2f, 1f, 3f), GyroMath.toScreen(1f, 2f, 3f, 1))
        assertEquals(Triple(2f, -1f, 3f), GyroMath.toScreen(1f, 2f, 3f, 3))
        val c = Control(type = ControlType.Gyro, x = 0f, y = 0f, w = 0f, h = 0f)
        val m = GyroMapper()
        // Turning right (positive rate about screen y) aims right; noise is ignored.
        assertEquals(1f to 0f, m.aim(0.01f, 1f, 0f, c))
        assertEquals(-1f to 0f, m.aim(0f, 1f, 0f, c.copy(gyroInvertX = true)))
        assertEquals(-0.5f to 0f, m.aim(0f, 0f, 0.5f, c.copy(gyroRoll = true)))
        // 1 rad/s for 1 s (16 samples of 1/16 s) at speed 1 = 1000 px; tilting up moves the pointer up.
        var x = 0
        var y = 0
        repeat(16) { m.mouse(1f, 1f, 0.0625f, 1f).let { (dx, dy) -> x += dx; y += dy } }
        assertEquals(1000, x)
        assertEquals(-1000, y)
        assertEquals(1f to -0.3f, m.stick(5f, -0.5f, 1f))
    }

    @Test
    fun chargeTriggerFillsWaitsAndDrops() {
        // 500 ms to charge, 200 ms wait, 400 ms to drop.
        fun step(v: Float, held: Boolean, since: Float, dt: Float) = chargeStep(v, held, since, dt, 500, 400, 200)
        assertEquals(0.2f, step(0f, true, 0f, 100f), 1e-5f)
        assertEquals(1f, step(0.9f, true, 0f, 100f), 1e-5f) // stops at full
        assertEquals(1f, step(1f, false, 150f, 50f), 1e-5f) // still waiting
        assertEquals(0.875f, step(1f, false, 250f, 100f), 1e-5f) // only the 50 ms after the wait count
        assertEquals(0f, step(0.1f, false, 900f, 100f), 1e-5f)
        assertEquals(1f, chargeStep(0f, true, 0f, 16f, 0, 0, 0), 0f) // 0 ms = at once
        assertEquals(0f, chargeStep(1f, false, 16f, 16f, 0, 0, 0), 0f)
    }
}
