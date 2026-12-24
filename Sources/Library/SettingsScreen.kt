package app.flux

import android.graphics.Color
import android.text.format.Formatter
import android.view.View
import android.widget.*
import androidx.core.content.edit
import androidx.core.view.isNotEmpty

val speeds = listOf("0.25", "0.5", "0.75", "1", "1.25", "1.5", "1.75", "2", "3", "4")

fun FLUXApp.selectServer() {
    choose("Media Servers", servers) {
        put("server", it.toString())
        render()
    }
}

fun FLUXApp.serverSettings() {
    val bdixSwitch =
        Switch(this).apply {
            text = "Show BDIX warning"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = enabled("showBDIXWarning", true)
            setOnCheckedChangeListener { _, v ->
                put("showBDIXWarning", v.toString())
                if (!v) connections.warning = false
            }
            background = round(panel, 12)
            pad(16, 16)
        }
    body.addView(bdixSwitch, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })
    body.addView(
        label(
                "Show a message at launch if none of the media servers can be reached.",
                13,
                false,
                Color.GRAY,
            )
            .apply { pad(6, 4) }
    )
    section("Browse and search")
    option("Active server", servers[server]) { selectServer() }
    val iccVal = pref("iccSession", "")
    option("ICC session", if (iccVal.isNotEmpty()) "••••" else "") {
        input("ICC session", iccVal, true) {
            put("iccSession", it)
            render()
        }
    }
    section("Connection status")
    val diagnostics = column()
    val screenToken = generation
    fun rebuildDiagnostics() {
        if (generation != screenToken || isDestroyed) return
        diagnostics.removeAllViews()
        val prev = body
        body = diagnostics
        try {
            val testingAll = connections.testing.isNotEmpty()
            option(if (testingAll) "Testing connections…" else "Test connections", "") {
                if (!testingAll) connections.checkAll()
            }
            servers.forEachIndexed { index, name ->
                val isTesting = index in connections.testing
                val statusText =
                    if (isTesting) "Testing…"
                    else connections.results[index]?.label ?: "Test"
                option(name, if (isTesting) "Testing…" else "$statusText   ↻") {
                    if (!isTesting) connections.check(index)
                }
            }
        } finally {
            body = prev
        }
    }
    connections.onChange = { rebuildDiagnostics() }
    rebuildDiagnostics()
    body.addView(diagnostics)
    body.addView(
        label("Server availability depends on your BDIX connection.", 13, false, Color.GRAY).apply {
            pad(6, 10)
        }
    )
}

fun FLUXApp.settings() {
    heading("Settings")
    fun toggle(title: String, key: String, default: Boolean = true, onChanged: ((Boolean) -> Unit)? = null) {
        val view = Switch(this)
        view.text = title
        view.textSize = 16f
        view.setTextColor(Color.WHITE)
        view.isChecked = enabled(key, default)
        view.setOnCheckedChangeListener { _, v ->
            put(key, v.toString())
            onChanged?.invoke(v)
        }
        view.background = round(panel, 12)
        with(this) { view.pad(16, 16) }
        body.addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(2) })
    }
    fun select(title: String, key: String, d: String, values: List<String>) {
        option(title, pref(key, d)) {
            choose(title, values) {
                put(key, values[it])
                render()
            }
        }
    }
    fun edit(title: String, key: String, secret: Boolean = false) {
        val value = pref(key, if (key == "subtitleLanguage") "en" else "")
        option(title, if (secret && value.isNotEmpty()) "••••" else value) {
            input(title, value, secret) {
                put(key, it)
                render()
            }
        }
    }
    var groupBox = column()
    fun groupHeading(title: String) {
        body.addView(
            label(title, 16, false, Color.LTGRAY).apply {
                setPadding(dp(18), dp(21), 0, dp(9))
            }
        )
        groupBox =
            column().apply {
                background = round(panel, 22)
                clipToOutline = true
            }
        body.addView(
            groupBox,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(5), 0, dp(5), 0)
            },
        )
    }
    fun group(title: String, value: String = "", screen: () -> Unit) {
        if (groupBox.isNotEmpty())
            groupBox.addView(
                View(this).apply { setBackgroundColor(0x22ffffff) },
                LinearLayout.LayoutParams(MATCH, 1).apply { leftMargin = dp(52) },
            )
        val line = row().apply { pad(16, 20) }
        val iconId =
            when (title) {
                "Playback" -> R.drawable.play
                "Subtitle & Audio" -> R.drawable.captions
                "Browse" -> R.drawable.browse
                "Media Servers" -> R.drawable.server
                "Downloads & Storage" -> R.drawable.storage
                "Sync Devices" -> R.drawable.people
                else -> R.drawable.history
            }
        if (title != "FLUX") {
            line.addView(
                ImageView(this).apply {
                    setImageResource(iconId)
                    setColorFilter(Color.LTGRAY)
                },
                LinearLayout.LayoutParams(dp(19), dp(19)).apply {
                    rightMargin = dp(12)
                },
            )
            line.setOnClickListener {
                push {
                    heading(title)
                    screen()
                }
            }
        }
        line.addView(label(title, 16), LinearLayout.LayoutParams(0, WRAP, 1f))
        line.addView(
            label(
                value + if (title != "FLUX") "  ›" else "",
                15,
                false,
                Color.LTGRAY,
            )
        )
        groupBox.addView(line)
    }
    groupHeading("Watching")
    group("Playback") {
        toggle("Background Play", "backgroundPlay")
        toggle("Resume where I left off", "resumePlayback")
        toggle("Autoplay next episode", "autoplayNext")
        section("Controls")
        option(
            "Lock Behavior",
            if (enabled("lockRotationOnly", false)) "Only Rotation" else "Default",
        ) {
            choose("Lock Behavior", listOf("Default", "Only Rotation")) {
                put("lockRotationOnly", (it == 1).toString())
                render()
            }
        }
        toggle("Show time remaining", "showRemainingTime", false)
        select("Default speed", "defaultSpeed", "1", speeds)
        select("Skip seconds", "skipSeconds", "10", listOf("5", "10", "15", "30"))
        select(
            "Hide controls (0 = never)",
            "controlsTimeout",
            "4",
            listOf("2", "4", "6", "10", "0"),
        )
    }
    val titleSwitch =
        Switch(this).apply {
            text = "Media Title Normalization"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = enabled("mediaTitleNormalization")
            setOnCheckedChangeListener { _, checked ->
                put("mediaTitleNormalization", checked.toString())
            }
        }
    titleSwitch.pad(16, 16)
    groupBox.addView(titleSwitch, MATCH, WRAP)
    group("Subtitle & Audio", pref("subtitleLanguage", "en").uppercase()) {
        section("Embedded tracks")
        toggle("Prefer English subtitles", "preferDialogue")
        toggle("Prefer English audio", "preferEnglishAudio")
        section("OpenSubtitles")
        edit("Language code", "subtitleLanguage")
        edit("Application API key", "subtitleAPIKey", true)
    }
    group("Browse") {
        section("Home screen")
        toggle("Continue Watching", "showContinueWatching")
        toggle("Popular on FLUX", "showTopPicks")
        toggle("Find missing posters online", "posterLookup")
        body.addView(
            label(
                    "FLUX sends cleaned titles to Cinemeta to find missing posters.",
                    13,
                    false,
                    Color.GRAY,
                )
                .apply { pad(6, 6) }
        )
    }
    groupHeading("Media")
    group("Media Servers", servers[server]) { serverSettings() }
    val files = items("files")
    val totalBytes = files.sumOf { it.file.length() }
    val cachedBytes = files.filter { it.detail == "Viewing cache" }.sumOf { it.file.length() }
    group("Downloads & Storage", Formatter.formatFileSize(this, totalBytes)) {
        section("On this device")
        option("Library files", Formatter.formatFileSize(this, totalBytes - cachedBytes)) {
            push {
                heading("Library files")
                managedFiles(items("files").filter { it.detail != "Viewing cache" })
            }
        }
        option("Viewing cache", Formatter.formatFileSize(this, cachedBytes)) {}
        option("Total", Formatter.formatFileSize(this, totalBytes)) {
            push {
                heading("All stored files")
                managedFiles(items("files"))
            }
        }
        section("Downloads")
        toggle("Use cellular for new downloads", "cellularDownloads", false)
        option("Downloads") { push { downloads() } }
        section("Viewing cache")
        toggle("Cache videos while watching", "viewingCache", false)
        select("Cache limit (GB)", "cacheLimitGB", "10", listOf("1", "2", "5", "10", "20"))
        val limitBytes = (pref("cacheLimitGB", "10").toLongOrNull() ?: 10L) * 1073741824L
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        bar.progress = ((cachedBytes * 1000L) / limitBytes.coerceAtLeast(1L)).toInt().coerceIn(0, 1000)
        bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
        body.addView(bar, LinearLayout.LayoutParams(MATCH, dp(8)).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) })
        option("Clear viewing cache") {
            choose("Remove cached videos and cancel cache transfers?", listOf("Clear", "Cancel")) { i ->
                if (i == 0)
                    items("files")
                        .filter { it.detail == "Viewing cache" }
                        .forEach { removeFile(it) }
                render()
            }
        }
    }
    group("Sync Devices", if (sync.link != null) "Linked" else "") { syncDevicesScreen() }
    group("Watch History") {
        toggle("Save watch history", "saveWatchHistory") { enabled ->
            sync.historyPreferenceChanged(enabled)
        }
        option("Watch History") { push { collection("Watch History", "history") } }
        option("Clear Watch History") {
            choose("Clear history and playback positions?", listOf("Clear", "Cancel")) { i ->
                if (i == 0) {
                    sync.clearHistory()
                    prefs.edit {
                        remove("history")
                        remove("link")
                        prefs.all.keys
                            .filter { it.startsWith("pos:") || it.startsWith("duration:") }
                            .forEach { remove(it) }
                    }
                    render()
                }
            }
        }
    }
    groupHeading("About")
    group("FLUX", "0.1.0") {}
    body.addView(
        label("Playback powered by VideoLAN libVLC", 13, false, Color.GRAY).apply {
            pad(16, 10)
        }
    )
}
