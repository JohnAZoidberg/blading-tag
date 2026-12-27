package app.bladingtag

/** CSC notifications repeat the last rate until the next crank event or timeout. */
internal class CrankStats {
    private var previous: Int? = null
    private var timedTurns = 0L
    private val durations = sortedMapOf<Float, Double>()

    var turns = 0L
        private set
    var seconds = 0.0
        private set
    val average get() = (60 * timedTurns / seconds).toFloat()
    val peak get() = durations.lastKey()
    val median: Float get() {
        var elapsed = 0.0
        for ((rpm, duration) in durations) {
            elapsed += duration
            if (elapsed >= seconds / 2) return rpm
        }
        return Float.NaN
    }

    fun observe(count: Int, rpm: Float) {
        val old = previous
        previous = count
        if (old == null) return
        val delta = (count - old) and 0xffff
        // Ignore duplicates and backward jumps from sensor resets. A single
        // turn after a long stop can be counted even when its rate is unknown.
        if (delta !in 1..32767 || (delta > 1 && !rpm.isFinite())) return
        turns += delta
        if (!rpm.isFinite() || rpm <= 0) return
        val duration = 60.0 * delta / rpm
        timedTurns += delta
        seconds += duration
        durations[rpm] = (durations[rpm] ?: 0.0) + duration
    }
}
