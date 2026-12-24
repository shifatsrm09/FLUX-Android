package app.flux

// Five one-second intervals, weighted by actual elapsed time. Compare each
// transfer separately so removing a file cannot subtract another file's bytes.
class DownloadSpeedMeter {
    private var previous = mutableMapOf<String, Long>()
    private val samples = ArrayDeque<Pair<Double, Long>>()

    fun sample(totals: Map<String, Long>, nowSeconds: Double): Double? {
        val last = samples.lastOrNull()
        if (last == null || nowSeconds <= last.first || nowSeconds - last.first >= 5.0) {
            samples.clear()
            samples.addLast(nowSeconds to 0L)
            previous = totals.toMutableMap()
            return null
        }
        var bytes = last.second
        for ((id, total) in totals) {
            val old = previous[id]
            if (old != null) bytes += maxOf(0L, total - old)
        }
        previous = totals.toMutableMap()
        samples.addLast(nowSeconds to bytes)
        if (samples.size > 6) samples.removeFirst()
        val first = samples.first()
        val dt = nowSeconds - first.first
        return if (dt > 0.0) (bytes - first.second).toDouble() / dt / 1_000_000.0 else null
    }
}
