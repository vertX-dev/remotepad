package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class StickZonesTest {
    private val w = Keys.A + ('W' - 'A')
    private val a = Keys.A
    private val s = Keys.A + ('S' - 'A')
    private val d = Keys.A + ('D' - 'A')

    private fun ZoneTracker.at(deg: Float, dist: Float, zones: List<StickZone>): Set<Int> {
        val r = Math.toRadians(deg.toDouble())
        return update((cos(r) * dist).toFloat(), (sin(r) * dist).toFloat(), zones)
    }

    @Test
    fun anglesAndDifferences() {
        assertEquals(0f, angleOf(1f, 0f), 0.01f)
        assertEquals(90f, angleOf(0f, 1f), 0.01f)
        assertEquals(225f, angleOf(-1f, -1f), 0.01f)
        assertEquals(20f, angleDiff(350f, 10f), 0.01f)
        assertEquals(180f, angleDiff(0f, 180f), 0.01f)
    }

    @Test
    fun wasdPresetBehavesLikeEightWay() {
        val zones = StickPresets.wasd()
        assertEquals(4, zones.size)
        assertEquals(emptySet<Int>(), ZoneTracker().at(90f, 0.2f, zones)) // dead zone
        assertEquals(setOf(w), ZoneTracker().at(90f, 0.3f, zones)) // light push
        assertEquals(setOf(w, d), ZoneTracker().at(45f, 0.3f, zones)) // diagonal, light push
        assertEquals(setOf(s, a), ZoneTracker().at(225f, 1f, zones))
        assertEquals(setOf(d), ZoneTracker().at(10f, 0.6f, zones))
    }

    @Test
    fun anyNumberOfZones() {
        val three = StickPresets.all.first { it.first == "3" }.second()
        assertEquals(3, three.size)
        assertEquals(setOf(Keys.DIGIT_1), ZoneTracker().at(90f, 0.8f, three))
        val eight = StickPresets.all.first { it.first.startsWith("8") }.second()
        assertEquals(8, eight.size)
        // 8 separate zones: exactly one key anywhere outside the dead zone.
        for (deg in 0 until 360 step 15) assertEquals("at $deg°", 1, ZoneTracker().at(deg.toFloat(), 0.8f, eight).size)
        val single = listOf(StickZone(listOf(Keys.SPACE), angle = 0f, width = 360f))
        assertEquals(setOf(Keys.SPACE), ZoneTracker().at(123f, 0.5f, single))
    }

    @Test
    fun distanceRingsForWalkAndRun() {
        val zones = StickPresets.all.first { it.first == "Walk / run" }.second()
        assertEquals(setOf(w), ZoneTracker().at(90f, 0.5f, zones))
        assertEquals(setOf(Keys.LEFT_SHIFT, w), ZoneTracker().at(90f, 0.95f, zones))
    }

    @Test
    fun activeZonesAreStickyAtTheirEdges() {
        val zones = listOf(StickZone(listOf(w), 90f, 90f)) // 45°..135°
        val t = ZoneTracker()
        assertEquals(emptySet<Int>(), t.at(40f, 0.8f, zones)) // not yet
        assertEquals(setOf(w), t.at(50f, 0.8f, zones))
        assertEquals(setOf(w), t.at(41f, 0.8f, zones)) // 4° past the edge: still held
        assertEquals(emptySet<Int>(), t.at(37f, 0.8f, zones)) // 8° past: released
        assertEquals(setOf(w), t.at(90f, 0.27f, zones))
        assertEquals(setOf(w), t.at(90f, 0.22f, zones)) // below minDist, within stickiness
        assertEquals(emptySet<Int>(), t.at(90f, 0.15f, zones))
    }

    @Test
    fun lockPointsSnapWithinTheirRadius() {
        val forward = LockPoint(angle = 90f, distance = 1f, radius = 0.2f)
        val (x, y) = forward.position()
        assertEquals(0f, x, 1e-5f)
        assertEquals(1f, y, 1e-5f)
        assertEquals(forward, findLock(0.05f, 0.9f, listOf(forward)))
        assertNull(findLock(0f, 0.7f, listOf(forward)))
        val left = LockPoint(angle = 180f)
        assertEquals(left, findLock(-0.95f, 0.05f, listOf(forward, left)))
    }

    @Test
    fun customSticksSurviveJsonAndOldLayoutsStillLoad() {
        val c = Control(
            type = ControlType.Stick, stick = StickMode.Custom, x = 0f, y = 0f, w = 0.2f, h = 0.4f,
            zones = StickPresets.wasd(), locks = listOf(LockPoint(90f)), floating = false,
        )
        val layout = Layout(name = "t", controls = listOf(c, c.copy(id = newId(), type = ControlType.Button, action = ButtonAction.OpenKeyboard)))
        assertEquals(layout, LayoutJson.decodeList(LayoutJson.encodeList(listOf(layout))).single())
        // A layout saved before zones existed.
        val old = """{"name":"old","controls":[{"type":"Stick","stick":"Wasd","x":0,"y":0,"w":0.2,"h":0.4}]}"""
        val loaded = LayoutJson.decodeShared(old).controls.single()
        assertTrue(loaded.zones.isEmpty() && loaded.locks.isEmpty() && loaded.floating)
    }
}
