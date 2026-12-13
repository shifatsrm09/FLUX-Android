package app.flux

import android.app.DownloadManager
import android.content.*
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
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
            "Bookmark" -> remember("marks", item)
            "Remove Bookmark" -> store("marks", items("marks").filterNot { it.url == item.url })
            "Download" -> download(item)
            "Download Folder" -> downloadFolder(item)
            "Share" -> share(listOf(item))
            "Remove from History" -> {
                store("history", items("history").filterNot { it.url == item.url })
                put("pos:" + item.url, "0")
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
    heading(
        "Library",
        button("↗") {
            input("Open Link", pref("link")) { url ->
                val u = url.toUri()
                if (
                    u.scheme in listOf("https", "http") &&
                        !u.host.isNullOrEmpty() &&
                        u.userInfo == null
                ) {
                    if (enabled("saveWatchHistory")) put("link", url)
                    open(Item(url.fileName(), url))
                } else toast("Enter a direct video URL.")
            }
        },
        button("↓") { push { downloads() } },
        button("+") { pickFile(1) },
    )
    refreshDownloads()
    option("Search downloaded videos") {
        input("Search") { q ->
            push {
                heading(q)
                grid(items("files").filter { it.title.contains(q, true) })
            }
        }
    }
    val files = items("files")
    if (files.isEmpty()) section("No videos yet")
    if (files.isNotEmpty()) managedFiles(files)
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

fun FLUXApp.importVideo(uri: Uri) {
    val name =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Video"
    val file = videoFile(name)
    toast("Importing $name")
    io.execute {
        runCatching {
                contentResolver.openInputStream(uri)!!.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            }
            .onFailure { file.delete() }
            .also { result ->
                main.post {
                    if (result.isSuccess)
                        remember(
                            "files",
                            Item(name, Uri.fromFile(file).toString(), detail = "Imports"),
                        )
                    else toast("Import failed")
                    if (player == null && !isDestroyed) render()
                }
            }
    }
}

fun FLUXApp.videoFile(title: String) =
    File(
        getExternalFilesDir(null) ?: filesDir,
        UUID.randomUUID().toString() +
            "." +
            title.substringAfterLast('.', "mp4").filter(Char::isLetterOrDigit).take(8),
    )

val FLUXApp.manager
    get() = getSystemService(DownloadManager::class.java)
val Item.file
    get() = File(url.toUri().path!!)

fun FLUXApp.removeFile(item: Item) {
    val id = pref("id:" + item.url).toLongOrNull()
    if (id != null) manager.remove(id)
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
    val dest = Uri.fromFile(file)
    runCatching {
            val id =
                manager.enqueue(
                    DownloadManager.Request(item.url.toUri())
                        .setTitle(item.title)
                        .setAllowedOverMetered(enabled("cellularDownloads", false))
                        .setDestinationUri(dest)
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                )
            put("id:$dest", id.toString())
            put("source:$dest", item.url)
            remember(
                "pending",
                item.copy(url = dest.toString(), detail = if (cache) "Viewing cache" else folder),
            )
            if (!cache && collecting == null) toast("Download queued")
        }
        .onFailure { toast("Unable to queue download") }
}

fun FLUXApp.refreshDownloads(show: Boolean = false) {
    for (item in items("pending")) {
        val id = pref("id:" + item.url).toLongOrNull() ?: continue
        var progress = "Queued"
        val status =
            manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (!c.moveToFirst()) DownloadManager.STATUS_FAILED
                else {
                    val total =
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done =
                        c.getLong(
                            c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        )
                    val state = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    progress =
                        when (state) {
                            DownloadManager.STATUS_FAILED -> "Failed"
                            DownloadManager.STATUS_PAUSED -> "Paused"
                            DownloadManager.STATUS_RUNNING ->
                                if (total > 0) "${done*100/total}%"
                                else android.text.format.Formatter.formatFileSize(this, done)
                            else -> "Queued"
                        }
                    state
                }
            }
        if (status == DownloadManager.STATUS_SUCCESSFUL) {
            remember("files", item)
            store("pending", items("pending") - item)
        } else if (show)
            option(
                item.title,
                if (status == DownloadManager.STATUS_FAILED) "Failed" else progress,
            ) {
                choose(item.title, listOf("Remove", "Retry")) { i ->
                    val source = pref("source:" + item.url)
                    removeFile(item)
                    if (i == 1)
                        download(
                            item.copy(url = source),
                            item.detail == "Viewing cache",
                            item.detail,
                        )
                    render()
                }
            }
    }
    var limit = pref("cacheLimitGB", "10").toLong() * 1073741824
    for (item in items("files").filter { it.detail == "Viewing cache" }) {
        limit -= item.file.length()
        if (limit < 0) removeFile(item)
    }
}

fun FLUXApp.downloads() {
    heading("Downloads", button("↻") { render() })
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
    fun update(): Unit {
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
        if (items("pending").isEmpty() && collecting == null) section("No active downloads")
        else main.postDelayed({ update() }, 1200)
    }
    refreshDownloads()
    update()
    if (token == generation) managedFiles(items("files"))
}
