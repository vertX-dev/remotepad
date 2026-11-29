package dev.remotepad.gamepad

import dev.remotepad.protocol.Pad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Turns a 2D push into one of 8 directions, as D-pad bits.
 *
 * - The circle is cut into 8 equal 45° slices, so a diagonal is as easy to hit
 *   as a straight direction at any distance from the center.
 * - Pushes shorter than [engage] count as centered (a dead zone). Once engaged,
 *   it only lets go below [release], so it doesn't flicker on and off at the edge.
 * - The current direction is kept until the push moves [stickyDeg] past the
 *   slice edge, so keys don't flicker when the thumb rests on a boundary.
 */
class EightWay(
    private val engage: Float = 0.25f,
    private val release: Float = 0.18f,
    private val stickyDeg: Float = 8f,
) {
    /** 0 = right, counting counter-clockwise in 45° steps; -1 = centered. */
    private var sector = -1

    /** [x], [y] in about -1..1, with +y = up. Returns [Pad] D-pad bits. */
    fun update(x: Float, y: Float): Int {
        val distance = hypot(x, y)
        if (distance < if (sector < 0) engage else release) {
            sector = -1
            return 0
        }
        val angle = (Math.toDegrees(atan2(y, x).toDouble()).toFloat() + 360f) % 360f
        if (sector >= 0) {
            val offCenter = abs((angle - sector * 45f + 540f) % 360f - 180f)
            if (offCenter <= 22.5f + stickyDeg) return SECTOR_BITS[sector]
        }
        sector = ((angle + 22.5f) / 45f).toInt() % 8
        return SECTOR_BITS[sector]
    }

    fun reset() {
        sector = -1
    }

    companion object {
        private val SECTOR_BITS = intArrayOf(
            Pad.DPAD_RIGHT,
            Pad.DPAD_UP or Pad.DPAD_RIGHT,
            Pad.DPAD_UP,
            Pad.DPAD_UP or Pad.DPAD_LEFT,
            Pad.DPAD_LEFT,
            Pad.DPAD_DOWN or Pad.DPAD_LEFT,
            Pad.DPAD_DOWN,
            Pad.DPAD_DOWN or Pad.DPAD_RIGHT,
        )
    }
}
