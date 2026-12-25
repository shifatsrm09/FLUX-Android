package app.flux

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import org.json.JSONObject
import org.videolan.libvlc.interfaces.IMedia

private fun String.trackLabel() = lowercase().replace(Regex("""\b(?:track|audio|subtitle)?\s*\d+\b"""), "")
    .replace(Regex("""[^\p{L}]+"""), " ").trim()

private fun String.trackRole(): String? {
    val words = trackLabel().split(" ")
    val languages = mapOf("en" to "english", "eng" to "english", "ja" to "japanese",
        "jpn" to "japanese", "hin" to "hindi", "hi" to "hindi", "ben" to "bengali",
        "bn" to "bengali", "spa" to "spanish", "es" to "spanish")
    val language = words.map { languages[it] ?: it }.firstOrNull { it in languages.values } ?: return null
    return language + words.filter { it in listOf("commentary", "forced", "description", "descriptive",
        "signs", "songs", "sdh") }.sorted().joinToString()
}

private fun PlayerScreen.trackKey(audio: Boolean) = preferenceKey + if (audio) ":audio" else ":subtitle"
private fun PlayerScreen.externalFile(): File {
    val id = java.util.UUID.nameUUIDFromBytes(item.url.toByteArray())
    return File(app.filesDir, "subtitle-$id.srt")
}

fun PlayerScreen.preferEnglish() {
    for (audio in listOf(true, false)) {
        if (!audio && externalFile().isFile && app.enabled("external:" + item.url, false)) {
            if (vlc.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(externalFile()), true)) continue
        }
        val key = trackKey(audio)
        val saved = app.pref(key)
        if (!audio && saved == ":off") {
            vlc.setSpuTrack(-1)
            continue
        }
        val tracks = (if (audio) vlc.audioTracks else vlc.spuTracks).orEmpty().filter { it.id >= 0 }
        val exact = tracks.filter { saved.isNotEmpty() && it.name.trackLabel() == saved }
        val role = saved.trackRole()
        val compatible = tracks.filter { role != null && it.name.trackRole() == role }
        val chosen = exact.getOrNull(app.pref(key + ":index").toIntOrNull() ?: 0)
            ?: compatible.getOrNull(app.pref(key + ":ordinal").toIntOrNull() ?: 0)
            ?: compatible.firstOrNull()
            ?: if (app.enabled(if (audio) "preferEnglishAudio" else "preferDialogue"))
                tracks.filter { it.name.trackRole()?.startsWith("english") == true }
                    .minByOrNull { if (it.name.trackRole() == "english") 0 else 1 }
            else null
        if (chosen != null) {
            if (audio) vlc.setAudioTrack(chosen.id) else vlc.setSpuTrack(chosen.id)
        }
    }
}

/**
 * Unified Audio & subtitles panel matching FLUX-iOS PlayerScreen+Tracks.swift:
 * - Portrait: full-width bottom sheet (50% height, #141414 surface)
 * - Landscape: left sidebar (min(380dp, 50% width), full height, #141414 surface)
 */
fun PlayerScreen.tracks() {
    val isPortrait = !landscapeMode()
    val metrics = app.resources.displayMetrics
    val panelW = if (isPortrait) MATCH else minOf(app.dp(380), metrics.widthPixels / 2)
    val panelH = if (isPortrait) metrics.heightPixels / 2 else MATCH

    val surfaceBg = Color.rgb(20, 20, 20) // Color(white: 0.08)
    val selectedBg = Color.argb(18, 255, 255, 255) // white.opacity(0.07)
    val sectionLabelColor = Color.argb(179, 255, 255, 255) // white.opacity(0.7)
    val unselectedColor = Color.argb(191, 255, 255, 255) // white.opacity(0.75)
    val dividerColor = Color.argb(31, 255, 255, 255) // white.opacity(0.12)

    val root =
        app.column().apply {
            setBackgroundColor(surfaceBg)
        }
    val window = PopupWindow(root, panelW, panelH, true)
    window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    window.isOutsideTouchable = true
    window.animationStyle = android.R.style.Animation_Dialog

    // Header: "Audio & subtitles" + close X button
    val header =
        app.row().apply {
            setPadding(app.dp(14), app.dp(12), app.dp(6), app.dp(12))
            addView(
                app.label("Audio & subtitles", 17, false, Color.WHITE).apply {
                    typeface = app.semibold()
                },
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            addView(
                PlayerButton(app, PlayerGlyph.CLOSE, "Close") { window.dismiss() }.apply {
                    tint = Color.argb(217, 255, 255, 255)
                },
                app.dp(44),
                app.dp(44),
            )
        }
    root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
    root.addView(
        View(app).apply { setBackgroundColor(dividerColor) },
        LinearLayout.LayoutParams(MATCH, 1),
    )

    val content =
        app.column().apply {
            setPadding(app.dp(14), app.dp(12), app.dp(14), app.dp(16) + app.bottomInset)
        }
    val scroll = ScrollView(app).apply { addView(content) }
    root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))

    fun renderContent() {
        content.removeAllViews()

        fun addSectionTitle(text: String, topMarginDp: Int) {
            content.addView(
                app.label(text, 14, false, sectionLabelColor).apply {
                    typeface = app.semibold()
                },
                LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = app.dp(topMarginDp)
                    bottomMargin = app.dp(6)
                },
            )
        }

        fun addTrackRow(title: String, selected: Boolean, onClick: () -> Unit) {
            val rowView =
                app.row().apply {
                    setBackgroundColor(if (selected) selectedBg else Color.TRANSPARENT)
                    minimumHeight = app.dp(44)
                    setPadding(app.dp(12), app.dp(10), app.dp(12), app.dp(10))
                    addView(
                        app.label(title, 15, false, if (selected) Color.WHITE else unselectedColor)
                            .apply {
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            },
                        LinearLayout.LayoutParams(0, WRAP, 1f),
                    )
                    if (selected) {
                        addView(
                            ImageView(app).apply {
                                setImageResource(R.drawable.ic_checkmark)
                                setColorFilter(sectionLabelColor)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                            },
                            LinearLayout.LayoutParams(app.dp(16), app.dp(16)).apply {
                                leftMargin = app.dp(10)
                            },
                        )
                    }
                    setOnClickListener { onClick() }
                }
            content.addView(
                rowView,
                LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = app.dp(2) },
            )
        }

        // 1. Audio tracks
        val audioTracks = vlc.audioTracks.orEmpty().filter { it.id >= 0 }
        val currentAudio = vlc.audioTrack
        if (audioTracks.isNotEmpty()) {
            addSectionTitle("Audio tracks", topMarginDp = 0)
            audioTracks.forEachIndexed { i, track ->
                addTrackRow(track.name, track.id == currentAudio) {
                    if (vlc.setAudioTrack(track.id)) {
                        val key = trackKey(true)
                        val before = audioTracks.take(i)
                        app.put(key, track.name.trackLabel())
                        app.put(key + ":index", before.count { it.name.trackLabel() == track.name.trackLabel() }.toString())
                        app.put(key + ":ordinal", before.count { it.name.trackRole() == track.name.trackRole() }.toString())
                        renderContent()
                    } else app.toast("Could not change track")
                }
            }
        }

        // 2. Subtitles
        val spuTracks = vlc.spuTracks.orEmpty().filter { it.id >= 0 }
        val currentSpu = vlc.spuTrack
        val subOff = spuTracks.none { it.id == currentSpu }
        addSectionTitle("Subtitles", topMarginDp = if (audioTracks.isNotEmpty()) 14 else 0)
        addTrackRow("Off", subOff) {
            if (vlc.setSpuTrack(-1)) {
                app.put("external:" + item.url, "false")
                app.put(trackKey(false), ":off")
                renderContent()
            } else app.toast("Could not disable subtitles")
        }
        spuTracks.forEachIndexed { i, track ->
            addTrackRow(track.name, track.id == currentSpu) {
                if (vlc.setSpuTrack(track.id)) {
                    app.put("external:" + item.url, "false")
                    val key = trackKey(false)
                    val before = spuTracks.take(i)
                    app.put(key, track.name.trackLabel())
                    app.put(key + ":index", before.count { it.name.trackLabel() == track.name.trackLabel() }.toString())
                    app.put(key + ":ordinal", before.count { it.name.trackRole() == track.name.trackRole() }.toString())
                    renderContent()
                } else app.toast("Could not change track")
            }
        }

        // 3. Subtitle tools
        addSectionTitle("Subtitle tools", topMarginDp = 14)

        fun addToolRow(iconRes: Int, labelText: String, onClick: () -> Unit) {
            val toolRow =
                app.row().apply {
                    minimumHeight = app.dp(44)
                    setPadding(app.dp(12), app.dp(10), app.dp(12), app.dp(10))
                    addView(
                        ImageView(app).apply {
                            setImageResource(iconRes)
                            setColorFilter(Color.WHITE)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(app.dp(17), app.dp(17)).apply {
                            rightMargin = app.dp(10)
                        },
                    )
                    addView(app.label(labelText, 15, false, Color.WHITE))
                    setOnClickListener {
                        window.dismiss()
                        onClick()
                    }
                }
            content.addView(
                toolRow,
                LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = app.dp(4) },
            )
        }

        addToolRow(R.drawable.search, "Find subtitles") { subtitleSearch() }
        addToolRow(R.drawable.ic_plus, "Import subtitle") { app.pickFile(2) }

        val delayRow =
            app.row().apply {
                setPadding(app.dp(12), app.dp(4), app.dp(12), app.dp(8))
            }
        fun delayPill(text: String, onClick: () -> Unit) =
            app.label(text, 12, false, Color.WHITE).apply {
                typeface = app.semibold()
                gravity = Gravity.CENTER
                background = app.round(Color.argb(36, 255, 255, 255), 8)
                setPadding(app.dp(12), app.dp(8), app.dp(12), app.dp(8))
                setOnClickListener { onClick() }
            }
        delayRow.addView(
            delayPill("-0.5s") {
                vlc.setSpuDelay(vlc.spuDelay - 500_000L)
                showFeedback("Subtitle delay: ${vlc.spuDelay / 1000} ms")
            },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = app.dp(8) },
        )
        delayRow.addView(
            delayPill("Reset") {
                vlc.setSpuDelay(0L)
                showFeedback("Subtitle delay: 0 ms")
            },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = app.dp(8) },
        )
        delayRow.addView(
            delayPill("+0.5s") {
                vlc.setSpuDelay(vlc.spuDelay + 500_000L)
                showFeedback("Subtitle delay: ${vlc.spuDelay / 1000} ms")
            },
            LinearLayout.LayoutParams(WRAP, WRAP),
        )
        content.addView(delayRow, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    renderContent()
    showCustomPanel(window)
    window.showAtLocation(
        app.window.decorView,
        if (isPortrait) Gravity.BOTTOM else (Gravity.START or Gravity.CENTER_VERTICAL),
        0,
        0,
    )
}

private fun PlayerScreen.installSubtitle(file: File) {
    if (app.player !== this) return
    val target = externalFile()
    if (file.renameTo(target) && vlc.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(target), true))
        app.put("external:" + item.url, "true")
    else app.toast("Could not load subtitles")
}

fun PlayerScreen.subtitle(uri: Uri) {
    app.async({
        val file = File.createTempFile("subtitle", ".srt", app.cacheDir)
        app.contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        file
    }) {
        installSubtitle(it)
    }
}

fun PlayerScreen.subtitleSearch(): Unit =
    with(app) {
        val key = pref("subtitleAPIKey")
        if (key.isBlank()) {
            input("OpenSubtitles application API key", "", true) {
                if (it.isNotBlank()) {
                    put("subtitleAPIKey", it)
                    subtitleSearch()
                }
            }
            return@with
        }
        val base = "https://api.opensubtitles.com/api/v1/"
        input("Movie or episode title", item.title.clean()) { q ->
            input("Language", pref("subtitleLanguage", "en")) { lang ->
                async({
                    val url =
                        base + "subtitles?query=" + q.encoded() + "&languages=" + lang.encoded()
                    JSONObject(String(request(url, key = key)))
                        .getJSONArray("data")
                        .rows()
                        .flatMap { it.getJSONObject("attributes").getJSONArray("files").rows() }
                }) { files ->
                    if (files.isEmpty()) toast("No subtitles found")
                    else
                        choose("OpenSubtitles", files.map { it.optString("file_name") }) { i ->
                            async({
                                val body = json("file_id" to files[i].getInt("file_id"))
                                val url =
                                    JSONObject(
                                            String(request(base + "download", body.toString(), key))
                                        )
                                        .getString("link")
                                require(url.startsWith("https://"))
                                val file = File.createTempFile("subtitle", ".srt", cacheDir)
                                file.writeBytes(request(url))
                                file
                            }) {
                                installSubtitle(it)
                            }
                        }
                }
            }
        }
    }
