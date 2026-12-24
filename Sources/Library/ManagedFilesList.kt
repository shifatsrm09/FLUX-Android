package app.flux

import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.widget.*
import androidx.core.content.FileProvider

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
                        val size = android.text.format.Formatter.formatFileSize(this, item.file.length())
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
