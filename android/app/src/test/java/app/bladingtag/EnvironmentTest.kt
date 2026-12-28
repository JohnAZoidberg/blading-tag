package app.bladingtag

import org.junit.Assert.*
import org.junit.Test
import kotlin.io.path.createTempDirectory

class EnvironmentTest {
    @Test fun standardAndCompactObjects() {
        val example = byteArrayOf(0x40, 2, 0xc4.toByte(), 9, 3, 0xbf.toByte(), 19)
        assertEquals(EnvironmentReading(25.0, 50.55, null), BTHome.decode(example))
        for (n in example.indices) assertNull(BTHome.decode(example.copyOf(n)))
        for (header in listOf(0x41, 0x20)) {
            assertNull(BTHome.decode(example.copyOf().apply { this[0] = header.toByte() }))
        }
        assertEquals(EnvironmentReading(-2.5, 35.0, 255),
            BTHome.decode(byteArrayOf(0x40, 0, -1, 1, 85, 0x2e, 35, 0x45, -25, -1)))
        assertNull(BTHome.decode(byteArrayOf(0x40, 2, 0, 0, 0x2e, 101)))
        assertNull(BTHome.decode(byteArrayOf(0x40, -1, 2, 0, 0, 3, 0, 0)))
    }

    @Test fun repeatedAdvertisementsAndSplit() {
        val dir = createTempDirectory().toFile()
        try {
            val value = EnvironmentReading(-1.25, 40.0, 255)
            SensorLogs(dir, 0, 0).close()
            assertFalse(dir.resolve("environment.csv").exists())
            for (name in listOf("before", "after")) {
                val session = dir.resolve(name).apply { mkdir() }
                val logs = SensorLogs(session, 0, 0, true)
                val log = logs.environment!!
                log.append(1, value)
                log.append(2, value)
                log.append(3, value.copy(packet = 0))
                log.append(2, value)
                logs.close()
                assertEquals(listOf("elapsed_ns,temperature_c,humidity_pct", "1,-1.25,40.0", "3,-1.25,40.0"),
                    session.resolve("environment.csv").readLines())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
