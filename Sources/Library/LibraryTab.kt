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
    // Match iOS LibraryTab exact edge-to-edge padding (16dp horizontal on sections)
    body.setPadding(0, 0, 0, 0)
    body.isFocusableInTouchMode = true
    if (libraryQuery.isEmpty()) body.requestFocus()

    val secondary = Color.argb(153, 235, 235, 245) // iOS .secondary on dark background
    val activeCount = downloader.activeCount()

    fun headerIcon(resId: Int, iconDp: Int, desc: String, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            contentDescription = desc
            addView(
                ImageView(this@library).apply {
                    setImageResource(resId)
                    setColorFilter(Color.WHITE)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER),
            )
            setOnClickListener { onClick() }
        }
    }

    val linkBtn =
        headerIcon(R.drawable.ic_link, 21, "Open Link") {
            input(
                title = "Open Link",
                initial = pref("link"),
                subtitle = "Enter a direct video URL.",
                hint = "https://server/video.mkv",
                confirmLabel = "Play",
            ) { url ->
                val valid = webUrlOrNull(url)
                if (valid != null) {
                    if (enabled("saveWatchHistory")) put("link", valid)
                    open(Item(valid.fileName(), valid))
                } else toast("Enter a direct video URL.")
            }
        }

    val downloadsBtn =
        headerIcon(R.drawable.ic_arrow_down_circle, 21, "Downloads") { push { downloads() } }
            .apply {
                clipChildren = false
                clipToPadding = false
                if (activeCount > 0) {
                    val badge =
                        label(
                                if (activeCount > 99) "99+" else activeCount.toString(),
                                10,
                                false,
                                Color.WHITE,
                            )
                            .apply {
                                typeface = semibold()
                                background = round(blue, 10)
                                gravity = Gravity.CENTER
                                setPadding(dp(4), dp(1), dp(4), dp(1))
                                minWidth = dp(16)
                                minHeight = dp(16)
                            }
                    addView(
                        badge,
                        FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
                            topMargin = dp(2)
                            rightMargin = 0
                        },
                    )
                }
            }

    val importBtn =
        headerIcon(R.drawable.ic_plus, 20, "Import") {
            val opts =
                if (importingFolderName == null) listOf("Import Files", "Import Folder")
                else listOf("Import Files")
            choose("Import", opts) { i ->
                if (i == 0) pickFilesForImport() else pickFolderForImport()
            }
        }

    // Header: Text("Library").font(.title2.bold()) + Spacer + 3 icons, padding(.horizontal, 16), padding(.vertical, 8)
    val headerRow =
        row().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            clipChildren = false
            clipToPadding = false
            addView(
                label("Library", 22, true, Color.WHITE),
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            addView(linkBtn, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(8) })
            addView(
                downloadsBtn,
                LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(8) },
            )
            addView(importBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
    body.addView(headerRow, LinearLayout.LayoutParams(MATCH, WRAP))

    // Search bar: HStack { magnifyingglass + TextField }, padding(10), white.opacity(0.08), radius 10
    val searchField =
        EditText(this).apply {
            setSingleLine()
            background = null
            setPadding(0, 0, 0, 0)
            textSize = 16f
            hint = "Search downloaded videos"
            setText(libraryQuery)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(128, 235, 235, 245))
        }
    val searchBox =
        row().apply {
            background = round(Color.argb(20, 255, 255, 255), 10)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            addView(
                ImageView(this@library).apply {
                    setImageResource(R.drawable.search)
                    setColorFilter(secondary)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(8) },
            )
            addView(searchField, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    body.addView(
        searchBox,
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(16), 0, dp(16), dp(6))
        },
    )

    importingFolderName?.let { name ->
        val banner =
            row().apply {
                setPadding(dp(16), dp(6), dp(16), dp(6))
                addView(
                    ProgressBar(this@library),
                    LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) },
                )
                addView(
                    label("Importing $name", 15, false, Color.WHITE).apply { maxLines = 1 },
                    LinearLayout.LayoutParams(0, WRAP, 1f),
                )
                addView(
                    label("Cancel", 15, false, blue).apply {
                        setPadding(dp(8), dp(4), 0, dp(4))
                        setOnClickListener { cancelFolderImport?.invoke() }
                    }
                )
            }
        body.addView(banner, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    val listContainer = column()
    body.addView(listContainer, LinearLayout.LayoutParams(MATCH, WRAP))

    fun renderFiles(q: String) {
        listContainer.removeAllViews()
        val prevBody = body
        body = listContainer
        try {
            val all = items("files")
            val filtered =
                if (q.isBlank()) all
                else all.filter { it.title.contains(q, true) || it.detail.contains(q, true) }
            managedLibraryFiles(filtered, query = q)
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
    reloadLibraryFiles()
    refreshDownloads()
    body.setPadding(0, 0, 0, 0)
    body.isFocusableInTouchMode = true
    if (downloadsQuery.isEmpty()) body.requestFocus()

    val secondary = Color.argb(153, 235, 235, 245) // iOS .secondary
    val dividerColor = Color.argb(38, 255, 255, 255) // subtle hairline separator
    val extensionRegex = Regex("""(?i)\.(mp4|mkv|avi|mov|webm|wmv|m4v|ts|mpg|mpeg|flv|m2ts|iso)$""")

    val speedLabel =
        label("", 12, false, secondary).apply {
            typeface = Typeface.MONOSPACE
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

    // Top bar matching iOS DownloadsScreen: circular back button left, centered "Downloads" title, speed right
    val backBtn =
        FrameLayout(this).apply {
            background =
                android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.rgb(28, 28, 30))
                    setStroke(dp(1), Color.argb(55, 255, 255, 255))
                }
            addView(
                ImageView(this@downloads).apply {
                    setImageResource(R.drawable.ic_chevron_left)
                    setColorFilter(Color.WHITE)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
            )
            setOnClickListener {
                downloadsSelecting = false
                downloadsSelected.clear()
                onBackPressed()
            }
        }

    val topBar =
        FrameLayout(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(backBtn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(
                label("Downloads", 17, true, Color.WHITE).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER),
            )
            addView(
                speedLabel,
                FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL),
            )
        }
    body.addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP))

    // Pill-shaped search bar matching iOS .searchable(prompt: "Search downloads")
    val searchField =
        EditText(this).apply {
            setSingleLine()
            background = null
            setPadding(0, 0, 0, 0)
            textSize = 16f
            hint = "Search downloads"
            setText(downloadsQuery)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(128, 235, 235, 245))
        }
    val searchBox =
        row().apply {
            background = round(Color.argb(20, 255, 255, 255), 22)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(
                ImageView(this@downloads).apply {
                    setImageResource(R.drawable.search)
                    setColorFilter(secondary)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(8) },
            )
            addView(searchField, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    body.addView(
        searchBox,
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(16), dp(4), dp(16), dp(6))
        },
    )

    val listContainer = column()
    body.addView(listContainer, LinearLayout.LayoutParams(MATCH, WRAP))

    val token = generation
    val meter = DownloadSpeedMeter()

    fun renderDownloadsList() {
        listContainer.removeAllViews()
        val q = downloadsQuery
        val newest = enabled("sortNewest")

        val pendingRaw = items("pending")
        val completedRaw = items("files").filter { it.detail != "Imports" }
        val pendingFiltered =
            if (q.isBlank()) pendingRaw
            else pendingRaw.filter { it.title.contains(q, true) || it.detail.contains(q, true) }
        val completedFiltered =
            if (q.isBlank()) completedRaw
            else completedRaw.filter { it.title.contains(q, true) || it.detail.contains(q, true) }

        val sortedPending =
            (if (newest) pendingFiltered else pendingFiltered.sortedBy { it.title.lowercase() })
                .sortedByDescending { downloader.state(it.url)?.status == "Downloading" }
        val sortedCompleted =
            if (newest) completedFiltered else completedFiltered.sortedBy { it.title.lowercase() }

        val totalCount = sortedPending.size + sortedCompleted.size
        val validPendingUrls = sortedPending.map { it.url }.toSet()
        downloadsSelected.retainAll(validPendingUrls)

        // Toolbar row: "N items" ... [↑↓ Sort] [Select]
        val tools =
            row().apply {
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(44)
            }
        if (downloadsSelecting) {
            tools.addView(
                label("${downloadsSelected.size} selected", 15, false, Color.WHITE),
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            tools.addView(
                label("Selection", 15, false, blue).apply {
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    setOnClickListener {
                        choose("Selection", listOf("Select all shown", "Clear selection")) { idx ->
                            if (idx == 0) downloadsSelected.addAll(validPendingUrls)
                            else downloadsSelected.clear()
                            renderDownloadsList()
                        }
                    }
                },
                LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) },
            )
            tools.addView(
                label("Done", 15, false, blue).apply {
                    setPadding(dp(6), dp(8), 0, dp(8))
                    setOnClickListener {
                        downloadsSelecting = false
                        downloadsSelected.clear()
                        renderDownloadsList()
                    }
                }
            )
        } else {
            tools.addView(
                label(if (totalCount == 1) "1 items" else "$totalCount items", 15, false, secondary),
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            val sortBtn =
                row().apply {
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    addView(
                        ImageView(this@downloads).apply {
                            setImageResource(R.drawable.ic_sort)
                            setColorFilter(blue)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(5) },
                    )
                    addView(label("Sort", 15, false, blue))
                    setOnClickListener {
                        choose(
                            title = "Sort",
                            items = listOf("Name", "Recently added"),
                            selectedIndex = if (newest) 1 else 0,
                        ) {
                            put("sortNewest", (it == 1).toString())
                            renderDownloadsList()
                        }
                    }
                }
            tools.addView(sortBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
            tools.addView(
                label("Select", 15, false, blue).apply {
                    setPadding(dp(4), dp(8), 0, dp(8))
                    setOnClickListener {
                        downloadsSelecting = true
                        downloadsSelected.clear()
                        renderDownloadsList()
                    }
                }
            )
        }
        listContainer.addView(tools, LinearLayout.LayoutParams(MATCH, WRAP))

        collecting?.let {
            val collectRow =
                row().apply {
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    addView(
                        ProgressBar(this@downloads),
                        LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(12) },
                    )
                    addView(
                        label("Finding videos in ${it.title}", 15, false, Color.WHITE),
                        LinearLayout.LayoutParams(0, WRAP, 1f),
                    )
                    addView(
                        label("Stop", 15, false, blue).apply {
                            setPadding(dp(8), dp(6), 0, dp(6))
                            setOnClickListener {
                                collecting = null
                                renderDownloadsList()
                            }
                        }
                    )
                }
            listContainer.addView(collectRow, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        if (totalCount == 0 && collecting == null) {
            listContainer.addView(
                label(
                        if (q.isBlank()) "No downloads yet" else "No matching files",
                        15,
                        false,
                        secondary,
                    )
                    .apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(16), dp(36), dp(16), dp(16))
                    },
                LinearLayout.LayoutParams(MATCH, WRAP),
            )
            return
        }

        fun addDivider() {
            listContainer.addView(
                View(this@downloads).apply { setBackgroundColor(dividerColor) },
                LinearLayout.LayoutParams(MATCH, 1).apply {
                    setMargins(dp(56), 0, dp(16), 0)
                },
            )
        }

        // Pending / active transfers first
        for (item in sortedPending) {
            val state = downloader.state(item.url)
            val status = state?.status ?: if (item.file.exists()) "Complete" else "Paused"
            val received = state?.received?.get() ?: 0L
            val expected = state?.expected ?: -1L
            val bytesText = Formatter.formatFileSize(this, received)
            val subtitle =
                if (expected > 0 && status == "Downloading")
                    "$status · ${received * 100 / expected}% · $bytesText"
                else "$status · $bytesText"

            val itemRow =
                row().apply {
                    setPadding(dp(16), dp(12), dp(8), dp(12))
                    minimumHeight = dp(64)
                    val iconRes =
                        if (downloadsSelecting)
                            if (item.url in downloadsSelected) R.drawable.ic_check_circle
                            else R.drawable.ic_circle
                        else R.drawable.ic_arrow_down_circle
                    addView(
                        ImageView(this@downloads).apply {
                            setImageResource(iconRes)
                            setColorFilter(Color.WHITE)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                            leftMargin = dp(3)
                            rightMargin = dp(15)
                        },
                    )
                    val info =
                        column().apply {
                            addView(
                                label(item.title.replace(extensionRegex, ""), 16, false, Color.WHITE)
                                    .apply {
                                        maxLines = 2
                                        ellipsize = android.text.TextUtils.TruncateAt.END
                                        setLineSpacing(dp(3).toFloat(), 1f)
                                    }
                            )
                            addView(
                                label(subtitle, 12, false, secondary),
                                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) },
                            )
                            if (status == "Downloading" && expected > 0) {
                                val bar =
                                    ProgressBar(
                                        this@downloads,
                                        null,
                                        android.R.attr.progressBarStyleHorizontal,
                                    )
                                bar.max = 1000
                                bar.progress = (received * 1000 / expected).toInt().coerceIn(0, 1000)
                                bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
                                addView(
                                    bar,
                                    LinearLayout.LayoutParams(MATCH, dp(4)).apply {
                                        topMargin = dp(6)
                                    },
                                )
                            }
                        }
                    addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))

                    if (!downloadsSelecting) {
                        val paused = status == "Paused" || status == "Failed"
                        addView(
                            FrameLayout(this@downloads).apply {
                                addView(
                                    ImageView(this@downloads).apply {
                                        setImageResource(
                                            if (paused) R.drawable.play else R.drawable.ic_pause_fill
                                        )
                                        setColorFilter(Color.WHITE)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    },
                                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
                                )
                                setOnClickListener {
                                    val src = pref("source:" + item.url)
                                    if (paused && src.isNotBlank()) {
                                        downloader.resume(item.copy(url = src), item.file, item.url) {
                                            completeDownload(item)
                                        }
                                    } else {
                                        downloader.pause(item.url)
                                    }
                                    renderDownloadsList()
                                }
                            },
                            LinearLayout.LayoutParams(dp(44), dp(44)),
                        )
                        addView(
                            FrameLayout(this@downloads).apply {
                                addView(
                                    ImageView(this@downloads).apply {
                                        setImageResource(R.drawable.ic_xmark)
                                        setColorFilter(Color.WHITE)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    },
                                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
                                )
                                setOnClickListener {
                                    removeFile(item)
                                    renderDownloadsList()
                                }
                            },
                            LinearLayout.LayoutParams(dp(44), dp(44)),
                        )
                    }

                    setOnClickListener {
                        if (downloadsSelecting) {
                            if (!downloadsSelected.add(item.url)) downloadsSelected.remove(item.url)
                            renderDownloadsList()
                        }
                    }
                }
            listContainer.addView(itemRow, LinearLayout.LayoutParams(MATCH, WRAP))
            addDivider()
        }

        // Completed downloads (matching iOS screenshot: film icon, 2-line title, "Complete · 2.25 GB", blue doc-search icon)
        for (item in sortedCompleted) {
            val sizeText = Formatter.formatFileSize(this, item.file.length())
            val statusPrefix = if (item.detail == "Viewing cache") "Viewing cache" else "Complete"
            val subtitle = "$statusPrefix · $sizeText"

            fun revealInLibrary() {
                libraryQuery = ""
                libraryFolder = null
                downloadsSelecting = false
                downloadsSelected.clear()
                stack.clear()
                tab = 2
                render()
            }

            val itemRow =
                row().apply {
                    setPadding(dp(16), dp(12), dp(8), dp(12))
                    minimumHeight = dp(64)
                    addView(
                        ImageView(this@downloads).apply {
                            setImageResource(R.drawable.ic_film)
                            setColorFilter(Color.WHITE)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                            leftMargin = dp(3)
                            rightMargin = dp(15)
                        },
                    )
                    val info =
                        column().apply {
                            addView(
                                label(item.title.replace(extensionRegex, ""), 16, false, Color.WHITE)
                                    .apply {
                                        maxLines = 2
                                        ellipsize = android.text.TextUtils.TruncateAt.END
                                        setLineSpacing(dp(3).toFloat(), 1f)
                                    }
                            )
                            addView(
                                label(subtitle, 12, false, secondary),
                                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) },
                            )
                        }
                    addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))

                    if (!downloadsSelecting) {
                        addView(
                            FrameLayout(this@downloads).apply {
                                contentDescription = "Show in Library"
                                addView(
                                    ImageView(this@downloads).apply {
                                        setImageResource(R.drawable.ic_doc_search)
                                        setColorFilter(blue)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    },
                                    FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER),
                                )
                                setOnClickListener { revealInLibrary() }
                            },
                            LinearLayout.LayoutParams(dp(44), dp(44)),
                        )
                    }

                    setOnClickListener {
                        if (!downloadsSelecting) revealInLibrary()
                    }
                    setOnLongClickListener {
                        choose(
                            title = item.title.replace(extensionRegex, ""),
                            items = listOf("Show in Library", "Delete permanently"),
                            subtitle = subtitle,
                        ) { idx ->
                            if (idx == 0) revealInLibrary()
                            else {
                                choose("Delete 1 item?", listOf("Delete", "Cancel")) { c ->
                                    if (c == 0) {
                                        removeFile(item)
                                        renderDownloadsList()
                                    }
                                }
                            }
                        }
                        true
                    }
                }
            listContainer.addView(itemRow, LinearLayout.LayoutParams(MATCH, WRAP))
            addDivider()
        }

        // Bottom selection action bar for active transfers
        if (downloadsSelecting) {
            val hasSel = downloadsSelected.isNotEmpty()
            val actionBar =
                row().apply {
                    setBackgroundColor(Color.argb(13, 255, 255, 255))
                    setPadding(dp(16), 0, dp(16), 0)
                    minimumHeight = dp(52)
                    addView(
                        label("Transfers", 15, false, if (hasSel) blue else secondary).apply {
                            setPadding(0, dp(12), dp(12), dp(12))
                            if (hasSel) {
                                setOnClickListener {
                                    choose(
                                        "Transfers",
                                        listOf("Pause selected", "Resume selected"),
                                    ) { idx ->
                                        val chosen =
                                            sortedPending.filter { it.url in downloadsSelected }
                                        for (item in chosen) {
                                            if (idx == 0) downloader.pause(item.url)
                                            else {
                                                val src = pref("source:" + item.url)
                                                if (src.isNotBlank()) {
                                                    downloader.resume(
                                                        item.copy(url = src),
                                                        item.file,
                                                        item.url,
                                                    ) { completeDownload(item) }
                                                }
                                            }
                                        }
                                        renderDownloadsList()
                                    }
                                }
                            }
                        }
                    )
                    addView(View(this@downloads), LinearLayout.LayoutParams(0, 1, 1f))
                    addView(
                        label(
                                "Delete",
                                15,
                                false,
                                if (hasSel) Color.rgb(255, 69, 58) else secondary,
                            )
                            .apply {
                                setPadding(dp(8), dp(12), 0, dp(12))
                                if (hasSel) {
                                    setOnClickListener {
                                        val chosen =
                                            sortedPending.filter { it.url in downloadsSelected }
                                        choose(
                                            "Delete ${chosen.size} ${if (chosen.size == 1) "item" else "items"}?",
                                            listOf("Delete", "Cancel"),
                                        ) {
                                            if (it == 0) {
                                                chosen.forEach { file -> removeFile(file) }
                                                downloadsSelected.clear()
                                                downloadsSelecting = false
                                                renderDownloadsList()
                                            }
                                        }
                                    }
                                }
                            }
                    )
                }
            listContainer.addView(actionBar, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    fun tick() {
        if (generation != token || isDestroyed) return
        val oldFiles = items("files")
        refreshDownloads(false)
        if (items("files") != oldFiles || items("pending").isNotEmpty()) {
            renderDownloadsList()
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
        if (items("pending").isNotEmpty() || collecting != null) {
            main.postDelayed({ tick() }, 1000)
        }
    }

    renderDownloadsList()
    tick()
    searchField.doAfterTextChanged {
        downloadsQuery = it?.toString().orEmpty()
        renderDownloadsList()
    }
}
