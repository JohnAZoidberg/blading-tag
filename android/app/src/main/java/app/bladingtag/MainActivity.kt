package app.bladingtag

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.text.InputType
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Home: find tags and start a recording, or watch it while it runs.
 * Past sessions live in a separate tab. The recording itself lives in [RecorderService], so
 * this activity can come and go.
 */
@SuppressLint("MissingPermission") // every BLE call is behind hasPermissions()
class MainActivity : Activity() {

    /** A tag seen while scanning. */
    private class Found(val address: String, val name: String) {
        var adv: Protocol.Adv? = null
        var rssi = 0
        var seenAt = 0L
    }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val found = LinkedHashMap<String, Found>()
    private val selected = LinkedHashSet<String>()
    /** Set once the user ticks or unticks a tag; stops [autoSelect]. */
    private var userPicked = false
    private val rowText = HashMap<String, TextView>()
    /** Per tag: the Stop and Sleep buttons, enabled by advertised state. */
    private val powerButtons = HashMap<String, Pair<Button, Button>>()
    private var recordingConfirmation: AlertDialog? = null
    private var scanning = false
    private var recordingFullscreen = false
    private var shownRecording: RecorderService.Recording? = null

    private lateinit var notice: TextView
    private lateinit var noticeButton: Button
    private lateinit var recordingPages: RecordingPages
    private lateinit var appTitle: TextView
    private lateinit var homeScroll: ScrollView
    private lateinit var recordingText: TextView
    private lateinit var livePanel: LivePanel
    private lateinit var tagsBox: LinearLayout
    private lateinit var tagList: LinearLayout
    private lateinit var startButton: Button
    private lateinit var standbyButton: Button
    private lateinit var standbyBox: LinearLayout
    private lateinit var standbyText: TextView
    private lateinit var standbyHint: TextView
    private lateinit var secondHrmPicker: Button
    private lateinit var wheelPicker: Button
    private lateinit var cyclingPicker: Button
    private lateinit var wheelSize: Button
    private val cyclingDevices = mutableMapOf<String, Pair<Long, String>>()
    private fun cyclingEnabled() = prefs().getBoolean("record_cycling", false)
    private lateinit var hrmBox: Switch
    private lateinit var hrmPicker: Button
    private lateinit var environmentBox: Switch
    private lateinit var environmentPicker: Button
    private val thermometers = mutableMapOf<String, Pair<Long, String>>()
    private lateinit var hrmStatus: TextView
    private val hrmSeenAt = LinkedHashMap<String, Long>()
    private val hrmDevices = LinkedHashMap<String, String>()
    private lateinit var useTagsBox: Switch
    private lateinit var gpsBox: Switch
    private lateinit var activityName: TextView
    private lateinit var gearSettings: GearSettings
    private lateinit var profilePicker: GearSettings.Picker
    private lateinit var gearLabel: TextView
    private lateinit var gearField: AutoCompleteTextView
    private lateinit var tagsHint: TextView
    private lateinit var startHint: TextView
    private lateinit var navigationTabs: RadioGroup
    private lateinit var homeTab: RadioButton
    private enum class Page { HOME, SESSIONS, SETTINGS, INFO }
    private var page = Page.HOME
    private lateinit var sessionList: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        // Let skaters check stats without unlocking the phone.
        setShowWhenLocked(true)
        setTurnScreenOn(true)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        notice = TextView(this).apply { textSize = 15f; setTextColor(getColor(R.color.warning)) }
        noticeButton = Button(this)
        root.addView(notice, lp(dp(12)))
        root.addView(noticeButton, lp(dp(4)))

        val summary = LiveStats(this)
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        recordingPages = RecordingPages(this, summary, details)
        livePanel = LivePanel(this, summary)
        recordingPages.onPageChanged = {
            RecorderService.current?.let { livePanel.update(it, recordingPages.showingDetails) }
        }
        recordingText = TextView(this).apply { textSize = 15f; typeface = Typeface.MONOSPACE }
        val recordingActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun recordingAction(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            setOnClickListener { confirmRecordingAction(label, action) }
            recordingActions.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
        }
        recordingAction("Save and start new") {
            RecorderService.split(this@MainActivity)
            toast("Saved. Recording a new session")
        }
        recordingAction("Stop") { RecorderService.stop(this@MainActivity) }.apply {
            setTextColor(getColor(R.color.warning))
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        }
        Sharing.init(this)
        details.addView(recordingActions)
        details.addView(sharingButton())
        details.addView(livePanel, lp(dp(12)))
        details.addView(recordingText, lp(dp(16)))

        // Standby, waiting for a tag's button
        standbyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        standbyBox.addView(heading("Standby"))
        standbyText = TextView(this).apply { textSize = 15f }
        standbyBox.addView(standbyText, lp(dp(8)))
        standbyBox.addView(TextView(this).apply {
            text = "On the tag:\n" +
                "• green flash: the tag started recording\n" +
                "• blue blinking a few seconds later: the phone joined and records it\n" +
                "• yellow blip every second: no phone yet, the tag buffers (~70 s)\n" +
                "• red blip every second: buffer full, data is being lost\n" +
                "To stop, hold the button for 2 seconds until it flashes red, then release. Short presses while recording do nothing. The phone then waits for the next press."
            textSize = 14f
            setTextColor(getColor(R.color.muted))
        }, lp(dp(8)))
        standbyBox.addView(Button(this).apply {
            text = "Leave standby"
            setOnClickListener {
                RecorderService.leaveStandby(this@MainActivity)
                ui.postDelayed({ refresh() }, 200)
            }
        }, lp(dp(12)))
        root.addView(standbyBox, lp(dp(8)))

        // While idle
        tagsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val picked = pickedActivity()
        tagsBox.addView(section("Activity"))
        activityName = heading(picked.label).apply { textSize = 40f }
        tagsBox.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(activityName, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = "Change"
                contentDescription = "Change activity"
                setOnClickListener {
                    val choices = ActivityKind.PICKABLE
                    AlertDialog.Builder(this@MainActivity).setTitle("Activity")
                        .setSingleChoiceItems(choices.map { it.label }.toTypedArray(),
                            choices.indexOf(pickedActivity())) { dialog, index ->
                            val choice = choices[index]
                            if (choice != pickedActivity()) {
                                prefs().edit().putString(PREF_ACTIVITY, choice.key).apply()
                                showActivity(choice)
                            }
                            dialog.dismiss()
                        }.show()
                }
            })
        })
        gearLabel = TextView(this).apply { textSize = 15f }
        tagsBox.addView(gearLabel, lp(dp(8)))
        gearField = gearField("")
        tagsBox.addView(gearField)
        gearSettings = GearSettings(this, prefs()) { profilePicker.show(pickedActivity()) }
        profilePicker = gearSettings.Picker(remember = true)
        tagsBox.addView(profilePicker)

        tagsBox.addView(section("Sensors"), lp(dp(16)))
        val sensors = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.panel)
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        tagsBox.addView(sensors, lp(dp(8)))
        useTagsBox = sensorSwitch().apply {
            text = "Tags"
            isChecked = prefs().getBoolean("record_tags", true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("record_tags", on).apply()
                showTagOptions(pickedActivity())
                refresh()
            }
        }
        sensors.addView(useTagsBox, lp(dp(4)))
        tagsHint = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.muted))
        }
        sensors.addView(tagsHint, lp(dp(4)))
        tagList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sensors.addView(tagList)
        gpsBox = sensorSwitch().apply {
            isEnabled = hasGpsHardware()
            isChecked = isEnabled && prefs().getBoolean(PREF_GPS, true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean(PREF_GPS, on).apply()
                if (on && !hasLocation()) requestPermissions(arrayOf(LOCATION), REQ_PERMISSIONS)
            }
        }
        sensors.addView(gpsBox)
        cyclingPicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickSensor(heart = false, second = false) }
        }
        wheelPicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickSensor(heart = false, second = true) }
        }

        wheelSize = Button(this).apply {
            isAllCaps = false
            setOnClickListener {
                val field = EditText(this@MainActivity).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    setText(prefs().getInt("wheel_mm", 2105).toString())
                    selectAll()
                }
                AlertDialog.Builder(this@MainActivity).setTitle("Wheel circumference (mm)")
                    .setView(field).setPositiveButton("Save") { _, _ ->
                        val mm = field.text.toString().toIntOrNull()
                        if (mm != null && mm in 100..5000)
                            prefs().edit().putInt("wheel_mm", mm).apply()
                        else toast("Enter 100–5000 mm. Wheel size unchanged.")
                    }.setNegativeButton("Cancel", null).show()
            }
        }

        hrmBox = sensorSwitch().apply {
            text = "Heart-rate monitor"
            isChecked = prefs().getBoolean("record_hrm", false)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("record_hrm", on).apply()
                hrmPicker.visibility = if (on) View.VISIBLE else View.GONE
                refresh()
            }
        }
        sensors.addView(hrmBox, lp(dp(4)))
        hrmPicker = Button(this).apply {
            isAllCaps = false
            visibility = if (hrmBox.isChecked) View.VISIBLE else View.GONE
            setOnClickListener { pickSensor(heart = true, second = false) }
        }
        sensors.addView(hrmPicker)
        secondHrmPicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickSensor(heart = true, second = true) }
        }
        sensors.addView(secondHrmPicker)
        hrmStatus = TextView(this).apply { textSize = 15f }
        sensors.addView(hrmStatus, lp(dp(4)))
        sensors.addView(cyclingPicker)
        sensors.addView(wheelPicker)
        sensors.addView(wheelSize)
        environmentBox = sensorSwitch().apply {
            text = "Temperature and humidity"
            isChecked = prefs().getBoolean("record_environment", false)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("record_environment", on).apply()
                refresh()
            }
        }
        sensors.addView(environmentBox)
        environmentPicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickThermometer() }
        }
        sensors.addView(environmentPicker)
        startButton = Button(this).apply {
            text = "Start recording"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(60)
            setBackgroundResource(R.drawable.start)
            setTextColor(getColorStateList(R.color.start_text))
            setOnClickListener { startRecording() }
        }
        startHint = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.muted))
        }
        startHint.gravity = Gravity.CENTER
        tagsBox.addView(startHint, lp(dp(16)))
        tagsBox.addView(startButton, lp(dp(10)))
        standbyButton = Button(this).apply {
            text = "Standby with tag button"
            setOnClickListener { enterStandby() }
        }
        tagsBox.addView(standbyButton, lp(dp(4)))
        standbyHint = TextView(this).apply {
            text = "Press a selected tag’s button to start. Hold for 2 seconds to stop."
            textSize = 14f
            setTextColor(getColor(R.color.muted))
        }
        tagsBox.addView(standbyHint, lp(dp(4)))
        root.addView(tagsBox, lp(dp(8)))

        val sessionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        sessionsBox.addView(sharingButton())
        sessionsBox.addView(heading("Past sessions"))
        sessionList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sessionsBox.addView(sessionList, lp(dp(4)))

        homeScroll = ScrollView(this).apply { addView(root) }
        val sessionsScroll = ScrollView(this).apply { addView(sessionsBox) }
        val shell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appTitle = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(getColor(R.color.ink))
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        shell.addView(appTitle)
        navigationTabs = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        fun tab(label: String) = RadioButton(this).apply {
            id = View.generateViewId()
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            buttonDrawable = null
            val style = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = style.getDrawable(0)
            style.recycle()
            setPadding(0, 0, 0, 0)
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            navigationTabs.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        homeTab = tab("Home")
        val sessionsTab = tab("Sessions")
        val settingsTab = tab("Settings")
        val infoTab = tab("Info")
        val infoScroll = infoPage()
        details.addView(Button(this).apply {
            text = "Sessions"
            setOnClickListener { navigationTabs.check(sessionsTab.id) }
        }, 2)
        val tabs = mapOf(homeTab to Page.HOME, sessionsTab to Page.SESSIONS, settingsTab to Page.SETTINGS, infoTab to Page.INFO)
        navigationTabs.setOnCheckedChangeListener { _, id ->
            page = tabs.entries.first { it.key.id == id }.value
            homeScroll.visibility = if (page == Page.HOME && RecorderService.current == null) View.VISIBLE else View.GONE
            sessionsScroll.visibility = if (page == Page.SESSIONS) View.VISIBLE else View.GONE
            gearSettings.page.visibility = if (page == Page.SETTINGS) View.VISIBLE else View.GONE
            infoScroll.visibility = if (page == Page.INFO) View.VISIBLE else View.GONE
            tabs.forEach { (tab, target) ->
                tab.setTextColor(getColor(if (page == target) R.color.accent else R.color.muted))
                tab.setTypeface(null, if (page == target) Typeface.BOLD else Typeface.NORMAL)
            }
            if (page == Page.SESSIONS) refreshSessions()
        }
        shell.addView(navigationTabs)
        for (scroll in listOf(homeScroll, sessionsScroll, gearSettings.page, infoScroll)) {
            shell.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val savedPage = savedInstanceState?.getString("page") ?: Page.HOME.name
        navigationTabs.check(tabs.entries.first { it.value.name == savedPage }.key.id)
        recordingPages.visibility = View.GONE
        shell.addView(recordingPages, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        recordingPages.updateLaps(RecorderService.current)
        recordingPages.displayedChild = savedInstanceState?.getInt("recording_page") ?: 0
        // targetSdk 35+ draws edge to edge; keep content out of the bars.
        shell.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(shell)

        if (BuildConfig.DEBUG) {
            if (savedInstanceState?.getBoolean("simulated_selected") == true) selected.add(SimulatedTag.ADDRESS)
            found[SimulatedTag.ADDRESS] = Found(SimulatedTag.ADDRESS, "Simulated tag (debug build)")
        }
        showActivity(picked)
        savedInstanceState?.getString("shoe_input")?.let { gearField.setText(it, false) }
    }

    /** Recording continues while the user slides or cancels this dialog. */
    private fun confirmRecordingAction(label: String, action: () -> Unit) {
        val recording = RecorderService.current ?: return
        recordingConfirmation?.dismiss()
        val dialog = AlertDialog.Builder(this)
            .setTitle(label)
            .setMessage("Slide the left circle all the way right without lifting. Release early to cancel.")
            .setNegativeButton("Keep recording", null)
            .create()
        val slider = HoldSlideView(this) {
            dialog.dismiss()
            // A tag or notification may have stopped or split it while the dialog was open.
            if (RecorderService.current === recording) action()
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(72)))
        }
        dialog.setView(box)
        recordingConfirmation = dialog
        dialog.setOnDismissListener {
            slider.reset()
            recordingConfirmation = null
        }
        dialog.show()
    }

    // ---- activity and gear --------------------------------------------------

    private fun pickedActivity(): ActivityKind =
        ActivityKind.of(prefs().getString(PREF_ACTIVITY, null)).takeIf { it != ActivityKind.UNKNOWN } ?: ActivityKind.SKATING

    /** Names typed before for this activity's gear, most recent first. */
    private fun gearNames(a: ActivityKind): List<String> =
        prefs().getString(PREF_GEAR_NAMES + a.key, "")!!.split("\n").filter { it.isNotBlank() }

    /** Adds [gear] to the names offered; [asLast]: also preset it for the next recording. */
    private fun rememberGear(a: ActivityKind, gear: String, asLast: Boolean = true) {
        val names = (listOf(gear).filter { it.isNotBlank() } + gearNames(a).filter { it != gear }).take(20)
        val e = prefs().edit().putString(PREF_GEAR_NAMES + a.key, names.joinToString("\n"))
        if (asLast) e.putString(PREF_GEAR + a.key, gear)
        e.apply()
    }

    /** A text field offering the names used before, see [gearNames]. */
    private fun gearField(current: String, names: List<String> = emptyList()) = AutoCompleteTextView(this).apply {
        setText(current)
        threshold = 1
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        isSingleLine = true
        setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, names))
        setOnClickListener { if (adapter.count > 0) showDropDown() }
    }

    /** Wording and gear field for the picked activity. */
    private fun showActivity(a: ActivityKind) {
        activityName.text = a.label
        gearLabel.text = "${a.gear} (optional)"
        profilePicker.show(a)
        gearField.visibility = if (a.hasProfiles) View.GONE else View.VISIBLE
        gearField.hint = a.gearHint
        gearField.setText(prefs().getString(PREF_GEAR + a.key, ""))
        gearField.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, gearNames(a)))
        gpsBox.text = if (gpsBox.isEnabled) "Record GPS" else "GPS unavailable"
        showTagOptions(a)
    }

    private fun showTagOptions(a: ActivityKind) {
        tagsHint.text = "Move the ${a.moving} to wake it. Select up to two tags."
        startHint.text = if (useTagsBox.isChecked)
            "After starting, stand still for 2 seconds, then ${a.verb}."
        else if (!gpsBox.isEnabled) "Record without tags using Bluetooth sensors."
        else "Record without tags using GPS or Bluetooth sensors."
        tagsHint.visibility = if (useTagsBox.isChecked) View.VISIBLE else View.GONE
        tagList.visibility = if (useTagsBox.isChecked) View.VISIBLE else View.GONE
        standbyButton.visibility = if (useTagsBox.isChecked) View.VISIBLE else View.GONE
        standbyHint.visibility = standbyButton.visibility
    }

    /** Freeze the selection for the entire recording, including standby. */
    private fun label(): RecorderService.Label {
        val a = pickedActivity()
        if (a.hasProfiles) {
            val profile = profilePicker.current
            return RecorderService.Label(a, profile?.name.orEmpty(), profile)
        }
        val gear = gearField.text.toString().trim()
        rememberGear(a, gear)
        return RecorderService.Label(a, gear)
    }

    private fun labelText(activity: ActivityKind, gear: String) =
        listOfNotNull(activity.label.takeIf { activity != ActivityKind.UNKNOWN }, gear.takeIf { it.isNotBlank() })
            .joinToString(" · ")

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("recording_page", recordingPages.displayedChild)
        outState.putString("page", page.name)
        outState.putBoolean("simulated_selected", SimulatedTag.ADDRESS in selected)
        if (!pickedActivity().hasProfiles) outState.putString("shoe_input", gearField.text.toString())
    }

    override fun onResume() {
        super.onResume()
        if (!hasPermissions()) requestPermissions(wantedPermissions(), REQ_PERMISSIONS)
        refreshSessions()
        refresh()
    }

    override fun onPause() {
        recordingConfirmation?.dismiss()
        stopScan()
        ui.removeCallbacks(tick)
        ui.removeCallbacks(frame)
        super.onPause()
    }

    override fun onDestroy() {
        livePanel.clearRouteMap()
        io.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        // GPS was asked for but location was refused: show it as off rather
        // than silently recording without it.
        if (LOCATION in perms && !hasLocation() && gpsBox.isChecked) {
            gpsBox.isChecked = false
            toast("GPS is off: it needs the location permission")
        }
        refresh()
    }

    private val tick = Runnable { refresh() }

    /** Redraws the motion plots at ~20 fps while a recording is shown. */
    private val frame = object : Runnable {
        override fun run() {
            val rec = RecorderService.current ?: return
            if (recordingPages.showingDetails) livePanel.animate(rec)
            ui.postDelayed(this, FRAME_MS)
        }
    }

    /** Redraws the live parts; runs every 500 ms while visible. */
    private fun refresh() {
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, 500)
        val rec = RecorderService.current
        val recordingVisible = rec != null && page == Page.HOME
        setRecordingFullscreen(recordingVisible)
        for (button in shareButtons) {
            button.visibility = if (Sharing.busy || rec?.gps != null || Sharing.failed) View.VISIBLE else View.GONE
            button.isEnabled = Sharing.link != null || (!Sharing.busy && rec?.gps != null)
            val label = when {
                Sharing.link != null -> Sharing.status + " · Send or stop"
                Sharing.busy -> Sharing.status
                Sharing.failed -> Sharing.status
                else -> "Share live location"
            }
            if (button.text != label) button.text = label
        }
        navigationTabs.visibility = if (recordingVisible) View.GONE else View.VISIBLE
        val tabTitle = if (rec == null) "Home" else "Recording"
        if (homeTab.text != tabTitle) homeTab.text = tabTitle
        appTitle.visibility = navigationTabs.visibility
        homeScroll.visibility = if (rec == null && page == Page.HOME) View.VISIBLE else View.GONE
        recordingPages.visibility = if (recordingVisible) View.VISIBLE else View.GONE
        recordingPages.updateLaps(rec)
        if (rec == null) {
            recordingPages.displayedChild = 0
            livePanel.clearRouteMap()
        }
        // A recording just ended, or was split: a session was saved.
        if (shownRecording != null && rec !== shownRecording) refreshSessions()
        shownRecording = rec

        val adapter = getSystemService(BluetoothManager::class.java).adapter
        when {
            !hasPermissions() -> notice("Bluetooth and notification permissions are needed.",
                "Grant permissions") { openAppSettings() }
            (useTagsBox.isChecked || hrmBox.isChecked || environmentBox.isChecked || cyclingEnabled()) && (adapter == null || !adapter.isEnabled) -> notice("Bluetooth is off.", "Turn on Bluetooth") {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
            else -> notice(null, null) {}
        }

        val standby = RecorderService.standby
        standbyBox.visibility = if (rec == null && standby != null) View.VISIBLE else View.GONE
        tagsBox.visibility = if (rec == null && standby == null) View.VISIBLE else View.GONE
        if (rec != null) {
            stopScan()
            recordingText.text = describe(rec)
            livePanel.update(rec, recordingPages.showingDetails)
            if (!ui.hasCallbacks(frame)) ui.post(frame)
        } else if (standby != null) {
            // The service scans for the tags; a second scan here would only compete.
            stopScan()
            standbyText.text = "Waiting for the button on " +
                standby.addresses.joinToString(" or ") { it.takeLast(5) } +
                (if (standby.gps) ". GPS on." else ". GPS off.") +
                labelText(standby.label.activity, standby.label.gear).let { if (it.isEmpty()) "" else "\n$it" }
        } else {
            if ((useTagsBox.isChecked || hrmBox.isChecked || environmentBox.isChecked || cyclingEnabled()) && hasPermissions() && adapter?.isEnabled == true) startScan() else stopScan()
            environmentPicker.visibility = if (environmentBox.isChecked) View.VISIBLE else View.GONE
            val address = prefs().getString("environment_address", null)
            val available = recentThermometers()
            environmentPicker.text = when {
                address != null -> "$address · ${available[address]?.second ?: "waiting for broadcast…"}"
                available.isEmpty() -> "Searching for BTHome sensors…"
                else -> "Choose a BTHome sensor (${available.size})"
            }
            val pinned = prefs().getString("cycling_address", null)
            val nearby = recentCycling()
            val device = if (pinned == null) nearby.values.firstOrNull() else nearby[pinned]
            val wheel = prefs().getString("wheel_address", null)
            wheelPicker.visibility = if (cyclingEnabled() && pinned != null) View.VISIBLE else View.GONE
            wheelPicker.text = if (wheel == null) "Add separate wheel sensor…"
                else "Wheel · ${wheel.takeLast(5)} · ${if (wheel in nearby) "nearby" else "not seen"}"
            val cyclingTitle = if (wheel != null) "Crank" else "Cycling speed / cadence"
            cyclingPicker.text = "$cyclingTitle · " + when {
                !cyclingEnabled() -> "off"
                device != null -> "${device.second} ${pinned?.takeLast(5).orEmpty()} nearby · change…"
                else -> "${pinned ?: "automatic"} · spin sensor to wake"
            }
            wheelSize.visibility = if (cyclingEnabled() && profilePicker.current?.circumferenceMm == null) View.VISIBLE else View.GONE
            wheelSize.text = "Wheel circumference · ${prefs().getInt("wheel_mm", 2105)} mm (speed only)"
            hrmStatus.visibility = if (hrmBox.isChecked) View.VISIBLE else View.GONE
            val selectedHrm = prefs().getString("last_hrm", null)
            val second = prefs().getString("secondary_hrm", null)
            val recentHrms = recentHeartRates().keys
            hrmPicker.text = if (selectedHrm == null) "HRM: first available · choose…"
                else "Primary · ${prefs().getString("last_hrm_name", null)} · ${selectedHrm.takeLast(5)}"
            secondHrmPicker.visibility = if (hrmBox.isChecked && selectedHrm != null) View.VISIBLE else View.GONE
            secondHrmPicker.text = if (second == null) "Add second HRM…"
                else "Second · ${prefs().getString("secondary_hrm_name", null)} · ${second.takeLast(5)}"
            hrmStatus.text = when {
                !hasPermissions() -> "HRM: Bluetooth permissions needed"
                adapter?.isEnabled != true -> "HRM: Bluetooth is off"
                second != null -> listOf("Primary" to selectedHrm, "Second" to second).joinToString(" · ") {
                    (label, addr) -> "$label ${if (addr in recentHrms) "nearby" else "not seen"}"
                }
                selectedHrm != null && selectedHrm in recentHrms ->
                    "HRM available nearby: ${hrmDevices[selectedHrm]}"
                selectedHrm == null && recentHrms.isNotEmpty() ->
                    "HRM available nearby: ${hrmDevices[recentHrms.first()]}"
                selectedHrm != null && recentHrms.isNotEmpty() ->
                    "Selected HRM not seen. Another HRM is nearby; choose a monitor or Automatic."
                else -> "HRM not seen nearby · wake/wear it and disconnect other readers"
            }
            renderTags()
        }
    }

    private fun setRecordingFullscreen(fullscreen: Boolean) {
        if (recordingFullscreen == fullscreen) return
        val controller = window.insetsController ?: return
        recordingFullscreen = fullscreen
        if (fullscreen) {
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.systemBars())
        } else {
            controller.show(WindowInsets.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_DEFAULT
        }
    }

    private fun notice(text: String?, button: String?, action: () -> Unit) {
        notice.visibility = if (text != null) View.VISIBLE else View.GONE
        notice.text = text
        noticeButton.visibility = if (button != null) View.VISIBLE else View.GONE
        noticeButton.text = button
        noticeButton.setOnClickListener { action() }
    }

    private fun describe(rec: RecorderService.Recording): String {
        val sb = StringBuilder()
        // Elapsed time and "stopping…" are at the top of the live panel.
        if (RecorderService.standby != null) sb.append("standby: back to waiting for the button after this\n")
        labelText(rec.meta.activity, rec.meta.gear).takeIf { it.isNotEmpty() }?.let { sb.append(it).append("\n") }
        rec.meta.notes.takeIf { it.isNotBlank() }?.let { sb.append(it.lines().first()).append("\n") }
        for (l in rec.links) {
            val s = l.status
            sb.append("\n").append(if (l.address == SimulatedTag.ADDRESS) "simulated" else l.address)
            s?.let { sb.append("  ").append(Protocol.positionLabel(Protocol.positionName(it.position))) }
            sb.append("\n  ")
            sb.append(when {
                !l.connected && l.packets == 0L -> "connecting…"
                !l.connected -> "link lost, reconnecting… (tag keeps recording)"
                s == null -> "setting up…"
                else -> Protocol.stateName(s.state)
            })
            l.error?.let { sb.append("\n  ! ").append(it) }
            sb.append("\n  samples ").append(l.samples)
            val rate = l.measuredRate
            if (!rate.isNaN()) sb.append("  @ %.1f Hz".format(rate))
            if (!l.accelG.isNaN()) sb.append("\n  |a| %.2f g".format(l.accelG))
            if (s != null) {
                sb.append("\n  battery ").append(s.batteryMv).append(" mV")
                if (s.flags and Protocol.FLAG_LOW_BATTERY != 0) sb.append(" LOW")
                if (s.bufferFill > 0) sb.append("  buffered ").append(s.bufferFill)
                if (s.flags and Protocol.FLAG_IMU_FAULT != 0) sb.append("\n  ! IMU fault")
            }
            val lost = maxOf(l.missingSamples, s?.samplesDropped ?: 0)
            if (lost > 0 || l.seqGaps > 0) sb.append("\n  lost ").append(lost).append(" samples, ")
                .append(l.seqGaps).append(" packets")
            if (l.reconnects > 0) sb.append("\n  reconnects ").append(l.reconnects)
            if (l.restarts > 0) sb.append(", restarted ").append(l.restarts).append("×")
            rec.logs[l.address]?.let { sb.append("\n  file ").append(size(it.bytes)) }
        }
        rec.sensors.environment?.let {
            sb.append("\n\nTemperature and humidity · ").append(it.status(SystemClock.elapsedRealtimeNanos()))
        }
        rec.cyclingLinks.forEachIndexed { i, link ->
            sb.append("\n\n")
            if (rec.cyclingLinks.size > 1) sb.append(if (i == 0) "Crank sensor · " else "Wheel sensor · ")
            sb.append(link.display()).append("\n  reconnects ").append(link.reconnects)
        }
        rec.heartRateLinks.forEachIndexed { i, link ->
            sb.append("\n\n")
            val device = if (i == 0) rec.meta.heartRate else rec.meta.secondHeartRate
            if (rec.heartRateLinks.size > 1) sb.append(if (i == 0) "Primary · " else "Second · ")
            device?.let { sb.append(it.name).append(" · ").append(it.address.takeLast(5)).append('\n') }
            sb.append(link.display()).append("\n  reconnects ").append(link.reconnects)
        }
        sb.append("\n\nGPS  ")
        val fix = rec.lastFix
        when {
            rec.gps == null -> sb.append("off")
            fix == null -> sb.append("waiting for fix…")
            else -> {
                val age = (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000_000
                sb.append("±%.0f m".format(fix.accuracy))
                if (fix.hasSpeed()) sb.append("  %.1f km/h".format(fix.speed * 3.6))
                if (age > 3) sb.append("  (${age}s old)")
                sb.append("\n     ").append(rec.gps.fixes).append(" fixes")
            }
        }
        return sb.toString()
    }

    // ---- tags list ----------------------------------------------------------

    private fun renderTags() {
        val now = SystemClock.elapsedRealtime()
        // Forget tags not heard from in a while (asleep, or out of range).
        found.values.removeAll { it.address != SimulatedTag.ADDRESS && now - it.seenAt > 30_000 }
        selected.retainAll(found.keys)
        if (rowText.keys != found.keys) {
            tagList.removeAllViews()
            rowText.clear()
            powerButtons.clear()
            if (found.isEmpty()) tagList.addView(TextView(this).apply {
                text = if (scanning) "Searching…" else "Not searching."
                textSize = 15f
            })
            for (f in found.values) tagList.addView(tagRow(f))
        }
        for (f in found.values) {
            rowText[f.address]?.text = rowDescription(f)
            // This app's own recordings hide the list, so a RECORDING tag here
            // was started elsewhere (another phone/laptop, or its button).
            // The tag refuses SLEEP while recording (BAD_STATE): Stop first.
            val recording = f.adv?.state == Protocol.STATE_RECORDING
            powerButtons[f.address]?.let { (stop, sleep) ->
                stop.isEnabled = recording
                sleep.isEnabled = !recording
            }
        }
        startButton.isEnabled = (!useTagsBox.isChecked || selected.isNotEmpty()) && hasPermissions()
        standbyButton.isEnabled = selected.any { it != SimulatedTag.ADDRESS } && hasPermissions()
    }

    private fun rowDescription(f: Found): String {
        if (f.address == SimulatedTag.ADDRESS) return "Fake 200 Hz data, no hardware needed"
        val a = f.adv ?: return "${f.address}  ${f.rssi} dBm"
        val parts = mutableListOf(Protocol.stateName(a.state),
            Protocol.positionLabel(Protocol.positionName(a.position)),
            "${a.batteryMv} mV", "${f.rssi} dBm")
        if (a.version != Protocol.VERSION) parts.add(0, "protocol v${a.version}, update needed")
        return parts.joinToString(" · ")
    }

    private fun tagRow(f: Found): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(CheckBox(this).apply {
            text = f.name
            textSize = 17f
            isChecked = f.address in selected
            setOnCheckedChangeListener { b, on ->
                if (on && selected.size >= 2) {
                    b.isChecked = false
                    toast("At most two tags")
                } else if (on) selected.add(f.address) else selected.remove(f.address)
                userPicked = true
                startButton.isEnabled = (!useTagsBox.isChecked || selected.isNotEmpty()) && hasPermissions()
                standbyButton.isEnabled = selected.any { it != SimulatedTag.ADDRESS }
            }
        })
        val desc = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.muted))
            setPadding(dp(32), 0, 0, 0)
        }
        rowText[f.address] = desc
        row.addView(desc)
        if (f.address != SimulatedTag.ADDRESS) {
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(28), 0, 0, 0)
            }
            fun b(into: LinearLayout, label: String, cmd: ByteArray, done: String, onOk: () -> Unit = {}) =
                Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener { oneShot(f.address, cmd, done, onOk) }
                    into.addView(this)
                }
            b(buttons, "Blink", Protocol.identify(5), "Blinking")
            buttons.addView(Button(this).apply {
                text = "Body location…"
                isAllCaps = false
                setOnClickListener { pickBodyLocation(f) }
            })
            row.addView(buttons)
            // Own line: more buttons don't fit, and it keeps the ones that
            // end something apart from the harmless ones.
            val power = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(28), 0, 0, 0)
            }
            // Without Data notifications the tag drops what it still has
            // buffered and goes READY at once (whoever started it loses
            // that tail).
            val stop = b(power, "Stop", Protocol.stop(), "Stopped")
            // System OFF: the tag stops advertising, so drop it from the list
            // now rather than after the 30 s timeout. Only its button (or,
            // once it works, motion) wakes it again.
            val sleep = b(power, "Sleep", Protocol.sleep(),
                "Asleep. Press its button to wake it") { found.remove(f.address) }
            powerButtons[f.address] = stop to sleep
            row.addView(power)
        }
        return row
    }

    /** Stores on the tag where it is worn. */
    private fun pickBodyLocation(f: Found) {
        val locations = Protocol.BODY_LOCATIONS
        AlertDialog.Builder(this)
            .setTitle("Where is the tag worn?")
            .setSingleChoiceItems(locations.map { it.label }.toTypedArray(), f.adv?.position ?: -1) { d, i ->
                d.dismiss()
                oneShot(f.address, Protocol.setPosition(locations[i].value), "Set to ${locations[i].label.lowercase()}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Connect just long enough to send one Control command. */
    private fun oneShot(address: String, cmd: ByteArray, okText: String, onOk: () -> Unit = {}) {
        if (!hasPermissions()) return
        toast("Connecting…")
        stopScan() // scanning slows connection setup on many phones
        val quiet = object : TagLink.Listener {
            override fun onInfo(link: TagLink, raw: ByteArray) {}
            override fun onRecord(link: TagLink, kind: Int, elapsedNs: Long, payload: ByteArray) {}
        }
        GattTag(this, address, quiet, oneShot = cmd, onOneShotDone = { err ->
            ui.post {
                toast(err?.let { "Failed: $it" } ?: okText)
                if (err == null) onOk()
                // The tag readvertises with the new state/position.
                if (!isFinishing) refresh()
            }
        }).start()
    }

    private fun recentThermometers() = thermometers.filterValues {
        SystemClock.elapsedRealtime() - it.first < 60_000
    }

    private fun pickThermometer() {
        val choices = recentThermometers().toList()
        val dialog = AlertDialog.Builder(this).setTitle("Temperature and humidity")
            .setNegativeButton("Cancel", null)
        if (choices.isEmpty()) {
            dialog.setMessage("Use unencrypted BTHome v2 with both readings in one broadcast. Wait for a reading and reopen this list.")
        } else {
            dialog.setItems(choices.map { (address, sensor) -> "$address · ${sensor.second}" }.toTypedArray()) { _, i ->
                prefs().edit().putString("environment_address", choices[i].first).apply()
                refresh()
            }
        }
        dialog.show()
    }

    private fun recentHeartRates() = hrmDevices.filterKeys {
        SystemClock.elapsedRealtime() - (hrmSeenAt[it] ?: 0) < 15_000
    }

    /** Pin both devices for a pair so reconnects cannot put the same sensor in both files. */
    private fun pickSensor(heart: Boolean, second: Boolean) {
        val firstKey = if (heart) "last_hrm" else "cycling_address"
        val secondKey = if (heart) "secondary_hrm" else "wheel_address"
        val first = prefs().getString(firstKey, null)
        val other = prefs().getString(secondKey, null)
        val nearby = if (heart) recentHeartRates() else recentCycling().mapValues { it.value.second }
        val choices = nearby.filterKeys { it != first && it != other }.keys.toList()
        val labels = buildList {
            if (second || !heart) add("Off")
            if (!second) add(if (heart) "Automatic: first available HRM" else "Automatic · first available")
            if (other != null) add(if (heart) "Swap primary and second" else "Swap crank and wheel")
        }
        val title = when {
            heart -> if (second) "Second heart-rate monitor" else "Primary heart-rate monitor"
            second -> "Wheel speed sensor"
            else -> "Cycling speed / cadence"
        }
        val items = labels + choices.map { "${nearby[it]} · $it" }
        val hint = when {
            second && other != null -> "Choose Off to keep just the first device."
            second && choices.isEmpty() -> "Wake another sensor, then reopen this list."
            !second && other != null -> "Automatic selection removes the second sensor."
            !second && heart -> "Choose a specific monitor to add a second one."
            !second -> "For two sensors, select the crank sensor first."
            else -> "Select a different nearby sensor."
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(8))
            addView(TextView(context).apply { text = title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD })
            addView(TextView(context).apply { text = hint; textSize = 15f; setPadding(0, dp(6), 0, 0) })
        }
        AlertDialog.Builder(this).setCustomTitle(heading)
            .setItems(items.toTypedArray()) { _, index ->
                val address = choices.getOrNull(index - labels.size)
                val edit = prefs().edit()
                fun pin(key: String, addr: String?) {
                    edit.putString(key, addr)
                    if (heart) {
                        val oldKey = if (addr == first) firstKey else secondKey
                        edit.putString("${key}_name", addr?.let { nearby[it] ?: prefs().getString("${oldKey}_name", it) })
                    }
                }
                when {
                    other != null && index == labels.lastIndex -> {
                        pin(firstKey, other)
                        pin(secondKey, first)
                    }
                    second -> pin(secondKey, address)
                    else -> {
                        if (!heart) edit.putBoolean("record_cycling", index != 0)
                        pin(firstKey, address)
                        if (address == null) pin(secondKey, null)
                    }
                }
                edit.apply()
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun recentCycling() = cyclingDevices.filterValues {
        SystemClock.elapsedRealtime() - it.first < 15_000
    }

    private fun startRecording() {
        if (useTagsBox.isChecked && selected.isEmpty()) return
        stopScan()
        RecorderService.start(this, if (useTagsBox.isChecked) selected.toList() else emptyList(), gps = gpsBox.isChecked && hasLocation(), label(),
            hrm = hrmBox.isChecked, hrmAddress = prefs().getString("last_hrm", null))
        if (useTagsBox.isChecked) rememberTags()
        resetTagSelection()
        ui.postDelayed({ refresh() }, 200)
    }

    private fun enterStandby() {
        val tags = selected.filter { it != SimulatedTag.ADDRESS }
        if (tags.isEmpty()) return
        stopScan()
        // From here, while the app is visible: Android only lets a foreground
        // service use GPS in the background if it was started in the foreground.
        RecorderService.standby(this, tags, gps = gpsBox.isChecked && hasLocation(), label(),
            hrm = hrmBox.isChecked, hrmAddress = prefs().getString("last_hrm", null))
        rememberTags()
        resetTagSelection()
        ui.postDelayed({ refresh() }, 200)
    }

    private fun resetTagSelection() {
        selected.clear()
        userPicked = false
        // Rebuild checkboxes even if the same tags are still nearby on return.
        rowText.clear()
        tagList.removeAllViews()
    }

    /** Prefer the same tags next time, see [autoSelect]. */
    private fun rememberTags() {
        prefs().edit().putStringSet(PREF_TAGS, selected.filter { it != SimulatedTag.ADDRESS }.toSet()).apply()
    }

    /**
     * Tick tags as they show up, so the usual case is just pressing Start.
     * At most two; a tag used last time takes the place of one that wasn't.
     */
    private fun autoSelect(addr: String) {
        if (userPicked) return
        val remembered = prefs().getStringSet(PREF_TAGS, emptySet())!!
        if (selected.size < 2) selected.add(addr)
        else if (addr in remembered) selected.firstOrNull { it !in remembered }?.let {
            selected.remove(it)
            selected.add(addr)
        }
    }

    // ---- scanning -----------------------------------------------------------

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val addr = r.device.address
            BTHome.read(r.scanRecord)?.let {
                thermometers[addr] = SystemClock.elapsedRealtime() to it.display()
                return
            }
            val services = r.scanRecord?.serviceUuids.orEmpty()
            val cycling = ParcelUuid(Cycling.SERVICE) in services
            val heart = ParcelUuid(HeartRate.SERVICE) in services
            if (cycling) {
                cyclingDevices[addr] = SystemClock.elapsedRealtime() to
                    (r.scanRecord?.deviceName ?: r.device.name ?: "Cycling sensor")
            }
            if (heart) {
                hrmSeenAt[addr] = SystemClock.elapsedRealtime()
                hrmDevices[addr] = r.scanRecord?.deviceName ?: r.device.name ?: "Heart-rate monitor"
            }
            if (cycling || heart || ParcelUuid(Protocol.SERVICE) !in services) return
            val f = found.getOrPut(addr) {
                autoSelect(addr)
                Found(addr, r.scanRecord?.deviceName ?: r.device.name ?: "BladeTag-" +
                    addr.takeLast(5).replace(":", ""))
            }
            f.rssi = r.rssi
            f.seenAt = SystemClock.elapsedRealtime()
            r.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID)?.let { f.adv = Protocol.parseAdv(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            notice("Bluetooth scan failed ($errorCode).", null) {}
        }
    }

    private fun startScan() {
        if (scanning) return
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter, ScanFilter.Builder().setServiceData(BTHome.uuid, byteArrayOf()).build(), ScanFilter.Builder().setServiceUuid(ParcelUuid(Cycling.SERVICE)).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(HeartRate.SERVICE)).build()), settings, scanCallback)
        scanning = true
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        if (!hasPermissions()) return
        getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner?.stopScan(scanCallback)
    }

    // ---- sessions -----------------------------------------------------------

    private val shareButtons = mutableListOf<Button>()

    private fun sharingButton() = Button(this).apply {
        isAllCaps = false
        shareButtons.add(this)
        setOnClickListener {
            if (Sharing.link != null) {
                val selectedLink = Sharing.link
                AlertDialog.Builder(this@MainActivity).setTitle(Sharing.status)
                    .setMessage("Anyone with the link can see this route.")
                    .setPositiveButton("Send link") { _, _ ->
                        Sharing.link?.takeIf { it == selectedLink }?.let { link ->
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, link)
                            }, "Send route"))
                        }
                    }.setNegativeButton("Stop sharing") { _, _ -> if (selectedLink == Sharing.link) Sharing.stop() }.show()
            } else RecorderService.current?.let { shareDialog(it, null) }
        }
    }

    private fun shareDialog(rec: RecorderService.Recording?, saved: Sessions.Summary?) {
        if (Sharing.busy) return toast("Stop the current share first")
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(12))
        }
        fields.addView(TextView(this).apply {
            text = if (saved == null) "Share new GPS positions, speed and altitude until recording ends. Anyone with the link can follow."
                else "Share the entire GPS route including start and end for one hour. Anyone with the link can view it."
        })
        val server = EditText(this).apply {
            hint = "https://live.example.org"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(Sharing.prefs.getString("server", if (BuildConfig.DEBUG) "http://127.0.0.1:8787" else ""))
        }
        val key = EditText(this).apply {
            hint = "Server creation key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Sharing.prefs.getString("key", ""))
        }
        fields.addView(server)
        fields.addView(key)
        val hr = CheckBox(this).apply { text = "Heart rate" }
        val tag = CheckBox(this).apply { text = "Tag cadence" }
        if (rec?.heartRateLink != null) fields.addView(hr)
        if (rec?.links?.isNotEmpty() == true) fields.addView(tag)
        AlertDialog.Builder(this).setTitle(if (saved == null) "Share live session" else "Share saved route")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create link", null).show().apply {
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val url = server.text.toString().trim().trimEnd('/')
                    val secret = key.text.toString().trim()
                    if (!Sharing.valid(url)) server.error = "Enter an HTTPS origin without a path"
                    else if (secret.length < 32 || secret.any { it.code !in 33..126 }) key.error = "Check the key"
                    else if (url != Sharing.prefs.getString("server", url) && secret == Sharing.prefs.getString("key", "")) {
                        key.error = "Use a separate key for each server"
                    } else {
                        Sharing.start(url, secret, rec, saved?.dir, hr.isChecked, tag.isChecked)
                        dismiss()
                    }
                }
            }
    }

    private fun refreshSessions() {
        io.execute {
            val active = RecorderService.current?.dir
            Sessions.explainUnfinished(this, active)
            val list = Sessions.list(this)
            ui.post { renderSessions(list.filter { it.dir != active }) }
        }
    }

    private fun renderSessions(list: List<Sessions.Summary>) {
        sessionList.removeAllViews()
        if (list.isEmpty()) {
            sessionList.addView(TextView(this).apply { text = "None yet."; textSize = 15f })
            return
        }
        val startFormat = DateTimeFormatter.ofPattern("EEEE, d MMM HH:mm", Locale.ENGLISH)
            .withZone(ZoneId.systemDefault())
        val folderFormat = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        for (s in list) {
            val folderLabel = s.dir.name.removePrefix("session-")
            val start = s.json?.startUtc ?: try {
                LocalDateTime.parse(folderLabel, folderFormat).toInstant(ZoneOffset.UTC)
            } catch (_: DateTimeParseException) {
                null
            }
            val started = start?.let { startFormat.format(it) } ?: folderLabel
            val d = s.durationS
            val why = s.json?.let { j ->
                EndReason.label(j.endReason)?.let { r -> j.endDetail?.let { "$r: ${it.take(60)}" } ?: r }
            }
            val stats = buildList {
                if (d != null) add("Duration %d:%02d:%02d".format(d / 3600, d / 60 % 60, d % 60))
                s.distanceM?.let { add("Distance %.2f km".format(it / 1000)) }
            }
            val feet = s.json?.tags?.filter { TagLog.fileName(it.address) in s.tagFiles }?.joinToString(" + ") {
                if (it.simulated) "simulated" else Protocol.positionLabel(it.position).lowercase()
            }?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
            val sensors = buildList {
                if (s.gpsFixes > 0) add("🌐 GPS")
                if (s.hasCycling) add("🚲 Cycling sensor")
                if (s.hasHeartRate) add("❤️ HRM")
                val tags = s.tagFiles.size
                if (tags > 0) add("🦶 $tags ${if (tags == 1) "tag" else "tags"}$feet")
            }
            val fake = "SIMULATED".takeIf { s.json?.simulated == true }
            val what = s.json?.let { labelText(it.activity, it.gear) }?.takeIf { it.isNotEmpty() }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.panel)
                setPadding(dp(14), dp(12), dp(14), dp(4))
            }
            sessionList.addView(card, lp(dp(12)))
            card.addView(heading(started).apply { textSize = 17f })
            card.addView(TextView(this).apply {
                text = buildList {
                    listOfNotNull(fake, what).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
                    if (stats.isNotEmpty()) add(stats.joinToString(" · "))
                    if (sensors.isNotEmpty()) add(sensors.joinToString(" · "))
                    add(listOfNotNull("Unfinished".takeIf { d == null }, why, size(s.bytes)).joinToString(" · "))
                }.joinToString("\n")
                textSize = 14f
                setPadding(0, dp(10), 0, 0)
            })
            s.json?.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                card.addView(TextView(this).apply {
                    text = notes
                    textSize = 14f
                    setTypeface(typeface, Typeface.ITALIC)
                })
            }
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun action(icon: Int, label: String, onClick: () -> Unit) {
                buttons.addView(sessionAction(icon, label, onClick), LinearLayout.LayoutParams(0, dp(48), 1f))
            }
            action(R.drawable.ic_session_view, "View") { viewSession(s, started) }
            if (s.json != null) action(R.drawable.ic_session_edit, "Edit") { edit(s, s.json) }
            action(R.drawable.ic_session_share, "Share") { export(s) }
            action(R.drawable.ic_session_delete, "Delete") { confirmDelete(s) }
            if (s.gpsFixes > 0) buttons.addView(Button(this).apply {
                text = "Link"
                isAllCaps = false
                setOnClickListener { shareDialog(null, s) }
            })
            card.addView(buttons)
        }
    }

    private fun sessionAction(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
        val style = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        background = style.getDrawable(0)
        style.recycle()
        setImageResource(icon)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        contentDescription = label
        tooltipText = label
        setOnClickListener { onClick() }
    }

    private fun viewSession(session: Sessions.Summary, title: String) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 18f
                isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val close = sessionAction(R.drawable.ic_session_close, "Close") { dialog.dismiss() }
            addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        root.addView(header)
        val body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val status = TextView(this).apply { text = "Loading recording…" }
        body.addView(status)
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(-1, -1)

        io.execute {
            val result = runCatching { RecordedSession(session) }
            ui.post {
                if (!dialog.isShowing || isFinishing || isDestroyed) return@post
                val data = result.getOrElse {
                    status.text = "Could not read this recording."
                    return@post
                }
                val details = ScrollView(this).apply {
                    isFillViewport = true
                    addView(LivePanel(this@MainActivity).apply { showRecorded(data, session.distanceM) })
                }
                body.removeAllViews()
                body.addView(details, FrameLayout.LayoutParams(-1, -1))
                if (data.route.isNotEmpty()) {
                    val map = SessionStreetMap(this, data.route).apply { visibility = View.GONE }
                    body.addView(map, FrameLayout.LayoutParams(-1, -1))
                    dialog.setOnDismissListener { map.close() }
                    fun tab(label: String) = RadioButton(this).apply {
                        id = View.generateViewId()
                        text = label
                        textSize = 16f
                        gravity = Gravity.CENTER
                        setButtonDrawable(android.R.color.transparent)
                    }
                    val stats = tab("Stats")
                    val route = tab("Map")
                    val tabs = RadioGroup(this).apply {
                        orientation = RadioGroup.HORIZONTAL
                        addView(stats, RadioGroup.LayoutParams(0, dp(48), 1f))
                        addView(route, RadioGroup.LayoutParams(0, dp(48), 1f))
                        stats.setTypeface(null, Typeface.BOLD)
                        check(stats.id)
                        setOnCheckedChangeListener { _, checked ->
                            val showStats = checked == stats.id
                            details.visibility = if (showStats) View.VISIBLE else View.GONE
                            map.visibility = if (showStats) View.GONE else View.VISIBLE
                            if (!showStats) map.load()
                            stats.setTypeface(null, if (showStats) Typeface.BOLD else Typeface.NORMAL)
                            route.setTypeface(null, if (showStats) Typeface.NORMAL else Typeface.BOLD)
                        }
                    }
                    root.addView(tabs, 1)
                }
            }
        }
    }

    private fun export(s: Sessions.Summary) {
        toast("Saving to Downloads/blading-tag…")
        io.execute {
            val result = runCatching { Sessions.exportZip(this, s.dir) }
            ui.post {
                result.onSuccess { uri ->
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), s.dir.name))
                }.onFailure { toast("Export failed: ${it.message}") }
            }
        }
    }

    private fun notesField(current: String) = EditText(this).apply {
        hint = "e.g. crossovers, double push, uphill"
        setText(current)
        setSelection(text.length)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }

    /** Description, activity, gear and body location of each tag for a saved session. */
    private fun edit(s: Sessions.Summary, json: SessionJson) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(TextView(this).apply { text = "Description"; textSize = 15f })
        val field = notesField(json.notes)
        box.addView(field)
        box.addView(TextView(this).apply { text = "Activity"; textSize = 15f }, lp(dp(16)))
        val activities = ActivityKind.PICKABLE + ActivityKind.UNKNOWN
        val activitySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                activities.map { it.label })
            setSelection(activities.indexOf(json.activity))
        }
        box.addView(activitySpinner)
        val gearTitle = TextView(this).apply { textSize = 15f }
        box.addView(gearTitle, lp(dp(16)))
        val gear = gearField(json.gear)
        box.addView(gear)
        val picker = gearSettings.Picker(remember = false)
        box.addView(picker)
        val reviewForm = RideReviewForm(this, json.review)
        box.addView(reviewForm, lp(dp(12)))
        val original = if (json.activity.hasProfiles && json.gear.isNotBlank())
            json.profile ?: GearProfile(json.activity, json.gear) else null
        var shown: ActivityKind? = null
        fun showGear(a: ActivityKind) {
            if (shown == a) return
            shown = a
            reviewForm.visibility = if (a == ActivityKind.CYCLING) View.VISIBLE else View.GONE
            gear.visibility = if (a.hasProfiles) View.GONE else View.VISIBLE
            picker.show(a, original?.takeIf { it.activity == a })
            gear.setText(if (a == json.activity) json.gear else "")
            gearTitle.text = a.gear
            gear.hint = a.gearHint
            val names = if (a == ActivityKind.UNKNOWN) ActivityKind.PICKABLE.flatMap { gearNames(it) }.distinct()
                        else gearNames(a)
            gear.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, names))
        }
        showGear(json.activity)
        activitySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) =
                showGear(activities[pos])
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        val locations = Protocol.BODY_LOCATIONS
        val choices = json.tags.map { t ->
            box.addView(TextView(this).apply {
                text = if (t.address == SimulatedTag.ADDRESS) "Simulated tag" else "Tag ${t.address}"
                textSize = 15f
            }, lp(dp(16)))
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                    locations.map { it.label })
                setSelection(locations.indexOfFirst { it.name == t.position }.coerceAtLeast(0))
            }
            box.addView(spinner)
            t to spinner
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(s.dir.name)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val review = if (reviewForm.visibility == View.VISIBLE) reviewForm.read() ?: return@setOnClickListener else null
            val notes = field.text.toString().trim()
            val feet = choices.associate { (t, spinner) ->
                t.address to locations[spinner.selectedItemPosition].name
            }
            val activity = activities[activitySpinner.selectedItemPosition]
            val gearName = if (activity.hasProfiles) picker.current?.name.orEmpty() else gear.text.toString().trim()
            // Leave the original JSON untouched for notes-only edits, including legacy sessions.
            val profile = picker.current?.takeUnless { it == original }
            if (activity == ActivityKind.WALKING && gearName.isNotEmpty()) rememberGear(activity, gearName, asLast = false)
            io.execute {
                val r = runCatching { SessionJson.edit(s.dir, notes, feet, activity, gearName, profile, review) }
                ui.post { r.onFailure { toast("Saving failed: ${it.message}") } }
                refreshSessions()
            }
            dialog.dismiss()
        }
    }

    private fun confirmDelete(s: Sessions.Summary) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${s.dir.name}?")
            .setMessage("This removes the recording from the phone. Exported copies in Downloads stay.")
            .setPositiveButton("Delete") { _, _ ->
                if (Sharing.prefs.getString("saved", null) == s.dir.name) Sharing.stop()
                io.execute { s.dir.deleteRecursively(); refreshSessions() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- helpers ------------------------------------------------------------

    private fun hasGpsHardware() = packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)

    private fun infoPage(): ScrollView {
        val repo = "https://github.com/JohnAZoidberg/blading-tag"
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        fun paragraph(value: String) {
            column.addView(TextView(this).apply {
                text = value
                textSize = 16f
                setTextIsSelectable(true)
            }, lp(dp(8)))
        }
        fun link(label: String, path: String) {
            column.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("$repo/$path")))
                    } catch (_: android.content.ActivityNotFoundException) {
                        toast("No browser available")
                    }
                }
            }, lp(dp(8)))
        }

        column.addView(heading("Installed build"))
        val built = java.time.Instant.ofEpochSecond(BuildConfig.BUILD_TIME)
        val format = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm z")
            .withZone(java.time.ZoneId.systemDefault())
        paragraph("Built ${format.format(built)} · ${BuildConfig.BUILD_TYPE}")
        val revision = BuildConfig.REVISION
        if (revision == "unknown") paragraph("Commit unavailable")
        else link("View commit ${revision.take(10)}", "commit/$revision")

        column.addView(heading("Hardware support"), lp(dp(24)))
        val hasBle = packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        paragraph("Bluetooth LE: ${if (hasBle) "Yes" else "No"}")
        paragraph("GPS: ${if (hasGpsHardware()) "Yes" else "No"}")

        column.addView(heading("Updates"), lp(dp(24)))
        paragraph("Open the downloaded APK and confirm the update in Android.")
        if (BuildConfig.DEBUG) {
            paragraph("GitHub APKs use a different signing key. Export your sessions before uninstalling this debug build.")
        }
        link("Download latest release", "releases/latest/download/blading-tag.apk")
        paragraph("The latest successful build from main may include experimental changes.")
        link("Download latest main build", "releases/download/main-build/blading-tag.apk")
        return ScrollView(this).apply { addView(column) }
    }

    private fun sensorSwitch() = Switch(this).apply {
        minHeight = dp(48)
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        switchPadding = dp(8)
    }

    private fun section(title: String) = heading(title.uppercase()).apply {
        textSize = 13f
        letterSpacing = 0.1f
        setTextColor(getColor(R.color.muted))
        isAccessibilityHeading = true
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t
        setTextColor(getColor(R.color.ink))
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun lp(topMargin: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { this.topMargin = topMargin }

    private fun size(bytes: Long) =
        if (bytes < 1_000_000) "%d kB".format(bytes / 1000) else "%.1f MB".format(bytes / 1e6)

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    /** Only the permissions the app can't work without; location is optional (no gps.csv without it). */
    private fun hasPermissions() = REQUIRED.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun hasLocation() = checkSelfPermission(LOCATION) == PackageManager.PERMISSION_GRANTED

    /** REQUIRED, plus location if GPS recording is switched on. */
    private fun wantedPermissions() =
        if (gpsBox.isChecked) REQUIRED + LOCATION else REQUIRED

    private fun prefs() = getSharedPreferences("bladingtag", MODE_PRIVATE)

    private fun openAppSettings() {
        if (REQUIRED.any { shouldShowRequestPermissionRationale(it) } ||
            REQUIRED.none { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(wantedPermissions(), REQ_PERMISSIONS)
        } else {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", packageName, null)))
        }
    }

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val FRAME_MS = 50L
        private val REQUIRED = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        /** Only needed for the optional GPS track. */
        private const val LOCATION = Manifest.permission.ACCESS_FINE_LOCATION
        private const val PREF_GPS = "record_gps"
        private const val PREF_ACTIVITY = "activity"
        /** + activity key: the gear last used, and the names used before (newline separated). */
        private const val PREF_GEAR = "gear_"
        private const val PREF_GEAR_NAMES = "gear_names_"
        /** Addresses ticked for the last recording or standby. */
        private const val PREF_TAGS = "last_tags"
    }
}
