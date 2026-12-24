package app.flux

import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.text.format.Formatter
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import java.io.File
import java.util.UUID
import org.json.JSONArray

fun FLUXApp.items(key: String) = JSONArray(pref(key, "[]")).rows().map(::Item)

fun FLUXApp.store(key: String, list: List<Item>) =
    put(key, JSONArray(list.map { it.save() }).toString())

fun FLUXApp.remember(key: String, item: Item) {
    val list = listOf(item) + items(key).filterNot { it.url == item.url }
    store(key, if (key == "history") list.take(30) else list)
}

fun FLUXApp.collection(title: String, key: String) {
    heading(
        title,
        icon(R.drawable.search, "Search $title") {
            input("Search $title") { q ->
                push {
                    heading(q)
                    grid(items(key).filter { it.title.contains(q, true) })
                }
            }
        },
    )
    val list = items(key)
    if (list.isEmpty()) section(if (key == "marks") "No bookmarks yet" else "No watch history")
    grid(list, personal = true)
}

fun FLUXApp.actions(item: Item) {
    val marked = items("marks").any { it.url == item.url }
    val local = item.url.startsWith("file:")
    val options = buildList {
        add(if (marked) "Remove Bookmark" else "Bookmark")
        if (
            !local && item.kind == "video" && !item.url.substringBefore('?').endsWith(".m3u8", true)
        )
            add("Download")
        if (item.kind != "video") add("Download Folder")
        add("Share")
        if (items("history").any { it.url == item.url }) add("Remove from History")
        if (local) {
            add("Rename")
            add("Delete")
        } else add("Copy Link")
    }
    choose(item.title, options) { index ->
        when (options[index]) {
            "Bookmark" -> {
                remember("marks", item)
                sync.bookmark(item, removed = false)
            }
            "Remove Bookmark" -> {
                store("marks", items("marks").filterNot { it.url == item.url })
                sync.bookmark(item, removed = true)
            }
            "Download" -> download(item)
            "Download Folder" -> downloadFolder(item)
            "Share" -> share(listOf(item))
            "Remove from History" -> {
                store("history", items("history").filterNot { it.url == item.url })
                put("pos:" + item.url, "0")
                sync.removeHistoryItem(item.url)
            }
            "Rename" ->
                input("Rename", item.title) { title ->
                    if (title.isNotBlank()) {
                        for (key in listOf("files", "marks", "history")) store(
                            key,
                            items(key).map {
                                if (it.url == item.url) it.copy(title = title) else it
                            },
                        )
                        render()
                    }
                }
            "Delete" ->
                choose("Delete ${item.title}?", listOf("Delete", "Cancel")) {
                    if (it == 0) {
                        removeFile(item)
                        render()
                    }
                }
            "Copy Link" ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(item.title, item.url))
        }
        render()
    }
}

fun FLUXApp.library() {
    reloadLibraryFiles()
    refreshDownloads()
    val activeCount = downloader.activeCount()
    val downloadsBtn =
        FrameLayout(this).apply {
            addView(
                button("↓") { push { downloads() } },
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER),
            )
            if (activeCount > 0) {
                val badge =
                    label(if (activeCount > 99) "99+" else activeCount.toString(), 10, true, Color.WHITE)
                        .apply {
                            background = round(blue, 10)
                            gravity = Gravity.CENTER
                            setPadding(dp(4), dp(1), dp(4), dp(1))
                            minWidth = dp(16)
                            minHeight = dp(16)
                        }
                addView(
                    badge,
                    FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(4)
                        rightMargin = dp(2)
                    },
                )
            }
        }
    val importBtn =
        button("+") {
            val opts =
                if (importingFolderName == null) listOf("Import Files", "Import Folder")
                else listOf("Import Files")
            choose("Import", opts) { i ->
                if (i == 0) pickFilesForImport() else pickFolderForImport()
            }
        }
    heading(
        "Library",
        button("↗") {
            input("Open Link", pref("link")) { url ->
                val valid = webUrlOrNull(url)
                if (valid != null) {
                    if (enabled("saveWatchHistory")) put("link", valid)
                    open(Item(valid.fileName(), valid))
                } else toast("Enter a direct video URL.")
            }
        },
        downloadsBtn,
        importBtn,
    )

    // Inline search field matching iOS LibraryTab
    val searchField =
        EditText(this).apply {
            setSingleLine()
            hint = "Search downloaded videos"
            setText(libraryQuery)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            background = round(panel, 10)
            pad(12, 10)
        }
    body.addView(
        searchField,
        LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) },
    )

    importingFolderName?.let { name ->
        val banner =
            row().apply {
                background = round(panel, 10)
                pad(12, 8)
                addView(ProgressBar(this@library), LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                    rightMargin = dp(10)
                })
                addView(
                    label("Importing $name", 14).apply { maxLines = 1 },
                    LinearLayout.LayoutParams(0, WRAP, 1f),
                )
                addView(
                    button("Cancel") { cancelFolderImport?.invoke() }.apply {
                        textSize = 14f
                        setTextColor(blue)
                    }
                )
            }
        body.addView(banner, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
    }

    val listContainer = column()
    body.addView(listContainer)

    fun renderFiles(q: String) {
        listContainer.removeAllViews()
        val prevBody = body
        body = listContainer
        try {
            val all = items("files")
            val filtered =
                if (q.isBlank()) all
                else all.filter { it.title.contains(q, true) || it.detail.contains(q, true) }
            if (filtered.isEmpty()) {
                section(if (q.isBlank()) "No files yet" else "No matching files")
            } else {
                managedFiles(filtered)
            }
        } finally {
            body = prevBody
        }
    }

    renderFiles(libraryQuery)
    searchField.doAfterTextChanged {
        libraryQuery = it?.toString().orEmpty()
        renderFiles(libraryQuery)
    }
}

fun FLUXApp.pickFile(code: Int) {
    startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (code == 1) "video/*" else "*/*"
        },
        code,
    )
}

fun FLUXApp.videoFile(title: String) =
    File(
        libraryRootDir(),
        UUID.randomUUID().toString() +
            "." +
            title.substringAfterLast('.', "mp4").filter(Char::isLetterOrDigit).take(8),
    )

val Item.file
    get() = File(url.toUri().path!!)

fun FLUXApp.removeFile(item: Item) {
    downloader.cancel(item.url)
    item.file.delete()
    for (key in listOf("files", "marks", "history", "pending")) store(
        key,
        items(key).filterNot { it.url == item.url },
    )
    prefs.edit {
        remove("id:" + item.url)
        remove("source:" + item.url)
        remove("pos:" + item.url)
    }
}

fun FLUXApp.download(item: Item, cache: Boolean = false, folder: String = "Downloads") {
    if (item.url.substringBefore('?').endsWith(".m3u8", true)) return
    for (key in listOf("files", "pending")) {
        val entries = items(key)
        val existing = entries.find { pref("source:" + it.url) == item.url } ?: continue
        if (!cache && existing.detail == "Viewing cache") {
            store(key, entries.map { if (it == existing) it.copy(detail = folder) else it })
            toast("Saved to Downloads")
        } else if (!cache && collecting == null) toast("Already in Downloads")
        return
    }
    val file = videoFile(item.url.fileName())
    val dest = Uri.fromFile(file).toString()
    val pendingItem = item.copy(url = dest, detail = if (cache) "Viewing cache" else folder)
    put("source:$dest", item.url)
    remember("pending", pendingItem)
    downloader.enqueue(item, file, dest) {
        completeDownload(pendingItem)
    }
    if (!cache && collecting == null) toast("Download started")
}

private fun FLUXApp.completeDownload(item: Item) {
    val currentPending = items("pending")
    if (currentPending.none { it.url == item.url }) return
    remember("files", item)
    store("pending", currentPending.filterNot { it.url == item.url })
    enforceCacheLimit()
    if (player == null && !isDestroyed && tab == 2) render()
}

fun FLUXApp.enforceCacheLimit() {
    var limit = (pref("cacheLimitGB", "10").toLongOrNull() ?: 10L) * 1073741824L
    for (item in items("files").filter { it.detail == "Viewing cache" }) {
        limit -= item.file.length()
        if (limit < 0) removeFile(item)
    }
}

fun FLUXApp.refreshDownloads(show: Boolean = false) {
    for (item in items("pending")) {
        val state = downloader.state(item.url)
        val status = state?.status ?: if (item.file.exists()) "Complete" else "Paused"
        if (status == "Complete" && item.file.exists()) {
            remember("files", item)
            store("pending", items("pending").filterNot { it.url == item.url })
            continue
        }
        if (show) {
            val received = state?.received?.get() ?: 0L
            val expected = state?.expected ?: -1L
            val bytesText = Formatter.formatFileSize(this, received)
            val detail =
                if (expected > 0 && status == "Downloading")
                    "$status · ${received * 100 / expected}% · $bytesText"
                else "$status · $bytesText"

            val card =
                column().apply {
                    background = round(panel, 12)
                    pad(14, 12)
                }
            val top = row()
            val info = column()
            info.addView(label(item.title, 15, true).apply { maxLines = 2 })
            info.addView(label(detail, 12, false, Color.LTGRAY))
            top.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))

            if (status in listOf("Downloading", "Queued", "Paused", "Failed")) {
                val paused = status == "Paused" || status == "Failed"
                top.addView(
                    button(if (paused) "▶" else "Ⅱ") {
                            val src = pref("source:" + item.url)
                            if (paused && src.isNotBlank()) {
                                downloader.resume(item.copy(url = src), item.file, item.url) {
                                    completeDownload(item)
                                }
                            } else {
                                downloader.pause(item.url)
                            }
                            render()
                        }
                        .apply { textSize = 15f }
                )
                top.addView(
                    button("×") {
                            removeFile(item)
                            render()
                        }
                        .apply { textSize = 16f }
                )
            }
            card.addView(top)
            if (status == "Downloading" && expected > 0) {
                val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
                bar.max = 1000
                bar.progress = (received * 1000 / expected).toInt().coerceIn(0, 1000)
                bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
                card.addView(bar, LinearLayout.LayoutParams(MATCH, dp(6)).apply { topMargin = dp(6) })
            }
            body.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })
        }
    }
    enforceCacheLimit()
}

fun FLUXApp.downloads() {
    val speedLabel =
        label("", 12, false, Color.LTGRAY).apply {
            typeface = Typeface.MONOSPACE
            pad(8, 0)
        }
    heading("Downloads", speedLabel, button("↻") { render() })
    collecting?.let {
        option("Finding videos in " + it.title, "Stop") {
            collecting = null
            render()
        }
    }
    val page = body
    val transfers = column()
    page.addView(transfers)
    val token = generation
    val meter = DownloadSpeedMeter()

    fun update() {
        if (generation != token || isDestroyed) return
        transfers.removeAllViews()
        val old = items("files")
        body = transfers
        try {
            refreshDownloads(true)
        } finally {
            body = page
        }
        if (items("files") != old) {
            render()
            return
        }
        val activeMap =
            downloader.transfers
                .filterValues { it.status == "Downloading" }
                .mapValues { it.value.received.get() }
        if (activeMap.isNotEmpty()) {
            val speed = meter.sample(activeMap, SystemClock.elapsedRealtime() / 1000.0)
            speedLabel.text = if (speed != null) "%.2f MB/s".format(speed) else "— MB/s"
        } else {
            speedLabel.text = ""
        }
        if (items("pending").isEmpty() && collecting == null) section("No active downloads")
        else main.postDelayed({ update() }, 1000)
    }
    refreshDownloads()
    update()
    if (token == generation) managedFiles(items("files"), showReveal = true)
}
