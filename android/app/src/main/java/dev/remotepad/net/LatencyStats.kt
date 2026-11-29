package dev.remotepad.net

import kotlin.math.abs

/** Round-trip times (ms) summed up for the latency screen. */
data class LatencyStats(
    /** Typical round trip. */
    val median: Double,
    /** 1 in 20 round trips is slower than this: the spikes you feel. */
    val p95: Double,
    /** Average change between one round trip and the next. */
    val jitter: Double,
    val worst: Double,
) {
    companion object {
        fun of(samples: List<Double>): LatencyStats? {
            if (samples.isEmpty()) return null
            val sorted = samples.sorted()
            fun pct(p: Double) = sorted[((sorted.size - 1) * p).toInt()]
            val jitter = if (samples.size < 2) 0.0 else samples.zipWithNext { a, b -> abs(b - a) }.average()
            return LatencyStats(pct(0.5), pct(0.95), jitter, sorted.last())
        }
    }
}
