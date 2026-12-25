package app.flux

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.format.Formatter
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.view.isNotEmpty

val speeds = listOf("0.25", "0.5", "0.75", "1", "1.25", "1.5", "1.75", "2", "3", "4")

private val settingsSecondary = Color.argb(153, 235, 235, 245) // iOS .secondary
private val settingsDivider = Color.argb(38, 255, 255, 255) // hairline divider
private val settingsDestructive = Color.rgb(255, 69, 58) // iOS systemRed dark

/** Custom iOS-style pill toggle switch (51dp x 31dp, #5865F2 ON / #39393D OFF, crisp white knob). */
class IosToggle(
    context: Context,
    initial: Boolean,
    private val onToggle: (Boolean) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    var checked: Boolean = initial
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    init {
        isClickable = true
        setOnClickListener {
            checked = !checked
            onToggle(checked)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((51 * density).toInt(), (31 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        paint.color = if (checked) blue else Color.rgb(57, 57, 61)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)

        val inset = 2f * density
        val knobR = r - inset
        val cx = if (checked) w - r else r
        paint.color = Color.WHITE
        canvas.drawCircle(cx, r, knobR, paint)
    }
}

/** Shared iOS-style sub-screen top bar: circular dark back button left + centered 17sp bold title. */
fun FLUXApp.iosSubHeader(
    title: String,
    chevronTint: Int = Color.WHITE,
    onBack: () -> Unit = { onBackPressed() },
) {
    val backBtn =
        FrameLayout(this).apply {
            background =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(28, 28, 30))
                    setStroke(dp(1), Color.argb(55, 255, 255, 255))
                }
            addView(
                ImageView(this@iosSubHeader).apply {
                    setImageResource(R.drawable.ic_chevron_left)
                    setColorFilter(chevronTint)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
            )
            setOnClickListener { onBack() }
        }
    val topBar =
        FrameLayout(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(12))
            addView(backBtn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(
                label(title, 17, true, Color.WHITE).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER),
            )
        }
    body.addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP))
}

fun FLUXApp.iosSectionHeader(title: String, topDp: Int = 20, bold: Boolean = false) {
    body.addView(
        label(title, 15, bold, settingsSecondary).apply {
            setPadding(dp(24), dp(topDp), dp(24), dp(8))
        },
        LinearLayout.LayoutParams(MATCH, WRAP),
    )
}

fun FLUXApp.iosSectionFooter(text: String) {
    body.addView(
        label(text, 13, false, settingsSecondary).apply {
            setPadding(dp(24), dp(8), dp(24), dp(4))
            setLineSpacing(dp(2).toFloat(), 1f)
        },
        LinearLayout.LayoutParams(MATCH, WRAP),
    )
}

fun FLUXApp.iosCard(topMarginDp: Int = 0): LinearLayout {
    val card =
        column().apply {
            background = round(panel, 24)
            clipToOutline = true
        }
    body.addView(
        card,
        LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(16), dp(topMarginDp), dp(16), 0)
        },
    )
    return card
}

fun FLUXApp.iosCardDivider(card: LinearLayout, leftInsetDp: Int = 18) {
    if (card.isNotEmpty()) {
        card.addView(
            View(this).apply { setBackgroundColor(settingsDivider) },
            LinearLayout.LayoutParams(MATCH, 1).apply {
                setMargins(dp(leftInsetDp), 0, dp(18), 0)
            },
        )
    }
}

fun FLUXApp.iosToggleRow(
    card: LinearLayout,
    title: String,
    key: String,
    default: Boolean = true,
    leadingText: String? = null,
    onChanged: ((Boolean) -> Unit)? = null,
) {
    iosCardDivider(card, if (leadingText != null) 54 else 18)
    val toggle =
        IosToggle(this, enabled(key, default)) { v ->
            put(key, v.toString())
            onChanged?.invoke(v)
        }
    val line =
        row().apply {
            setPadding(dp(18), dp(13), dp(16), dp(13))
            minimumHeight = dp(54)
            if (leadingText != null) {
                addView(
                    label(leadingText, 16, false, settingsSecondary).apply {
                        gravity = Gravity.CENTER
                    },
                    LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(12) },
                )
            }
            addView(label(title, 16, false, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(toggle)
            setOnClickListener { toggle.performClick() }
        }
    card.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
}

fun FLUXApp.iosValueRow(
    card: LinearLayout,
    title: String,
    value: String = "",
    chevron: Boolean = true,
    titleColor: Int = Color.WHITE,
    boldTitle: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    iosCardDivider(card, 18)
    val line =
        row().apply {
            setPadding(dp(18), dp(15), dp(16), dp(15))
            minimumHeight = dp(52)
            addView(
                label(title, 16, boldTitle, titleColor),
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            if (value.isNotEmpty()) {
                addView(
                    label(value, 15, false, settingsSecondary),
                    LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        if (chevron) rightMargin = dp(6)
                    },
                )
            }
            if (chevron) {
                addView(
                    ImageView(this@iosValueRow).apply {
                        setImageResource(R.drawable.ic_chevron_right)
                        setColorFilter(Color.argb(110, 235, 235, 245))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(dp(14), dp(14)),
                )
            }
            if (onClick != null) setOnClickListener { onClick() }
        }
    card.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
}

fun FLUXApp.selectServer() {
    choose("Media Servers", servers, selectedIndex = server) {
        put("server", it.toString())
        render()
    }
}

/** Matches FLUX-iOS ServerSettings (attached screenshot #4). */
fun FLUXApp.serverSettings() {
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Media Servers")

    val warnCard = iosCard(topMarginDp = 4)
    iosToggleRow(warnCard, "Show BDIX warning", "showBDIXWarning", true) { v ->
        if (!v) connections.warning = false
    }
    iosSectionFooter("Show a message at launch if none of the media servers can be reached.")

    iosSectionHeader("Browse and search", topDp = 18)
    val serverCard = iosCard()
    // Header row inside card ("Media server") + inline radio list with #5865F2 checkmark
    val serverLabelRow =
        row().apply {
            setPadding(dp(18), dp(15), dp(18), dp(15))
            minimumHeight = dp(50)
            addView(label("Media server", 16, false, Color.WHITE))
        }
    serverCard.addView(serverLabelRow, LinearLayout.LayoutParams(MATCH, WRAP))
    servers.forEachIndexed { idx, name ->
        iosCardDivider(serverCard, 18)
        val selected = idx == server
        val line =
            row().apply {
                setPadding(dp(18), dp(15), dp(18), dp(15))
                minimumHeight = dp(52)
                addView(label(name, 16, false, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
                if (selected) {
                    addView(
                        ImageView(this@serverSettings).apply {
                            setImageResource(R.drawable.ic_checkmark)
                            setColorFilter(blue)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(18), dp(18)),
                    )
                }
                setOnClickListener {
                    put("server", idx.toString())
                    render()
                }
            }
        serverCard.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    val diagCard = iosCard(topMarginDp = 24)
    val screenToken = generation
    fun rebuildDiagnostics() {
        if (generation != screenToken || isDestroyed) return
        diagCard.removeAllViews()
        val testingAll = connections.testing.isNotEmpty()
        val testAllRow =
            row().apply {
                setPadding(dp(18), dp(15), dp(18), dp(15))
                minimumHeight = dp(52)
                addView(
                    label(
                        "Test connections",
                        16,
                        false,
                        if (testingAll) settingsSecondary else blue,
                    )
                )
                setOnClickListener { if (!testingAll) connections.checkAll() }
            }
        diagCard.addView(testAllRow, LinearLayout.LayoutParams(MATCH, WRAP))

        servers.forEachIndexed { index, name ->
            iosCardDivider(diagCard, 18)
            val isTesting = index in connections.testing
            val resultLabel = connections.results[index]?.label.orEmpty()
            val line =
                row().apply {
                    setPadding(dp(18), dp(14), dp(18), dp(14))
                    minimumHeight = dp(52)
                    addView(label(name, 16, false, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
                    if (isTesting) {
                        addView(
                            ProgressBar(this@serverSettings),
                            LinearLayout.LayoutParams(dp(20), dp(20)),
                        )
                    } else {
                        if (resultLabel.isNotEmpty()) {
                            addView(
                                label(resultLabel, 15, false, settingsSecondary).apply {
                                    fontFeatureSettings = "tnum"
                                },
                                LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(12) },
                            )
                        }
                        addView(
                            label("Test", 16, false, blue).apply {
                                setPadding(dp(4), dp(4), 0, dp(4))
                                setOnClickListener { connections.check(index) }
                            }
                        )
                    }
                }
            diagCard.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }
    connections.onChange = { rebuildDiagnostics() }
    rebuildDiagnostics()
    iosSectionFooter("Server availability depends on your BDIX connection.")
}

/** Matches FLUX-iOS SettingsScreen (attached screenshot #1). */
fun FLUXApp.settings() {
    body.setPadding(0, 0, 0, dp(24))

    // Root "Settings" header matching LibraryTab & iOS SettingsScreen (22sp bold, 16dp H / 8dp V)
    body.addView(
        label("Settings", 22, true, Color.WHITE).apply {
            setPadding(dp(16), dp(8), dp(16), dp(6))
        },
        LinearLayout.LayoutParams(MATCH, WRAP),
    )

    fun settingsNavRow(
        card: LinearLayout,
        title: String,
        iconRes: Int,
        value: String = "",
        onClick: () -> Unit,
    ) {
        iosCardDivider(card, 54)
        val line =
            row().apply {
                setPadding(dp(18), dp(15), dp(16), dp(15))
                minimumHeight = dp(54)
                addView(
                    ImageView(this@settings).apply {
                        setImageResource(iconRes)
                        setColorFilter(settingsSecondary)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(14) },
                )
                addView(label(title, 16, false, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
                if (value.isNotEmpty()) {
                    addView(
                        label(value, 15, false, settingsSecondary),
                        LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) },
                    )
                }
                addView(
                    ImageView(this@settings).apply {
                        setImageResource(R.drawable.ic_chevron_right)
                        setColorFilter(Color.argb(110, 235, 235, 245))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(dp(14), dp(14)),
                )
                setOnClickListener { onClick() }
            }
        card.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    // Section 1: Watching
    iosSectionHeader("Watching", topDp = 12)
    val watchingCard = iosCard()
    settingsNavRow(watchingCard, "Playback", R.drawable.ic_play_outline) {
        push { playbackSettings() }
    }
    iosToggleRow(watchingCard, "Media Title Normalization", "mediaTitleNormalization", true, leadingText = "Aa")
    settingsNavRow(
        watchingCard,
        "Subtitle & Audio",
        R.drawable.captions,
        pref("subtitleLanguage", "en").uppercase(),
    ) { push { subtitleAudioSettings() } }
    settingsNavRow(watchingCard, "Browse", R.drawable.browse) {
        push { browseSettings() }
    }

    // Section 2: Media
    iosSectionHeader("Media", topDp = 22)
    val mediaCard = iosCard()
    settingsNavRow(mediaCard, "Media Servers", R.drawable.server, servers[server]) {
        push { serverSettings() }
    }
    val files = items("files")
    val totalBytes = files.sumOf { it.file.length() }
    settingsNavRow(
        mediaCard,
        "Downloads & Storage",
        R.drawable.ic_arrow_down_circle,
        Formatter.formatFileSize(this, totalBytes),
    ) { push { storageSettings() } }
    settingsNavRow(mediaCard, "Sync Devices", R.drawable.ic_sync) {
        push { syncDevicesScreen() }
    }
    settingsNavRow(mediaCard, "Watch History", R.drawable.history) {
        push { historySettings() }
    }

    // Section 3: About
    iosSectionHeader("About", topDp = 22)
    val aboutCard = iosCard()
    iosValueRow(aboutCard, "FLUX", "0.1.0", chevron = false)
    iosSectionFooter("Playback powered by VideoLAN libVLC")
}

private fun FLUXApp.playbackSettings() {
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Playback")

    val bgCard = iosCard(topMarginDp = 4)
    iosToggleRow(bgCard, "Background Play", "backgroundPlay", true)
    iosSectionFooter("Keep audio playing when you lock your screen or switch apps. Picture in Picture works independently.")

    val playCard = iosCard(topMarginDp = 18)
    iosToggleRow(playCard, "Resume where I left off", "resumePlayback", true)
    iosToggleRow(playCard, "Autoplay next episode", "autoplayNext", true)
    val speedVals = listOf("0.5", "0.75", "1", "1.25", "1.5", "2")
    val curSpeed = pref("defaultSpeed", "1")
    iosValueRow(playCard, "Starting speed", "${curSpeed}×") {
        choose("Starting speed", speedVals.map { "${it}×" }, selectedIndex = speedVals.indexOf(curSpeed)) {
            put("defaultSpeed", speedVals[it])
            render()
        }
    }
    iosSectionFooter("Teleparty uses the room’s position and plays at 1×.")

    iosSectionHeader("Controls", topDp = 18)
    val ctrlCard = iosCard()
    val lockOnly = enabled("lockRotationOnly", false)
    iosValueRow(ctrlCard, "Lock Behavior", if (lockOnly) "Only Rotation" else "Default") {
        choose("Lock Behavior", listOf("Default", "Only Rotation"), selectedIndex = if (lockOnly) 1 else 0) {
            put("lockRotationOnly", (it == 1).toString())
            render()
        }
    }
    val skipVals = listOf("5", "10", "15", "30")
    val curSkip = pref("skipSeconds", "10")
    iosValueRow(ctrlCard, "Skip interval", "$curSkip seconds") {
        choose("Skip interval", skipVals.map { "$it seconds" }, selectedIndex = skipVals.indexOf(curSkip)) {
            put("skipSeconds", skipVals[it])
            render()
        }
    }
    val hideVals = listOf("2", "4", "6", "10", "0")
    val hideLabels = listOf("After 2s", "After 4s", "After 6s", "After 10s", "Never")
    val curHide = pref("controlsTimeout", "4")
    val curHideIdx = hideVals.indexOf(curHide).coerceAtLeast(0)
    iosValueRow(ctrlCard, "Hide controls", hideLabels[curHideIdx]) {
        choose("Hide controls", hideLabels, selectedIndex = curHideIdx) {
            put("controlsTimeout", hideVals[it])
            render()
        }
    }
    iosToggleRow(ctrlCard, "Show time remaining", "showRemainingTime", false)
}

private fun FLUXApp.subtitleAudioSettings() {
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Subtitle & Audio")

    iosSectionHeader("Embedded tracks", topDp = 8)
    val embCard = iosCard()
    iosToggleRow(embCard, "Prefer English subtitles", "preferDialogue", true)
    iosToggleRow(embCard, "Prefer English audio", "preferEnglishAudio", true)

    iosSectionHeader("OpenSubtitles", topDp = 18)
    val osCard = iosCard()
    val lang = pref("subtitleLanguage", "en")
    iosValueRow(osCard, "Language code", lang) {
        input("Language code", lang, hint = "en", confirmLabel = "Save") {
            if (it.isNotBlank()) put("subtitleLanguage", it.lowercase())
            render()
        }
    }
    val key = pref("subtitleAPIKey", "")
    iosValueRow(osCard, "Application API key", if (key.isNotEmpty()) "••••" else "") {
        input("Application API key", key, secret = true, confirmLabel = "Save") {
            put("subtitleAPIKey", it)
            render()
        }
    }
    iosSectionFooter("Use a language code such as en for English or bn for Bengali. You can change it for an individual search in the player.")
}

private fun FLUXApp.browseSettings() {
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Browse")

    iosSectionHeader("Home screen", topDp = 8)
    val homeCard = iosCard()
    iosToggleRow(homeCard, "Continue Watching", "showContinueWatching", true)
    iosToggleRow(homeCard, "Popular on FLUX", "showTopPicks", true)

    val posterCard = iosCard(topMarginDp = 20)
    iosToggleRow(posterCard, "Find missing posters online", "posterLookup", true)
    iosSectionFooter("FLUX sends cleaned titles to Cinemeta when artwork is missing. Turn this off to use fallback artwork instead.")
}

private fun FLUXApp.storageSettings() {
    reloadLibraryFiles()
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Downloads & Storage")

    val files = items("files")
    val totalBytes = files.sumOf { it.file.length() }
    val cachedBytes = files.filter { it.detail == "Viewing cache" }.sumOf { it.file.length() }

    iosSectionHeader("On this device", topDp = 8)
    val devCard = iosCard()
    iosValueRow(devCard, "Library files", Formatter.formatFileSize(this, totalBytes - cachedBytes)) {
        push {
            body.setPadding(0, 0, 0, 0)
            iosSubHeader("Library files")
            managedLibraryFiles(items("files").filter { it.detail != "Viewing cache" })
        }
    }
    iosValueRow(devCard, "Viewing cache", Formatter.formatFileSize(this, cachedBytes), chevron = false)
    iosValueRow(devCard, "Total", Formatter.formatFileSize(this, totalBytes), boldTitle = true) {
        push {
            body.setPadding(0, 0, 0, 0)
            iosSubHeader("All stored files")
            managedLibraryFiles(items("files"))
        }
    }

    iosSectionHeader("Downloads", topDp = 18)
    val dlCard = iosCard()
    iosToggleRow(dlCard, "Use cellular for new downloads", "cellularDownloads", false)

    iosSectionHeader("Viewing cache", topDp = 18)
    val cacheCard = iosCard()
    iosToggleRow(cacheCard, "Cache videos while watching", "viewingCache", false)
    val limitVals = listOf("1", "2", "5", "10", "20")
    val curLimit = pref("cacheLimitGB", "10")
    iosValueRow(cacheCard, "Cache limit", "$curLimit GB") {
        choose("Cache limit", limitVals.map { "$it GB" }, selectedIndex = limitVals.indexOf(curLimit)) {
            put("cacheLimitGB", limitVals[it])
            render()
        }
    }
    val limitBytes = (curLimit.toLongOrNull() ?: 10L) * 1073741824L
    iosCardDivider(cacheCard, 18)
    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
    bar.max = 1000
    bar.progress = ((cachedBytes * 1000L) / limitBytes.coerceAtLeast(1L)).toInt().coerceIn(0, 1000)
    bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
    cacheCard.addView(
        bar,
        LinearLayout.LayoutParams(MATCH, dp(6)).apply { setMargins(dp(18), dp(14), dp(18), dp(14)) },
    )
    val hasCache = files.any { it.detail == "Viewing cache" }
    iosValueRow(
        cacheCard,
        "Clear viewing cache",
        chevron = false,
        titleColor = if (hasCache) settingsDestructive else settingsSecondary,
    ) {
        if (!hasCache) return@iosValueRow
        choose(
            title = "Remove cached videos and cancel cache transfers?",
            items = listOf("Clear viewing cache", "Cancel"),
        ) { i ->
            if (i == 0) {
                items("files").filter { it.detail == "Viewing cache" }.forEach { removeFile(it) }
                render()
            }
        }
    }
    iosSectionFooter("Streaming saves a full copy when caching is on. The oldest cached videos are removed on the next completed download if the limit is exceeded. Manual downloads and imports are kept.")
}

private fun FLUXApp.historySettings() {
    body.setPadding(0, 0, 0, dp(24))
    iosSubHeader("Watch History")

    val saveCard = iosCard(topMarginDp = 4)
    iosToggleRow(saveCard, "Save watch history", "saveWatchHistory", true) { enabled ->
        sync.historyPreferenceChanged(enabled)
    }
    iosSectionFooter("Turn this off to stop saving new titles, stream links and playback positions. Existing history is kept.")

    val clearCard = iosCard(topMarginDp = 18)
    iosValueRow(clearCard, "Clear watch history", chevron = false, titleColor = settingsDestructive) {
        choose(
            title = "Clear watch history and saved positions?",
            items = listOf("Clear watch history", "Cancel"),
        ) { i ->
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
    iosSectionFooter("Clears Continue Watching and saved positions on linked devices, and the last stream link here. Bookmarks and Library files stay on this device.")
}
