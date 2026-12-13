package app.flux

import android.text.format.Formatter
import android.widget.Switch
import androidx.core.content.edit
import androidx.core.view.isNotEmpty

val speeds = listOf("0.5", "0.75", "1", "1.25", "1.5", "1.75", "2")

fun FLUXApp.selectServer() {
    choose("Media Servers", servers) {
        put("server", it.toString())
        render()
    }
}

fun FLUXApp.settings() {
    heading("Settings")
    fun toggle(title: String, key: String, default: Boolean = true) {
        val view = Switch(this)
        view.text = title
        view.textSize = 16f
        view.setTextColor(android.graphics.Color.WHITE)
        view.isChecked = enabled(key, default)
        view.setOnCheckedChangeListener { _, v -> put(key, v.toString()) }
        view.background = round(panel)
        with(this) { view.pad(16, 16) }
        body.addView(view)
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
            label(title, 16, false, android.graphics.Color.LTGRAY).apply {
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
            android.widget.LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(5), 0, dp(5), 0)
            },
        )
    }
    fun group(title: String, value: String = "", screen: () -> Unit) {
        if (groupBox.isNotEmpty())
            groupBox.addView(
                android.view.View(this).apply { setBackgroundColor(0x22ffffff) },
                android.widget.LinearLayout.LayoutParams(MATCH, 1).apply { leftMargin = dp(52) },
            )
        val line = row().apply { pad(16, 20) }
        val iconId =
            when (title) {
                "Playback" -> R.drawable.play
                "Subtitle & Audio" -> R.drawable.captions
                "Browse" -> R.drawable.browse
                "Media Servers" -> R.drawable.server
                "Downloads & Storage" -> R.drawable.storage
                else -> R.drawable.history
            }
        if (title != "FLUX") {
            line.addView(
                android.widget.ImageView(this).apply {
                    setImageResource(iconId)
                    setColorFilter(android.graphics.Color.LTGRAY)
                },
                android.widget.LinearLayout.LayoutParams(dp(19), dp(19)).apply {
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
        line.addView(label(title, 16), android.widget.LinearLayout.LayoutParams(0, WRAP, 1f))
        line.addView(
            label(
                value + if (title != "FLUX") "  ›" else "",
                15,
                false,
                android.graphics.Color.LTGRAY,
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
    val titleSwitch = Switch(this).apply {
        text = "Media Title Normalization"
        textSize = 16f
        setTextColor(android.graphics.Color.WHITE)
        isChecked = enabled("mediaTitleNormalization")
        setOnCheckedChangeListener { _, checked -> put("mediaTitleNormalization", checked.toString()) }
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
        toggle("Top Picks", "showTopPicks")
        toggle("Find missing posters online", "posterLookup")
        body.addView(label("FLUX sends cleaned titles to Cinemeta to find missing posters.", 14))
    }
    groupHeading("Media")
    group("Media Servers", servers[server]) {
        option("Active server", servers[server]) { selectServer() }
        edit("ICC session", "iccSession", true)
        val diagnostics = column()
        option("Test connections") {
            diagnostics.removeAllViews()
            listOf("media_library", "icc_library", "circle_library").forEachIndexed { index, name ->
                val url =
                    if (index == 1) "http://10.16.100.244/login.php"
                    else org.json.JSONArray(asset(name)).getJSONObject(0).getString("url")
                val result = label(servers[index] + "   Testing…").apply { pad(12, 8) }
                diagnostics.addView(result)
                async({
                    val start = android.os.SystemClock.elapsedRealtime()
                    runCatching {
                            request(url, timeout = 4000)
                            (android.os.SystemClock.elapsedRealtime() - start).toString() + " ms"
                        }
                        .getOrDefault("Unavailable")
                }) {
                    result.text = getString(R.string.server_result, servers[index], it)
                }
            }
        }
        body.addView(diagnostics)
        body.addView(label("Server availability depends on your BDIX connection.", 14))
    }
    val files = items("files")
    group("Downloads & Storage", Formatter.formatFileSize(this, files.sumOf { it.file.length() })) {
        toggle("Use cellular for new downloads", "cellularDownloads", false)
        toggle("Cache videos while watching", "viewingCache", false)
        select("Cache limit (GB)", "cacheLimitGB", "10", listOf("1", "2", "5", "10", "20"))
        option("Downloads") { push { downloads() } }
        option("Clear viewing cache") {
            choose("Clear cached videos?", listOf("Clear", "Cancel")) { i ->
                if (i == 0)
                    items("files")
                        .filter { it.detail == "Viewing cache" }
                        .forEach { removeFile(it) }
                render()
            }
        }
    }
    group("Watch History") {
        toggle("Save watch history", "saveWatchHistory")
        option("Watch History") { push { collection("Watch History", "history") } }
        option("Clear Watch History") {
            choose("Clear history and playback positions?", listOf("Clear", "Cancel")) { i ->
                if (i == 0) {
                    prefs.edit {
                        remove("history")
                        remove("link")
                        prefs.all.keys.filter { it.startsWith("pos:") }.forEach { remove(it) }
                    }
                    render()
                }
            }
        }
    }
    groupHeading("About")
    group("FLUX", "0.1.0") {}
    body.addView(
        label("Playback powered by VideoLAN libVLC", 13, false, android.graphics.Color.GRAY).apply {
            pad(16, 10)
        }
    )
}
