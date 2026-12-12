package app.bladingtag

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.floor

/** A shared time axis and a fixed, labelled vertical range for each metric. */
internal class RecordedTimeline(context: Context, private val data: RecordedSession) : LinearLayout(context) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    private val colors = (if (dark) listOf("#36c494", "#ff8a53", "#bf9dff", "#65acff")
        else listOf("#087b59", "#af4b13", "#7848b7", "#2768bb")).map(Color::parseColor)
    private val plot = PlotView(context).apply {
        title = "Session timeline"
        independentScales = true
        zoomable = true
        xLabel = { LivePanel.clock(it) }
        emptyText = "No recorded data"
    }
    private val legend = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        addView(plot, LayoutParams(LayoutParams.MATCH_PARENT, dp(280)).apply { topMargin = dp(8) })
        addView(legend)
        val lines = mutableListOf<PlotView.Series>()

        fun line(label: String, units: String, trace: RecordedSession.Trace, channel: Int,
                 color: Int, range: ClosedFloatingPointRange<Float>) {
            lines.add(PlotView.Series(label, color, trace.channels[channel], trace.t, range))
            legend.addView(TextView(context).apply {
                text = "$label ($units)"
                contentDescription = "$label, scale ${range.start} to ${range.endInclusive} $units"
                setTextColor(color)
                setPadding(0, dp(3), 0, dp(3))
            })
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

        metric("Heart rate", "bpm", data.heartRate, 0, colors[0], 100f)
        metric("Speed", "km/h", data.gps, 0, colors[1], 10f)
        metric("Cadence", data.unit.rate, data.cadence, 0, colors[2], 20f)
        metric("Elevation", "m", data.gps, 1, colors[3], 20f, fit = true)

        plot.set(FloatArray(0), lines, 0f, data.end)
    }
}
