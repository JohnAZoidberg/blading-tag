package app.bladingtag

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray

/** Shared by Settings, the start screen and the saved-session editor. */
internal class GearSettings(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onLibraryChanged: () -> Unit,
) {
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(16))
    }
    private val content = column()
    val page = ScrollView(context).apply { addView(content) }
    private val kinds = listOf(ActivityKind.CYCLING, ActivityKind.SKATING)
    private val library = kinds.associateWith { a ->
        val stored = prefs.getString("profiles_" + a.key, null)
        if (stored == null) {
            // Upgrade previous free-text choices until the first library change.
            val names = prefs.getString("gear_names_" + a.key, "").orEmpty().lines() + last(a)
            names.filter { it.isNotBlank() }.distinct().map { GearProfile(a, it) }
        } else {
            val array = JSONArray(stored)
            List(array.length()) { GearProfile.parse(array.getJSONObject(it)) }
        }
    }.toMutableMap()

    private fun last(a: ActivityKind) = prefs.getString("gear_" + a.key, "").orEmpty()
    private fun selected(a: ActivityKind): GearProfile? {
        val name = last(a)
        return library[a]?.find { it.name == name }
    }

    private fun save(a: ActivityKind, old: GearProfile?, updated: GearProfile?) {
        val profiles = library.getValue(a).toMutableList()
        if (old != null) profiles.remove(old)
        if (updated != null) profiles.add(updated)
        library[a] = profiles.sortedBy { it.name.lowercase() }
        val edit = prefs.edit().putString("profiles_" + a.key, JSONArray(library.getValue(a).map { it.json() }).toString())
        if (old != null && last(a) == old.name) edit.putString("gear_" + a.key, updated?.name.orEmpty())
        edit.apply()
        render()
        onLibraryChanged()
    }

    init {
        importInitialProfiles()
        render()
    }

    /** Optional one-time setup via ADB. Never replace saved configurations or resurrect deleted ones. */
    private fun importInitialProfiles() {
        if (prefs.getBoolean("initial_profiles_loaded", false)) return
        val file = context.getExternalFilesDir(null)?.resolve("gear-profiles.json") ?: return
        if (!file.isFile) return
        val profiles = runCatching {
            require(file.length() <= 64 * 1024)
            val array = JSONArray(file.readText())
            List(array.length()) { GearProfile.parse(array.getJSONObject(it)) }
        }.getOrElse {
            Toast.makeText(context, "Could not read gear-profiles.json", Toast.LENGTH_LONG).show()
            return
        }
        val edit = prefs.edit()
        for ((a, additions) in profiles.groupBy { it.activity }) {
            val key = "profiles_" + a.key
            val existing = library.getValue(a)
            // A legacy name alone can be upgraded to a full profile.
            val combined = if (prefs.contains(key)) existing + additions else additions + existing
            val merged = combined.distinctBy { it.name.lowercase() }.sortedBy { it.name.lowercase() }
            library[a] = merged
            edit.putString(key, JSONArray(merged.map { it.json() }).toString())
        }
        edit.putBoolean("initial_profiles_loaded", true).apply()
    }

    private fun render() {
        content.removeAllViews()
        for (a in kinds) {
            val bike = a == ActivityKind.CYCLING
            content.addView(TextView(context).apply {
                text = if (bike) "Bikes" else "Skates"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                isAccessibilityHeading = true
                setPadding(0, dp(12), 0, dp(4))
            })
            for (profile in library.getValue(a)) {
                content.addView(Button(context).apply {
                    isAllCaps = false
                    text = listOf(profile.name, profile.details).filter { it.isNotEmpty() }.joinToString("\n")
                    setOnClickListener { editor(a, profile) }
                })
            }
            content.addView(Button(context).apply {
                text = if (bike) "Add bike" else "Add skates"
                isAllCaps = false
                setOnClickListener { editor(a, null) }
            })
        }
        content.addView(TextView(context).apply {
            text = "Tap a profile to edit or delete it. Saved sessions keep their original settings."
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(Switch(context).apply {
            text = "Vibrate on automatic laps"
            minHeight = dp(56)
            isChecked = prefs.getBoolean(RecorderService.PREF_LAP_VIBRATION, false)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(RecorderService.PREF_LAP_VIBRATION, on).apply()
            }
        })
        content.addView(TextView(context).apply {
            text = "Walking and Skating with GPS. One pulse when two laps are confirmed, then one per lap."
        })
    }

    private fun editor(a: ActivityKind, old: GearProfile?, added: (GearProfile) -> Unit = {}) {
        val box = column()
        fun field(label: String, value: Any?, example: String, numeric: Boolean = false): EditText {
            val input = EditText(context).apply {
                id = View.generateViewId()
                isSingleLine = true
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
                setText(value?.toString().orEmpty())
                hint = example
            }
            box.addView(TextView(context).apply {
                text = label
                labelFor = input.id
                setPadding(0, dp(8), 0, 0)
            })
            box.addView(input)
            return input
        }
        val bike = a == ActivityKind.CYCLING
        val name = field("Name", old?.name, if (bike) "Road bike" else "Urban skates")
        box.addView(TextView(context).apply { text = "Measurements are optional." })
        val tire = if (bike) field("Tire size", old?.tireSize, "700 × 25C") else null
        val size = if (bike) field("Wheel circumference (mm)", old?.circumferenceMm, "2105", true)
            else field("Wheel diameter (mm)", old?.diameterMm, "90", true)
        val wheels = if (bike) null else field("Wheels per skate", old?.wheelsPerSkate, "4", true)
        val front = if (bike) field("Front chainrings (teeth)", old?.chainrings?.joinToString(", "), "50, 34") else null
        val cassette = if (bike) field("Cassette model", old?.cassetteModel, "Make and model") else null
        val speeds = if (bike) field("Rear speeds", old?.rearSpeeds, "10", true) else null
        val rear = if (bike) field("Rear teeth (range or complete list)",
            old?.cassetteRange?.let { "${it.first}–${it.last}" } ?: old?.sprockets?.joinToString(", "),
            "12–28 or 12, 13, 14, …") else null
        fun EditText.number(): Int? {
            if (text.isBlank()) return null
            return text.toString().toIntOrNull() ?: throw IllegalArgumentException("Enter a whole number.")
        }
        val builder = AlertDialog.Builder(context)
            .setTitle((if (old == null) "Add " else "Edit ") + a.gear.lowercase())
            .setView(ScrollView(context).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
        if (old != null) builder.setNeutralButton("Delete", null)
        val dialog = builder.show()
        if (old != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            AlertDialog.Builder(context).setTitle("Delete ${old.name}?")
                .setMessage("Saved sessions will keep their settings.")
                .setPositiveButton("Delete") { _, _ -> save(a, old, null); dialog.dismiss() }
                .setNegativeButton("Cancel", null).show()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val profile = try {
                val title = name.text.toString().trim()
                require(library.getValue(a).none { it != old && it.name.equals(title, true) }) {
                    "Choose a different name for this profile."
                }
                if (bike) {
                    val teeth = rear!!.text.toString()
                    val range = if ('-' in teeth || '–' in teeth) GearProfile.parseRange(teeth) else null
                    GearProfile(a, title, size.number(), GearProfile.parseTeeth(front!!.text.toString()),
                        sprockets = if (range == null) GearProfile.parseTeeth(teeth) else emptyList(),
                        tireSize = tire!!.text.toString().trim().ifEmpty { null },
                        cassetteModel = cassette?.text?.toString()?.trim()?.ifEmpty { null },
                        rearSpeeds = speeds?.number(), cassetteRange = range)
                } else GearProfile(a, title, diameterMm = size.number(), wheelsPerSkate = wheels?.number())
            } catch (e: IllegalArgumentException) {
                Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            save(a, old, profile)
            added(profile)
            dialog.dismiss()
        }
    }

    /** Keep a recorded configuration selectable even after its library entry changes. */
    inner class Picker(private val remember: Boolean) : LinearLayout(context) {
        private val spinner = Spinner(context)
        private val details = TextView(context)
        private val add = Button(context).apply { text = "Add"; isAllCaps = false }
        private var choices = emptyList<GearProfile?>()
        val current get() = choices.getOrNull(spinner.selectedItemPosition)

        init {
            orientation = VERTICAL
            addView(LinearLayout(context).apply {
                addView(spinner, LayoutParams(0, dp(48), 1f))
                addView(add)
            })
            addView(details)
        }

        fun show(a: ActivityKind, chosen: GearProfile? = selected(a), original: GearProfile? = chosen) {
            visibility = if (a.hasProfiles) VISIBLE else GONE
            if (!a.hasProfiles) {
                spinner.onItemSelectedListener = null
                choices = emptyList()
                return
            }
            val profiles = library.getValue(a)
            val recorded = original?.takeUnless { it in profiles }
            choices = listOf(null) + listOfNotNull(recorded) + profiles
            val labels = choices.mapIndexed { i, profile ->
                when {
                    profile == null -> "None"
                    recorded != null && i == 1 -> "${profile.name} (recorded)"
                    else -> profile.name
                }
            }
            fun update() {
                val profile = current
                details.text = profile?.details.orEmpty()
                details.visibility = if (details.text.isEmpty()) GONE else VISIBLE
                if (remember) prefs.edit().putString("gear_" + a.key, profile?.name.orEmpty()).apply()
            }
            spinner.contentDescription = a.gear
            spinner.onItemSelectedListener = null
            spinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            spinner.setSelection(choices.indexOf(chosen))
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, v: View?, pos: Int, id: Long) = update()
                override fun onNothingSelected(parent: AdapterView<*>) {}
            }
            update()
            add.contentDescription = "Add ${a.gear.lowercase()}"
            add.setOnClickListener { editor(a, null) { show(a, it, original) } }
        }
    }
}
