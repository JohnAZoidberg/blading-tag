package app.bladingtag

import android.content.Context
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import kotlin.math.roundToInt

/** Recording details, including session totals and live plots. */
class LivePanel(context: Context, private val summary: LiveStats? = null) : LinearLayout(context) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val colors = PlotView.palette(context)
    private val stats = TableLayout(context).apply {
        setColumnStretchable(0, true)
        setColumnShrinkable(0, true)
    }
    private val peakHeartRate = stat("Highest heart rate", "bpm")
    private val peakSpeed = stat("Highest speed", "km/h")
    private val peakElevation = stat("Highest elevation", "m")
    private val ascent = stat("Ascent", "m")
    private val descent = stat("Descent", "m")
    private val distancePerCycle = stat("", "m")
    private val elevationTrend = PlotView(context).apply {
        title = "Elevation, m"; minSpan = 20f; emptyText = "waiting for elevation…"
        fitRange = true
        xLabel = ::clock
    }
    private val rateTrend = PlotView(context).apply {
        minSpan = 20f; emptyText = "no repetitive motion yet"
        xLabel = ::clock
    }
    private val speedTrend = PlotView(context).apply {
        title = "Speed, km/h"; minSpan = 10f; emptyText = "no GPS speed yet"
        xLabel = ::clock
    }
    private val heartRateTrend = PlotView(context).apply {
        title = "Heart rate, bpm"; minSpan = 100f; emptyText = "waiting for heart rate…"
        xLabel = ::clock
    }
    private var mapRecording: RecorderService.Recording? = null
    private var routeMap: SessionStreetMap? = null
    private var routeSize = 0

    fun clearRouteMap() {
        routeMap?.let {
            it.close()
            removeView(it)
        }
        routeMap = null
        mapRecording = null
        routeSize = 0
    }

    private fun updateRouteMap(rec: RecorderService.Recording) {
        if (mapRecording !== rec) clearRouteMap()
        if (rec.route.size == routeSize) return
        routeSize = rec.route.size
        val map = routeMap
        if (map != null) {
            map.updateRoute()
        } else {
            mapRecording = rec
            routeMap = SessionStreetMap(context, rec.route, live = true).also {
                addView(it, 1, LayoutParams(LayoutParams.MATCH_PARENT, dp(240)).apply { topMargin = dp(8) })
                it.load()
            }
        }
    }

    private val scopeBox = LinearLayout(context).apply { orientation = VERTICAL }
    private var scopeLinks: List<TagLink> = emptyList()
    private val scopes = ArrayList<PlotView>()
    /** Tap a motion plot to switch between gyro and accel. */
    private var showAccel = false

    init {
        orientation = VERTICAL
        addView(stats)
        for (plot in listOf(heartRateTrend, speedTrend, rateTrend, elevationTrend)) {
            addView(plot, LayoutParams(LayoutParams.MATCH_PARENT, dp(120)).apply { topMargin = dp(8) })
        }
        addView(scopeBox)
    }

    fun update(rec: RecorderService.Recording, detailsVisible: Boolean) {
        summary?.update(rec)
        if (mapRecording != null && mapRecording !== rec) clearRouteMap()
        if (!detailsVisible) return
        updateRouteMap(rec)

        val hasGps = rec.gps != null
        val hasHrm = rec.heartRateLink != null
        val hasTags = rec.links.isNotEmpty()
        val tr = rec.trend
        showTotals(tr, hasGps, hasHrm)

        val unit = RateUnit.of(rec.meta.activity)
        val kmh = tr.lastSpeedKmh
        val metres = if (kmh >= MIN_PER_CYCLE_KMH) unit.distancePer(kmh, tr.lastCyclesPerMin) else Float.NaN
        distancePerCycle.label.text = "Distance per ${unit.one}"
        distancePerCycle.show(hasGps && hasTags, metres, if (unit.perCycle == 1) 2 else 1)

        val now = (SystemClock.elapsedRealtimeNanos() - rec.startElapsedNs) / 1e9f
        val end = maxOf(now, 1f)
        val start = maxOf(0f, end - 15 * 60)
        val first = tr.firstAtOrAfter(start)
        val t = tr.t.copyOfRange(first, tr.size)
        fun plot(view: PlotView, enabled: Boolean, label: String, color: Int, values: FloatArray, scale: Int = 1) {
            view.visibility = if (enabled) VISIBLE else GONE
            if (enabled) {
                val y = FloatArray(t.size) { values[first + it] * scale }
                view.set(t, listOf(PlotView.Series(label, color, y)), start, end)
            }
        }

        rateTrend.title = unit.title
        plot(rateTrend, hasTags, unit.rate, colors[0], tr.cyclesPerMin, unit.perCycle)
        plot(speedTrend, hasGps, "km/h", colors[1], tr.speedKmh)
        if (rec.secondHeartRateLink == null) {
            plot(heartRateTrend, hasHrm, "bpm", colors[2], tr.heartRateBpm)
        } else {
            heartRateTrend.visibility = VISIBLE
            heartRateTrend.set(t, listOf(
                PlotView.Series("Primary", colors[2], tr.heartRateBpm.copyOfRange(first, tr.size)),
                PlotView.Series("Second", colors[1], tr.secondBpm.copyOfRange(first, tr.size)),
            ), start, end)
        }
        plot(elevationTrend, hasGps, "m", colors[0], tr.elevationM)

        if (rec.links != scopeLinks) {
            scopeLinks = rec.links
            scopeBox.removeAllViews()
            scopes.clear()
            for (l in rec.links) {
                val p = PlotView(context).apply {
                    fromZero = false
                    xLabel = { if (it == 0f) "now" else "%.0f s".format(it) }
                    setOnClickListener { showAccel = !showAccel; animate(rec) }
                }
                scopes.add(p)
                scopeBox.addView(p, LayoutParams(LayoutParams.MATCH_PARENT, dp(120)).apply { topMargin = dp(12) })
            }
        }
    }

    private fun showTotals(tr: Trend, hasGps: Boolean, hasHrm: Boolean) {
        peakHeartRate.show(hasHrm, tr.peakHeartRateBpm, 0)
        peakSpeed.show(hasGps, tr.peakSpeedKmh, 1)
        peakElevation.show(hasGps, tr.elevation.peakM, 0)
        ascent.show(hasGps, tr.elevation.ascentM, 0)
        descent.show(hasGps, tr.elevation.descentM, 0)
        stats.visibility = if (hasGps || hasHrm) VISIBLE else GONE

    }

    internal fun showRecorded(data: RecordedSession, distanceM: Double?) {
        val hasGps = data.gps.t.isNotEmpty()
        val hasHrm = data.heartRate.t.isNotEmpty()
        showTotals(data.totals, hasGps, hasHrm)
        fun section(title: String) {
            val top = if (stats.childCount == 0) 0 else dp(12)
            stats.addView(TextView(context).apply {
                text = title
                typeface = Typeface.DEFAULT_BOLD
                textSize = 16f
                isAccessibilityHeading = true
                setPaddingRelative(0, top, 0, dp(3))
            })
        }

        stats.removeAllViews()
        section("Overview")
        stat("Duration", "").showText(clock(data.duration), true)
        distanceM?.let { stat("Distance", "km").show(true, (it / 1000).toFloat(), 2) }
        stats.addView(peakSpeed)
        stats.addView(peakHeartRate)
        stats.addView(distancePerCycle)

        if (hasGps) {
            section("Elevation")
            stats.addView(peakElevation)
            stats.addView(ascent)
            stats.addView(descent)
        }

        val crank = data.crank
        if (crank.turns > 0) {
            section("Pedaling")
            stat("Crank revolutions", "").showText(crank.turns.toString(), true)
        }
        if (crank.seconds > 0) {
            stat("Pedaling time", "").showText(clock(crank.seconds.toFloat()), true)
            stat("Average cadence", "rpm").show(true, crank.average, 1)
            stat("Median cadence", "rpm").show(true, crank.median, 1)
            stat("Peak cadence", "rpm").show(true, crank.peak, 1)
        }
        stats.visibility = VISIBLE
        distancePerCycle.label.text = "Average distance per ${data.unit.one}"
        distancePerCycle.show(data.distancePerCycle.isFinite(), data.distancePerCycle,
            if (data.unit.perCycle == 1) 2 else 1)

        listOf(heartRateTrend, speedTrend, rateTrend, elevationTrend).forEach { it.visibility = GONE }
        data.review?.takeUnless { it == RideReview() }?.let { review ->
            section("Ride review")
            review.legs?.let { stat("Leg fatigue", "/10").showText(it.toString(), true) }
            review.breathing?.let { stat("Breathing difficulty", "/10").showText(it.toString(), true) }
            review.recovery?.let { stat("Morning recovery", "/10").showText(it.toString(), true) }
            review.fluidMl?.let { stat("Drinks", "mL").showText(it.toString(), true) }
            review.temperatureC?.let { stat("Temperature", "°C").show(true, it.toFloat(), 1) }
            for ((title, value) in listOf("Food before" to review.before, "Food during" to review.during,
                                         "Comments" to review.comments)) {
                if (value.isNotEmpty()) scopeBox.addView(TextView(context).apply {
                    text = "$title · $value"
                    textSize = 16f
                    setPadding(0, dp(4), 0, dp(4))
                })
            }
        }
        if (data.laps.isNotEmpty()) showLaps(data.laps)
        scopeBox.addView(RecordedTimeline(context, data))

        for ((name, trace) in data.motion) {
            if (trace.t.isEmpty()) continue
            val plot = PlotView(context).apply {
                fromZero = false
                xLabel = ::clock
            }
            var accel = false
            fun updateAxes() {
                plot.title = if (accel) "$name accel g" else "$name gyro °/s"
                plot.minSpan = if (accel) 2f else 100f
                val base = if (accel) 0 else 3
                plot.zoomable = true
                plot.set(trace.t, listOf("x", "y", "z").mapIndexed { i, axis ->
                    PlotView.Series(axis, colors[i], trace.channels[base + i])
                }, 0f, data.end)
            }
            updateAxes()
            plot.setOnClickListener { accel = !accel; updateAxes() }
            scopeBox.addView(plot, LayoutParams(LayoutParams.MATCH_PARENT, dp(120)).apply { topMargin = dp(12) })
        }
    }

    private fun showLaps(rows: List<RecordedSession.LapRow>) {
        scopeBox.addView(TextView(context).apply {
            text = "Automatic laps · ${rows.size}"
            isAccessibilityHeading = true
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
            setPadding(0, dp(16), 0, dp(6))
        })
        val table = TableLayout(context).apply { isStretchAllColumns = true }
        fun row(vararg cells: String, header: Boolean = false) {
            val line = TableRow(context)
            if (table.childCount % 2 == 0) line.setBackgroundColor(context.getColor(R.color.panel))
            for ((index, cell) in cells.withIndex()) line.addView(TextView(context).apply {
                text = cell
                textSize = 15f
                fontFeatureSettings = "tnum"
                gravity = if (index == 0) Gravity.START else Gravity.END
                if (header) typeface = Typeface.DEFAULT_BOLD
                if (header || index == 0) setTextColor(context.getColor(R.color.accent))
                setPadding(dp(3), dp(7), dp(3), dp(7))
            })
            table.addView(line)
        }
        row("Lap", "Time", "m", "min/km", "bpm", header = true)
        for ((index, r) in rows.withIndex()) {
            val lap = r.lap
            val hr = r.bpm?.let { it.roundToInt().toString() + if (r.hrCoverage < 0.5) "*" else "" } ?: "—"
            row((index + 1).toString(), clock(lap.seconds.roundToInt().toFloat()), lap.metres.roundToInt().toString(),
                clock((lap.seconds * 1000 / lap.metres).roundToInt().toFloat()), hr)
        }
        scopeBox.addView(table)
        scopeBox.addView(TextView(context).apply {
            val mean = (rows.sumOf { it.lap.metres } / rows.size).roundToInt()
            text = "Average $mean m per lap. Times include pauses." +
                if (rows.any { it.bpm != null && it.hrCoverage < 0.5 }) "\n* Heart rate available for less than half the lap." else ""
            setTextColor(context.getColor(R.color.muted))
            setPadding(0, dp(6), 0, dp(6))
        })
    }

    private fun stat(caption: String, unit: String) = StatRow(caption, unit).also { stats.addView(it) }

    private inner class StatRow(caption: String, unit: String) : TableRow(this@LivePanel.context) {
        val label = cell(caption).apply { setPaddingRelative(0, 0, dp(12), 0) }
        private val value = cell("").apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            fontFeatureSettings = "tnum"
        }

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(label)
            addView(value)
            addView(cell(unit).apply {
                alpha = 0.75f
                setPaddingRelative(dp(8), 0, 0, 0)
            })
        }

        private fun cell(content: String) = TextView(context).apply {
            text = content
            textSize = 16f
        }

        fun show(enabled: Boolean, number: Float, decimals: Int) {
            showText(if (enabled) formatLiveValue(number, decimals) else "", enabled)
        }

        fun showText(formatted: String, enabled: Boolean) {
            visibility = if (enabled) VISIBLE else GONE
            if (enabled && value.text != formatted) value.text = formatted
        }
    }

    private fun scopeTitle(l: TagLink): String {
        val name = if (l.address == SimulatedTag.ADDRESS) "Simulated" else
            l.status?.let { Protocol.positionLabel(Protocol.positionName(it.position)) }
                ?.takeIf { it.isNotBlank() } ?: l.address.takeLast(5)
        val what = if (showAccel) "accel g" else "gyro °/s"
        val c = l.cadence
        val rep = if (c == null) "" else " · repetitive %.0f%%".format(100 * c.strength.coerceIn(0f, 1f))
        return "$name $what$rep"
    }

    /** Redraw the motion plots from the tags' newest samples. */
    fun animate(rec: RecorderService.Recording) {
        if (rec.links != scopeLinks) return
        for ((i, l) in rec.links.withIndex()) {
            val w = l.live.window(SCOPE_S)
            val p = scopes[i]
            p.minSpan = if (showAccel) 2f else 100f
            val base = if (showAccel) 0 else 3
            val series = listOf("x", "y", "z").mapIndexed { a, name ->
                PlotView.Series(name, colors[a], w.ch[base + a])
            }
            p.title = scopeTitle(l)
            p.set(w.t, series, -SCOPE_S, 0f)
        }
    }

    companion object {
        const val SCOPE_S = 10f
        const val MIN_PER_CYCLE_KMH = 3f

        /** Elapsed recording time on the trend axis. */
        fun clock(s: Float): String {
            val seconds = s.toInt()
            return if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60)
                else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
}
