package app.flux

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.*
import android.widget.*
import androidx.core.net.toUri
import androidx.core.view.isVisible
import kotlin.math.abs
import org.videolan.libvlc.*
import org.videolan.libvlc.util.VLCVideoLayout

fun FLUXApp.play(item: Item, remote: Boolean = false) {
    generation++
    val preset = player?.equalizer ?: 0
    player?.release()
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
    player = PlayerScreen(this, item, preset)
    player!!.start()
    if (!remote) party?.opened(item)
}

fun FLUXApp.dismissPlayer() {
    val active = player ?: return
    if (party?.active == true) {
        active.minimize()
        active.restoreSystemBars()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        render()
    } else closePlayer()
}

fun FLUXApp.closePlayer() {
    sleepDeadline = 0L
    party?.suspendPlayback()
    player?.restoreSystemBars()
    player?.release()
    player = null
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    render()
}

enum class PlayerAspectOption(val label: String, val vlcRatio: String? = null) {
    ORIGINAL("Original"),
    BEST_FIT("Best Fit"),
    FILL_SCREEN("Fill Screen"),
    RATIO_16_9("16:9", "16:9"),
    RATIO_4_3("4:3", "4:3"),
    RATIO_16_10("16:10", "16:10"),
    RATIO_221("2.21:1", "221:100"),
    RATIO_235("2.35:1", "235:100"),
    RATIO_1_1("1:1", "1:1"),
    RATIO_5_4("5:4", "5:4");

    fun apply(vlc: MediaPlayer) {
        vlc.scale = 0f
        when (this) {
            ORIGINAL, BEST_FIT -> {
                vlc.aspectRatio = null
                vlc.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
            }
            FILL_SCREEN -> {
                vlc.aspectRatio = null
                vlc.videoScale = MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
            }
            else -> {
                vlc.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
                vlc.aspectRatio = vlcRatio
            }
        }
    }
}

class PlayerScreen(val app: FLUXApp, val item: Item, preset: Int = 0) {
    val lib = LibVLC(app, arrayListOf("--network-caching=1500"))
    val vlc = MediaPlayer(lib)
    val controls = FrameLayout(app)
    private val controlsContent = app.column()
    private val lowerBar = app.row().apply { gravity = Gravity.CENTER_VERTICAL }
    private val frame = FrameLayout(app)
    private val video = VLCVideoLayout(app)
    var minimized = false
        private set
    private var viewsAttached = false

    private var miniToggle: TextView? = null
    private val hud = app.label("", 15, true)
    private val hideHud = Runnable { hud.visibility = View.GONE }
    private val seekPill =
        app.label("", 15, false, Color.WHITE).apply {
            typeface = Typeface.MONOSPACE
            background = app.round(0xD11A1A1A.toInt(), 24)
            setPadding(app.dp(12), app.dp(7), app.dp(12), app.dp(7))
            visibility = View.GONE
        }
    private var seekSeconds = 0L
    private var pendingSeekMs: Long? = null
    private val hideSeekPill = Runnable {
        seekSeconds = 0L
        pendingSeekMs = null
        seekPill.visibility = View.GONE
    }
    private val failedBox = app.column().apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private var failed = false

    private val light =
        LevelBar(app, true) { value ->
            app.window.attributes =
                app.window.attributes.apply { screenBrightness = value.coerceAtLeast(.01f) }
            reveal()
        }
    private val sound =
        LevelBar(app, false) { value ->
            vlc.setVolume((value * 100).toInt())
            reveal()
        }

    private fun brightness(): Float =
        app.window.attributes.screenBrightness.takeIf { it >= 0 }
            ?: (android.provider.Settings.System.getInt(
                    app.contentResolver,
                    android.provider.Settings.System.SCREEN_BRIGHTNESS,
                    128,
                ) / 255f)
                .coerceIn(.01f, 1f)

    private val spinner = ProgressBar(app)
    private val durationLabel =
        app.label("", 13, false, Color.WHITE).apply {
            typeface = app.semibold()
            fontFeatureSettings = "tnum"
        }
    private var popup: PopupWindow? = null
    private var endTimer = false
    var equalizer = preset
        private set

    private var rotationLocked = false
    private val lockRotationOnly
        get() = app.enabled("lockRotationOnly", false)
    private val controlsLocked
        get() = rotationLocked && !lockRotationOnly

    private lateinit var lockButton: PlayerButton
    private lateinit var rotateButton: PlayerButton

    private val unlock =
        PlayerButton(app, PlayerGlyph.LOCK, "Unlock controls and rotation") {
            setPlayerLocked(false)
            reveal()
        }
    private val hideUnlock = Runnable { unlock.visibility = View.GONE }

    private fun showUnlock() {
        unlock.visibility = View.VISIBLE
        app.main.removeCallbacks(hideUnlock)
        app.main.postDelayed(hideUnlock, 3000)
    }

    private var oldOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
    private val service = android.content.Intent(app, PlaybackService::class.java)
    private val accent = blue
    private val title
        get() = item.displayTitle(app.enabled("mediaTitleNormalization"))
    val preferenceKey by lazy { historyItem.playbackKey() }

    private var currentAspect = PlayerAspectOption.ORIGINAL
    private var packageBackups = ArrayDeque<String>()
    private var sourceStarted = 0L
    private var lastAdvance = 0L
    private var lastSourceTime = -1L
    private var episodesLoaded = false

    private fun attachSurface() {
        if (viewsAttached || minimized) return
        viewsAttached = true
        vlc.attachViews(video, null, false, false)
    }

    private fun detachSurface() {
        if (!viewsAttached) return
        viewsAttached = false
        vlc.detachViews()
    }

    fun onBackground() {
        if (!minimized) detachSurface()
    }

    fun onForeground() {
        if (minimized || app.player !== this) return
        if (!viewsAttached) {
            attachSurface()
            updateSystemBars()
            currentAspect.apply(vlc)
            if (vlc.isPlaying) {
                val pos = vlc.time
                if (pos > 0) vlc.time = pos
            }
        }
    }

    fun minimize() {
        if (minimized) return
        minimized = true
        detachSurface()
    }

    fun expand() {
        if (!minimized || app.player !== this) return
        app.generation++
        minimized = false
        miniToggle = null
        app.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        app.setContentView(frame)
        updateSystemBars()
        attachSurface()
        reveal()
    }

    fun miniBar() =
        with(app) {
            val bar = row()
            bar.background = round(panel, 12)
            bar.addView(
                icon(R.drawable.people, "Teleparty") { teleparty() }
                    .apply { setColorFilter(Color.GREEN) }
            )
            bar.addView(
                label(this@PlayerScreen.title + "\n" + (party?.status ?: ""), 14, true).apply {
                    maxLines = 2
                    setOnClickListener { expand() }
                },
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            miniToggle = button(if (vlc.isPlaying) "Ⅱ" else "▶") { toggle() }
            bar.addView(miniToggle)
            bar.addView(button("×") { closePlayer() })
            bar
        }

    private val scrubber =
        VLCScrubber(
            app,
            onEditingChanged = { editing, fraction ->
                dragging = editing
                if (editing) {
                    app.main.removeCallbacksAndMessages("autohide")
                    time.text = format((vlc.length * fraction).toLong())
                } else {
                    seek((vlc.length * fraction).toLong())
                    reveal()
                }
            },
            onValueChanged = { fraction ->
                if (dragging) time.text = format((vlc.length * fraction).toLong())
            },
        )
    private val time =
        app.label("", 13, false, blue).apply {
            typeface = app.semibold()
            fontFeatureSettings = "tnum"
        }
    private val transport = PlayerButton(app, PlayerGlyph.PAUSE, "Pause") { toggle() }
    private val skip
        get() = app.pref("skipSeconds", "10").toLongOrNull() ?: 10L
    private val timeout
        get() = (app.pref("controlsTimeout", "4").toLongOrNull() ?: 4L) * 1000L
    private var hideAt = 0L
    private var dragging = false
    private var lastSave = 0L
    private val historyItem = item.copy(url = app.pref("source:" + item.url, item.url))
    private var started = false
    private var finished = false
    private var target: Pair<Long, Boolean>? = null
    private val clock
        get() = SystemClock.elapsedRealtime()

    private fun setPlayerLocked(value: Boolean) {
        app.main.removeCallbacks(hideUnlock)
        unlock.visibility = View.GONE
        rotationLocked = value
        if (value) {
            oldOrientation = app.requestedOrientation
            app.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            if (controlsLocked) {
                controls.visibility = View.GONE
                showUnlock()
            }
        } else {
            app.requestedOrientation = oldOrientation
        }
        if (::lockButton.isInitialized) {
            lockButton.symbol = if (rotationLocked) PlayerGlyph.LOCK_FILLED else PlayerGlyph.LOCK
            lockButton.tint = Color.WHITE
        }
        if (::rotateButton.isInitialized) {
            rotateButton.isEnabled = !rotationLocked
        }
    }

    private fun adjacent(direction: Int): Item? {
        val index = app.playlist.indexOfFirst { it.url == item.url }
        return if (index < 0) null else app.playlist.getOrNull(index + direction)
    }

    fun remoteToggle(play: Boolean) = app.main.post {
        if (app.player !== this) return@post
        if (play && !vlc.isPlaying) toggle()
        else if (!play && vlc.isPlaying) toggle()
    }

    fun remoteSeek(ms: Long) = app.main.post {
        if (app.player === this) seek(ms)
    }

    fun remoteJumpEpisode(direction: Int) = app.main.post {
        if (app.player !== this) return@post
        adjacent(direction)?.let { app.play(it) }
    }

    private fun updateMediaService() {
        if (!app.enabled("backgroundPlay") || failed) return
        PlaybackService.activePlayer = this
        runCatching {
            app.startForegroundService(
                service
                    .putExtra("title", title)
                    .putExtra("playing", vlc.isPlaying)
                    .putExtra("position", vlc.time.coerceAtLeast(0))
                    .putExtra("duration", vlc.length.coerceAtLeast(0))
                    .putExtra("rate", vlc.rate)
                    .putExtra("hasPrev", adjacent(-1) != null)
                    .putExtra("hasNext", adjacent(1) != null)
            )
        }
    }

    fun start() =
        with(app) {
            PlaybackService.activePlayer = this@PlayerScreen
            PlaybackService.activeArtwork = posters.get(item.poster)

            frame.setBackgroundColor(Color.BLACK)
            frame.addView(video, FrameLayout.LayoutParams(MATCH, MATCH))
            frame.addView(controls, FrameLayout.LayoutParams(MATCH, MATCH))

            // Top & bottom scrim gradients matching FLUX-iOS PlayerScreen.swift (100dp top, 160dp bottom, clear middle)
            val topScrim =
                View(app).apply {
                    background =
                        android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(0xB8000000.toInt(), 0x00000000),
                        )
                }
            val bottomScrim =
                View(app).apply {
                    background =
                        android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(0x00000000, 0xD1000000.toInt()),
                        )
                }
            controls.addView(topScrim, FrameLayout.LayoutParams(MATCH, dp(100), Gravity.TOP))
            controls.addView(bottomScrim, FrameLayout.LayoutParams(MATCH, dp(160), Gravity.BOTTOM))
            controls.addView(controlsContent, FrameLayout.LayoutParams(MATCH, MATCH))

            fun action(glyph: PlayerGlyph, name: String, block: () -> Unit) =
                PlayerButton(app, glyph, name) {
                    reveal()
                    block()
                }

            // Top bar matching iOS PlayerScreen+Controls.swift
            val top = row()
            top.addView(action(PlayerGlyph.CLOSE, "Close player") { dismissPlayer() }, dp(44), dp(44))
            top.addView(
                label(this@PlayerScreen.title, 15, false, Color.WHITE).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                },
                LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    leftMargin = dp(8)
                    rightMargin = dp(8)
                },
            )
            rotateButton =
                action(PlayerGlyph.ROTATE, "Rotate screen") {
                    if (!rotationLocked) {
                        requestedOrientation =
                            if (landscape()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }
            top.addView(rotateButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(4) })
            val partyBtn =
                FrameLayout(app).apply {
                    contentDescription = "Teleparty"
                    addView(
                        ImageView(app).apply {
                            setImageResource(R.drawable.people)
                            setColorFilter(
                                if (party?.active == true) Color.rgb(48, 209, 88) else Color.WHITE
                            )
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
                    )
                    setOnClickListener {
                        reveal()
                        teleparty()
                    }
                }
            top.addView(partyBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(4) })
            top.addView(action(PlayerGlyph.MORE, "More playback options") { more() }, dp(44), dp(44))
            controlsContent.addView(top, LinearLayout.LayoutParams(MATCH, WRAP))

            // Side brightness & volume bars matching iOS VLCVerticalBar (28dp wide, 145dp track, centered vertically)
            val sides =
                row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                }
            sides.addView(light, dp(28), dp(175))
            sides.addView(Space(app), LinearLayout.LayoutParams(0, 1, 1f))
            sides.addView(sound, dp(28), dp(190))
            controlsContent.addView(sides, LinearLayout.LayoutParams(MATCH, 0, 1f))

            // Bottom stack: Timestamps -> VLCScrubber -> 3-group transport bar
            val times = row()
            time.setTextColor(accent)
            times.addView(time, LinearLayout.LayoutParams(0, WRAP, 1f))
            durationLabel.setOnClickListener {
                put("showRemainingTime", (!enabled("showRemainingTime", false)).toString())
                reveal()
            }
            durationLabel.setPadding(dp(4), dp(2), 0, dp(2))
            times.addView(durationLabel)
            controlsContent.addView(times, LinearLayout.LayoutParams(MATCH, WRAP))

            controlsContent.addView(
                scrubber,
                LinearLayout.LayoutParams(MATCH, dp(24)).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(6)
                },
            )

            val lower = lowerBar
            lower.removeAllViews()
            val sideGap = if (landscape()) dp(10) else dp(2)
            val centerGap = if (landscape()) dp(16) else dp(6)

            lockButton =
                action(PlayerGlyph.LOCK, "Lock player") {
                    setPlayerLocked(!rotationLocked)
                }
            lower.addView(lockButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = sideGap })
            lower.addView(action(PlayerGlyph.TRACKS, "Audio and subtitles") { tracks() }, dp(44), dp(44))
            lower.addView(Space(app), LinearLayout.LayoutParams(0, 1, 1f))

            fun jump(direction: Int) {
                val next = adjacent(direction)
                if (next != null) play(next) else seek(vlc.time + direction * skip * 1000)
            }
            lower.addView(
                action(
                    PlayerGlyph.PREVIOUS,
                    if (adjacent(-1) != null) "Previous episode" else "Back $skip seconds",
                ) {
                    jump(-1)
                },
                LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = centerGap },
            )
            lower.addView(
                transport,
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = centerGap },
            )
            lower.addView(
                action(
                    PlayerGlyph.NEXT,
                    if (adjacent(1) != null) "Next episode" else "Forward $skip seconds",
                ) {
                    jump(1)
                },
                dp(44),
                dp(44),
            )

            lower.addView(Space(app), LinearLayout.LayoutParams(0, 1, 1f))
            val aspectOptions = PlayerAspectOption.values()
            lower.addView(
                action(PlayerGlyph.ASPECT, "Aspect ratio") {
                        val next = aspectOptions[(currentAspect.ordinal + 1) % aspectOptions.size]
                        selectAspect(next)
                    }
                    .apply {
                        setOnLongClickListener {
                            panel(
                                "Aspect ratio",
                                aspectOptions.map { it.label },
                                currentAspect.ordinal,
                            ) {
                                selectAspect(aspectOptions[it])
                            }
                            true
                        }
                    },
                LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = sideGap },
            )
            lower.addView(
                action(PlayerGlyph.LIST, "Playlist") {
                    if (!episodesLoaded || playlist.size < 2) refreshEpisodes()
                    val entries =
                        playlist.takeIf { list -> list.any { it.url == item.url } } ?: listOf(item)
                    panel(
                        "Playlist",
                        entries.map { it.displayTitle(enabled("mediaTitleNormalization")) },
                        entries.indexOfFirst { it.url == item.url },
                    ) {
                        if (entries[it].url != item.url) play(entries[it])
                    }
                },
                dp(44),
                dp(44),
            )
            controlsContent.addView(
                lower,
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) },
            )
            unlock.visibility = View.GONE
            unlock.background = round(0x88000000.toInt(), 22)
            frame.addView(
                unlock,
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply {
                    leftMargin = dp(16)
                    topMargin = dp(16)
                },
            )
            frame.addView(spinner, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
            hud.background = round(0xb0000000.toInt(), 24)
            hud.pad(16, 9)
            hud.visibility = View.GONE
            frame.addView(hud, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            frame.addView(seekPill, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))

            failedBox.addView(
                label("The video couldn’t be played.", 15, true).apply {
                    setShadowLayer(6f, 0f, 2f, Color.BLACK)
                    pad(0, 12)
                }
            )
            val retryBtn =
                button("↻  Retry") {
                        failed = false
                        failedBox.visibility = View.GONE
                        spinner.visibility = View.VISIBLE
                        openMedia(item.url)
                    }
                    .apply {
                        setTextColor(Color.BLACK)
                        textSize = 14f
                        background = round(Color.WHITE, 22)
                        setPadding(dp(20), dp(10), dp(20), dp(10))
                    }
            failedBox.addView(retryBtn)
            frame.addView(failedBox, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))

            setContentView(frame)
            updateSystemBars()
            gestures(frame)
            reveal()
            attachSurface()

            // Prepare package fallback mirrors if available
            val mirrors = MediaPackageCatalog.sources(this)[item.url]?.drop(1).orEmpty()
            packageBackups = ArrayDeque(mirrors)

            vlc.setEventListener { e ->
                if (player !== this@PlayerScreen) return@setEventListener
                when (e.type) {
                    MediaPlayer.Event.Paused -> {
                        spinner.visibility = View.GONE
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        if (enabled("backgroundPlay")) updateMediaService() else stopService(service)
                    }
                    MediaPlayer.Event.Playing -> {
                        failed = false
                        failedBox.visibility = View.GONE
                        spinner.visibility = View.GONE
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        if (stopped && !isInPictureInPictureMode && !enabled("backgroundPlay")) {
                            vlc.pause()
                            return@setEventListener
                        }
                        if (enabled("backgroundPlay")) updateMediaService()
                        restoreAspect()
                        if (!started) {
                            started = true
                            vlc.rate =
                                if (party == null) pref("defaultSpeed", "1").toFloat() else 1f
                            if (party == null && enabled("resumePlayback")) {
                                val pos = pref("pos:" + historyItem.url, "0").toLongOrNull() ?: 0L
                                if (pos > 0) vlc.setTime(pos)
                            }
                            if (enabled("saveWatchHistory")) remember("history", historyItem)
                            if (enabled("viewingCache", false) && item.url.startsWith("http"))
                                download(item, true)
                            main.postDelayed(
                                { if (player === this@PlayerScreen) preferEnglish() },
                                700,
                            )
                        }
                        target?.let { (t, p) -> align(t, p) }
                        party?.ready(true)
                    }
                    MediaPlayer.Event.Buffering -> {
                        spinner.isVisible = e.buffering < 100f && !failed
                        party?.ready(e.buffering >= 100f)
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        main.post {
                            if (player !== this@PlayerScreen) return@post
                            if (clock - sourceStarted > 400 && tryBackup()) return@post
                            showFailed()
                        }
                    }
                    MediaPlayer.Event.EndReached -> {
                        finished = true
                        val next = playlist.indexOfFirst { it.url == item.url } + 1
                        main.post {
                            if (player === this@PlayerScreen) {
                                if (
                                    !endTimer &&
                                        (sleepDeadline == 0L || clock < sleepDeadline) &&
                                        next in 1 until playlist.size &&
                                        enabled("autoplayNext")
                                )
                                    play(playlist[next])
                                else closePlayer()
                            }
                        }
                    }
                }
            }
            val local =
                items("files").find { pref("source:" + it.url) == item.url && it.file.exists() }
            openMedia(local?.url ?: item.url)
            refreshEpisodes()
            update()
        }

    private fun openMedia(url: String) {
        sourceStarted = clock
        lastAdvance = sourceStarted
        lastSourceTime = -1L
        val media = Media(lib, url.toUri())
        if (equalizer > 0) vlc.setEqualizer(MediaPlayer.Equalizer.createFromPreset(equalizer - 1))
        vlc.media = media
        media.release()
        vlc.play()
    }

    private fun tryBackup(): Boolean {
        val next = packageBackups.removeFirstOrNull() ?: return false
        val resumePos = vlc.time.takeIf { it > 0 } ?: (app.pref("pos:" + historyItem.url, "0").toLongOrNull() ?: 0L)
        started = false
        if (resumePos > 0) app.put("pos:" + historyItem.url, resumePos.toString())
        spinner.visibility = View.VISIBLE
        openMedia(next)
        return true
    }

    private fun showFailed() {
        failed = true
        spinner.visibility = View.GONE
        failedBox.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        app.stopService(service)
    }

    private fun refreshEpisodes() {
        episodesLoaded = true
        val initial = app.resolveEpisodes(item, app.playlist)
        if (initial.size >= app.playlist.size) app.playlist = initial
        if (app.connections.offline) return
        val parent = parentDirectoryItem(item) { app.pref("source:$it", it) } ?: return
        app.io.execute {
            val listing = runCatching { app.listing(parent) }.getOrNull().orEmpty()
            if (listing.isEmpty()) return@execute
            app.main.post {
                if (app.player !== this || app.isDestroyed) return@post
                val merged = app.resolveEpisodes(item, listing)
                if (merged.isNotEmpty()) {
                    app.playlist = merged
                    if (app.enabled("backgroundPlay")) updateMediaService()
                }
            }
        }
    }

    fun pictureMode(pip: Boolean) {
        if (pip) {
            closePanel()
            unlock.visibility = View.GONE
            controls.visibility = View.GONE
            hud.visibility = View.GONE
            seekPill.visibility = View.GONE
        } else {
            restoreAspect()
            if (controlsLocked) showUnlock() else reveal()
        }
    }

    private fun reveal() {
        if (!controlsLocked) unlock.visibility = View.GONE
        hideAt = clock + timeout
        if (!controlsLocked && !app.isInPictureInPictureMode) controls.visibility = View.VISIBLE
    }

    private fun gestures(frame: View) {
        var initialVolume = 0
        var initialLight = 0f
        val gestures =
            GestureDetector(
                app,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent): Boolean {
                        initialVolume = vlc.volume
                        initialLight = brightness()
                        return true
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (controlsLocked) {
                            if (unlock.isVisible) unlock.visibility = View.GONE else showUnlock()
                        } else if (controls.isVisible) controls.visibility = View.GONE
                        else reveal()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        if (!controlsLocked && !failed && vlc.isSeekable) {
                            val delta = if (e.x < frame.width / 2) -skip else skip
                            val base = pendingSeekMs ?: vlc.time.coerceAtLeast(0L)
                            val dest = (base + delta * 1000L).coerceIn(0, vlc.length.coerceAtLeast(0))
                            pendingSeekMs = dest
                            seek(dest, showControls = false)
                            seekSeconds =
                                if (seekSeconds != 0L && (seekSeconds < 0) == (delta < 0))
                                    seekSeconds + delta
                                else delta
                            val absSec = abs(seekSeconds)
                            val arrow = if (seekSeconds < 0) "⇐" else "⇒"
                            hud.visibility = View.GONE
                            seekPill.text = "%s %02d:%02d".format(arrow, absSec / 60, absSec % 60)
                            seekPill.visibility = View.VISIBLE
                            app.main.removeCallbacks(hideSeekPill)
                            app.main.postDelayed(hideSeekPill, 850)
                        }
                        return true
                    }

                    override fun onScroll(
                        a: MotionEvent?,
                        b: MotionEvent,
                        dx: Float,
                        dy: Float,
                    ): Boolean {
                        if (a == null || b.pointerCount > 1 || controlsLocked || abs(dy) < abs(dx))
                            return false
                        val delta = (a.y - b.y) / (frame.height * 0.55f)
                        if (a.x < frame.width / 2)
                            app.window.attributes =
                                app.window.attributes.apply {
                                    screenBrightness = (initialLight + delta).coerceIn(.01f, 1f)
                                }
                        else vlc.setVolume((initialVolume + delta * 200).toInt().coerceIn(0, 200))
                        light.level = brightness()
                        sound.level = vlc.volume / 100f
                        feedback(
                            if (a.x < frame.width / 2)
                                "Brightness ${(app.window.attributes.screenBrightness * 100).toInt()}%"
                            else "Volume ${vlc.volume}%"
                        )
                        return true
                    }
                },
            )
        frame.setOnClickListener { if (!controlsLocked) toggle(showFeedback = true) }
        frame.setOnTouchListener { view, e ->
            if (
                !controlsLocked &&
                    e.actionMasked == MotionEvent.ACTION_POINTER_DOWN &&
                    e.pointerCount == 2
            )
                view.performClick()
            gestures.onTouchEvent(e)
        }
    }

    fun align(t: Long, p: Boolean) {
        if (!started) {
            target = t to p
            return
        }
        target = null
        vlc.setTime(t)
        if (p && !vlc.isPlaying) vlc.play() else if (!p && vlc.isPlaying) vlc.pause()
    }

    private fun toggle(showFeedback: Boolean = false) {
        reveal()
        val pause = vlc.isPlaying
        if (pause) vlc.pause() else vlc.play()
        if (showFeedback) feedback(if (pause) "Paused" else "Playing")
        app.party?.control(if (pause) "pause" else "play", vlc.time)
    }

    private fun seek(value: Long, showControls: Boolean = true) {
        if (showControls) reveal()
        val t = value.coerceIn(0, vlc.length.coerceAtLeast(0))
        vlc.setTime(t)
        app.party?.control("seek", t)
    }

    private fun format(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    private fun update() {
        if (app.player !== this) return
        light.level = brightness()
        sound.level = vlc.volume / 100f
        val duration = vlc.length
        val t = vlc.time

        // Package mirror stall detection (>15s without advancing)
        if (packageBackups.isNotEmpty() && !failed && !finished) {
            if (!vlc.isPlaying && started) {
                lastAdvance = clock
            } else if (t > 0 && t != lastSourceTime) {
                lastSourceTime = t
                lastAdvance = clock
            } else if (clock - lastAdvance > 15000) {
                if (tryBackup()) {
                    app.main.postDelayed({ update() }, 400)
                    return
                }
            }
        }

        if (!dragging) {
            if (popup == null && !failed && timeout > 0 && clock > hideAt && vlc.isPlaying)
                controls.visibility = View.GONE
            val playing = vlc.isPlaying
            transport.symbol = if (playing) PlayerGlyph.PAUSE else PlayerGlyph.PLAY
            transport.contentDescription = if (playing) "Pause" else "Play"
            miniToggle?.text = if (playing) "Ⅱ" else "▶"
            scrubber.isEnabled = duration > 0 && vlc.isSeekable
            if (!dragging) scrubber.value = if (duration > 0) (t.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
            time.text = format(t)
            durationLabel.text =
                if (app.enabled("showRemainingTime", false)) "-" + format(duration - t)
                else format(duration)
        }
        if (app.sleepDeadline > 0 && clock >= app.sleepDeadline) {
            app.sleepDeadline = 0
            if (vlc.isPlaying) toggle()
            feedback("Sleep timer ended")
        }
        if (clock - lastSave > 5000) {
            save()
            lastSave = clock
        }
        app.main.postDelayed({ update() }, 400)
    }

    fun save() {
        if (started && app.enabled("saveWatchHistory")) {
            val complete = finished || (vlc.length > 0 && vlc.time >= vlc.length * 0.97)
            if (vlc.length > 0) app.put("duration:" + historyItem.url, vlc.length.toString())
            if (complete)
                app.store("history", app.items("history").filterNot { it.url == historyItem.url })
            if (vlc.time >= 0 || finished)
                app.put("pos:" + historyItem.url, if (complete) "0" else vlc.time.toString())
            app.sync.checkpoint(
                historyItem.url,
                historyItem.title,
                vlc.time.coerceAtLeast(0),
                vlc.length.coerceAtLeast(0),
                complete,
            )
        }
    }

    fun release() {
        closePanel()
        if (PlaybackService.activePlayer === this) PlaybackService.activePlayer = null
        app.stopService(service)
        app.main.removeCallbacks(hideHud)
        app.main.removeCallbacks(hideUnlock)
        app.main.removeCallbacks(hideSeekPill)
        app.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        save()
        vlc.setEventListener(null)
        vlc.stop()
        detachSurface()
        vlc.release()
        lib.release()
    }

    private fun feedback(message: String) {
        seekPill.visibility = View.GONE
        hud.text = message
        hud.visibility = View.VISIBLE
        app.main.removeCallbacks(hideHud)
        app.main.postDelayed(hideHud, 1000)
    }

    private fun landscape() =
        app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun aspectKey() = preferenceKey + if (landscape()) ":landscape" else ":portrait"

    private fun selectAspect(option: PlayerAspectOption) {
        currentAspect = option
        option.apply(vlc)
        app.put(aspectKey(), option.label)
        feedback(option.label)
    }

    /**
     * Issue #13: Hide system status & navigation bars in landscape fullscreen mode,
     * and restore them in portrait or when leaving the player.
     */
    fun updateSystemBars() {
        val controller =
            androidx.core.view.WindowCompat.getInsetsController(app.window, app.window.decorView)
        val isLand = landscape()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            app.window.attributes =
                app.window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        if (isLand) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
        }
        if (isLand) {
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            controlsContent.setPadding(
                maxOf(app.dp(20), app.leftInset),
                app.dp(8),
                maxOf(app.dp(20), app.rightInset),
                app.dp(10),
            )
            (unlock.layoutParams as? FrameLayout.LayoutParams)?.apply {
                leftMargin = maxOf(app.dp(16), app.leftInset)
                topMargin = app.dp(16)
            }
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            controlsContent.setPadding(
                app.dp(16),
                app.topInset + app.dp(8),
                app.dp(16),
                app.bottomInset + app.dp(10),
            )
            (unlock.layoutParams as? FrameLayout.LayoutParams)?.apply {
                leftMargin = app.dp(16)
                topMargin = app.topInset + app.dp(16)
            }
        }
        if (lowerBar.childCount == 9) {
            val sideGap = if (isLand) app.dp(10) else app.dp(2)
            val centerGap = if (isLand) app.dp(16) else app.dp(6)
            (lowerBar.getChildAt(0).layoutParams as? LinearLayout.LayoutParams)?.rightMargin = sideGap
            (lowerBar.getChildAt(3).layoutParams as? LinearLayout.LayoutParams)?.rightMargin = centerGap
            (lowerBar.getChildAt(4).layoutParams as? LinearLayout.LayoutParams)?.rightMargin = centerGap
            (lowerBar.getChildAt(7).layoutParams as? LinearLayout.LayoutParams)?.rightMargin = sideGap
            lowerBar.requestLayout()
        }
        controlsContent.requestLayout()
        unlock.requestLayout()
    }

    fun restoreSystemBars() {
        val controller =
            androidx.core.view.WindowCompat.getInsetsController(app.window, app.window.decorView)
        controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            app.window.attributes =
                app.window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
        }
    }

    fun restoreAspect() {
        updateSystemBars()
        val saved = app.pref(aspectKey())
        val option =
            PlayerAspectOption.values().firstOrNull { it.label == saved }
                ?: PlayerAspectOption.ORIGINAL
        currentAspect = option
        option.apply(vlc)
    }

    fun closePanel(): Boolean {
        val active = popup ?: return false
        active.dismiss()
        return true
    }

    fun showCustomPanel(popupWindow: PopupWindow) {
        closePanel()
        popup =
            popupWindow.apply {
                setOnDismissListener {
                    popup = null
                    reveal()
                }
            }
    }

    fun landscapeMode() = landscape()

    fun showFeedback(message: String) = feedback(message)

    fun panel(name: String, rows: List<String>, selected: Int = -1, action: (Int) -> Unit) {
        closePanel()
        popup =
            app.playerPanel(name, rows, selected, action).apply {
                setOnDismissListener {
                    popup = null
                    reveal()
                }
            }
    }

    private fun more() {
        val minutes = listOf(10, 15, 30, 45)
        val timer =
            when {
                endTimer -> "End of Track"
                app.sleepDeadline > clock -> format(app.sleepDeadline - clock)
                else -> "Off"
            }
        val presets =
            listOf("Off") +
                List(MediaPlayer.Equalizer.getPresetCount()) {
                    MediaPlayer.Equalizer.getPresetName(it)
                }
        val lockMode = if (lockRotationOnly) "Only Rotation" else "Default"
        panel(
            "Playback Options",
            listOf(
                "Playback Speed    ${vlc.rate}×",
                "Equalizer    ${presets[equalizer]}",
                "Sleep Timer    $timer",
                "Lock Behavior    $lockMode",
                "Picture in Picture",
                "Audio delay",
                "Subtitle delay",
            ),
        ) { i ->
            when (i) {
                0 ->
                    if (app.party?.active == true) feedback("Teleparty plays at 1×")
                    else
                        panel(
                            "Playback Speed",
                            speeds.map { it + "×" },
                            speeds.indexOfFirst { it.toFloat() == vlc.rate },
                        ) {
                            vlc.rate = speeds[it].toFloat()
                        }
                1 ->
                    panel("Equalizer", presets, equalizer) {
                        vlc.setEqualizer(
                            if (it == 0) null else MediaPlayer.Equalizer.createFromPreset(it - 1)
                        )
                        equalizer = it
                    }
                2 ->
                    panel(
                        "Sleep Timer",
                        listOf("Off") + minutes.map { "$it minutes" } + "End of Track",
                        if (endTimer) minutes.size + 1
                        else if (app.sleepDeadline == 0L) 0 else -1,
                    ) {
                        endTimer = it == minutes.size + 1
                        app.sleepDeadline =
                            minutes.getOrNull(it - 1)?.let { m -> clock + m * 60000L } ?: 0L
                        feedback(
                            if (it == 0) "Timer off"
                            else if (endTimer) "End of Track" else "${minutes[it - 1]} minutes"
                        )
                    }
                3 ->
                    panel(
                        "Lock Behavior",
                        listOf("Default", "Only Rotation"),
                        if (lockRotationOnly) 1 else 0,
                    ) {
                        app.put("lockRotationOnly", (it == 1).toString())
                        if (rotationLocked) {
                            setPlayerLocked(false)
                            setPlayerLocked(true)
                        }
                    }
                4 ->
                    runCatching {
                            val rect = android.graphics.Rect()
                            video.getGlobalVisibleRect(rect)
                            val params =
                                PictureInPictureParams.Builder()
                                    .setSourceRectHint(rect)
                                    .setAspectRatio(android.util.Rational(16, 9))
                                    .build()
                            check(app.enterPictureInPictureMode(params))
                        }
                        .onFailure { feedback("Picture in Picture unavailable") }
                else ->
                    app.input(
                        "Delay (ms)",
                        ((if (i == 5) vlc.audioDelay else vlc.spuDelay) / 1000).toString(),
                    ) {
                        val delay = (it.toLongOrNull() ?: 0).coerceIn(-60000, 60000) * 1000
                        if (i == 5) vlc.setAudioDelay(delay) else vlc.setSpuDelay(delay)
                    }
            }
        }
    }
}
