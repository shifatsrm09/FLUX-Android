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
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        render()
    } else closePlayer()
}

fun FLUXApp.closePlayer() {
    sleepDeadline = 0L
    party?.suspendPlayback()
    player?.release()
    player = null
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    render()
}

class PlayerScreen(val app: FLUXApp, val item: Item, preset: Int = 0) {
    val lib = LibVLC(app, arrayListOf("--network-caching=1500"))
    val vlc = MediaPlayer(lib)
    val controls = app.column()
    private val frame = FrameLayout(app)
    private val video = VLCVideoLayout(app)
    var minimized = false
        private set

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
    private val durationLabel = app.label("", 13, true)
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
    private val orange = 0xffff9500.toInt()
    private val title
        get() = item.displayTitle(app.enabled("mediaTitleNormalization"))
    val preferenceKey by lazy { historyItem.playbackKey() }

    private var packageBackups = ArrayDeque<String>()
    private var sourceStarted = 0L
    private var lastAdvance = 0L
    private var lastSourceTime = -1L
    private var episodesLoaded = false

    fun minimize() {
        if (minimized) return
        minimized = true
        vlc.detachViews()
    }

    fun expand() {
        if (!minimized || app.player !== this) return
        app.generation++
        minimized = false
        miniToggle = null
        app.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        app.setContentView(frame)
        vlc.attachViews(video, null, false, false)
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

    private val progress = SeekBar(app)
    private val time = app.label("", 13)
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
            lockButton.tint = if (rotationLocked) orange else Color.WHITE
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
            frame.addView(video)
            frame.addView(controls)
            controls.background =
                android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xb8000000.toInt(), 0, 0, 0xd1000000.toInt()),
                )
            controls.pad(12, 8)
            val top = row()
            fun action(glyph: PlayerGlyph, name: String, block: () -> Unit) =
                PlayerButton(app, glyph, name) {
                    reveal()
                    block()
                }
            top.addView(action(PlayerGlyph.CLOSE, "Close player") { dismissPlayer() }, dp(44), dp(44))
            top.addView(
                label(this@PlayerScreen.title, 15).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            rotateButton =
                action(PlayerGlyph.ROTATE, "Rotate screen") {
                    if (!rotationLocked) {
                        requestedOrientation =
                            if (landscape()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }
            top.addView(rotateButton, dp(44), dp(44))
            top.addView(
                icon(R.drawable.people, "Teleparty") { teleparty() }.apply {
                    setColorFilter(if (party?.active == true) Color.GREEN else Color.WHITE)
                },
                dp(44),
                dp(44),
            )
            top.addView(action(PlayerGlyph.MORE, "More playback options") { more() }, dp(44), dp(44))
            controls.addView(top)
            val sides = row()
            sides.addView(light, dp(32), dp(145))
            sides.addView(Space(app), LinearLayout.LayoutParams(0, 1, 1f))
            sides.addView(sound, dp(32), dp(145))
            controls.addView(sides, LinearLayout.LayoutParams(MATCH, 0, 1f))
            val times = row()
            time.setTextColor(orange)
            times.addView(time, LinearLayout.LayoutParams(0, WRAP, 1f))
            durationLabel.setOnClickListener {
                put("showRemainingTime", (!enabled("showRemainingTime", false)).toString())
                reveal()
            }
            durationLabel.pad(4, 6)
            times.addView(durationLabel)
            controls.addView(times)
            progress.progressTintList = android.content.res.ColorStateList.valueOf(orange)
            progress.thumbTintList = progress.progressTintList
            progress.contentDescription = "Playback position"
            progress.max = 10000
            progress.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar: SeekBar) {
                        dragging = true
                    }

                    override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                        if (user) time.text = format(vlc.length * value / 10000)
                    }

                    override fun onStopTrackingTouch(bar: SeekBar) {
                        dragging = false
                        seek(vlc.length * bar.progress / 10000)
                    }
                }
            )
            controls.addView(progress)
            val lower = row()
            fun slot(view: View) = lower.addView(view, LinearLayout.LayoutParams(0, dp(48), 1f))
            lockButton =
                action(PlayerGlyph.LOCK, "Lock player") {
                    setPlayerLocked(!rotationLocked)
                }
            slot(lockButton)
            slot(action(PlayerGlyph.TRACKS, "Audio and subtitles") { tracks() })
            fun jump(direction: Int) {
                val next = adjacent(direction)
                if (next != null) play(next) else seek(vlc.time + direction * skip * 1000)
            }
            slot(
                action(
                    PlayerGlyph.PREVIOUS,
                    if (adjacent(-1) != null) "Previous episode" else "Back $skip seconds",
                ) {
                    jump(-1)
                }
            )
            slot(transport)
            slot(
                action(
                    PlayerGlyph.NEXT,
                    if (adjacent(1) != null) "Next episode" else "Forward $skip seconds",
                ) {
                    jump(1)
                }
            )
            val modes = MediaPlayer.ScaleType.values()
            slot(
                action(PlayerGlyph.ASPECT, "Aspect ratio") {
                        selectAspect(modes[(vlc.videoScale.ordinal + 1) % modes.size])
                    }
                    .apply {
                        setOnLongClickListener {
                            panel(
                                "Aspect ratio",
                                modes.map { aspectName(it) },
                                vlc.videoScale.ordinal,
                            ) {
                                selectAspect(modes[it])
                            }
                            true
                        }
                    }
            )
            slot(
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
                }
            )
            controls.addView(lower)
            unlock.visibility = View.GONE
            unlock.background = round(0x88000000.toInt(), 22)
            frame.addView(
                unlock,
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply {
                    leftMargin = dp(14)
                    topMargin = dp(10)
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
            gestures(frame)
            reveal()
            vlc.attachViews(video, null, false, false)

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
            progress.isEnabled = duration > 0 && vlc.isSeekable
            progress.progress = if (duration > 0) (t * 10000 / duration).toInt() else 0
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
        if (!minimized) vlc.detachViews()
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

    private fun aspectName(mode: MediaPlayer.ScaleType) =
        mode.name.removePrefix("SURFACE_").replace('_', ' ')

    private fun selectAspect(mode: MediaPlayer.ScaleType) {
        vlc.videoScale = mode
        app.put(aspectKey(), mode.name)
        feedback(aspectName(mode))
    }

    fun restoreAspect() {
        val modes = MediaPlayer.ScaleType.values()
        vlc.videoScale = modes.firstOrNull { it.name == app.pref(aspectKey()) } ?: modes.first()
    }

    fun closePanel(): Boolean {
        val active = popup ?: return false
        active.dismiss()
        return true
    }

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
