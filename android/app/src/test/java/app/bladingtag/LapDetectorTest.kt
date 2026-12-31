package app.bladingtag

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class LapDetectorTest {
    @get:Rule val folder = TemporaryFolder()
    private val detector = LapDetector()
    private val alerts = mutableListOf<Int>()
    private var distance = 0.0
    private var now = 0.0

    private fun travel(seconds: Int, speed: Double = 3.0, reverse: Boolean = false, shuttle: Boolean = false) {
        repeat(seconds) {
            val angle = distance * 2 * PI / 240 * if (reverse) -1 else 1
            val radius = 240 / (2 * PI * 111320)
            val lat = if (shuttle) 0.0 else radius * sin(angle)
            if (detector.observe(now, lat, radius * cos(angle), speed, 4.0, 0.3)) alerts.add(detector.laps.size)
            distance += speed
            now++
        }
    }

    @Test fun confirmsOnceThenIncludesSlowerLapsAndRest() {
        travel(160)
        assertTrue(detector.laps.isEmpty())
        travel(1)
        assertEquals(listOf(2), alerts)
        assertEquals(0.0, detector.currentSeconds(160.0)!!, 0.01)
        travel(60, 1.5)
        travel(35, 0.0)
        travel(100, 1.5)
        assertEquals(listOf(2, 3), alerts)
        val last = detector.laps.last()
        assertEquals(194.0, last.seconds, 0.1)
        assertEquals(240.0, last.metres, 2.0)
    }

    @Test fun gapPreservesLapsButRequiresNewEvidence() {
        travel(170, reverse = true)
        assertEquals(2, detector.laps.size)
        now += 10
        assertNull(detector.currentSeconds(now))
        travel(120, reverse = true)
        assertEquals(2, detector.laps.size)
        travel(50, reverse = true)
        assertEquals(listOf(2, 4), alerts)
        assertTrue(detector.laps[2].startS >= 180)
    }

    @Test fun badFixBreaksPartialLaps() {
        travel(125)
        assertFalse(detector.observe(now++, 0.0, 0.0, 3.0, 50.0, 0.5))
        travel(125)
        assertFalse(detector.observe(now++, 0.0, 0.0, Double.NaN, 5.0, 0.5))
        travel(125)
        assertTrue(detector.laps.isEmpty())
    }

    @Test fun noLapsForShuttlesOrReversedLoop() {
        travel(500, shuttle = true)
        assertTrue(detector.laps.isEmpty())
        now += 10
        distance = 0.0
        travel(80)
        travel(81, reverse = true)
        assertTrue(detector.laps.isEmpty())
    }

    @Test fun supportsSkatingSpeeds() {
        travel(92, 8.0)
        assertEquals(listOf(2, 3), alerts)
        assertEquals(30.0, detector.laps.last().seconds, 0.1)
        assertNotNull(LapDetector.forActivity(ActivityKind.SKATING))
        assertNotNull(LapDetector.forActivity(ActivityKind.WALKING))
        assertNull(LapDetector.forActivity(ActivityKind.CYCLING))
        assertNull(LapDetector.forActivity(ActivityKind.UNKNOWN))
    }

    @Test fun savedLapsMatchLiveAndWeightOnlyFreshHeartRateWithContact() {
        val dir = folder.newFolder()
        val gps = GpsLog(File(dir, "gps.csv"))
        val startNs = 100_000_000_000L
        repeat(161) { i ->
            val angle = 2 * PI * i / 80
            val radius = 240 / (2 * PI * 111320)
            val lat = radius * sin(angle)
            val lon = radius * cos(angle)
            detector.observe(i.toDouble(), lat, lon, 3.0, 4.0, null)
            gps.append(GpsLog.Fix(startNs + i * 1_000_000_000L, 0, lat, lon, null, 3f, null, 4f, null))
        }
        gps.close()
        File(dir, "heartrate.csv").writeText("""
            elapsed_ns,bpm,contact_supported,contact_detected
            178000000000,120,true,true
            181000000000,180,true,false
            195000000000,150,true,true
        """.trimIndent())
        val json = SessionJson(startNs, startNs + 161_000_000_000L, emptyList(), "", ActivityKind.WALKING)
        val saved = RecordedSession(Sessions.Summary(dir, json, 161L, 0L, emptySet(), 161, 480.0, true))
        assertEquals(2, saved.laps.size)
        assertEquals(detector.laps, saved.laps.map { it.lap })
        assertEquals(120.0, saved.laps[0].bpm!!, 0.01)
        assertEquals(145.0, saved.laps[1].bpm!!, 0.01)
        assertEquals(6.0 / 80, saved.laps[1].hrCoverage, 1e-5)
    }
}
