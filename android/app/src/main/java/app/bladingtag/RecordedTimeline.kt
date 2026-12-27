package app.bladingtag

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.widget.CheckBox
import android.widget.LinearLayout
import kotlin.math.ceil
import kotlin.math.floor

/** A shared time axis and a fixed, labelled vertical range for each metric. */
internal class RecordedTimeline(context: Context, private val data: RecordedSession) : LinearLayout(context) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    private val colors = (if (dark) listOf("#36c494", "#ff8a53", "#bf9dff", "#65acff", "#ff80af", "#e4ca53")
        else listOf("#087b59", "#af4b13", "#7848b7", "#2768bb", "#bb2260", "#876700")).map(Color::parseColor)
    private val plot = PlotView(context).apply {
        title = "Session timeline"
        independentScales = true
        zoomable = true
        xLabel = { LivePanel.clock(it) }
    }
    private val legend = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        addView(plot, LayoutParams(LayoutParams.MATCH_PARENT, dp(280)).apply { topMargin = dp(8) })
        addView(legend)
        val metrics = mutableListOf<Pair<CheckBox, PlotView.Series>>()

        fun updatePlot() {
            val visible = metrics.filter { it.first.isChecked }.map { it.second }
            plot.emptyText = if (metrics.isEmpty()) "No recorded data" else "Select a metric below"
            plot.set(FloatArray(0), visible, 0f, data.end)
        }

        fun line(label: String, units: String, trace: RecordedSession.Trace, channel: Int,
                 color: Int, range: ClosedFloatingPointRange<Float>) {
            val series = PlotView.Series(label, color, trace.channels[channel], trace.t, range)
            val toggle = CheckBox(context).apply {
                text = "$label ($units)"
                contentDescription = "$label, scale ${range.start} to ${range.endInclusive} $units"
                setTextColor(color)
                minHeight = dp(48)
                isChecked = true
                setOnCheckedChangeListener { _, _ -> updatePlot() }
            }
            metrics.add(toggle to series)
            legend.addView(toggle)
        }

        fun metric(label: String, units: String, trace: RecordedSession.Trace, channel: Int,
                   color: Int, minimumSpan: Float, fit: Boolean = false) {
            var low = Float.POSITIVE_INFINITY
            var high = Float.NEGATIVE_INFINITY
            for (value in trace.channels[channel]) {
                if (!value.isFinite()) continue
                low = minOf(low, value)
                high = maxOf(high, value)
            }
            if (!high.isFinite()) return
            val start = if (fit) floor(low / 10) * 10 else 0f
            val end = if (fit) maxOf(start + minimumSpan, ceil(high / 10) * 10)
                else PlotView.niceCeil(maxOf(minimumSpan, high))
            line(label, units, trace, channel, color, start..end)
        }

        if (data.secondHeartRate.t.isEmpty() && data.secondHrmName == null) {
            metric("Heart rate", "bpm", data.heartRate, 0, colors[0], 100f)
        } else {
            // Identical scales keep a 10 bpm difference meaningful when overlaid.
            val primary = data.heartRate.channels[0]
            val second = data.secondHeartRate.channels[0]
            val peak = (primary.asSequence() + second.asSequence()).filter { it.isFinite() }.maxOrNull() ?: 0f
            val range = 0f..PlotView.niceCeil(maxOf(100f, peak))
            if (primary.any { it.isFinite() }) line("Primary · ${data.primaryHrmName ?: "HRM"}",
                "bpm", data.heartRate, 0, colors[0], range)
            if (second.any { it.isFinite() }) line("Second · ${data.secondHrmName ?: "HRM"}",
                "bpm", data.secondHeartRate, 0, Color.parseColor(if (dark) "#ffddaa" else "#3c39c4"), range)
        }
        metric("GPS speed", "km/h", data.gps, 0, colors[1], 10f)
        metric("Tag cadence", data.unit.rate, data.cadence, 0, colors[2], 20f)
        metric("Crank cadence", "rpm", data.cycling, 1, colors[4], 20f)
        metric("Wheel speed", "km/h", data.wheel, 0, colors[5], 10f)
        metric("Elevation", "m", data.gps, 1, colors[3], 20f, fit = true)

        updatePlot()
    }
}
