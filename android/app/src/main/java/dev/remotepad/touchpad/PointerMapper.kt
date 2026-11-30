package dev.remotepad.touchpad

import kotlin.math.hypot

data class TouchpadSettings(
    /** Overall pointer speed multiplier. */
    val sensitivity: Float = 1.0f,
    /** How much faster the pointer goes when the finger moves fast. 0 = none. */
    val acceleration: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    /** Content follows the fingers, like scrolling on the phone itself. */
    val naturalScroll: Boolean = true,
    /** Touchpad screen: a strip beside the touchpad for one-finger scrolling. */
    val scrollStrip: Boolean = true,
)

/**
 * Turns finger movement (phone pixels) into PC pointer pixels and scroll
 * units. Keeps the fractional leftovers between events, so slow movements
 * aren't lost to rounding.
 */
class PointerMapper(private val density: Float) {
    var settings = TouchpadSettings()

    private var restX = 0f
    private var restY = 0f
    private var scrollRestX = 0f
    private var scrollRestY = 0f

    /** Call at the start of each gesture. */
    fun reset() {
        restX = 0f
        restY = 0f
        scrollRestX = 0f
        scrollRestY = 0f
    }

    /** Returns whole PC pixels to move. */
    fun move(dxPx: Float, dyPx: Float, dtMs: Long): Pair<Int, Int> {
        val dxDp = dxPx / density
        val dyDp = dyPx / density
        val speed = hypot(dxDp, dyDp) / dtMs.coerceAtLeast(1) // dp per ms
        // Slow, precise movements get the base gain; fast ones up to 3x more.
        val boost = 1f + settings.acceleration * (speed - SLOW_SPEED).coerceIn(0f, MAX_BOOST_SPEED)
        val gain = BASE_GAIN * settings.sensitivity * boost
        return take(dxDp * gain + restX, dyDp * gain + restY) { rx, ry ->
            restX = rx
            restY = ry
        }
    }

    /** Returns scroll units (120 per notch). Positive y = scroll up, positive x = right. */
    fun scroll(dxPx: Float, dyPx: Float): Pair<Int, Int> {
        val k = SCROLL_UNITS_PER_DP * settings.scrollSpeed
        // Natural: fingers up -> content up -> view scrolls down (negative).
        val sign = if (settings.naturalScroll) 1f else -1f
        val ux = -sign * (dxPx / density) * k
        val uy = sign * (dyPx / density) * k
        return take(ux + scrollRestX, uy + scrollRestY) { rx, ry ->
            scrollRestX = rx
            scrollRestY = ry
        }
    }

    private inline fun take(x: Float, y: Float, keepRest: (Float, Float) -> Unit): Pair<Int, Int> {
        // Truncate toward zero; the remainder carries to the next event.
        val ix = x.toInt()
        val iy = y.toInt()
        keepRest(x - ix, y - iy)
        return ix to iy
    }

    companion object {
        /** PC pixels per dp of finger movement at base speed. */
        const val BASE_GAIN = 2.0f
        const val SLOW_SPEED = 0.15f
        const val MAX_BOOST_SPEED = 2.0f
        /** 40 dp of finger travel = one wheel notch at scroll speed 1. */
        const val SCROLL_UNITS_PER_DP = 3.0f
    }
}
