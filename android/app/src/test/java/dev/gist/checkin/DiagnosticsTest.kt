package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers on the Diagnostics page. */
class DiagnosticsTest {
    @Test
    fun cpuIsTheShareOfEveryCoreAndOfOne() {
        // 500 ms of CPU in a second, on 4 cores: an eighth of the phone, half a core.
        assertEquals(12.5, CpuUse.percent(500, 1000, 4), 0.001)
        assertEquals(50.0, CpuUse.ofOneCore(500, 1000), 0.001)
        // Two cores flat out: more than one core's worth, but never past 100% of the phone.
        assertEquals(200.0, CpuUse.ofOneCore(2000, 1000), 0.001)
        assertEquals(100.0, CpuUse.percent(9000, 1000, 4), 0.001)
        // No time passed (or no cores): nothing to say.
        assertEquals(0.0, CpuUse.percent(10, 0, 4), 0.001)
        assertEquals(0.0, CpuUse.percent(10, 1000, 0), 0.001)
        assertEquals(0.0, CpuUse.ofOneCore(-5, 1000), 0.001)
    }

    @Test
    fun sizesAndDurationsReadPlainly() {
        assertEquals("512 KB", DiagnosticsActivity.mb(512 * 1024L))
        assertEquals("1.5 MB", DiagnosticsActivity.mb(1536 * 1024L))
        assertEquals("42s", DiagnosticsActivity.duration(42_000))
        assertEquals("3m 5s", DiagnosticsActivity.duration(185_000))
        assertEquals("2h 1m", DiagnosticsActivity.duration(7_260_000))
        assertEquals("1d 2h", DiagnosticsActivity.duration(93_600_000))
    }
}
