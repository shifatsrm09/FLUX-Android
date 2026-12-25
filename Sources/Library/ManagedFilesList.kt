package app.flux

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider

private val iosSecondary = Color.argb(153, 235, 235, 245) // iOS .secondary on dark
private val iosDestructive = Color.rgb(255, 69, 58) // iOS systemRed dark

fun FLUXApp.share(files: List<Item>) {
    if (files.isEmpty()) return
    val send =
        if (files.first().url.startsWith("file:")) {
            val uris =
                ArrayList(files.map { FileProvider.getUriForFile(this, "app.flux.files", it.file) })
            Intent().apply {
                type = "video/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (uris.size == 1) {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                } else {
                    action = Intent.ACTION_SEND_MULTIPLE
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }
        } else
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, files.first().url)
    startActivity(Intent.createChooser(send, "Share"))
}

private fun FLUXApp.circleBg(color: Int) =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

private fun FLUXApp.libraryFileActions(item: Item) {
    val sizeText = Formatter.formatFileSize(this, item.file.length())
    val subtitle = if (item.detail == "Viewing cache") "Viewing cache · $sizeText" else sizeText
    val opts = listOf("Play", "Share file", "Rename", "Select", "Delete permanently")
    choose(
        title = item.displayTitle(enabled("mediaTitleNormalization")),
        items = opts,
        subtitle = subtitle,
    ) { index ->
        when (opts[index]) {
            "Play" -> open(item, items("files"))
            "Share file" -> share(listOf(item))
            "Rename" ->
                input(
                    title = "Rename file",
                    initial = item.title,
                    subtitle = "The file extension is preserved.",
                    hint = "File name",
                    confirmLabel = "Save",
                ) { title ->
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
            "Select" -> {
                librarySelecting = true
                librarySelected.add(item.url)
                render()
            }
            "Delete permanently" ->
                choose(
                    title = "Delete 1 item?",
                    items = listOf("Delete", "Cancel"),
                    subtitle = "This can’t be undone.",
                ) {
                    if (it == 0) {
                        removeFile(item)
                        librarySelected.remove(item.url)
                        render()
                    }
                }
        }
    }
}

private fun FLUXApp.selectionBadge(marked: Boolean): FrameLayout {
    return FrameLayout(this).apply {
        val circle =
            FrameLayout(this@selectionBadge).apply {
                background = circleBg(Color.argb(153, 0, 0, 0))
                addView(
                    ImageView(this@selectionBadge).apply {
                        setImageResource(
                            if (marked) R.drawable.ic_check_circle else R.drawable.ic_circle
                        )
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
                )
            }
        addView(circle, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
    }
}

/**
 * Matches FLUX-iOS ManagedFilesList.swift in completedOnly (Library) mode:
 * - Optional folder back bar
 * - Toolbar row: "N items" ... [↑↓ Sort] [Select]  (44dp min height, 16dp horizontal padding, 15sp)
 * - 3-column PosterGrid (16dp horizontal padding, 12dp col spacing, 14dp row spacing)
 * - Sharp 2:3 poster cards with 32dp top-trailing ellipsis circle & 7dp-spaced 12sp semibold title
 * - Inline selection mode with bottom action bar
 */
fun FLUXApp.managedLibraryFiles(files: List<Item>, query: String = "") {
    val rootFolders = setOf("Downloads", "Imports", "Viewing cache")
    val newest = enabled("sortNewest")

    // Prune stale selections
    val validUrls = files.map { it.url }.toSet()
    librarySelected.retainAll(validUrls)

    // Group custom folders vs root files
    val currentFolder = libraryFolder
    val folderGroups: List<Pair<String, List<Item>>>
    val visibleFiles: List<Item>
    if (currentFolder != null) {
        val inside = files.filter { it.detail == currentFolder }
        if (inside.isEmpty()) {
            libraryFolder = null
        }
        folderGroups = emptyList()
        visibleFiles = if (newest) inside else inside.sortedBy { it.title.lowercase() }
    } else {
        val grouped = files.groupBy { it.detail.ifBlank { "Downloads" } }
        val custom =
            grouped
                .filterKeys { it !in rootFolders }
                .entries
                .map { (name, list) ->
                    name to (if (newest) list else list.sortedBy { it.title.lowercase() })
                }
                .let { list -> if (newest) list else list.sortedBy { it.first.lowercase() } }
        val root =
            grouped
                .filterKeys { it in rootFolders }
                .values
                .flatten()
                .let { list -> if (newest) list else list.sortedBy { it.title.lowercase() } }
        folderGroups = custom
        visibleFiles = root
    }

    val totalCount = visibleFiles.size + folderGroups.size
    val chosenItems = files.filter { it.url in librarySelected }

    // Back bar when inside a custom folder
    if (libraryFolder != null) {
        val backRow =
            row().apply {
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(44)
                addView(
                    ImageView(this@managedLibraryFiles).apply {
                        setImageResource(R.drawable.ic_chevron_left)
                        setColorFilter(blue)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(4) },
                )
                addView(
                    label(libraryFolder!!, 17, true, blue).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, WRAP, 1f),
                )
                setOnClickListener {
                    libraryFolder = null
                    librarySelecting = false
                    librarySelected.clear()
                    render()
                }
            }
        body.addView(backRow, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    // Toolbar row: "N items" ... [↑↓ Sort]  [Select]
    val tools =
        row().apply {
            setPadding(dp(16), 0, dp(16), 0)
            minimumHeight = dp(44)
        }

    if (librarySelecting) {
        tools.addView(
            label("${chosenItems.size} selected", 15, false, Color.WHITE),
            LinearLayout.LayoutParams(0, WRAP, 1f),
        )
        tools.addView(
            label("Selection", 15, false, blue).apply {
                setPadding(dp(6), dp(8), dp(6), dp(8))
                setOnClickListener {
                    choose("Selection", listOf("Select all shown", "Clear selection")) { idx ->
                        if (idx == 0) {
                            folderGroups.forEach { (_, list) ->
                                librarySelected.addAll(list.map { it.url })
                            }
                            librarySelected.addAll(visibleFiles.map { it.url })
                        } else {
                            librarySelected.clear()
                        }
                        render()
                    }
                }
            },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) },
        )
        tools.addView(
            label("Done", 15, false, blue).apply {
                setPadding(dp(6), dp(8), 0, dp(8))
                setOnClickListener {
                    librarySelecting = false
                    librarySelected.clear()
                    render()
                }
            }
        )
    } else {
        tools.addView(
            label(if (totalCount == 1) "1 item" else "$totalCount items", 15, false, iosSecondary),
            LinearLayout.LayoutParams(0, WRAP, 1f),
        )
        val sortBtn =
            row().apply {
                setPadding(dp(4), dp(8), dp(4), dp(8))
                addView(
                    ImageView(this@managedLibraryFiles).apply {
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
                        render()
                    }
                }
            }
        tools.addView(sortBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        tools.addView(
            label("Select", 15, false, blue).apply {
                setPadding(dp(4), dp(8), 0, dp(8))
                setOnClickListener {
                    librarySelecting = true
                    librarySelected.clear()
                    render()
                }
            }
        )
    }
    body.addView(tools, LinearLayout.LayoutParams(MATCH, WRAP))

    if (totalCount == 0) {
        val empty =
            label(
                    if (query.isBlank()) "No files yet" else "No matching files",
                    15,
                    false,
                    iosSecondary,
                )
                .apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(32), dp(16), dp(16))
                }
        body.addView(empty, LinearLayout.LayoutParams(MATCH, WRAP))
    } else {
        // 3-column PosterGrid: 16dp horizontal padding, 12dp column gap, 14dp row gap
        val hPad = dp(16)
        val colGap = dp(12)
        val rowGap = dp(14)
        val cardWidth = (resources.displayMetrics.widthPixels - hPad * 2 - colGap * 2) / 3
        val posterHeight = cardWidth * 3 / 2

        val gridContainer =
            column().apply {
                setPadding(hPad, 0, hPad, dp(12))
            }

        // Build unified list of cards (folders first, then files — matching iOS LazyVGrid)
        val cards = mutableListOf<View>()

        for ((folderName, list) in folderGroups) {
            val cover = list.first()
            val card = column()
            val frame =
                FrameLayout(this).apply {
                    background = round(panel, 0)
                    clipToOutline = true
                }
            frame.addView(fallback(cover.copy(kind = "directory", title = folderName)))
            val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(art)
            poster(cover, art)

            // Top-leading folder badge
            val folderBadge =
                FrameLayout(this).apply {
                    background = circleBg(Color.argb(153, 0, 0, 0))
                    addView(
                        ImageView(this@managedLibraryFiles).apply {
                            setImageResource(R.drawable.ic_folder_fill)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER),
                    )
                }
            frame.addView(
                folderBadge,
                FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.START).apply {
                    topMargin = dp(6)
                    leftMargin = dp(6)
                },
            )

            if (librarySelecting) {
                val allSelected = list.all { it.url in librarySelected }
                frame.addView(
                    selectionBadge(allSelected),
                    FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END),
                )
            }

            card.addView(frame, LinearLayout.LayoutParams(cardWidth, posterHeight))
            card.addView(
                label(folderName, 12, false, Color.WHITE).apply {
                    typeface = semibold()
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(dp(2).toFloat(), 1f)
                },
                LinearLayout.LayoutParams(cardWidth, WRAP).apply { topMargin = dp(7) },
            )
            card.setOnClickListener {
                if (librarySelecting) {
                    val urls = list.map { it.url }
                    if (urls.all { it in librarySelected }) librarySelected.removeAll(urls.toSet())
                    else librarySelected.addAll(urls)
                    render()
                } else {
                    libraryFolder = folderName
                    render()
                }
            }
            card.setOnLongClickListener {
                choose(folderName, listOf("Select folder contents", "Delete folder contents")) { i ->
                    if (i == 0) {
                        librarySelecting = true
                        librarySelected.addAll(list.map { it.url })
                        render()
                    } else {
                        choose("Delete ${list.size} items?", listOf("Delete", "Cancel")) { c ->
                            if (c == 0) {
                                list.forEach { removeFile(it) }
                                render()
                            }
                        }
                    }
                }
                true
            }
            cards.add(card)
        }

        for (item in visibleFiles) {
            val card = column()
            val frame =
                FrameLayout(this).apply {
                    background = round(panel, 0)
                    clipToOutline = true
                }
            frame.addView(fallback(item))
            val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(art)
            poster(item, art)

            // Top-trailing overlay: selection checkmark or 32dp ellipsis circle in 44dp hit target
            if (librarySelecting) {
                frame.addView(
                    selectionBadge(item.url in librarySelected),
                    FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END),
                )
            } else {
                val menuHit =
                    FrameLayout(this).apply {
                        contentDescription = "Actions for ${item.title}"
                        val circle =
                            FrameLayout(this@managedLibraryFiles).apply {
                                background = circleBg(Color.argb(153, 0, 0, 0))
                                addView(
                                    ImageView(this@managedLibraryFiles).apply {
                                        setImageResource(R.drawable.ic_ellipsis)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    },
                                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
                                )
                            }
                        addView(circle, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
                        setOnClickListener { libraryFileActions(item) }
                    }
                frame.addView(
                    menuHit,
                    FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END),
                )
            }

            card.addView(frame, LinearLayout.LayoutParams(cardWidth, posterHeight))
            card.addView(
                label(
                        item.displayTitle(enabled("mediaTitleNormalization")),
                        12,
                        false,
                        Color.WHITE,
                    )
                    .apply {
                        typeface = semibold()
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setLineSpacing(dp(2).toFloat(), 1f)
                    },
                LinearLayout.LayoutParams(cardWidth, WRAP).apply { topMargin = dp(7) },
            )
            card.setOnClickListener {
                if (librarySelecting) {
                    if (!librarySelected.add(item.url)) librarySelected.remove(item.url)
                    render()
                } else {
                    open(item, visibleFiles)
                }
            }
            card.setOnLongClickListener {
                libraryFileActions(item)
                true
            }
            cards.add(card)
        }

        cards.chunked(3).forEachIndexed { rowIdx, rowCards ->
            val line = row().apply { gravity = Gravity.TOP }
            rowCards.forEachIndexed { colIdx, cardView ->
                line.addView(
                    cardView,
                    LinearLayout.LayoutParams(cardWidth, WRAP).apply {
                        if (colIdx < 2) rightMargin = colGap
                    },
                )
            }
            gridContainer.addView(
                line,
                LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    if (rowIdx > 0) topMargin = rowGap
                },
            )
        }
        body.addView(gridContainer, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    // Inline selection bottom bar matching iOS ManagedFilesList.swift
    if (librarySelecting) {
        val actionBar =
            row().apply {
                setBackgroundColor(Color.argb(13, 255, 255, 255))
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(52)
            }
        val canRename = chosenItems.size == 1
        val hasSelection = chosenItems.isNotEmpty()

        actionBar.addView(
            label("Rename", 15, false, if (canRename) blue else iosSecondary).apply {
                setPadding(0, dp(12), dp(12), dp(12))
                if (canRename) {
                    setOnClickListener {
                        val target = chosenItems.first()
                        input("Rename file", target.title) { title ->
                            if (title.isNotBlank()) {
                                for (key in listOf("files", "marks", "history")) store(
                                    key,
                                    items(key).map {
                                        if (it.url == target.url) it.copy(title = title) else it
                                    },
                                )
                                render()
                            }
                        }
                    }
                }
            }
        )
        actionBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        actionBar.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_share)
                setColorFilter(if (hasSelection) blue else iosSecondary)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(10), dp(10), dp(10), dp(10))
                if (hasSelection) setOnClickListener { share(chosenItems) }
            },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(12) },
        )
        actionBar.addView(
            label("Delete", 15, false, if (hasSelection) iosDestructive else iosSecondary).apply {
                setPadding(dp(8), dp(12), 0, dp(12))
                if (hasSelection) {
                    setOnClickListener {
                        val n = chosenItems.size
                        choose(
                            "Delete $n ${if (n == 1) "item" else "items"}?",
                            listOf("Delete", "Cancel"),
                        ) {
                            if (it == 0) {
                                chosenItems.forEach { file -> removeFile(file) }
                                librarySelected.clear()
                                librarySelecting = false
                                render()
                            }
                        }
                    }
                }
            }
        )
        body.addView(actionBar, LinearLayout.LayoutParams(MATCH, WRAP))
    }
}

fun FLUXApp.managedFiles(files: List<Item>, showReveal: Boolean = false) {
    if (files.isEmpty()) return
    val newest = enabled("sortNewest")
    val sorted = if (newest) files else files.sortedBy { it.title.lowercase() }
    val tools = row()
    tools.addView(
        label(if (sorted.size == 1) "1 item" else "${sorted.size} items", 14, false, Color.LTGRAY),
        LinearLayout.LayoutParams(0, WRAP, 1f),
    )
    tools.addView(
        button("Sort") {
                choose("Sort", listOf("Name", "Recently added")) {
                    put("sortNewest", (it == 1).toString())
                    render()
                }
            }
            .apply { textSize = 14f }
    )
    tools.addView(
        button("Select") { push { selectFiles(sorted) } }.apply { textSize = 14f }
    )
    body.addView(tools)
    sorted
        .groupBy { it.detail.ifBlank { "Downloads" } }
        .forEach { (folder, list) ->
            if (folder in listOf("Downloads", "Imports", "Viewing cache")) {
                section(folder)
                if (showReveal) {
                    list.forEach { item ->
                        val size = Formatter.formatFileSize(this, item.file.length())
                        option(item.displayTitle(enabled("mediaTitleNormalization")), "$size  Show ›") {
                            libraryQuery = ""
                            stack.clear()
                            tab = 2
                            render()
                        }
                    }
                } else {
                    grid(list, personal = true)
                }
            } else {
                val line =
                    option("📁  $folder", "${list.size} files ›") {
                        push {
                            heading(folder, button("Select") { push { selectFiles(list) } })
                            grid(list, personal = true)
                        }
                    }
                line.setOnLongClickListener {
                    choose(folder, listOf("Select folder contents", "Delete folder contents")) { i ->
                        if (i == 0) push { selectFiles(list) }
                        else {
                            choose("Delete ${list.size} files in $folder?", listOf("Delete", "Cancel")) { c ->
                                if (c == 0) {
                                    list.forEach { removeFile(it) }
                                    render()
                                }
                            }
                        }
                    }
                    true
                }
            }
        }
}

private fun FLUXApp.selectFiles(list: List<Item>) {
    val available = items("files").map { it.url }.toSet()
    val selected = mutableSetOf<Item>()
    val boxes = mutableListOf<CheckBox>()
    heading(
        "Selection",
        button("All") { boxes.forEach { it.isChecked = true } },
        button("Clear") { boxes.forEach { it.isChecked = false } },
    )
    option("Share selected files") { share(selected.toList()) }
    option("Delete selected files") {
        if (selected.isNotEmpty())
            choose("Delete ${selected.size} files?", listOf("Delete", "Cancel")) {
                if (it == 0) {
                    selected.forEach { file -> removeFile(file) }
                    onBackPressed()
                }
            }
    }
    for (item in list.filter { it.url in available }) {
        val box = CheckBox(this)
        box.text = item.displayTitle(enabled("mediaTitleNormalization"))
        box.setTextColor(Color.WHITE)
        box.setOnCheckedChangeListener { _, on ->
            if (on) selected.add(item) else selected.remove(item)
        }
        boxes.add(box)
        body.addView(box)
    }
}
