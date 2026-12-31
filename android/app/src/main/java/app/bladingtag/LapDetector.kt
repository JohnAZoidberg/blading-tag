package app.bladingtag

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/** One streaming detector for both GPS callbacks and replaying a saved CSV. */
internal class LapDetector {
    data class Lap(val startS: Double, val endS: Double, val metres: Double) {
        val seconds get() = endS - startS
    }

    private data class Point(val t: Double, val d: Double, val x: Double, val y: Double)
    private class Gate(val origin: Point, val dx: Double, val dy: Double) {
        var last = origin
        var previous: Lap? = null
        var shape: List<Point>? = null

        /** Forward crossing of a short line perpendicular to the original heading. */
        fun crossing(a: Point, b: Point, ux: Double, uy: Double): Point? {
            if (b.d - last.d < MIN_M - 1 || ux * dx + uy * dy < 0.7) return null
            fun side(p: Point) = (p.x - origin.x) * dx + (p.y - origin.y) * dy
            val before = side(a)
            val after = side(b)
            if (before >= 0 || after < -1e-6 || after <= before) return null
            val f = (-before / (after - before)).coerceAtMost(1.0)
            val x = a.x + f * (b.x - a.x)
            val y = a.y + f * (b.y - a.y)
            if (hypot(x - origin.x, y - origin.y) > RADIUS_M) return null
            return Point(a.t + f * (b.t - a.t), a.d + f * (b.d - a.d), x, y)
        }
    }

    private val completed = mutableListOf<Lap>()
    val laps: List<Lap> get() = completed
    private val gates = ArrayDeque<Gate>()
    private val path = ArrayDeque<Point>()
    private var active: Gate? = null
    private var lastFix: Point? = null
    private var lastSpeed = 0.0
    private var lat0 = 0.0
    private var lon0 = 0.0
    private var eastScale = 0.0

    fun currentSeconds(now: Double): Double? {
        val fix = lastFix ?: return null
        val start = active?.last?.t ?: return null
        return (now - start).takeIf { now - fix.t <= GAP_S }
    }

    private fun reset() {
        active = null
        gates.clear()
        path.clear()
        lastFix = null
    }

    /** True once when two matching laps are confirmed together, then once per lap. */
    fun observe(t: Double, lat: Double, lon: Double, speed: Double, accuracy: Double?, speedAccuracy: Double?): Boolean {
        if (!t.isFinite() || t < 0 || lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
            speed !in 0.0..MAX_SPEED || accuracy == null || accuracy !in 0.0..20.0 ||
            (speedAccuracy != null && speedAccuracy !in 0.0..1.5)) {
            reset()
            return false
        }
        lastFix?.let { if (t <= it.t || t - it.t > GAP_S) reset() }
        val a = lastFix
        if (a == null) {
            if (speed < 0.5) return false
            lat0 = lat
            lon0 = lon
            eastScale = 111320 * cos(Math.toRadians(lat))
        }
        val d = if (a == null) 0.0 else a.d + (speed + lastSpeed) / 2 * (t - a.t)
        val b = Point(t, d, (lon - lon0) * eastScale, (lat - lat0) * 111320)
        lastFix = b
        lastSpeed = speed
        // Retain spatial samples rather than filling memory during pauses.
        while (path.isNotEmpty() && d - path.first().d > MAX_M + 50) path.removeFirst()
        if (path.isEmpty() || d - path.last().d >= 2) path.addLast(b)
        val locked = active
        if (locked != null && d - locked.last.d > laps.last().metres * 1.15 + 20) {
            gates.clear()
            active = null
        }
        if (a == null || speed < 0.5) return false
        val back = path.lastOrNull { d - it.d >= 10 } ?: return false
        val length = hypot(b.x - back.x, b.y - back.y)
        if (length < 5) return false
        val ux = (b.x - back.x) / length
        val uy = (b.y - back.y) / length
        // Try several possible start lines so the athlete can approach the track
        // from elsewhere. After confirmation only the chosen line is checked.
        if (active == null) {
            while (gates.isNotEmpty() && d - gates.first().origin.d > 2 * MAX_M) gates.removeFirst()
            if (gates.isEmpty() && back.d == 0.0 && length <= 20) gates.addLast(Gate(back, ux, uy))
            if (gates.isEmpty() || d - gates.last().origin.d >= 20) gates.addLast(Gate(b, ux, uy))
        }
        for (gate in gates) {
            val end = gate.crossing(a, b, ux, uy) ?: continue
            val lap = Lap(gate.last.t, end.t, end.d - gate.last.d)
            if (lap.metres !in MIN_M..MAX_M) continue
            val shape = shape(gate.last, end)
            val previous = gate.previous
            val template = gate.shape
            val matches = previous != null && template != null && shape != null &&
                abs(lap.metres - previous.metres) <= previous.metres * 0.12 &&
                shape.indices.sumOf { hypot(shape[it].x - template[it].x, shape[it].y - template[it].y) } <= RADIUS_M * shape.size
            if (matches) {
                if (active == null) {
                    completed.add(previous)
                    gates.clear()
                    gates.addLast(gate)
                    active = gate
                }
                completed.add(lap)
            } else if (active != null) {
                active = null
            }
            gate.last = end
            gate.previous = lap
            gate.shape = shape
            if (matches) return true
        }
        return false
    }

    /** Compare paths at equal fractions of distance, independent of pace.
     * Require enclosed area so a shuttle along one line cannot count as a lap. */
    private fun shape(start: Point, end: Point): List<Point>? {
        val step = (end.d - start.d) / 32
        val points = mutableListOf(start)
        var area = 0.0
        var i = path.indexOfLast { it.d <= start.d }.coerceAtLeast(0)
        for (k in 1..32) {
            val target = start.d + k * step
            while (i < path.lastIndex && path[i].d < target) i++
            val p = if (k == 32) start else path[i]
            val prev = points.last()
            area += (prev.x - start.x) * (p.y - start.y) - (prev.y - start.y) * (p.x - start.x)
            if (k != 32) points.add(p)
        }
        val distance = end.d - start.d
        return points.takeIf { abs(area) >= 0.024 * distance * distance }
    }

    companion object {
        private const val GAP_S = 5.0
        private const val MIN_M = 100.0
        private const val MAX_M = 5000.0
        private const val RADIUS_M = 15.0
        private const val MAX_SPEED = 20.0

        fun forActivity(activity: ActivityKind) = when (activity) {
            ActivityKind.WALKING, ActivityKind.SKATING -> LapDetector()
            else -> null
        }
    }
}
