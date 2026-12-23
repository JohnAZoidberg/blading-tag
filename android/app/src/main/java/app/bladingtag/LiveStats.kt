package app.bladingtag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView

/** Glanceable values for the sensors enabled in this recording. */
class LiveStats(context: Context) : LinearLayout(context) {
    private val elapsed = TextView(context)
    private val hint = pageHint("Swipe left for time")
    private val heartRate = Stat("Heart rate", "bpm")
    private val wheel = Stat("Wheel speed", "km/h")
    private val crank = Stat("Crank cadence", "rpm")
    private val speed = Stat("Current speed", "km/h")
    private val distance = Stat("Total distance", "km")
    private val cadence = Stat("Cadence")
    private val elevationStat = Stat("Current elevation", "m")

    val timePage = LinearLayout(context).apply {
        setupPage(pageHint("Swipe left for details"), Stat("Local time", value = TextClock(context)),
            Stat("Elapsed time (h:mm)", value = elapsed), elevationStat)
    }

    init {
        setupPage(hint, heartRate, wheel, crank, speed, distance, cadence)
    }

    private fun pageHint(message: String) = TextView(context).apply {
        text = message
        gravity = Gravity.END
        textSize = 14f
        alpha = 0.75f
    }

    private fun LinearLayout.setupPage(header: TextView, vararg readings: Stat) {
        orientation = VERTICAL
        val inset = (8 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset / 2, inset, inset / 2)
        addView(header)
        for (stat in readings) {
            addView(stat, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    fun update(rec: RecorderService.Recording) {
        val minutes = (SystemClock.elapsedRealtimeNanos() - rec.startElapsedNs) / 60_000_000_000L
        val time = "%d:%02d".format(minutes / 60, minutes % 60)
        if (!time.contentEquals(elapsed.text)) elapsed.text = time
        hint.text = if (rec.stopping) "Stopping…" else "Swipe left for time"
        val unit = RateUnit.of(rec.meta.activity)
        val hrm = rec.heartRateLink
        heartRate.show(hrm != null, hrm?.liveBpm() ?: Float.NaN, 0)
        val sensor = rec.cyclingLink
        val reading = sensor?.reading
        val live = reading?.takeIf { sensor.fresh() }
        wheel.show(reading?.wheel != null, live?.kmh?.toFloat() ?: Float.NaN, 1)
        crank.show(reading?.crank != null, live?.rpm?.toFloat() ?: Float.NaN, 0)
        speed.show(rec.gps != null, rec.trend.lastSpeedKmh, 1)
        distance.show(rec.gps != null, if (rec.lastFix == null) Float.NaN else (rec.distanceM / 1000).toFloat(), 2)
        cadence.unit = unit.rate
        cadence.show(rec.links.isNotEmpty(), unit.rate(rec.trend.lastCyclesPerMin), 0)
        val metres = rec.trend.lastElevationM
        elevationStat.show(metres.isFinite(), metres, 0)
    }

    private inner class Stat(
        caption: String,
        var unit: String = "",
        private val value: TextView = TextView(this@LiveStats.context)
    ) : LinearLayout(this@LiveStats.context) {
        private val label = TextView(context).apply {
            text = caption
            textSize = 15f
            alpha = 0.75f
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        init {
            value.apply {
                typeface = Typeface.create(Typeface.DEFAULT, 600, false)
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                gravity = Gravity.CENTER
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(1, 700, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            orientation = VERTICAL
            addView(value, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        fun show(enabled: Boolean, number: Float, decimals: Int) {
            visibility = if (enabled) VISIBLE else GONE
            val formatted = formatLiveValue(number, decimals)
            val reading = "$formatted\u00a0$unit"
            if (reading.contentEquals(value.text)) return
            if (number.isFinite()) {
                if (value.autoSizeTextType == TextView.AUTO_SIZE_TEXT_TYPE_NONE) {
                    value.setAutoSizeTextTypeUniformWithConfiguration(1, 700, 1, TypedValue.COMPLEX_UNIT_SP)
                }
            } else {
                value.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
                value.textSize = 30f
            }
            value.text = SpannableString(reading).apply {
                val slash = reading.indexOf('/')
                val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                if (slash < 0) {
                    setSpan(RelativeSizeSpan(0.55f), formatted.length, length, flags)
                } else {
                    setSpan(RatePart(0.47f), formatted.length, slash, flags)
                    setSpan(RateSlash(), slash, slash + 1, flags)
                    setSpan(RatePart(-0.06f), slash + 1, length, flags)
                }
            }
        }
    }
}

/** Keep the fraction aligned to the digits as the readout auto-sizes. */
private class RatePart(private val rise: Float) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) {
        paint.baselineShift -= (paint.textSize * rise).toInt()
        paint.textSize *= 0.38f
    }

    override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
}

/** Draw a 45° slash that extends into the space above and below the unit text. */
private class RateSlash : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) =
        (paint.textSize * 0.22f).toInt()

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val size = paint.textSize
        val cx = x + getSize(paint, text, start, end, null) / 2f
        val cy = y - size * 0.35f
        val half = size * 0.21f
        val width = paint.strokeWidth
        paint.strokeWidth = size * 0.055f
        canvas.drawLine(cx - half, cy + half, cx + half, cy - half, paint)
        paint.strokeWidth = width
    }
}

internal fun formatLiveValue(value: Float, decimals: Int): String =
    if (value.isFinite()) "%.${decimals}f".format(value) else "—"
