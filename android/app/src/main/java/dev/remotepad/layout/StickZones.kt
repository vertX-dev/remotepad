package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Direction of ([x], [y]) in degrees 0..360: 0 = right, 90 = up (+y = up). */
fun angleOf(x: Float, y: Float): Float =
    (Math.toDegrees(atan2(y, x).toDouble()).toFloat() + 360f) % 360f

/** Smallest difference between two angles, 0..180. */
fun angleDiff(a: Float, b: Float): Float = abs((a - b + 540f) % 360f - 180f)

/** Where a lock point is, as stick deflection (+y = up). */
fun LockPoint.position(): Pair<Float, Float> {
    val r = Math.toRadians(angle.toDouble())
    return (cos(r) * distance).toFloat() to (sin(r) * distance).toFloat()
}

/** The lock point ([x], [y]) is within reach of, nearest first; null if none. */
fun findLock(x: Float, y: Float, locks: List<LockPoint>): LockPoint? =
    locks
        .map { it to it.position().let { (lx, ly) -> hypot(x - lx, y - ly) } }
        .filter { (lock, dist) -> dist <= lock.radius }
        .minByOrNull { it.second }
        ?.first

/**
 * Which keys a custom stick holds. Remembers the active zones so they don't
 * flicker: an active zone stays active until the stick moves [STICKY_DEG]
 * past its edge (or [STICKY_DIST] past its distance range).
 */
class ZoneTracker {
    private var active: Set<Int> = emptySet()

    fun update(x: Float, y: Float, zones: List<StickZone>): Set<Int> {
        val d = hypot(x, y)
        if (d < 0.02f) {
            active = emptySet()
            return emptySet()
        }
        val angle = angleOf(x, y)
        active = zones.indices.filter { i ->
            val z = zones[i]
            val sticky = i in active
            val extraDeg = if (sticky) STICKY_DEG else 0f
            val extraDist = if (sticky) STICKY_DIST else 0f
            d >= z.minDist - extraDist &&
                d <= z.maxDist + extraDist + 0.001f &&
                (z.width >= 360f || angleDiff(angle, z.angle) <= z.width / 2f + extraDeg)
        }.toSet()
        return active.flatMap { zones[it].usages }.toSet()
    }

    fun reset() {
        active = emptySet()
    }

    companion object {
        const val STICKY_DEG = 6f
        const val STICKY_DIST = 0.05f
    }
}

/** Ready-made zone sets for custom sticks. */
object StickPresets {
    private fun key(c: Char) = Keys.A + (c - 'A')

    /** Evenly spaced zones, first one pointing up, going clockwise. */
    private fun ring(width: Float, vararg usages: List<Int>): List<StickZone> {
        val step = 360f / usages.size
        return usages.mapIndexed { i, u -> StickZone(u, angle = (90f - i * step + 360f) % 360f, width = width) }
    }

    val all: List<Pair<String, () -> List<StickZone>>> = listOf(
        // 135° each: neighbours overlap by 45°, which gives the diagonals.
        "4 (WASD)" to { ring(135f, listOf(key('W')), listOf(key('D')), listOf(key('S')), listOf(key('A'))) },
        "8 (numpad)" to {
            ring(45f, *listOf(0x60, 0x61, 0x5E, 0x5B, 0x5A, 0x59, 0x5C, 0x5F).map { listOf(it) }.toTypedArray())
        },
        "3" to { ring(120f, listOf(Keys.DIGIT_1), listOf(Keys.DIGIT_1 + 1), listOf(Keys.DIGIT_1 + 2)) },
        "2 ↔" to {
            listOf(StickZone(listOf(key('A')), 180f, 180f), StickZone(listOf(key('D')), 0f, 180f))
        },
        "2 ↕" to {
            listOf(StickZone(listOf(key('W')), 90f, 180f), StickZone(listOf(key('S')), 270f, 180f))
        },
        "Walk / run" to {
            // Inner ring walks; pushing to the edge adds Shift (sprint).
            val walk = ring(135f, listOf(key('W')), listOf(key('D')), listOf(key('S')), listOf(key('A')))
                .map { it.copy(maxDist = 0.75f) }
            val run = ring(135f, listOf(Keys.LEFT_SHIFT, key('W')), listOf(Keys.LEFT_SHIFT, key('D')),
                listOf(Keys.LEFT_SHIFT, key('S')), listOf(Keys.LEFT_SHIFT, key('A')))
                .map { it.copy(minDist = 0.75f) }
            walk + run
        },
    )

    fun wasd(): List<StickZone> = all.first().second()

    /** Four overlapping zones (diagonals press two keys), like the WASD preset. */
    fun fourWay(keys: DirKeys): List<StickZone> =
        ring(135f, listOf(keys.up), listOf(keys.right), listOf(keys.down), listOf(keys.left))
}
