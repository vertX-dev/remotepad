package dev.remotepad.layout

import dev.remotepad.layout.Arrange.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArrangeTest {
    private fun box(id: String, x: Float, y: Float, w: Float = 0.1f, h: Float = 0.1f, group: String? = null) =
        Control(id = id, type = ControlType.Button, x = x, y = y, w = w, h = h, group = group)

    private fun List<Control>.at(id: String) = first { it.id == id }
    private val eps = 1e-5f

    @Test
    fun moveStopsAtTheEdgesAndKeepsShape() {
        val cs = listOf(box("a", 0.1f, 0.1f), box("b", 0.5f, 0.3f), box("c", 0.8f, 0.8f))
        val moved = Arrange.moveBy(cs, setOf("a", "b"), -0.5f, 0.05f)
        assertEquals(0f, moved.at("a").x, eps) // stopped at the left edge
        assertEquals(0.4f, moved.at("b").x, eps) // same distance from a as before
        assertEquals(0.35f, moved.at("b").y, eps)
        assertEquals(cs.at("c"), moved.at("c")) // not selected
    }

    @Test
    fun alignOneToTheScreenSeveralToEachOther() {
        val cs = listOf(box("a", 0.1f, 0.1f), box("b", 0.5f, 0.3f, w = 0.2f))
        val one = Arrange.align(cs, setOf("b"), Edge.Right)
        assertEquals(0.8f, one.at("b").x, eps)
        val both = Arrange.align(cs, setOf("a", "b"), Edge.Right)
        assertEquals(0.6f, both.at("a").x, eps) // right edges at b's right (0.7)
        assertEquals(0.5f, both.at("b").x, eps)
        val middle = Arrange.align(cs, setOf("a", "b"), Edge.CenterV)
        assertEquals(middle.at("a").y, middle.at("b").y, eps)
    }

    @Test
    fun groupsAlignAsOneUnit() {
        val cs = listOf(box("a", 0.1f, 0.1f, group = "g"), box("b", 0.3f, 0.2f, group = "g"), box("c", 0.6f, 0.5f))
        val ids = Arrange.withGroups(cs, setOf("a", "c"))
        assertEquals(setOf("a", "b", "c"), ids)
        val out = Arrange.align(cs, ids, Edge.Top)
        // The group's top (a) lines up with c; b keeps its offset inside the group.
        assertEquals(0.1f, out.at("a").y, eps)
        assertEquals(0.2f, out.at("b").y, eps)
        assertEquals(0.1f, out.at("c").y, eps)
    }

    @Test
    fun distributeMakesEqualGaps() {
        val cs = listOf(box("a", 0f, 0f), box("b", 0.15f, 0f), box("c", 0.6f, 0f, w = 0.2f))
        val out = Arrange.distribute(cs, setOf("a", "b", "c"), horizontal = true)
        // Span 0..0.8, widths 0.4 → two gaps of 0.2.
        assertEquals(0f, out.at("a").x, eps)
        assertEquals(0.3f, out.at("b").x, eps)
        assertEquals(0.6f, out.at("c").x, eps)
    }

    @Test
    fun centerMovesTheBlock() {
        val cs = listOf(box("a", 0f, 0f), box("b", 0.2f, 0f))
        val out = Arrange.center(cs, setOf("a", "b"), horizontal = true)
        assertEquals(0.35f, out.at("a").x, eps)
        assertEquals(0.55f, out.at("b").x, eps)
    }

    @Test
    fun matchSizeStaysOnScreen() {
        val cs = listOf(box("a", 0f, 0f, w = 0.3f, h = 0.3f), box("b", 0.9f, 0.5f))
        val out = Arrange.matchSize(cs, setOf("a", "b"), cs.at("a"), width = true, height = true)
        assertEquals(0.3f, out.at("b").w, eps)
        assertEquals(0.7f, out.at("b").x, eps)
    }

    @Test
    fun groupUngroupAndDuplicate() {
        val cs = listOf(box("a", 0f, 0f), box("b", 0.2f, 0f), box("c", 0.5f, 0.5f))
        val grouped = Arrange.group(cs, setOf("a", "b"))
        val g = grouped.at("a").group
        assertEquals(g, grouped.at("b").group)
        assertNull(grouped.at("c").group)
        val (copied, newIds) = Arrange.duplicate(grouped, setOf("a", "b"), 0.05f, 0.05f)
        assertEquals(5, copied.size)
        val copies = copied.filter { it.id in newIds }
        assertEquals(1, copies.map { it.group }.distinct().size)
        assertNotEquals(g, copies.first().group) // a new group, not joined to the original
        assertNull(Arrange.ungroup(grouped, setOf("a", "b")).at("a").group)
    }

    @Test
    fun dragRectangleSelectsWhatItTouches() {
        val cs = listOf(box("a", 0f, 0f), box("b", 0.5f, 0.5f))
        assertEquals(setOf("a"), Arrange.inside(cs, Arrange.Bounds(0.05f, 0.05f, 0.3f, 0.3f)))
    }
}
