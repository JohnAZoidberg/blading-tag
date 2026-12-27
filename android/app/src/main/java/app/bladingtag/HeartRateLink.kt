package app.bladingtag

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log

/** All state transitions run on the main thread. Each failed attempt closes its GATT
 * and scans again; generation checks discard callbacks from previous connections. */
@SuppressLint("MissingPermission")
abstract class MeasurementLink(
    private val context: Context, private val address: String?,
    private val label: String, private val service: java.util.UUID,
    private val characteristic: java.util.UUID,
    private val found: (String, String) -> Unit
) {
    protected abstract fun reset()
    protected abstract fun receive(ns: Long, raw: ByteArray): String
    private val main = Handler(Looper.getMainLooper())
    private var selectedAddress = address
    private var active = false
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private val adapter get() = context.getSystemService(BluetoothManager::class.java).adapter
    var state = "Searching for $label…"
        private set
    var reconnects = 0
        private set
    private var joined = false
    fun start() { active = true; search() }
    fun stop() {
        active = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        val old = gatt; gatt = null
        old?.disconnect(); old?.close()
        reset()
    }
    private val retry = Runnable { search() }
    private val timeout = Runnable { failed("$label timed out") }
    private fun failed(reason: String) {
        if (!active) return
        Log.w("MeasurementLink", "$reason; retrying")
        state = "$reason; reconnecting…"
        reset()
        if (service != Cycling.SERVICE || !joined) selectedAddress = address
        main.removeCallbacks(timeout)
        stopScan()
        val old = gatt; gatt = null
        old?.disconnect(); old?.close()
        main.removeCallbacks(retry)
        main.postDelayed(retry, 10_000)
    }
    private fun search() {
        if (!active) return
        try {
            val scanner = adapter?.bluetoothLeScanner
            if (scanner == null) { failed("Bluetooth unavailable"); return }
            state = "Searching for $label…"
            val filter = ScanFilter.Builder().apply {
                if (selectedAddress != null) setDeviceAddress(selectedAddress!!) else setServiceUuid(ParcelUuid(service))
            }.build()
            scanner.startScan(listOf(filter), ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), scan)
            scanning = true
            main.postDelayed(timeout, 30_000)
        } catch (e: RuntimeException) { failed("$label scan failed: ${e.message}") }
    }
    private fun stopScan() {
        if (scanning) runCatching { adapter?.bluetoothLeScanner?.stopScan(scan) }
        scanning = false
    }
    private val scan = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) { failed("$label scan failed ($errorCode)") }
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            if (!active || !scanning) return
            stopScan()
            main.removeCallbacks(timeout)
            selectedAddress = r.device.address
            found(r.device.address, r.scanRecord?.deviceName ?: r.device.name ?: label)
            state = "Connecting to $label…"
            try {
                gatt = r.device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                main.postDelayed(timeout, 30_000)
            } catch (e: RuntimeException) { failed("$label connection failed: ${e.message}") }
        }
    }
    private fun dispatch(g: BluetoothGatt, action: () -> Unit) {
        main.post { if (active && gatt === g) action() }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = dispatch(g) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
                failed("$label disconnected ($status)")
            else if (newState == BluetoothProfile.STATE_CONNECTED) {
                state = "Setting up $label…"
                if (!g.discoverServices()) failed("$label discovery failed")
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = dispatch(g) {
            val c = g.getService(service)?.getCharacteristic(characteristic)
            val d = c?.getDescriptor(HeartRate.CCCD)
            if (status != BluetoothGatt.GATT_SUCCESS || c == null || d == null ||
                !g.setCharacteristicNotification(c, true) ||
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) != BluetoothStatusCodes.SUCCESS)
                failed("$label subscription failed")
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = dispatch(g) {
            if (status != BluetoothGatt.GATT_SUCCESS) failed("$label subscription failed ($status)")
            else {
                main.removeCallbacks(timeout)
                if (joined) reconnects++
                joined = true
                state = "Waiting for $label measurement…"
                Log.i("MeasurementLink", "subscribed; reconnects=$reconnects")
                main.postDelayed(timeout, 30_000)
            }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val ns = SystemClock.elapsedRealtimeNanos()
            val raw = value.copyOf()
            dispatch(g) {
                if (c.uuid == characteristic) {
                    state = receive(ns, raw)
                    main.removeCallbacks(timeout)
                    main.postDelayed(timeout, 30_000)
                }
            }
        }
    }
}

class HeartRateLink(context: Context, address: String?, onDevice: (HeartRateMeta) -> Unit,
                    private val onPacket: (Long, ByteArray, Float) -> Unit) :
    MeasurementLink(context, address, "HRM", HeartRate.SERVICE, HeartRate.MEASUREMENT,
        { addr, name -> onDevice(HeartRateMeta(addr, name)) }) {
    var measurement: HeartRate.Measurement? = null
        private set
    private var lastNs = 0L
    fun liveBpm(): Float = HeartRate.liveBpm(measurement, SystemClock.elapsedRealtimeNanos() - lastNs)
    fun display(): String {
        val bpm = liveBpm()
        return if (!bpm.isNaN()) "Heart rate  ${bpm.toInt()} bpm" else "Heart rate  – · $state"
    }
    override fun reset() { measurement = null }
    override fun receive(ns: Long, raw: ByteArray): String {
        measurement = runCatching { HeartRate.decode(raw) }.getOrNull()
        lastNs = ns
        onPacket(ns, raw, HeartRate.liveBpm(measurement, 0))
        return when {
            measurement == null -> "Invalid HRM measurement"
            measurement?.contactDetected == false -> "Check HRM contact"
            measurement?.bpm == 0 -> "HRM measurement unavailable"
            else -> "HRM reading stale"
        }
    }
}

class CyclingLink(context: Context, address: String?, val circumferenceMm: Int,
                  val role: Cycling.Role, found: (String, String) -> Unit,
                  private val onPacket: (Long, ByteArray, Cycling.Reading?) -> Unit) :
    MeasurementLink(context, address, "cycling sensor", Cycling.SERVICE, Cycling.MEASUREMENT, found) {
    private var sensor = Cycling(circumferenceMm)
    private var lastNs = 0L
    var reading: Cycling.Reading? = null
        private set
    fun fresh() = SystemClock.elapsedRealtimeNanos() - lastNs in 0 until 5_000_000_000L
    override fun reset() {
        sensor = Cycling(circumferenceMm)
        reading = null
    }
    override fun receive(ns: Long, raw: ByteArray): String {
        val decoded = sensor.read(ns, raw)
        reading = role.select(decoded)
        lastNs = ns
        onPacket(ns, raw, reading)
        return when {
            decoded == null -> "Invalid cycling measurement"
            reading == null -> "Check sensor mode · expected ${role.name.lowercase()}"
            else -> "Cycling reading stale"
        }
    }
    fun display(): String {
        val r = reading ?: return state
        if (!fresh()) return state
        return listOfNotNull(
            r.wheel?.let { "Wheel  ${r.kmh?.let { "%.1f".format(it) } ?: "–"} km/h" },
            r.crank?.let { "Crank  ${r.rpm?.let { "%.0f".format(it) } ?: "–"} rpm" }
        ).joinToString(" · ")
    }
}
