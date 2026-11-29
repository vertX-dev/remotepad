package dev.remotepad.gamepad

import dev.remotepad.protocol.Pad
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class EightWayTest {
    /** A push of [distance] at [degrees] (0 = right, 90 = up). */
    private fun EightWay.at(degrees: Float, distance: Float): Int {
        val r = Math.toRadians(degrees.toDouble())
        return update((cos(r) * distance).toFloat(), (sin(r) * distance).toFloat())
    }

    private val upRight = Pad.DPAD_UP or Pad.DPAD_RIGHT

    @Test
    fun smallPushesAreCentered() {
        assertEquals(0, EightWay().at(0f, 0.2f))
        assertEquals(0, EightWay().at(45f, 0.2f))
    }

    @Test
    fun aLightPushIsEnough() {
        assertEquals(Pad.DPAD_RIGHT, EightWay().at(0f, 0.3f))
        assertEquals(Pad.DPAD_UP, EightWay().at(90f, 0.3f))
    }

    @Test
    fun diagonalsWorkAtAnyDistance() {
        // The old per-axis check needed ~0.57 before a diagonal could register at all.
        for (d in listOf(0.3f, 0.5f, 0.57f, 1f)) {
            assertEquals("distance $d", upRight, EightWay().at(45f, d))
            assertEquals("distance $d", Pad.DPAD_DOWN or Pad.DPAD_LEFT, EightWay().at(225f, d))
        }
        // Diagonal slice is a full 45° wide.
        assertEquals(upRight, EightWay().at(24f, 0.5f))
        assertEquals(upRight, EightWay().at(66f, 0.5f))
        assertEquals(Pad.DPAD_RIGHT, EightWay().at(21f, 0.5f))
    }

    @Test
    fun directionIsStickyAtSliceEdges() {
        val e = EightWay()
        assertEquals(Pad.DPAD_RIGHT, e.at(15f, 0.8f))
        assertEquals(Pad.DPAD_RIGHT, e.at(27f, 0.8f)) // past the 22.5° edge, within 8° of stickiness
        assertEquals(upRight, e.at(33f, 0.8f))
        assertEquals(upRight, e.at(18f, 0.8f)) // and sticky going back
        assertEquals(Pad.DPAD_RIGHT, e.at(12f, 0.8f))
    }

    @Test
    fun releasesBelowTheReleaseDistance() {
        val e = EightWay()
        assertEquals(Pad.DPAD_LEFT, e.at(180f, 0.3f))
        assertEquals(Pad.DPAD_LEFT, e.at(180f, 0.2f)) // between release and engage: still held
        assertEquals(0, e.at(180f, 0.1f))
        assertEquals(0, e.at(180f, 0.2f)) // needs the full engage distance again
    }

    @Test
    fun wrapsAroundZeroDegrees() {
        assertEquals(Pad.DPAD_RIGHT, EightWay().at(350f, 0.5f))
        assertEquals(Pad.DPAD_DOWN or Pad.DPAD_RIGHT, EightWay().at(315f, 0.5f))
    }
}
