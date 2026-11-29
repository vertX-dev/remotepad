package dev.remotepad.layout

import kotlin.math.abs

/**
 * Gyro aiming maths. The phone's gyroscope reports rotation speed (rad/s)
 * around the device's own axes; [toScreen] turns that into the screen's axes
 * for the current rotation, and [GyroMapper] turns it into aim.
 */
object GyroMath {
    /**
     * Device-axis rates → screen-axis rates (x right, y up, z towards you)
     * for a screen rotated by [rotation] quarter turns (Surface.ROTATION_*).
     */
    fun toScreen(x: Float, y: Float, z: Float, rotation: Int): Triple<Float, Float, Float> = when (rotation and 3) {
        1 -> Triple(-y, x, z)
        2 -> Triple(-x, -y, z)
        3 -> Triple(y, -x, z)
        else -> Triple(x, y, z)
    }
}

/**
 * Turns screen-axis rotation rates into aim:
 * - turning the phone right (or tilting it clockwise in roll mode) aims right
 * - tilting its top edge towards you aims up
 */
class GyroMapper {
    private var restX = 0f
    private var restY = 0f

    /** Rates → (aim right, aim up) in rad/s, with a small dead zone against sensor noise. */
    fun aim(sx: Float, sy: Float, sz: Float, c: Control): Pair<Float, Float> {
        var right = if (c.gyroRoll) -sz else sy
        var up = sx
        if (abs(right) < NOISE) right = 0f
        if (abs(up) < NOISE) up = 0f
        if (c.gyroInvertX) right = -right
        if (c.gyroInvertY) up = -up
        return right to up
    }

    /** Mouse pixels for one sensor sample of [dtSeconds]. Keeps fractions between samples. */
    fun mouse(right: Float, up: Float, dtSeconds: Float, speed: Float): Pair<Int, Int> {
        val k = MOUSE_PX_PER_RAD * speed * dtSeconds
        val fx = right * k + restX
        val fy = -up * k + restY // screen y grows downward
        val ix = fx.toInt()
        val iy = fy.toInt()
        restX = fx - ix
        restY = fy - iy
        return ix to iy
    }

    /** Stick deflection (-1..1, +y up): turning faster pushes the stick further. */
    fun stick(right: Float, up: Float, speed: Float): Pair<Float, Float> =
        (right * STICK_GAIN * speed).coerceIn(-1f, 1f) to (up * STICK_GAIN * speed).coerceIn(-1f, 1f)

    companion object {
        /** About 17 px per degree at speed 1. */
        const val MOUSE_PX_PER_RAD = 1000f
        /** Full stick at ~1.7 rad/s (~95°/s). */
        const val STICK_GAIN = 0.6f
        const val NOISE = 0.02f
    }
}
