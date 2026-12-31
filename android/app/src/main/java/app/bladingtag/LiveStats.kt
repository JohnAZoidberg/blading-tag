package app.bladingtag

import android.content.Context
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.roundToInt

/** Glanceable values for the sensors enabled in this recording. */
class LiveStats(context: Context) : LinearLayout(context) {
    private val elapsed = Stat("Elapsed time (h:mm)", "hrs")
    private val status = pageHint("RECORDING")
    private val heartRate = Stat("Heart rate", "bpm")
    private val secondHeartRate = Stat("Second HRM", "bpm")
    private val wheel = Stat("Wheel speed", "km/h")
    private val crank = Stat("Crank cadence", "rpm")
    private val speed = Stat("Current speed", "km/h", highlight = true)
    private val pace = Stat("Current pace", "min/km")
    private val distance = Stat("Total distance", "km")
    private val cadence = Stat("Cadence")
    private val elevationStat = Stat("Current elevation", "m")
    private val nextPage = pageHint("Swipe left for time")
    private val completed = Stat("Completed laps", highlight = true)
    private val currentLap = Stat("Current lap")
    private val previousLap = Stat("Previous lap")
    private val averageLap = Stat("Average lap time")
    private val lapLength = Stat("Average lap distance", "m")

    val lapPage = LinearLayout(context).apply {
        setupPage(pageHint("Swipe left for time"), completed, currentLap, previousLap, averageLap, lapLength)
    }

    val timePage = LinearLayout(context).apply {
        setupPage(pageHint("Swipe left for details"), Stat("Local time", value = TextClock(context)),
            elapsed, elevationStat)
    }

    init {
        setupPage(nextPage, speed, pace, wheel, heartRate, secondHeartRate, crank, distance, cadence)
    }

    private fun pageHint(message: String) = TextView(context).apply {
        text = message
        gravity = Gravity.END
        textSize = 14f
        setTextColor(context.getColor(R.color.muted))
    }

    private fun LinearLayout.setupPage(header: TextView, vararg readings: Stat) {
        orientation = VERTICAL
        val inset = (20 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset / 2, inset, inset / 2)
        addView(LinearLayout(context).apply {
            if (this@setupPage === this@LiveStats) {
                status.typeface = Typeface.DEFAULT_BOLD
                status.setTextColor(context.getColor(R.color.accent))
                addView(status)
            }
            addView(header, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        for (stat in readings) {
            addView(stat, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    fun update(rec: RecorderService.Recording) {
        val now = (SystemClock.elapsedRealtimeNanos() - rec.startElapsedNs) / 1e9
        val seconds = now.toLong()
        val minutes = seconds / 60
        val time = "%d:%02d".format(minutes / 60, minutes % 60)
        elapsed.show(time)
        status.text = if (rec.stopping) "Stopping…" else "REC   $time:%02d".format(seconds % 60)
        val unit = RateUnit.of(rec.meta.activity)
        val hrm = rec.heartRateLink
        heartRate.show(hrm != null, hrm?.liveBpm() ?: Float.NaN, 0)
        val second = rec.secondHeartRateLink
        secondHeartRate.show(second != null, second?.liveBpm() ?: Float.NaN, 0)
        val sensor = rec.cyclingLink
        val reading = sensor?.reading
        val live = reading?.takeIf { sensor.fresh() }
        val wheelSensor = rec.wheelLink
        val wheelReading = wheelSensor?.reading
        wheel.show(wheelReading?.wheel != null, wheelReading?.takeIf { wheelSensor.fresh() }?.kmh?.toFloat() ?: Float.NaN, 1)
        crank.show(reading?.crank != null, live?.rpm?.toFloat() ?: Float.NaN, 0)
        speed.show(rec.gps != null, rec.trend.lastSpeedKmh, 1)
        pace.visibility = if (rec.gps != null && rec.meta.activity == ActivityKind.WALKING) VISIBLE else GONE
        if (pace.visibility == VISIBLE) {
            val formatted = formatLivePace(rec.trend)
            pace.show(formatted ?: "—", formatted != null)
        }
        distance.show(rec.gps != null, if (rec.lastFix == null) Float.NaN else (rec.distanceM / 1000).toFloat(), 2)
        cadence.unit = unit.rate
        cadence.show(rec.links.isNotEmpty(), unit.rate(rec.trend.lastCyclesPerMin), 0)
        val metres = rec.trend.lastElevationM
        elevationStat.show(metres.isFinite(), metres, 0)
        val detector = rec.lapDetector
        val laps = detector?.laps
        if (laps.isNullOrEmpty()) {
            nextPage.text = "Swipe left for time"
        } else {
            nextPage.text = "Swipe left for laps"
            completed.show(laps.size.toString())
            val elapsedS = detector.currentSeconds(now)
            currentLap.show(elapsedS?.let { LivePanel.clock(it.toFloat()) } ?: "—", elapsedS != null)
            previousLap.show(LivePanel.clock(laps.last().seconds.roundToInt().toFloat()))
            averageLap.show(LivePanel.clock((laps.sumOf { it.seconds } / laps.size).roundToInt().toFloat()))
            lapLength.show((laps.sumOf { it.metres } / laps.size).roundToInt().toString())
        }
    }

    private inner class Stat(
        caption: String,
        var unit: String = "",
        private val value: TextView = TextView(this@LiveStats.context),
        highlight: Boolean = false
    ) : LinearLayout(this@LiveStats.context) {
        private val label = TextView(context).apply {
            text = caption.uppercase()
            letterSpacing = 0.09f
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.muted))
            includeFontPadding = false
        }
        init {
            value.apply {
                typeface = Typeface.create(Typeface.DEFAULT, 800, false)
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(context.getColor(if (highlight) R.color.accent else R.color.ink))
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(1, 700, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            orientation = VERTICAL
            val gap = (10 * resources.displayMetrics.density).toInt()
            addView(android.view.View(context).apply {
                setBackgroundColor(context.getColor(R.color.divider))
            }, LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, gap / 10)).apply {
                topMargin = gap
                bottomMargin = gap
            })
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(value, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }

        fun show(enabled: Boolean, number: Float, decimals: Int) {
            visibility = if (enabled) VISIBLE else GONE
            show(formatLiveValue(number, decimals), number.isFinite())
        }

        fun show(formatted: String, available: Boolean = true) {
            val reading = if (unit.isEmpty()) formatted else "$formatted\u00a0$unit"
            if (reading.contentEquals(value.text)) return
            if (available) {
                if (value.autoSizeTextType == TextView.AUTO_SIZE_TEXT_TYPE_NONE) {
                    value.setAutoSizeTextTypeUniformWithConfiguration(1, 700, 1, TypedValue.COMPLEX_UNIT_SP)
                }
            } else {
                value.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
                value.textSize = 30f
            }
            value.text = SpannableString(reading).apply {
                val scale = if (!available) 0.65f else if (unit.length > 5) 0.19f else 0.26f
                if (unit.isNotEmpty()) setSpan(RelativeSizeSpan(scale), formatted.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}

internal fun formatLiveValue(value: Float, decimals: Int): String =
    if (value.isFinite()) "%.${decimals}f".format(value) else "—"

/** Smooth the display over five seconds of continuous movement, using the walking report's 0.5 m/s cutoff. */
internal fun formatLivePace(trend: Trend): String? {
    var sum = 0f
    var count = 0
    val last = trend.size - 1
    for (i in last downTo 0) {
        val speed = trend.speedKmh[i]
        if (trend.t[last] - trend.t[i] >= 5f || !speed.isFinite() || speed < 1.8f) break
        sum += speed
        count++
    }
    if (count == 0) return null
    val seconds = (3600f * count / sum).roundToInt()
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
