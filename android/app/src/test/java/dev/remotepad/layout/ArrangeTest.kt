package dev.remotepad.layout

import dev.remotepad.layout.Arrange.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.roundToInt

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

    @Test
    fun guidesSnapToNeighboursAndTheMiddle() {
        val cs = listOf(box("a", 0.1f, 0.1f), box("b", 0.5f, 0.62f, w = 0.2f))
        // Dragging b so its left edge is 0.01 off a's left edge: snaps onto it.
        val g = Arrange.snapToGuides(cs, setOf("b"), -0.39f, 0f, 0.02f, 0.02f)
        assertEquals(-0.4f, g.dx!!, eps)
        assertNull(g.dy) // b (0.62–0.72) isn't near the middle or a's edges
        // Both lines show: left on a's left, and b's middle (0.2) on a's right.
        assertEquals(listOf(Guide(true, 0.1f), Guide(true, 0.2f)), g.guides.map { Guide(it.vertical, (it.at * 1000).roundToInt() / 1000f) })
        // Nothing nearby: no snap.
        val none = Arrange.snapToGuides(cs, setOf("b"), 0.07f, 0.13f, 0.01f, 0.01f)
        assertNull(none.dx)
        assertNull(none.dy)
        // Centered on the screen's middle.
        val mid = Arrange.snapToGuides(cs, setOf("b"), -0.095f, 0f, 0.01f, 0.01f)
        assertEquals(-0.1f, mid.dx!!, eps)
    }

    @Test
    fun pasteKeepsOnScreenSizeAcrossOrientations() {
        // Copied from a 2000 x 1000 px landscape canvas, pasted into 1000 x 2000 portrait.
        val clip = ControlClip(listOf(box("a", 0.1f, 0.2f, w = 0.1f, h = 0.2f)), 2000f, 1000f)
        val (out, ids) = Arrange.paste(emptyList(), clip, 1000f, 2000f)
        val p = out.first { it.id in ids }
        assertEquals(0.2f, p.w, eps) // 200 px of 1000
        assertEquals(0.1f, p.h, eps) // 200 px of 2000
        assertNotEquals("a", p.id)
    }

    @Test
    fun pasteShrinksWhatDoesNotFitAndOffsetsExactCopies() {
        val wide = ControlClip(listOf(box("a", 0f, 0f, w = 1f, h = 0.2f)), 2000f, 1000f)
        val (out, _) = Arrange.paste(emptyList(), wide, 1000f, 2000f)
        assertEquals(1f, out.single().w, eps) // would be 2.0 wide: shrunk to fit
        assertEquals(0.05f, out.single().h, eps) // shrunk by the same factor
        val existing = listOf(box("a", 0.3f, 0.3f))
        val same = ControlClip(existing, 1000f, 1000f)
        val (twice, ids) = Arrange.paste(existing, same, 1000f, 1000f)
        val p = twice.first { it.id in ids }
        assertEquals(0.33f, p.x, eps)
        assertEquals(0.35f, p.y, eps)
    }
}
