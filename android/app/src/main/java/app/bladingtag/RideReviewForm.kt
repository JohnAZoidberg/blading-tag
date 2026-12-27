package app.bladingtag

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView

internal class RideReviewForm(context: Context, review: RideReview) : LinearLayout(context) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(title: String) = TextView(context).apply {
        text = title
        textSize = 15f
        setPadding(0, dp(10), 0, 0)
    }.also { addView(it) }

    private fun score(title: String, value: Int?, low: String, high: String): Spinner {
        val caption = label(title)
        return Spinner(context).apply {
            id = View.generateViewId()
            caption.labelFor = id
            val choices = listOf("Unset", "1 · $low") + (2..9).map { it.toString() } + "10 · $high"
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, choices)
            setSelection(value ?: 0)
            minimumHeight = dp(44)
        }.also { addView(it) }
    }

    private fun field(title: String, value: Any?, type: Int = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES): EditText {
        val caption = label(title)
        return EditText(context).apply {
            id = View.generateViewId()
            caption.labelFor = id
            inputType = type
            setText(value?.toString().orEmpty())
        }.also { addView(it) }
    }

    init {
        orientation = VERTICAL
        label("Ride review").apply {
            isAccessibilityHeading = true
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
        }
        label("Optional · included in shared recordings")
    }

    private val legs = score("Leg fatigue during ride", review.legs, "Fresh", "Exhausted")
    private val breathing = score("Breathing difficulty during ride", review.breathing, "Easy", "Very hard")
    private val before = field("Food before", review.before)
    private val during = field("Food during and at stops", review.during)
    private val fluids = field("Total drinks (mL)", review.fluidMl, InputType.TYPE_CLASS_NUMBER)
    private val temp = field("Temperature (°C)", review.temperatureC, InputType.TYPE_CLASS_NUMBER or
        InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
    private val recovery = score("Next morning · recovery", review.recovery, "Exhausted", "Fully recovered")
    private val comments = field("What felt hard? How did you feel later?", review.comments)

    fun read(): RideReview? {
        val ml = fluids.text.toString().toIntOrNull()
        val degrees = temp.text.toString().replace(',', '.').toDoubleOrNull()
        if (fluids.text.isNotBlank() && (ml == null || ml < 0)) {
            fluids.requestFocus()
            fluids.error = "Enter millilitres as a whole number."
            return null
        }
        if (temp.text.isNotBlank() && (degrees == null || !degrees.isFinite())) {
            temp.requestFocus()
            temp.error = "Enter a temperature in Celsius."
            return null
        }
        fun Spinner.rating() = selectedItemPosition.takeIf { it in 1..10 }
        return RideReview(legs.rating(), breathing.rating(), recovery.rating(), before.text.toString().trim(),
            during.text.toString().trim(), ml, degrees, comments.text.toString().trim())
    }
}
