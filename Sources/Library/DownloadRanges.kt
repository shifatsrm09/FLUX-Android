package app.flux

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class DownloadRanges(
    val generation: String,
    val size: Long,
    val validator: String,
) {
    companion object {
        const val SLOT_COUNT = 4
        const val MIN_PARALLEL_BYTES = 64L * 1024L * 1024L

        fun plan(statusCode: Int, contentLength: Long, acceptRanges: String?, etag: String?, lastModified: String?): DownloadRanges? {
            if (statusCode != 200 || contentLength < MIN_PARALLEL_BYTES) return null
            if (!acceptRanges.equals("bytes", ignoreCase = true)) return null
            val validator =
                if (etag != null && etag.startsWith("\"")) etag
                else lastModified?.takeIf { it.isNotBlank() }
            if (validator.isNullOrBlank()) return null
            return DownloadRanges(UUID.randomUUID().toString(), contentLength, validator)
        }

        fun probe(url: String): DownloadRanges? {
            val conn = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull() ?: return null
            return try {
                conn.requestMethod = "HEAD"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.setRequestProperty("Accept-Encoding", "identity")
                plan(
                    conn.responseCode,
                    conn.contentLengthLong,
                    conn.getHeaderField("Accept-Ranges"),
                    conn.getHeaderField("ETag"),
                    conn.getHeaderField("Last-Modified"),
                )
            } catch (_: Exception) {
                null
            } finally {
                conn.disconnect()
            }
        }
    }

    fun range(slot: Int): LongRange {
        val chunk = size / SLOT_COUNT
        val start = slot * chunk
        val end = if (slot == SLOT_COUNT - 1) size - 1 else start + chunk - 1
        return start..end
    }

    fun partFile(slot: Int, dir: File): File = File(dir, "$generation.$slot")

    fun clean(dir: File) {
        for (slot in 0 until SLOT_COUNT) partFile(slot, dir).delete()
        File(dir, "$generation.joined").delete()
    }

    fun assemble(dir: File, destination: File, cancelled: AtomicBoolean): Boolean {
        val joined = File(dir, "$generation.joined")
        joined.delete()
        try {
            FileOutputStream(joined).use { out ->
                val buf = ByteArray(256 * 1024)
                for (slot in 0 until SLOT_COUNT) {
                    val part = partFile(slot, dir)
                    val expected = range(slot).last - range(slot).first + 1
                    if (!part.exists() || part.length() != expected) return false
                    FileInputStream(part).use { input ->
                        while (true) {
                            if (cancelled.get()) return false
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                out.fd.sync()
            }
            if (joined.length() != size) {
                joined.delete()
                return false
            }
            destination.parentFile?.mkdirs()
            if (destination.exists()) destination.delete()
            val ok = joined.renameTo(destination)
            if (ok) clean(dir)
            return ok
        } catch (_: Exception) {
            joined.delete()
            return false
        }
    }
}

data class TransferState(
    val id: String,
    val destUrl: String,
    val sourceUrl: String,
    @Volatile var status: String = "Queued", // Queued, Downloading, Paused, Failed, Complete
    val received: AtomicLong = AtomicLong(0L),
    @Volatile var expected: Long = -1L,
    val cancelled: AtomicBoolean = AtomicBoolean(false),
    val paused: AtomicBoolean = AtomicBoolean(false),
    var future: Future<*>? = null,
)

class RangeDownloader(private val app: FLUXApp) {
    private val pool = Executors.newFixedThreadPool(3)
    private val slotPool = Executors.newFixedThreadPool(8)
    val transfers = ConcurrentHashMap<String, TransferState>()
    private val partsDir: File
        get() = File(app.cacheDir, "DownloadParts").apply { mkdirs() }

    fun activeCount(): Int =
        transfers.values.count { it.status == "Downloading" || it.status == "Queued" }

    fun state(destUrl: String): TransferState? = transfers[destUrl]

    fun enqueue(item: Item, destFile: File, destUrl: String, onComplete: () -> Unit) {
        val existing = transfers[destUrl]
        if (existing != null && (existing.status == "Downloading" || existing.status == "Queued")) return
        val state =
            TransferState(
                id = destUrl,
                destUrl = destUrl,
                sourceUrl = item.url,
                status = "Queued",
            )
        transfers[destUrl] = state
        state.future =
            pool.submit {
                runTransfer(state, destFile, onComplete)
            }
    }

    fun pause(destUrl: String) {
        val state = transfers[destUrl] ?: return
        state.paused.set(true)
        state.status = "Paused"
        state.future?.cancel(true)
    }

    fun resume(item: Item, destFile: File, destUrl: String, onComplete: () -> Unit) {
        val existing = transfers[destUrl]
        existing?.paused?.set(false)
        existing?.cancelled?.set(false)
        enqueue(item, destFile, destUrl, onComplete)
    }

    fun cancel(destUrl: String) {
        val state = transfers.remove(destUrl) ?: return
        state.cancelled.set(true)
        state.future?.cancel(true)
        File(partsDir, destUrl.hashCode().toString() + ".part").delete()
    }

    private fun runTransfer(state: TransferState, destFile: File, onComplete: () -> Unit) {
        state.status = "Downloading"
        try {
            val plan = DownloadRanges.probe(state.sourceUrl)
            val ok =
                if (plan != null) {
                    state.expected = plan.size
                    downloadParallel(state, plan, destFile)
                } else {
                    downloadSingle(state, destFile)
                }
            if (state.cancelled.get()) {
                destFile.delete()
                return
            }
            if (state.paused.get()) {
                state.status = "Paused"
                return
            }
            if (ok) {
                state.status = "Complete"
                app.main.post { onComplete() }
            } else {
                state.status = "Failed"
            }
        } catch (_: InterruptedException) {
            state.status = if (state.paused.get()) "Paused" else "Failed"
        } catch (_: Exception) {
            state.status = if (state.paused.get()) "Paused" else "Failed"
        }
    }

    private fun downloadParallel(state: TransferState, plan: DownloadRanges, destFile: File): Boolean {
        val dir = partsDir
        val slotBytes = Array(DownloadRanges.SLOT_COUNT) { AtomicLong(0L) }
        val jobs =
            (0 until DownloadRanges.SLOT_COUNT).map { slot ->
                slotPool.submit<Boolean> {
                    val range = plan.range(slot)
                    val part = plan.partFile(slot, dir)
                    val expectedLen = range.last - range.first + 1
                    if (part.exists() && part.length() == expectedLen) {
                        slotBytes[slot].set(expectedLen)
                        state.received.set(slotBytes.sumOf { it.get() })
                        return@submit true
                    }
                    val conn = URL(state.sourceUrl).openConnection() as HttpURLConnection
                    try {
                        conn.connectTimeout = 15000
                        conn.readTimeout = 30000
                        conn.setRequestProperty("Accept-Encoding", "identity")
                        conn.setRequestProperty("Range", "bytes=${range.first}-${range.last}")
                        conn.setRequestProperty("If-Range", plan.validator)
                        if (conn.responseCode != 206) return@submit false
                        val buf = ByteArray(64 * 1024)
                        var written = 0L
                        conn.inputStream.use { input ->
                            FileOutputStream(part).use { out ->
                                while (true) {
                                    if (state.cancelled.get() || state.paused.get() || Thread.currentThread().isInterrupted) {
                                        return@submit false
                                    }
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    written += n
                                    slotBytes[slot].set(written)
                                    state.received.set(slotBytes.sumOf { it.get() })
                                }
                            }
                        }
                        written == expectedLen
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        val allOk = jobs.all { runCatching { it.get() }.getOrDefault(false) }
        if (!allOk) {
            if (state.cancelled.get()) plan.clean(dir)
            return false
        }
        return plan.assemble(dir, destFile, state.cancelled)
    }

    private fun downloadSingle(state: TransferState, destFile: File): Boolean {
        val part = File(partsDir, state.destUrl.hashCode().toString() + ".part")
        val existingBytes = if (part.exists()) part.length() else 0L
        val conn = URL(state.sourceUrl).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (existingBytes > 0) conn.setRequestProperty("Range", "bytes=$existingBytes-")
            val code = conn.responseCode
            if (code !in 200..299) return false
            val append = code == 206 && existingBytes > 0
            val base = if (append) existingBytes else 0L
            val contentLen = conn.contentLengthLong
            state.expected = if (contentLen > 0) base + contentLen else -1L
            state.received.set(base)
            val buf = ByteArray(64 * 1024)
            var total = base
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    while (true) {
                        if (state.cancelled.get() || state.paused.get() || Thread.currentThread().isInterrupted) {
                            return false
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        state.received.set(total)
                    }
                }
            }
            destFile.parentFile?.mkdirs()
            if (destFile.exists()) destFile.delete()
            part.renameTo(destFile)
        } finally {
            conn.disconnect()
        }
    }

    fun shutdown() {
        transfers.values.forEach {
            it.cancelled.set(true)
            it.future?.cancel(true)
        }
        pool.shutdownNow()
        slotPool.shutdownNow()
    }
}
