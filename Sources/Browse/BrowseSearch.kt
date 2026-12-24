package app.flux

import android.graphics.Color
import android.view.View
import android.view.inputmethod.*
import android.widget.*
import androidx.core.view.isNotEmpty
import androidx.core.widget.doAfterTextChanged

fun FLUXApp.showSearch(header: LinearLayout, content: LinearLayout) {
    val keyboard = getSystemService(InputMethodManager::class.java)
    if (header.isNotEmpty()) {
        keyboard.hideSoftInputFromWindow(header.windowToken, 0)
        render()
        return
    }
    if (connections.offline) return
    val field =
        EditText(this).apply {
            setSingleLine()
            hint = "Search movies and shows"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = round(panel, 12)
            pad(12, 8)
        }
    val line = row()
    line.addView(field, LinearLayout.LayoutParams(0, WRAP, 1f))
    line.addView(
        button("Cancel") { openSearch?.invoke() }
            .apply {
                textSize = 15f
                setTextColor(blue)
            }
    )
    header.addView(line)
    val picker = row()
    header.addView(picker)
    val matches = column()
    header.addView(matches)
    var serial = 0
    val screen = generation
    fun update(): Unit {
        val q = field.text.toString().trim()
        val id = ++serial
        content.visibility = if (q.isBlank()) View.VISIBLE else View.GONE
        matches.removeAllViews()
        if (q.isBlank()) return
        matches.addView(ProgressBar(this))
        matches.addView(label("Searching " + servers[effectiveServer()], 14, false, Color.LTGRAY))
        main.postDelayed(
            {
                if (screen == generation && serial == id)
                    async({ runCatching { search(q, null) } }) { result ->
                        if (serial != id) return@async
                        matches.removeAllViews()
                        body = matches
                        try {
                            result.fold(
                                { list ->
                                    if (list.isEmpty()) section("No matching titles")
                                    val folders = list.filter { it.kind != "video" }
                                    val videos = list.filter { it.kind == "video" }
                                    if (folders.isNotEmpty()) {
                                        section("Folders & Series")
                                        grid(folders)
                                    }
                                    if (videos.isNotEmpty()) {
                                        section("Movies & Episodes")
                                        grid(videos)
                                    }
                                },
                                {
                                    section(it.message ?: "Search unavailable")
                                    option("Retry") { update() }
                                },
                            )
                        } finally {
                            body = content
                        }
                    }
            },
            if (q.length < 4) 550L else 300L,
        )
    }
    val availableServers = connections.available.ifEmpty { servers.indices.toList() }
    availableServers.forEach { index ->
        val title = servers[index]
        val b =
            button(title) {
                put("server", index.toString())
                for (i in 0 until picker.childCount) {
                    val child = picker.getChildAt(i) as TextView
                    child.setTextColor(if (availableServers[i] == effectiveServer()) blue else Color.WHITE)
                }
                field.hint = "Search " + servers[effectiveServer()]
                if (field.text.isBlank()) {
                    render()
                    openSearch?.invoke()
                } else update()
            }
        b.textSize = 14f
        if (index == effectiveServer()) b.setTextColor(blue)
        picker.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f))
    }
    field.doAfterTextChanged { update() }
    field.setOnEditorActionListener { _, _, _ ->
        keyboard.hideSoftInputFromWindow(field.windowToken, 0)
        true
    }
    field.requestFocus()
    field.post { keyboard.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
}
