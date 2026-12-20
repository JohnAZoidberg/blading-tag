package app.bladingtag

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors

/** Main-thread state. A single worker orders DELETE after any in-flight upload. */
internal object Sharing {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    lateinit var prefs: SharedPreferences
        private set
    private var live: RecorderService.Recording? = null
    private var heart = false
    private var tag = false
    private var nextFix = 0L
    private var uploading = false
    private var creating = false
    var failed = false
        private set
    var status = ""
        private set
    val link get() = prefs.getString("link", null)
    val busy get() = creating || prefs.contains("owner")
    private val server get() = prefs.getString("server", "")!!

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("sharing", Context.MODE_PRIVATE)
        if (prefs.contains("owner")) {
            if (prefs.contains("saved") && link != null) monitor() else stop()
        }
    }

    fun valid(url: String) = runCatching {
        val uri = URI(url)
        uri.host != null && uri.rawAuthority == uri.host + (if (uri.port == -1) "" else ":${uri.port}") &&
            uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http" && uri.host == "127.0.0.1"))
    }.getOrDefault(false)

    private fun request(method: String, token: String, body: String? = null): String? {
        val conn = URL("$server/share").openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            if (conn.responseCode == 404) return null
            check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode}" }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun start(url: String, key: String, rec: RecorderService.Recording?, saved: File?,
              hr: Boolean, cadence: Boolean) {
        if (busy || !valid(url) || (rec != null && (rec.stopping || RecorderService.current !== rec))) return
        prefs.edit().putString("server", url).putString("key", key).apply()
        live = rec
        heart = hr
        tag = cadence
        failed = false
        creating = true
        status = "Creating link…"
        worker.execute {
            val result = runCatching {
                val body = saved?.let { route(it) }
                val tokens = JSONObject(request("POST", key, body)!!)
                tokens.getString("owner") to tokens.getString("viewer")
            }
            main.post {
                creating = false
                result.onSuccess { (owner, viewer) ->
                    prefs.edit().putString("owner", owner).putString("link", "$url/watch#$viewer")
                        .putString("saved", saved?.name).apply()
                    if (rec !== live || (saved != null && !saved.exists())) stop()
                    else if (saved != null) monitor()
                    else {
                        nextFix = SystemClock.elapsedRealtimeNanos()
                        status = "Sharing · Waiting for GPS"
                        monitor()
                    }
                }.onFailure {
                    live = null
                    failed = true
                    status = "Could not share. Check the server, key and GPS data."
                }
            }
        }
    }

    private fun route(dir: File): String {
        val points = File(dir, "gps.csv").useLines { lines ->
            lines.mapNotNull { line ->
                val fields = line.split(',')
                val lat = fields.getOrNull(2)?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = fields.getOrNull(3)?.toDoubleOrNull() ?: return@mapNotNull null
                if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
            }.toList()
        }
        require(points.isNotEmpty())
        val count = minOf(points.size, 7200)
        val result = JSONArray()
        repeat(count) { i ->
            val (lat, lon) = points[(i.toLong() * (points.size - 1) / maxOf(1, count - 1)).toInt()]
            result.put(JSONObject().put("lat", lat).put("lon", lon))
        }
        return result.toString()
    }

    private fun monitor() {
        val owner = prefs.getString("owner", null) ?: return
        if (live == null) status = "Saved route · One-hour link"
        worker.execute {
            val exists = runCatching { request("HEAD", owner) != null }
            main.post {
                if (owner == prefs.getString("owner", null) && link != null) {
                    if (exists.getOrNull() == false) clear()
                    else {
                        if (exists.isFailure) status = "Server unreachable"
                        else if (live != null && SystemClock.elapsedRealtimeNanos() - nextFix > 15_000_000_000L) {
                            status = "Sharing · Waiting for GPS"
                        }
                        main.postDelayed({
                            if (owner == prefs.getString("owner", null) && link != null) monitor()
                        }, 30000)
                    }
                }
            }
        }
    }

    fun update(rec: RecorderService.Recording) {
        val fix = rec.lastFix ?: return
        if (live !== rec || uploading || creating || fix.elapsedRealtimeNanos < nextFix ||
            SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos > 5_000_000_000L) return
        val owner = prefs.getString("owner", null) ?: return
        nextFix = fix.elapsedRealtimeNanos + 5_000_000_000L
        if (fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) return
        val point = JSONObject().put("lat", fix.latitude).put("lon", fix.longitude)
        if (fix.hasSpeed() && fix.speed.isFinite()) point.put("speed", fix.speed)
        if (fix.hasAltitude() && fix.altitude.isFinite()) point.put("altitude", fix.altitude)
        if (heart) rec.heartRateLink?.liveBpm()?.takeIf { it.isFinite() }?.let { point.put("bpm", it) }
        val rate = RateUnit.of(rec.meta.activity)
        val value = rate.rate(rec.trend.lastCyclesPerMin)
        if (tag && value.isFinite()) point.put("cadence", value).put("unit", rate.rate)
        uploading = true
        worker.execute {
            val result = runCatching { request("PUT", owner, point.toString()) }
            main.post {
                uploading = false
                if (live === rec) {
                    if (result.isFailure) status = "Upload failed · Retrying"
                    else if (result.getOrNull() == null) clear()
                    else status = "Sharing live GPS"
                }
            }
        }
    }

    fun end(rec: RecorderService.Recording) {
        if (live === rec) stop()
    }

    private fun clear() {
        live = null
        prefs.edit().remove("owner").remove("link").remove("saved").apply()
        status = "Sharing ended"
    }

    fun stop() {
        live = null
        val owner = prefs.getString("owner", null) ?: return
        prefs.edit().remove("link").apply()
        status = "Deletion pending"
        worker.execute {
            val deleted = runCatching { request("DELETE", owner) }.isSuccess
            main.post {
                if (owner == prefs.getString("owner", null)) {
                    if (deleted) clear()
                    else main.postDelayed({ if (owner == prefs.getString("owner", null)) stop() }, 10000)
                }
            }
        }
    }
}
