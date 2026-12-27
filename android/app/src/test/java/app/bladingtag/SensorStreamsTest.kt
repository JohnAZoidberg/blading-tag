package app.bladingtag

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SensorStreamsTest {
    @Test fun twoLinksRequireDistinctPinnedAddresses() {
        assertTrue(sensorAddresses(false, "A", "B").isEmpty())
        assertEquals(listOf(null), sensorAddresses(true, null, "B"))
        assertEquals(listOf("A"), sensorAddresses(true, "A", "a"))
        assertEquals(listOf("A"), sensorAddresses(true, "A", null))
        assertEquals(listOf("B", "A"), sensorAddresses(true, "B", "A"))
    }

    @Test fun independentFilesAndClocksSurviveReplayAndEdits() {
        val dir = Files.createTempDirectory("four-sensors").toFile()
        try {
            val meta = SessionMeta("test", 0, 0, emptyList()).apply {
                heartRateEnabled = true
                heartRate = HeartRateMeta("A", "Strap")
                secondHeartRate = HeartRateMeta("B", "Watch")
                cyclingAddress = "C"
                wheelAddress = "D"
                wheelMm = 2000
            }
            writeSessionJson(dir, meta)
            val logs = SensorLogs(dir, 2, 2)
            val crank = Cycling(2000)
            val wheel = Cycling(2000)
            repeat(2) { i ->
                val ns = i * 1_000_000_000L
                logs.hearts[0].append(ns, byteArrayOf(0, 110))
                logs.hearts[1].append(ns + 250_000_000L, byteArrayOf(if (i == 0) 4 else 6, 125))
                val c = byteArrayOf(2, i.toByte(), 0, 0, (4*i).toByte())
                val w = byteArrayOf(1, (2*i).toByte(), 0, 0, 0, 0, (4*i).toByte())
                logs.bikes[0].append(ns, c, Cycling.Role.CRANK.select(crank.read(ns, c)))
                logs.bikes[1].append(ns + 500_000_000L, w, Cycling.Role.WHEEL.select(wheel.read(ns, w)))
            }
            logs.flush()
            logs.close()
            SessionJson.edit(dir, "ride", emptyMap())
            val json = JSONObject(dir.resolve("session.json").readText())
            assertEquals(SECOND_HR_FILE, json.getJSONObject("heart_rate_secondary").getString("file"))
            assertEquals("D", json.getJSONObject("cycling_wheel").getString("address"))
            val ride = RecordedSession(Sessions.Summary(dir, SessionJson.read(dir), null, 0, emptySet(), 0, null, true, true))
            assertEquals("Watch", ride.secondHrmName)
            assertEquals(110f, ride.totals.peakHeartRateBpm, 0f)
            assertArrayEquals(floatArrayOf(Float.NaN, 125f), ride.secondHeartRate.channels[0], 0f)
            assertEquals(1.25f, ride.secondHeartRate.t.last(), 0f)
            assertEquals(1.5f, ride.end, 0f)
            assertEquals(60f, ride.cycling.channels[1].last(), 0f)
            assertEquals(14.4f, ride.wheel.channels[0].last(), .001f)
            assertEquals(1L, ride.crank.turns)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun wrongModesCannotReplaceTheOtherSensor() {
        val e = Cycling.Event(2, 1024)
        val r = Cycling.Reading(e, e, 20.0, 80.0)
        assertEquals(r, Cycling.Role.SINGLE.select(r))
        assertNull(Cycling.Role.WHEEL.select(Cycling.Role.CRANK.select(r)))
        assertNull(Cycling.Role.CRANK.select(Cycling.Role.WHEEL.select(r)))
    }

    @Test fun secondaryGapsStayIndependentWhenTrendGrows() {
        val trend = Trend()
        repeat(1200) { i ->
            trend.add(i.toFloat(), 0f, 0f, 100f, secondHeartRate = if (i == 5) Float.NaN else 90f)
        }
        assertTrue(trend.secondBpm[5].isNaN())
        assertEquals(100f, trend.heartRateBpm[5], 0f)
        assertEquals(90f, trend.secondBpm[1199], 0f)
    }
}
