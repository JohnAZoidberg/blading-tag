package app.bladingtag

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class CyclingTest {
    private val sensor = Cycling(2000)
    private val second = 1_000_000_000L

    @Test fun bothCountersAndClocksWrap() {
        val first = sensor.read(0, byteArrayOf(3, -1,-1,-1,-1, 0,-4, -1,-1, 0,-4))!!
        assertNull(first.kmh)
        assertNull(first.rpm)
        val next = sensor.read(second, byteArrayOf(3, 1,0,0,0, 0,0, 0,0, 0,0))!!
        assertEquals(14.4, next.kmh!!, 0.001)
        assertEquals(60.0, next.rpm!!, 0.001)
    }

    @Test fun repeatedEventsStopAndLongGapsRebaseline() {
        val packet = byteArrayOf(2, 1,0, 0,4)
        sensor.read(0, byteArrayOf(2, 0,0, 0,0))
        assertEquals(60.0, sensor.read(second, packet)!!.rpm)
        assertEquals(60.0, sensor.read(second * 2, packet)!!.rpm)
        assertEquals(0.0, sensor.read(second * 6, packet)!!.rpm)
        assertNull(sensor.read(second * 70, byteArrayOf(2, 2,0, 0,8))!!.rpm)
    }

    @Test fun recordedTimelineReadsCyclingWithoutTagsOrMetadata() {
        val dir = Files.createTempDirectory("ride").toFile()
        try {
            val log = CyclingLog(dir.resolve("cycling.csv"))
            fun record(t: Long, packet: ByteArray) {
                log.append(t * second, packet, sensor.read(t * second, packet))
            }
            record(10, byteArrayOf(2, 0,0, 0,0))
            record(11, byteArrayOf(2, 1,0, 0,4))
            record(17, byteArrayOf(2, 1,0, 0,4))
            record(18, byteArrayOf(1, 0,0,0,0, 0,0))
            record(19, byteArrayOf(1, 1,0,0,0, 0,4))
            log.close()
            val ride = RecordedSession(Sessions.Summary(dir, null, null, 0, emptySet(), 0, null, false, true))
            assertEquals(1L, ride.crank.turns)
            assertEquals(1.0, ride.crank.seconds, 0.001)
            val missing = Float.NaN
            assertArrayEquals(floatArrayOf(0f, 1f, 6f, 7f, 8f, 9f), ride.cycling.t, 0.00001f)
            assertArrayEquals(floatArrayOf(missing, 60f, missing, 0f, missing, missing), ride.cycling.channels[1], 0f)
            assertEquals(7.2f, ride.cycling.channels[0].last(), 0.001f)
            assertEquals(9f, ride.end, 0.00001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun crankStatsWeightByTimeAndHandleWrapStopsAndResets() {
        val stats = CrankStats()
        stats.observe(65535, Float.NaN)
        stats.observe(0, 30f)
        stats.observe(0, 30f)
        stats.observe(0, 0f)
        stats.observe(2, 120f)
        stats.observe(3, Float.NaN)
        stats.observe(0, Float.NaN)
        assertEquals(4L, stats.turns)
        assertEquals(3.0, stats.seconds, 0.001)
        assertEquals(60f, stats.average, 0.001f)
        assertEquals(30f, stats.median, 0.001f)
        assertEquals(120f, stats.peak, 0.001f)
    }

    @Test fun malformedPacketsPreserveBaselineAndRawData() {
        sensor.read(0, byteArrayOf(1, 0,0,0,0, 0,0))
        val bad = byteArrayOf(1, -1)
        assertNull(sensor.read(second, bad))
        val r = sensor.read(second * 2, byteArrayOf(1, 2,0,0,0, 0,8))!!
        assertEquals(7.2, r.kmh!!, 0.001)
        assertNull(r.rpm)
        val file = Files.createTempFile("cycling", ".csv").toFile()
        val log = CyclingLog(file)
        log.append(second, bad, null)
        log.close()
        assertEquals("1000000000,,,,,,,01ff", file.readLines().last())
        file.delete()
    }
}
