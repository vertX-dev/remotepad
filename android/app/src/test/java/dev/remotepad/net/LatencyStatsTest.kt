package dev.remotepad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatencyStatsTest {
    @Test
    fun summary() {
        assertNull(LatencyStats.of(emptyList()))
        val s = LatencyStats.of(listOf(10.0, 12.0, 8.0, 11.0, 9.0, 10.0, 60.0, 10.0, 11.0, 9.0))!!
        assertEquals(10.0, s.median, 0.0)
        assertEquals(12.0, s.p95, 0.0) // the 60 ms spike is the worst, beyond the 95th percentile of 10
        assertEquals(60.0, s.worst, 0.0)
        assertEquals((2 + 4 + 3 + 2 + 1 + 50 + 50 + 1 + 2) / 9.0, s.jitter, 1e-9)
    }
}
