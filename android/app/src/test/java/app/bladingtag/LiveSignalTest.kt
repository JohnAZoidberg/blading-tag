package app.bladingtag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class LiveSignalTest {

    /** Stroke-like gyro: a roll pulse in the first 40 % of each cycle, noise, a slow yaw. */
    private fun gyro(t: Double, period: Double, rnd: Random): DoubleArray {
        val phase = (t / period) % 1.0
        val push = if (phase < 0.4) sin(phase / 0.4 * PI) else 0.0
        return doubleArrayOf(
            150 * push * sin(phase / 0.4 * 2 * PI) + rnd.nextDouble(-10.0, 10.0),
            20 * sin(2 * PI * t / period) + rnd.nextDouble(-10.0, 10.0),
            8 * sin(2 * PI * t / 7.3) + rnd.nextDouble(-10.0, 10.0),
        )
    }

    /** Raw IMU6 at [odr] Hz, ±16 g / ±2000 dps, as the tag sends it. */
    private fun feed(live: LiveSignal, seconds: Double, period: Double, odr: Int = 200, t0: Double = 0.0) {
        val rnd = Random(3)
        val n = (seconds * odr).toInt()
        for (i in 0 until n) {
            val t = t0 + i.toDouble() / odr
            val g = gyro(t, period, rnd)
            val raw = intArrayOf(0, 0, 2048,
                (g[0] * 16.384).toInt(), (g[1] * 16.384).toInt(), (g[2] * 16.384).toInt())
            live.add(raw, odr, 16, 2000)
        }
    }

    @Test
    fun cadenceFindsTheStrokePeriod() {
        for (period in listOf(0.9, 1.3, 1.7, 2.4)) {
            val rnd = Random(1)
            val fs = 50f
            val n = (Cadence.WINDOW_S * fs).toInt()
            val g = Array(3) { FloatArray(n) }
            for (i in 0 until n) gyro(i / fs.toDouble(), period, rnd).forEachIndexed { a, v -> g[a][i] = v.toFloat() }
            val c = Cadence.estimate(g[0], g[1], g[2], fs)!!
            assertEquals("period $period", period, c.periodS.toDouble(), period * 0.015)
            assertTrue("strength ${c.strength}", c.valid)
        }
    }

    @Test
    fun noiseIsNotACadence() {
        val rnd = Random(2)
        val n = 400
        val g = Array(3) { FloatArray(n) { rnd.nextFloat() * 200 - 100 } }
        val c = Cadence.estimate(g[0], g[1], g[2], 50f)
        assertTrue(c == null || !c.valid)
    }

    @Test
    fun standingStillIsNotACadence() {
        val rnd = Random(2)
        val g = Array(3) { FloatArray(400) { rnd.nextFloat() * 2 - 1 } }
        val c = Cadence.estimate(g[0], g[1], g[2], 50f)
        assertTrue(c == null || !c.valid)
    }

    /** A 4 s sway with a small 1 s wobble: the only autocorrelation peak is negative. This used to throw. */
    @Test
    fun onlyNegativePeaksIsNotACadence() {
        val fs = 50f
        val n = (Cadence.WINDOW_S * fs).toInt()
        val gx = FloatArray(n) { val t = it / fs; (100 * (sin(2 * PI * t / 4) + 0.3 * sin(2 * PI * t))).toFloat() }
        assertNull(Cadence.estimate(gx, FloatArray(n), FloatArray(n), fs))
    }

    @Test
    fun decimatesTo50HzAndKeepsThirtySeconds() {
        val live = LiveSignal()
        feed(live, 40.0, 1.5)
        assertEquals(50f, live.rateHz)
        val w = live.window(100f)
        assertEquals(LiveSignal.RATE_HZ * LiveSignal.SECONDS, w.size)
        assertEquals(0f, w.t.last())
        assertEquals(1f, w.ch[2].average().toFloat(), 1e-3f)   // az = 1 g
        val c = live.cadence()!!
        assertEquals(1.5, c.periodS.toDouble(), 0.02)
        assertEquals(40f, c.cyclesPerMin, 0.6f)
    }

    @Test
    fun lowRateIsNotDecimated() {
        val live = LiveSignal()
        feed(live, 10.0, 1.5, odr = 25)
        assertEquals(25f, live.rateHz)
        assertNotNull(live.cadence())
    }

    @Test
    fun noCadenceAcrossAGap() {
        val live = LiveSignal()
        feed(live, 10.0, 1.5)
        assertNotNull(live.cadence())
        live.gap()
        live.gap()   // a second gap in a row adds nothing
        assertEquals(1, live.window(30f).ch[3].count { it.isNaN() })
        feed(live, 5.0, 1.5, t0 = 12.0)
        assertNull(live.cadence())
        feed(live, 4.0, 1.5, t0 = 17.0)
        assertNotNull(live.cadence())
    }

    @Test
    fun emptySignal() {
        val live = LiveSignal()
        assertEquals(0, live.window(10f).size)
        assertNull(live.cadence())
        live.gap()
        assertEquals(0, live.window(10f).size)
    }

    @Test
    fun ratePerActivity() {
        // One foot at 40 cycles/min, 18 km/h = 5 m/s.
        val skate = RateUnit.of(ActivityKind.SKATING)
        assertEquals(80f, skate.rate(40f))
        assertEquals("pushes/min", skate.rate)
        assertEquals(3.75f, skate.distancePer(18f, 40f), 1e-4f)   // 5 m/s / (80/60 per s)
        assertEquals(80f, RateUnit.of(ActivityKind.WALKING).rate(40f))
        val bike = RateUnit.of(ActivityKind.CYCLING)
        assertEquals(40f, bike.rate(40f))
        assertEquals("rpm", bike.rate)
        assertEquals(7.5f, bike.distancePer(18f, 40f), 1e-4f)
        assertEquals(40f, RateUnit.of(ActivityKind.UNKNOWN).rate(40f))
    }

    @Test
    fun walkingPaceUsesRecentMeanSpeedAndRoundsToWholeSeconds() {
        val tr = Trend()
        assertNull(formatLivePace(tr))
        tr.add(0f, Float.NaN, 5f)
        assertEquals("12:00", formatLivePace(tr))
        tr.add(1f, Float.NaN, 7f)
        assertEquals("10:00", formatLivePace(tr))
        tr.add(6f, Float.NaN, 9.2f)
        assertEquals("6:31", formatLivePace(tr))
        tr.add(12f, Float.NaN, 9.99f)
        assertEquals("6:00", formatLivePace(tr))
    }

    @Test
    fun walkingPaceResetsAfterPausesAndMissingGps() {
        val tr = Trend()
        for (speed in listOf(0f, 1.7f, Float.NaN, Float.POSITIVE_INFINITY)) {
            tr.add(tr.size.toFloat(), Float.NaN, 9f)
            tr.add(tr.size.toFloat(), Float.NaN, speed)
            assertNull(formatLivePace(tr))
            tr.add(tr.size.toFloat(), Float.NaN, 4.5f)
            assertEquals("13:20", formatLivePace(tr))
        }
    }

    @Test
    fun trendGrows() {
        val tr = Trend()
        assertTrue(tr.lastCyclesPerMin.isNaN())
        for (i in 0 until 5000) tr.add(i.toFloat(), if (i % 2 == 0) Float.NaN else 60f, 20f)
        assertEquals(5000, tr.size)
        assertEquals(60f, tr.lastCyclesPerMin)
        assertEquals(4999f, tr.t[4999])
        assertFalse(tr.cyclesPerMin[4998] == 60f)
    }

    @Test
    fun liveWindowDropsOldRowsWithoutDroppingSessionHighs() {
        val tr = Trend()
        tr.observeSpeed(35f)
        tr.observeHeartRate(180f)
        for (i in 0..1200) tr.add(i.toFloat(), Float.NaN, 10f, 100f, i.toFloat())
        assertEquals(300, tr.firstAtOrAfter(300f))
        assertEquals(301, tr.firstAtOrAfter(300.5f))
        assertEquals(1201, tr.firstAtOrAfter(1201f))
        assertEquals(1200f, tr.lastElevationM)
        assertEquals(35f, tr.peakSpeedKmh)
        assertEquals(180f, tr.peakHeartRateBpm)
    }

    @Test
    fun elevationTotalsCountClimbsAndDescentsSeparately() {
        val totals = ElevationTotals()
        assertTrue(totals.ascentM.isNaN())
        listOf(-10f, -8f, -12f, Float.NaN, -4f, 2f, -6f, -7f).forEach(totals::observe)
        assertEquals(2f, totals.peakM)
        assertEquals(12f, totals.ascentM)
        assertEquals(8f, totals.descentM)
    }

    /**
     * Same answer as `cadence_track` in host/src/bladetag/explore.py on a
     * real recording. Skipped unless LIVE_PARITY_CSV names a file with
     * a "#fs <Hz>" line, lines "gx,gy,gz" (°/s, decimated to about 50 Hz),
     * and "# t_s,period_s,strength" rows from the host. host/live_parity.py
     * writes one from a session folder.
     */
    @Test
    fun matchesHostCadenceTrack() {
        val path = System.getenv("LIVE_PARITY_CSV") ?: return
        val lines = File(path).readLines()
        val samples = lines.filter { !it.startsWith("#") }.map { l -> l.split(",").map { it.toFloat() } }
        val host = lines.filter { it.startsWith("# ") }.map { l -> l.drop(2).split(",").map { it.toFloat() } }
        val fs = lines.first { it.startsWith("#fs ") }.drop(4).toFloat()
        val n = (Cadence.WINDOW_S * fs).toInt()
        var compared = 0
        var agree = 0
        for ((t, period, strength) in host) {
            val i0 = (t * fs).toInt() - n / 2
            if (i0 < 0 || i0 + n > samples.size || strength < Cadence.MIN_STRENGTH) continue
            val g = Array(3) { a -> FloatArray(n) { samples[i0 + it][a] } }
            val c = Cadence.estimate(g[0], g[1], g[2], fs) ?: continue
            compared++
            if (abs(c.periodS / period - 1) < 0.05) agree++
        }
        println("parity: $agree of $compared repetitive windows within 5 %")
        assertTrue(compared > 0)
        assertTrue("$agree of $compared", agree >= 0.9 * compared)
    }
}
