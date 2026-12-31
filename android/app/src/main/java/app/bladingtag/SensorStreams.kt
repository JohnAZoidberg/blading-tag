package app.bladingtag

import java.io.File

/** Automatic discovery is for one device only. Never open two links to the same address. */
internal fun sensorAddresses(enabled: Boolean, primary: String?, second: String?): List<String?> = when {
    !enabled -> emptyList()
    primary == null -> listOf(null)
    second.isNullOrBlank() || primary.equals(second, ignoreCase = true) -> listOf(primary)
    else -> listOf(primary, second)
}

internal const val SECOND_HR_FILE = "heartrate-secondary.csv"
internal const val WHEEL_FILE = "cycling-wheel.csv"

/** Links survive a split. Files and trends belong to just one session. */
internal class SensorLogs(dir: File, heartCount: Int, cyclingCount: Int, environmentEnabled: Boolean = false) {
    val environment = if (environmentEnabled) EnvironmentLog(File(dir, "environment.csv")) else null
    val hearts = List(heartCount) { HeartRateLog(File(dir, if (it == 0) "heartrate.csv" else SECOND_HR_FILE)) }
    val bikes = List(cyclingCount) { CyclingLog(File(dir, if (it == 0) "cycling.csv" else WHEEL_FILE)) }

    fun flush() {
        environment?.flush()
        hearts.forEach { it.flush() }
        bikes.forEach { it.flush() }
    }

    fun close() {
        environment?.close()
        hearts.forEach { it.close() }
        bikes.forEach { it.close() }
    }
}
