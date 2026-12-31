package app.bladingtag

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import java.io.File

/**
 * Foreground service that owns a recording: the tag links, GPS and the
 * session files. It keeps running with the screen off and the app in the
 * background (and holds a partial wake lock so BLE callbacks and file
 * writes aren't deferred during a 3 h skate).
 *
 * The activity reads the live state from [current]; there's only ever one
 * recording, in this process, so no binder is needed.
 *
 * [split] ends the session and starts the next one without touching the tag
 * links: the tags keep recording and only the files change, so no sample is
 * lost at the cut and there's no reconnect.
 *
 * **Standby** ([standby]): armed from the app, the service waits in the
 * foreground with a filtered BLE scan for one of its tags advertising
 * RECORDING, i.e. started with its button. Then it records from all of its
 * tags (starting the others) as if Start had been tapped; the tag's buffer
 * covers the few seconds until the phone notices. A tag's button stopping
 * it ends the recording, and the service goes back to waiting until standby
 * is left. Because the service is already in the foreground when the
 * recording starts, Android allows it BLE and GPS with the app in the
 * background and the screen off.
 */
@SuppressLint("MissingPermission") // the activity only arms standby/records with BLE permissions
class RecorderService : Service(), TagLink.Listener {

    /** Live state of the running recording's current session, for the UI. A split replaces it. */
    class Recording(
        val dir: File,
        val meta: SessionMeta,
        val links: List<TagLink>,
        val logs: Map<String, TagLog>,
        val gps: GpsLog?,
        val heartRateLinks: List<HeartRateLink>,
        val cyclingLinks: List<CyclingLink>,
    ) {
        internal val sensors = SensorLogs(dir, heartRateLinks.size, cyclingLinks.size, meta.environmentAddress != null)
        val heartRateLink get() = heartRateLinks.firstOrNull()
        val secondHeartRateLink get() = heartRateLinks.getOrNull(1)
        val cyclingLink get() = cyclingLinks.firstOrNull()
        val wheelLink get() = cyclingLinks.lastOrNull()
        fun stopSensors() {
            heartRateLinks.forEach { it.stop() }
            cyclingLinks.forEach { it.stop() }
        }
        val startElapsedNs get() = meta.startElapsedNs
        @Volatile var lastFix: Location? = null
        @Volatile var stopping = false
        /** Distance from GPS speed, like gps_frame() in the host analysis. */
        @Volatile var distanceM = 0.0
        /** Push rate and speed once a second (main thread). */
        val trend = Trend()
        internal val lapDetector = if (gps != null) LapDetector.forActivity(meta.activity) else null
        internal val route = ArrayList<RecordedSession.Point>() // Main thread
    }

    /** What a recording is of: session.json "activity" and "gear". */
    data class Label(val activity: ActivityKind, val gear: String, val profile: GearProfile? = null)

    /** Armed standby: which tags to watch and record, whether to record GPS, and what it'll be. */
    class Standby(val addresses: List<String>, val gps: Boolean, val label: Label, val hrm: Boolean, val hrmAddress: String?)

    private val main = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var locationListener: LocationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        saveOnCrash()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (current == null) {
                begin(intent.getStringArrayExtra(EXTRA_ADDRESSES)?.toList().orEmpty(),
                    intent.getBooleanExtra(EXTRA_GPS, true), label(intent),
                    intent.getBooleanExtra(EXTRA_HRM, false), intent.getStringExtra(EXTRA_HRM_ADDRESS))
            }
            ACTION_STOP -> end(intent.getStringExtra(EXTRA_REASON) ?: EndReason.STOP)
            ACTION_SPLIT -> split()
            ACTION_STANDBY -> if (current == null && standby == null) {
                arm(intent.getStringArrayExtra(EXTRA_ADDRESSES)?.toList().orEmpty(),
                    intent.getBooleanExtra(EXTRA_GPS, true), label(intent),
                    intent.getBooleanExtra(EXTRA_HRM, false), intent.getStringExtra(EXTRA_HRM_ADDRESS))
            }
            ACTION_LEAVE_STANDBY -> disarm()
        }
        return START_NOT_STICKY
    }

    private fun label(intent: Intent) =
        Label(ActivityKind.of(intent.getStringExtra(EXTRA_ACTIVITY)), intent.getStringExtra(EXTRA_GEAR).orEmpty(),
            intent.getStringExtra(EXTRA_PROFILE)?.let { GearProfile.parse(org.json.JSONObject(it)) })

    /** [wantGps]: the user's choice; GPS also needs the location permission. */
    private fun begin(addresses: List<String>, wantGps: Boolean, label: Label, hrm: Boolean, hrmAddress: String?) {
        val hasLocation = wantGps && granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (standby == null) {
            startForeground(NOTIFICATION_ID, notification("Starting…"), fgsTypes(hasLocation))
        } else {
            // Already in the foreground with these types since arm(). Calling
            // startForeground again now, from the background, could lose the
            // location type.
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification("Starting…"))
        }

        val startUtc = System.currentTimeMillis()
        val startElapsed = SystemClock.elapsedRealtimeNanos()
        val dir = newSessionDir(startUtc)
        val meta = SessionMeta(BuildConfig.VERSION_NAME, startUtc, startElapsed,
            addresses.map { TagMeta(it).apply { simulated = it == SimulatedTag.ADDRESS } })
        meta.activity = label.activity
        meta.gear = label.gear
        meta.profile = label.profile
        val prefs = getSharedPreferences("bladingtag", MODE_PRIVATE)
        if (prefs.getBoolean("record_environment", false)) {
            meta.environmentAddress = prefs.getString("environment_address", null)
        }
        if (prefs.getBoolean("record_cycling", false)) meta.wheelMm = label.profile?.circumferenceMm ?: prefs.getInt("wheel_mm", 2105)
        val hearts = sensorAddresses(hrm, hrmAddress, prefs.getString("secondary_hrm", null))
        val bikes = sensorAddresses(meta.wheelMm != null, prefs.getString("cycling_address", null),
            prefs.getString("wheel_address", null))
        meta.heartRateEnabled = hrm
        hrmAddress?.takeIf { hrm }?.let {
            meta.heartRate = HeartRateMeta(it, prefs.getString("last_hrm_name", null) ?: "Primary HRM")
        }
        hearts.getOrNull(1)?.let {
            meta.secondHeartRate = HeartRateMeta(it, prefs.getString("secondary_hrm_name", null) ?: "Second HRM")
        }
        meta.cyclingAddress = bikes.firstOrNull()
        meta.wheelAddress = bikes.getOrNull(1)
        writeSessionJson(dir, meta)

        val logs = addresses.associateWith { TagLog(File(dir, TagLog.fileName(it))) }
        val links = addresses.map { addr ->
            if (addr == SimulatedTag.ADDRESS) SimulatedTag(this) else GattTag(this, addr, this)
        }
        val gps = if (hasLocation) GpsLog(File(dir, "gps.csv")) else null
        val heartLinks = hearts.mapIndexed { index, address ->
            HeartRateLink(this, address, onDevice = { device ->
                current?.takeUnless { it.stopping }?.let { r ->
                    synchronized(r.meta) {
                        if (index == 0) r.meta.heartRate = device else r.meta.secondHeartRate = device
                        writeSessionJson(r.dir, r.meta)
                    }
                    if (address != null) prefs.edit()
                        .putString(if (index == 0) "last_hrm_name" else "secondary_hrm_name", device.name).apply()
                }
            }, onPacket = { ns, raw, bpm ->
                current?.takeUnless { it.stopping }?.let { r ->
                    r.sensors.hearts[index].append(ns, raw)
                    if (index == 0) r.trend.observeHeartRate(bpm)
                }
            })
        }
        val cyclingLinks = bikes.mapIndexed { index, address ->
            val role = when {
                bikes.size == 1 -> Cycling.Role.SINGLE
                index == 0 -> Cycling.Role.CRANK
                else -> Cycling.Role.WHEEL
            }
            CyclingLink(this, address, requireNotNull(meta.wheelMm), role, { addr, _ ->
                current?.takeUnless { it.stopping }?.let { r ->
                    synchronized(r.meta) {
                        if (index == 0) r.meta.cyclingAddress = addr else r.meta.wheelAddress = addr
                        writeSessionJson(r.dir, r.meta)
                    }
                }
            }, { ns, raw, reading ->
                current?.takeUnless { it.stopping }?.sensors?.bikes?.get(index)?.append(ns, raw, reading)
            })
        }
        val rec = Recording(dir, meta, links, logs, gps, heartLinks, cyclingLinks)
        current = rec
        environmentScan.run()

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bladingtag:recording")
            .apply { acquire(12 * 3600 * 1000L) }
        if (gps != null) startGps()
        links.forEach { it.start() }
        cyclingLinks.forEach { it.start() }
        heartLinks.forEach { it.start() }
        Log.i(TAG, "recording to $dir with ${addresses.size} tag(s), gps=${gps != null}")
        main.postDelayed(tick, TICK_MS)
        main.postDelayed(liveTick, LIVE_TICK_MS)
    }

    private fun fgsTypes(location: Boolean): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (location) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        return types
    }

    // ---- standby ------------------------------------------------------------

    /** [wantGps]: as for [begin]. Must be called while the app is visible. */
    private fun arm(addresses: List<String>, wantGps: Boolean, label: Label, hrm: Boolean, hrmAddress: String?) {
        val hasLocation = wantGps && granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val tags = addresses.filter { it != SimulatedTag.ADDRESS }
        if (tags.isEmpty()) { stopSelf(); return }
        startForeground(NOTIFICATION_ID, standbyNotification(), fgsTypes(hasLocation))
        standby = Standby(tags, hasLocation, label, hrm, hrmAddress)
        Log.i(TAG, "standby for $tags, gps=$hasLocation")
        startStandbyScan()
    }

    /** Leave standby. A recording in progress carries on; it stops the service when it ends. */
    private fun disarm() {
        if (standby == null) return
        standby = null
        stopStandbyScan()
        Log.i(TAG, "standby left")
        if (current == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            current?.let { rec ->
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification(summary(rec)))
            }
        }
    }

    private val environmentCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rec = current ?: return
            if (rec.stopping || result.timestampNanos < rec.meta.startElapsedNs ||
                result.device.address != rec.meta.environmentAddress) return
            val reading = BTHome.read(result.scanRecord) ?: return
            rec.sensors.environment?.append(result.timestampNanos, reading)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "Environment scan failed: $errorCode")
            retryEnvironmentScan()
        }
    }

    private fun retryEnvironmentScan() {
        main.removeCallbacks(environmentScan)
        main.postDelayed(environmentScan, SCAN_RETRY_MS)
    }

    private var environmentScanner: android.bluetooth.le.BluetoothLeScanner? = null

    private fun stopEnvironmentScan() {
        main.removeCallbacks(environmentScan)
        runCatching { environmentScanner?.stopScan(environmentCallback) }
        environmentScanner = null
    }

    private val environmentScan = object : Runnable {
        override fun run() {
            stopEnvironmentScan()
            val address = current?.takeUnless { it.stopping }?.meta?.environmentAddress ?: return
            val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
                ?: return retryEnvironmentScan()
            val filter = ScanFilter.Builder().setDeviceAddress(address).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
            environmentScanner = scanner
            scanner.startScan(listOf(filter), settings, environmentCallback)
            main.postDelayed(this, SCAN_RESTART_MS)
        }
    }

    private var scanning = false

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) = onAdvert(r)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::onAdvert)
        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "standby scan failed: $errorCode")
            scanning = false
            if (standby != null && current == null) {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, standbyNotification("Bluetooth scan failed ($errorCode), retrying…"))
                main.postDelayed(::startStandbyScan, SCAN_RETRY_MS)
            }
        }
    }

    /**
     * Only tags advertising RECORDING (manufacturer data byte 1, PROTOCOL.md
     * §1.1) match, so with the screen off the Bluetooth controller does the
     * filtering and the phone sleeps until a button is pressed.
     */
    private fun startStandbyScan() {
        main.removeCallbacks(restartScan)
        if (scanning || standby == null || current != null) return
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
        if (scanner == null) {
            // Bluetooth is off; try again later rather than give up standby.
            main.postDelayed(::startStandbyScan, SCAN_RETRY_MS)
            return
        }
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(Protocol.SERVICE))
            .setManufacturerData(Protocol.COMPANY_ID,
                byteArrayOf(0, Protocol.STATE_RECORDING.toByte()), byteArrayOf(0, 0xFF.toByte()))
            .build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanning = true
        // Android quietly demotes scans that run for 30 minutes; start afresh before that.
        main.postDelayed(restartScan, SCAN_RESTART_MS)
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, standbyNotification())
    }

    private val restartScan = Runnable {
        stopStandbyScan()
        startStandbyScan()
    }

    private fun stopStandbyScan() {
        main.removeCallbacks(restartScan)
        if (!scanning) return
        scanning = false
        runCatching {
            getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        }
    }

    /** On the main thread (BluetoothLeScanner delivers results there). */
    private fun onAdvert(r: ScanResult) {
        val sb = standby ?: return
        if (current != null || r.device.address !in sb.addresses) return
        val adv = r.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID)
            ?.let { Protocol.parseAdv(it) } ?: return
        if (adv.state != Protocol.STATE_RECORDING || adv.version != Protocol.VERSION) return
        Log.i(TAG, "standby: ${r.device.address} is recording, joining")
        stopStandbyScan()
        begin(sb.addresses, sb.gps, sb.label, sb.hrm, sb.hrmAddress)
    }

    /** A new folder; "-2", "-3"... if a split comes within the same second. */
    private fun newSessionDir(startUtc: Long): File {
        val name = SessionMeta.folderName(startUtc)
        var dir = File(sessionsDir(this), name)
        var n = 2
        while (dir.exists()) dir = File(sessionsDir(this), "$name-${n++}")
        return dir.apply { mkdirs() }
    }

    /** Fixes go to whichever session is current (on the main thread, like [split]). */
    @SuppressLint("MissingPermission") // checked in begin()
    private fun startGps() {
        val lm = getSystemService(LocationManager::class.java)
        val l = LocationListener { loc ->
            val rec = current ?: return@LocationListener
            rec.lastFix?.let { prev ->
                // Trapezoid on speed between fixes; GPS position jitter would
                // add distance while standing still.
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
                if (dt > 0 && loc.hasSpeed() && prev.hasSpeed()) rec.distanceM += (loc.speed + prev.speed) / 2 * dt
            }
            rec.lastFix = loc
            if (rec.gps != null && loc.latitude in -90.0..90.0 && loc.longitude in -180.0..180.0) {
                rec.route.add(RecordedSession.Point(loc.latitude, loc.longitude))
            }
            if (loc.hasSpeed()) rec.trend.observeSpeed(loc.speed * 3.6f)
            if (loc.hasAltitude()) rec.trend.elevation.observe(loc.altitude.toFloat())
            val fix = GpsLog.Fix(
                elapsedNs = loc.elapsedRealtimeNanos,
                utcMs = loc.time,
                lat = loc.latitude, lon = loc.longitude,
                altM = if (loc.hasAltitude()) loc.altitude else null,
                speedMps = if (loc.hasSpeed()) loc.speed else null,
                bearingDeg = if (loc.hasBearing()) loc.bearing else null,
                hAccM = if (loc.hasAccuracy()) loc.accuracy else null,
                speedAccMps = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else null,
            )
            rec.gps?.append(fix)
            val completed = rec.lapDetector?.observe((fix.elapsedNs - rec.startElapsedNs) / 1e9,
                fix.lat, fix.lon, fix.speedMps?.toDouble() ?: Double.NaN,
                fix.hAccM?.toDouble(), fix.speedAccMps?.toDouble())
            if (completed == true && !rec.stopping &&
                getSharedPreferences("bladingtag", MODE_PRIVATE).getBoolean(PREF_LAP_VIBRATION, false)) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(
                    VibrationEffect.createOneShot(160, VibrationEffect.DEFAULT_AMPLITUDE),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
            }
        }
        locationListener = l
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, l, Looper.getMainLooper())
    }

    /** Flush files and refresh the notification every few seconds. */
    private val tick = object : Runnable {
        override fun run() {
            val rec = current ?: return
            rec.logs.values.forEach { it.flush() }
            rec.gps?.flush()
            rec.sensors.flush()
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification(summary(rec)))
            main.postDelayed(this, TICK_MS)
        }
    }

    /** Cadence, GPS speed and fresh heart rate into the session trend. */
    private val liveTick = object : Runnable {
        override fun run() {
            val rec = current ?: return
            val rates = rec.links.mapNotNull { l ->
                // Only for display: a bug here must not crash the recording.
                l.cadence = try {
                    l.live.cadence()
                } catch (e: RuntimeException) {
                    Log.e(TAG, "live cadence failed", e)
                    null
                }
                l.cadence?.takeIf { it.valid }?.cyclesPerMin
            }
            val fix = rec.lastFix
            val fresh = fix != null && fix.elapsedRealtimeNanos >= rec.startElapsedNs &&
                SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos < 5_000_000_000L
            rec.trend.add(
                (SystemClock.elapsedRealtimeNanos() - rec.startElapsedNs) / 1e9f,
                if (rates.isEmpty()) Float.NaN else rates.average().toFloat(),
                if (fresh && fix!!.hasSpeed()) fix.speed * 3.6f else Float.NaN,
                rec.heartRateLink?.liveBpm() ?: Float.NaN,
                if (fresh && fix!!.hasAltitude()) fix.altitude.toFloat() else Float.NaN,
                rec.secondHeartRateLink?.liveBpm() ?: Float.NaN,
            )
            if (fresh) Sharing.update(rec)
            main.postDelayed(this, LIVE_TICK_MS)
        }
    }

    /**
     * Saves the current session, ending it now, and continues the recording
     * in a new one with the same tags and GPS setting.
     */
    private fun split() {
        val old = current ?: return
        if (old.stopping) return
        Sharing.end(old)
        val startUtc = System.currentTimeMillis()
        val startElapsed = SystemClock.elapsedRealtimeNanos()
        val dir = newSessionDir(startUtc)
        val logs = old.logs.keys.associateWith { TagLog(File(dir, TagLog.fileName(it))) }
        val gps = old.gps?.let { GpsLog(File(dir, "gps.csv")) }
        // Under the old meta's lock, so a concurrent updateMeta() either lands
        // before the copy or sees the new session and applies there.
        synchronized(old.meta) {
            val meta = SessionMeta(BuildConfig.VERSION_NAME, startUtc, startElapsed,
                old.meta.tags.map { it.copy() })
            meta.activity = old.meta.activity
            meta.gear = old.meta.gear
            meta.profile = old.meta.profile
            meta.environmentAddress = old.meta.environmentAddress
            meta.wheelMm = old.meta.wheelMm
            meta.cyclingAddress = old.meta.cyclingAddress
            meta.heartRateEnabled = old.meta.heartRateEnabled
            meta.heartRate = old.meta.heartRate
            meta.secondHeartRate = old.meta.secondHeartRate
            meta.wheelAddress = old.meta.wheelAddress
            writeSessionJson(dir, meta)
            current = Recording(dir, meta, old.links, logs, gps, old.heartRateLinks, old.cyclingLinks)
                .apply { lastFix = old.lastFix }
        }
        // A packet being appended right now retries into the new log (onRecord).
        save(old, startElapsed, EndReason.SPLIT)
        Log.i(TAG, "split: saved ${old.dir}, now recording to $dir")
    }

    /** [reason]: an [EndReason]; [end] passes the first one if asked twice. */
    private fun end(reason: String) {
        val rec = current
        if (rec == null) {
            // Stop with nothing recording ends standby too.
            if (standby != null) disarm() else stopSelf()
            return
        }
        if (rec.stopping) return
        rec.stopping = true
        stopEnvironmentScan()
        Sharing.end(rec)
        rec.stopSensors()
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification("Stopping…"))
        locationListener?.let { getSystemService(LocationManager::class.java).removeUpdates(it) }
        locationListener = null

        var pending = rec.links.size
        val finish = {
            main.removeCallbacks(tick)
            main.removeCallbacks(liveTick)
            save(rec, SystemClock.elapsedRealtimeNanos(), reason)
            wakeLock?.takeIf { it.isHeld }?.release()
            current = null
            Log.i(TAG, "recording saved to ${rec.dir}")
            if (standby != null) {
                startStandbyScan()
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        if (pending == 0) { finish(); return }
        rec.links.forEach { link ->
            link.stop { main.post { if (--pending == 0) finish() } }
        }
    }

    override fun onDestroy() {
        standby = null
        stopStandbyScan()
        stopEnvironmentScan()
        // Killed without a stop (e.g. swiped away on some OEM ROMs): keep what we have.
        current?.let { rec ->
            Sharing.end(rec)
            rec.stopSensors()
            rec.links.forEach { it.stop {} }
            save(rec, SystemClock.elapsedRealtimeNanos(), EndReason.SERVICE_DESTROYED)
            current = null
        }
        wakeLock?.takeIf { it.isHeld }?.release()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---- TagLink.Listener (on the link's thread) ----------------------------

    override fun onInfo(link: TagLink, raw: ByteArray) = updateMeta(link) {
        it.infoHex = Protocol.hexGroups(raw)
    }

    override fun onRecord(link: TagLink, kind: Int, elapsedNs: Long, payload: ByteArray) {
        var rec = current ?: return
        while (true) {
            val log = rec.logs[link.address] ?: return
            if (log.append(elapsedNs, kind, payload)) return
            // Closed: either stopping (drop it, as before) or split between
            // reading current and appending (write it to the new session).
            val next = current
            if (next == null || next === rec) return
            rec = next
        }
    }

    /** A tag's button stopped it: end the whole recording, stopping the other tag too. */
    override fun onTagStopped(link: TagLink) {
        main.post {
            // Only the recording this link belongs to (not a later one).
            if (current?.links?.contains(link) != true) return@post
            Log.i(TAG, "${link.address} was stopped on the tag, ending the recording")
            end(EndReason.TAG_BUTTON)
        }
    }

    override fun onStatus(link: TagLink, status: Protocol.Status) {
        if (status.state != Protocol.STATE_RECORDING) return
        val rec = current ?: return
        val t = rec.meta.tags.firstOrNull { it.address == link.address } ?: return
        // session.json has room for one tag-side session; keep the first one.
        // A restart mid-recording is still visible in the logged Status records.
        if (t.sessionId != null && t.position == Protocol.positionName(status.position)) return
        updateMeta(link) {
            if (it.sessionId == null) {
                it.sessionId = status.sessionId
                it.odrHz = status.odrHz
                it.accelRangeG = status.accelRangeG
                it.gyroRangeDps = status.gyroRangeDps
            }
            it.position = Protocol.positionName(status.position)
        }
    }

    private fun updateMeta(link: TagLink, f: (TagMeta) -> Unit) {
        while (true) {
            val rec = current ?: return
            synchronized(rec.meta) {
                // Split while waiting for the lock: apply it to the new session.
                if (current === rec) {
                    val t = rec.meta.tags.firstOrNull { it.address == link.address } ?: return
                    f(t)
                    writeSessionJson(rec.dir, rec.meta)
                    return
                }
            }
        }
    }

    // ---- notification -------------------------------------------------------

    private fun summary(rec: Recording): String {
        val secs = (SystemClock.elapsedRealtimeNanos() - rec.startElapsedNs) / 1_000_000_000
        val tags = rec.links.joinToString(" · ") { l ->
            when {
                l.error != null -> "error"
                !l.connected -> "reconnecting"
                else -> l.status?.let { Protocol.stateName(it.state) } ?: "connecting"
            }
        }
        val sb = StringBuilder("%d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60))
        val unit = RateUnit.of(rec.meta.activity)
        val cycles = rec.trend.lastCyclesPerMin
        val speed = rec.trend.lastSpeedKmh
        if (!cycles.isNaN()) sb.append(" · %.0f %s".format(unit.rate(cycles), unit.rate))
        if (!speed.isNaN()) sb.append(" · %.1f km/h".format(speed))
        if (rec.distanceM > 0) sb.append(" · %.2f km".format(rec.distanceM / 1000))
        if (tags.isNotEmpty()) sb.append(" · ").append(tags)
        return sb.toString()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording",
            NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java)
            .setAction(ACTION_STOP).putExtra(EXTRA_REASON, EndReason.NOTIFICATION),
            PendingIntent.FLAG_IMMUTABLE)
        val split = PendingIntent.getService(this, 2, Intent(this, RecorderService::class.java)
            .setAction(ACTION_SPLIT), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Recording skate session")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "New session", split).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun standbyNotification(text: String? = null): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording",
            NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val leave = PendingIntent.getService(this, 3, Intent(this, RecorderService::class.java)
            .setAction(ACTION_LEAVE_STANDBY), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Standby")
            .setContentText(text ?: "Press the button on a tag to start recording")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Leave standby", leave).build())
            .build()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "BladingTag"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val TICK_MS = 5_000L
        private const val LIVE_TICK_MS = 1_000L
        internal const val PREF_LAP_VIBRATION = "vibrate_on_lap"
        private const val SCAN_RESTART_MS = 20 * 60_000L
        private const val SCAN_RETRY_MS = 10_000L
        const val ACTION_START = "app.bladingtag.START"
        const val ACTION_STOP = "app.bladingtag.STOP"
        const val ACTION_SPLIT = "app.bladingtag.SPLIT"
        const val ACTION_STANDBY = "app.bladingtag.STANDBY"
        const val ACTION_LEAVE_STANDBY = "app.bladingtag.LEAVE_STANDBY"
        const val EXTRA_ADDRESSES = "addresses"
        const val EXTRA_GPS = "gps"
        const val EXTRA_HRM = "hrm"
        const val EXTRA_HRM_ADDRESS = "hrm_address"
        const val EXTRA_ACTIVITY = "activity"
        private const val EXTRA_PROFILE = "gear_profile"
        const val EXTRA_GEAR = "gear"
        /** ACTION_STOP: the [EndReason], [EndReason.STOP] if not given. */
        const val EXTRA_REASON = "reason"

        @Volatile var current: Recording? = null
            private set

        /** Non-null while standby is armed (also during a recording it started). */
        @Volatile var standby: Standby? = null
            private set

        /** Closes a session's files and records its end. */
        private fun save(rec: Recording, endElapsedNs: Long, reason: String, detail: String? = null) {
            rec.logs.values.forEach { it.close() }
            rec.gps?.close()
            rec.sensors.close()
            synchronized(rec.meta) {
                rec.meta.endElapsedNs = endElapsedNs
                rec.meta.endReason = reason
                rec.meta.endDetail = detail
                writeSessionJson(rec.dir, rec.meta)
            }
        }

        private var crashHandlerSet = false

        /**
         * On an uncaught exception anywhere in the process, end the session
         * being recorded with [EndReason.CRASH] before the app dies, so it
         * keeps its end time and says what happened.
         */
        private fun saveOnCrash() {
            if (crashHandlerSet) return
            crashHandlerSet = true
            val next = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, e ->
                try {
                    current?.let { rec ->
                        current = null
                        save(rec, SystemClock.elapsedRealtimeNanos(), EndReason.CRASH,
                            "${e.javaClass.simpleName}: ${e.message}")
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "saving the session after a crash failed", t)
                }
                next?.uncaughtException(thread, e)
            }
        }

        fun sessionsDir(c: Context) = File(c.getExternalFilesDir(null), "sessions").apply { mkdirs() }

        /** Without [gps] there is no gps.csv (PROTOCOL.md §2 allows it to be missing). */
        fun start(c: Context, addresses: List<String>, gps: Boolean, label: Label, hrm: Boolean = false, hrmAddress: String? = null) {
            c.startForegroundService(Intent(c, RecorderService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ADDRESSES, addresses.toTypedArray())
                .putExtra(EXTRA_GPS, gps)
                .putExtra(EXTRA_HRM, hrm)
                .putExtra(EXTRA_HRM_ADDRESS, hrmAddress)
                .putExtra(EXTRA_ACTIVITY, label.activity.key)
                .putExtra(EXTRA_PROFILE, label.profile?.json()?.toString())
                .putExtra(EXTRA_GEAR, label.gear))
        }

        /** Wait for one of [addresses] to be started with its button, then record from all of them.
         *  Call while the app is visible: the foreground service has to start from there. */
        fun standby(c: Context, addresses: List<String>, gps: Boolean, label: Label, hrm: Boolean = false, hrmAddress: String? = null) {
            c.startForegroundService(Intent(c, RecorderService::class.java)
                .setAction(ACTION_STANDBY)
                .putExtra(EXTRA_ADDRESSES, addresses.toTypedArray())
                .putExtra(EXTRA_GPS, gps)
                .putExtra(EXTRA_HRM, hrm)
                .putExtra(EXTRA_HRM_ADDRESS, hrmAddress)
                .putExtra(EXTRA_ACTIVITY, label.activity.key)
                .putExtra(EXTRA_PROFILE, label.profile?.json()?.toString())
                .putExtra(EXTRA_GEAR, label.gear))
        }

        fun leaveStandby(c: Context) {
            c.startService(Intent(c, RecorderService::class.java).setAction(ACTION_LEAVE_STANDBY))
        }

        fun stop(c: Context) {
            c.startService(Intent(c, RecorderService::class.java).setAction(ACTION_STOP))
        }

        /** Save the current session and keep recording into a new one. */
        fun split(c: Context) {
            c.startService(Intent(c, RecorderService::class.java).setAction(ACTION_SPLIT))
        }

        /** Sets the description (session.json "notes") of the session being recorded. */
        fun setNotes(rec: Recording, notes: String) {
            synchronized(rec.meta) {
                rec.meta.notes = notes
                writeSessionJson(rec.dir, rec.meta)
            }
        }
    }
}
