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
