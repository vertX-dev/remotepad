package dev.remotepad.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMapperTest {
    private val noAccel = TouchpadSettings(acceleration = 0f)

    @Test
    fun slowMovementIsNotLostToRounding() {
        val m = PointerMapper(density = 1f).apply { settings = noAccel }
        // 0.25 dp per event * gain 2 = 0.5 px per event: 10 events must add up to 5 px.
        var total = 0
        repeat(10) { total += m.move(0.25f, 0f, 16).first }
        assertEquals(5, total)
    }

    @Test
    fun usesDensityAndSensitivity() {
        val m = PointerMapper(density = 3f).apply { settings = noAccel.copy(sensitivity = 1.5f) }
        // 30 px = 10 dp; * 2 base * 1.5 = 30 PC px.
        assertEquals(30 to -30, m.move(30f, -30f, 16))
    }

    @Test
    fun fastMovementIsBoosted() {
        val slow = PointerMapper(1f).move(10f, 0f, 100).first // 0.1 dp/ms
        val fast = PointerMapper(1f).move(10f, 0f, 2).first // 5 dp/ms
        assertEquals(20, slow)
        assertTrue("fast=$fast", fast > slow * 2)
    }

    @Test
    fun naturalScrollFollowsFingers() {
        val m = PointerMapper(1f)
        // Fingers move up 40 dp -> content moves up -> scroll down one notch.
        assertEquals(0 to -120, m.scroll(0f, -40f))
        // Fingers move left -> scroll right.
        assertEquals(120 to 0, m.scroll(-40f, 0f))
    }

    @Test
    fun traditionalScrollIsInverted() {
        val m = PointerMapper(1f).apply { settings = TouchpadSettings(naturalScroll = false) }
        assertEquals(0 to 120, m.scroll(0f, -40f))
    }

    @Test
    fun resetDropsLeftovers() {
        val m = PointerMapper(1f).apply { settings = noAccel }
        m.move(0.4f, 0f, 16) // 0.8 px left over
        m.reset()
        assertEquals(0, m.move(0.1f, 0f, 16).first) // 0.2 px, not 1.0
    }
}
