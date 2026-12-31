package app.bladingtag

import android.bluetooth.le.ScanRecord
import android.os.ParcelUuid
import java.io.File

internal data class EnvironmentReading(val celsius: Double, val humidity: Double, val packet: Int?) {
    fun display() = "%.1f °C · %.1f%% RH".format(celsius, humidity)
}

// https://bthome.io/format/ — service data excludes the UUID.
internal object BTHome {
    val uuid by lazy { ParcelUuid.fromString("0000fcd2-0000-1000-8000-00805f9b34fb") }

    fun read(record: ScanRecord?) = record?.getServiceData(uuid)?.let(::decode)

    fun decode(data: ByteArray): EnvironmentReading? {
        fun byte(i: Int) = data[i].toInt() and 255
        if (data.isEmpty() || byte(0) and 0xe1 != 0x40) return null // v2, unencrypted
        var packet: Int? = null
        var temperature: Double? = null
        var humidity: Double? = null
        var i = 1
        while (i < data.size) {
            val id = byte(i++)
            val size = when (id) {
                0, 1, 9, in 0x0f..0x11, in 0x15..0x2f -> 1
                2, 3, in 6..8, in 0x0c..0x0e, in 0x12..0x14, 0x45 -> 2
                4, 5, 10, 11 -> 3
                else -> return null // Never guess the next object boundary.
            }
            if (i + size > data.size) return null
            fun word() = byte(i) or (byte(i + 1) shl 8)
            when (id) {
                0 -> packet = byte(i)
                2 -> temperature = word().toShort() / 100.0
                3 -> humidity = word() / 100.0
                0x2e -> humidity = byte(i).toDouble()
                0x45 -> temperature = word().toShort() / 10.0
            }
            if (temperature != null && humidity != null) {
                if (humidity > 100) return null
                return EnvironmentReading(temperature, humidity, packet)
            }
            i += size
        }
        return null
    }
}

internal class EnvironmentLog(file: File) {
    private val out = file.bufferedWriter().apply { write("elapsed_ns,temperature_c,humidity_pct\n") }
    private var last: EnvironmentReading? = null
    private var seen = 0L

    fun append(ns: Long, reading: EnvironmentReading) {
        if (ns <= seen) return
        // Repeated broadcasts still confirm the sensor is nearby.
        seen = ns
        if (reading.packet != null && reading == last) return
        last = reading
        out.write("$ns,${reading.celsius},${reading.humidity}\n")
    }

    fun status(now: Long): String {
        val value = last ?: return "waiting for broadcast…"
        return "${value.display()} · ${(now - seen) / 1_000_000_000}s ago"
    }

    fun flush() = out.flush()
    fun close() = out.close()
}
