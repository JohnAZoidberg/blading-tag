package app.bladingtag

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Bluetooth Cycling Speed and Cadence Measurement. Event clocks wrap every 64 seconds. */
class Cycling(private val circumferenceMm: Int) {
    companion object {
        val SERVICE: UUID = UUID.fromString("00001816-0000-1000-8000-00805f9b34fb")
        val MEASUREMENT: UUID = UUID.fromString("00002a5b-0000-1000-8000-00805f9b34fb")
    }

    enum class Role {
        SINGLE, CRANK, WHEEL;

        // Preserve the raw packet even when a switchable device is in the wrong mode.
        fun select(r: Reading?): Reading? = when (this) {
            SINGLE -> r
            CRANK -> r?.takeIf { it.crank != null }?.copy(wheel = null, kmh = null)
            WHEEL -> r?.takeIf { it.wheel != null }?.copy(crank = null, rpm = null)
        }
    }

    data class Event(val count: Long, val ticks: Int)
    data class Reading(val wheel: Event?, val crank: Event?, val kmh: Double?, val rpm: Double?)

    private class Counter(val mask: Long) {
        var previous: Event? = null
        var changed = 0L
        var rate: Double? = null

        fun update(event: Event?, ns: Long): Double? {
            val old = previous
            if (event != old) {
                val elapsed = ns - changed
                previous = event
                changed = ns
                rate = null
                if (old != null && event != null && elapsed in 0 until 64_000_000_000L) {
                    val ticks = (event.ticks - old.ticks) and 65535
                    val count = (event.count - old.count) and mask
                    if (ticks > 0 && count > 0)
                        rate = (count * 1024.0 / ticks).takeIf { it <= 100 }
                }
            }
            return if (event != null && ns - changed >= 5_000_000_000L) 0.0 else rate
        }
    }

    private val wheel = Counter(0xffffffffL)
    private val crank = Counter(65535)
    fun read(ns: Long, raw: ByteArray): Reading? {
        if (raw.isEmpty()) return null
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val flags = b.get().toInt()
        if (flags !in 1..3 || b.remaining() != listOf(0, 6, 4, 10)[flags]) return null
        fun short() = b.short.toInt() and 65535
        val w = if (flags and 1 != 0) Event(b.int.toLong() and 0xffffffffL, short()) else null
        val c = if (flags and 2 != 0) Event(short().toLong(), short()) else null
        return Reading(w, c, wheel.update(w, ns)?.times(circumferenceMm * 0.0036),
            crank.update(c, ns)?.times(60))
    }
}

class CyclingLog(file: File) {
    private val out = file.bufferedWriter()
    init { out.write("elapsed_ns,wheel_revs,wheel_ticks,crank_revs,crank_ticks,speed_kmh,cadence_rpm,raw_hex\n") }
    @Synchronized fun append(ns: Long, raw: ByteArray, r: Cycling.Reading?) {
        val hex = raw.joinToString("") { "%02x".format(it) }
        out.write(listOf(ns, r?.wheel?.count, r?.wheel?.ticks, r?.crank?.count, r?.crank?.ticks,
            r?.kmh, r?.rpm, hex).joinToString(",") { it?.toString().orEmpty() } + "\n")
    }
    @Synchronized fun flush() = out.flush()
    @Synchronized fun close() = out.close()
}
