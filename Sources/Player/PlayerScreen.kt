package app.flux

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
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
    player?.release()
    player = PlayerScreen(this, item)
    player!!.start()
    if (!remote) party?.opened(item)
}

fun FLUXApp.dismissPlayer() {
    val active = player ?: return
    if (party?.active == true) {
        active.minimize()
        window.attributes = window.attributes.apply { screenBrightness = -1f }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        render()
    } else closePlayer()
}

fun FLUXApp.closePlayer() {
    party?.suspendPlayback()
    player?.release()
    player = null
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    window.attributes = window.attributes.apply { screenBrightness = -1f }
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    render()
}

class PlayerScreen(val app: FLUXApp, val item: Item) {
    val lib = LibVLC(app, arrayListOf("--network-caching=1500"))
    val vlc = MediaPlayer(lib)
    val controls = app.column()
    private val frame = FrameLayout(app)
    private val video = VLCVideoLayout(app)
    var minimized = false
        private set

    private var miniToggle: TextView? = null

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
                    .apply { setColorFilter(android.graphics.Color.GREEN) }
            )
            bar.addView(
                label(item.title.clean() + "\n" + (party?.status ?: ""), 14, true).apply {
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
    private val toggle = app.button("Ⅱ") { toggle() }
    private val skip = app.pref("skipSeconds", "10").toLong()
    private val timeout = app.pref("controlsTimeout", "4").toLong() * 1000L
    private var hideAt = 0L
    private var dragging = false
    private var locked = false
    private var lastSave = 0L
    private val historyItem = item.copy(url = app.pref("source:" + item.url, item.url))
    private var started = false
    private var finished = false
    private var target: Pair<Long, Boolean>? = null
    private val clock
        get() = SystemClock.elapsedRealtime()

    fun start() =
        with(app) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            frame.addView(video)
            frame.addView(controls)
            controls.setBackgroundColor(0x50000000)
            controls.pad(8, 6)
            val top = row()
            top.addView(
                button("×") { dismissPlayer() }.apply { contentDescription = "Close player" }
            )
            top.addView(
                label(item.title.clean(), 15, true).apply { maxLines = 2 },
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            top.addView(
                button("↻") {
                    requestedOrientation =
                        if (
                            resources.configuration.orientation ==
                                Configuration.ORIENTATION_PORTRAIT
                        )
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            )
            top.addView(
                button("☷") { choose("Playlist", playlist.map { it.title }) { play(playlist[it]) } }
            )
            top.addView(icon(R.drawable.people, "Teleparty") { teleparty() })
            controls.addView(top)
            val center = row().apply { gravity = Gravity.CENTER }
            center.addView(button("−${skip}s") { seek(vlc.time - skip * 1000) })
            center.addView(
                toggle.apply {
                    textSize = 30f
                    minWidth = dp(84)
                }
            )
            center.addView(button("+${skip}s") { seek(vlc.time + skip * 1000) })
            controls.addView(center, LinearLayout.LayoutParams(MATCH, 0, 1f))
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
            lower.addView(time, LinearLayout.LayoutParams(0, WRAP, 1f))
            lower.addView(
                button("🔒") {
                    locked = true
                    controls.visibility = View.GONE
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
                    toast("Tap to unlock")
                }
            )
            lower.addView(button("CC") { tracks() })
            lower.addView(
                button("▣") {
                    val modes = MediaPlayer.ScaleType.values()
                    choose(
                        "Aspect ratio",
                        modes.map { it.name.removePrefix("SURFACE_").replace('_', ' ') },
                    ) {
                        vlc.videoScale = modes[it]
                    }
                }
            )
            lower.addView(button("•••") { more() })
            controls.addView(lower)
            setContentView(frame)
            gestures(frame)
            reveal()
            vlc.attachViews(video, null, false, false)
            vlc.setEventListener { e ->
                if (player !== this@PlayerScreen) return@setEventListener
                when (e.type) {
                    MediaPlayer.Event.Playing -> {
                        if (!started) {
                            started = true
                            vlc.rate =
                                if (party == null) pref("defaultSpeed", "1").toFloat() else 1f
                            if (party == null && enabled("resumePlayback")) {
                                val pos = pref("pos:" + historyItem.url, "0").toLong()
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
                    MediaPlayer.Event.Buffering ->
                        if (e.buffering < 100f) party?.ready(false) else party?.ready(true)
                    MediaPlayer.Event.EncounteredError -> {
                        toast("VLC could not play this video")
                        closePlayer()
                    }
                    MediaPlayer.Event.EndReached -> {
                        finished = true
                        val next = playlist.indexOf(item) + 1
                        main.post {
                            if (player === this@PlayerScreen) {
                                if (next in 1 until playlist.size && enabled("autoplayNext"))
                                    play(playlist[next])
                                else closePlayer()
                            }
                        }
                    }
                }
            }
            val local =
                items("files").find { pref("source:" + it.url) == item.url && it.file.exists() }
            val media = Media(lib, (local?.url ?: item.url).toUri())
            vlc.media = media
            media.release()
            vlc.play()
            update()
        }

    private fun reveal() {
        hideAt = clock + timeout
        if (!locked && !app.isInPictureInPictureMode) controls.visibility = View.VISIBLE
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
                        initialLight =
                            app.window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                        return true
                    }

                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (locked)
                            app.choose("Playback locked", listOf("Unlock")) {
                                locked = false
                                reveal()
                            }
                        else if (controls.isVisible) controls.visibility = View.GONE else reveal()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        if (!locked)
                            seek(vlc.time + skip * (if (e.x < frame.width / 2) -1000 else 1000))
                        return true
                    }

                    override fun onScroll(
                        a: MotionEvent?,
                        b: MotionEvent,
                        dx: Float,
                        dy: Float,
                    ): Boolean {
                        if (a == null || locked || abs(dy) < abs(dx)) return false
                        val delta = (a.y - b.y) / (frame.height * 0.55f)
                        if (a.x < frame.width / 2)
                            app.window.attributes =
                                app.window.attributes.apply {
                                    screenBrightness = (initialLight + delta).coerceIn(.01f, 1f)
                                }
                        else vlc.setVolume((initialVolume + delta * 200).toInt().coerceIn(0, 200))
                        return true
                    }
                },
            )
        frame.setOnClickListener { if (!locked) toggle() }
        frame.setOnTouchListener { view, e ->
            if (!locked && e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2)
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

    private fun toggle() {
        reveal()
        val p = vlc.isPlaying
        if (p) vlc.pause() else vlc.play()
        app.party?.control(if (p) "pause" else "play", vlc.time)
    }

    private fun seek(value: Long) {
        reveal()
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
        val duration = vlc.length
        val t = vlc.time
        if (!dragging) {
            if (timeout > 0 && clock > hideAt && vlc.isPlaying) controls.visibility = View.GONE
            toggle.text = if (vlc.isPlaying) "Ⅱ" else "▶"
            miniToggle?.text = toggle.text
            progress.progress = if (duration > 0) (t * 10000 / duration).toInt() else 0
            time.text =
                if (app.enabled("showRemainingTime", false)) "−" + format(duration - t)
                else format(t) + " / " + format(duration)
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
            if (complete)
                app.store("history", app.items("history").filterNot { it.url == historyItem.url })
            if (vlc.time >= 0 || finished)
                app.put("pos:" + historyItem.url, if (complete) "0" else vlc.time.toString())
        }
    }

    fun release() {
        save()
        vlc.setEventListener(null)
        vlc.stop()
        if (!minimized) vlc.detachViews()
        vlc.release()
        lib.release()
    }

    private fun more() =
        with(app) {
            choose(
                "Playback",
                listOf(
                    "Speed",
                    "Picture in Picture",
                    "Audio delay",
                    "Subtitle delay",
                    "Next episode",
                    "Previous episode",
                    "Equalizer",
                ),
            ) { i ->
                when (i) {
                    0 ->
                        if (party == null)
                            choose("Speed", speeds) { vlc.rate = speeds[it].toFloat() }
                        else toast("Teleparty plays at 1×")
                    1 ->
                        runCatching {
                                val rect = android.graphics.Rect()
                                video.getGlobalVisibleRect(rect)
                                val params =
                                    PictureInPictureParams.Builder()
                                        .setSourceRectHint(rect)
                                        .setAspectRatio(android.util.Rational(16, 9))
                                check(enterPictureInPictureMode(params.build()))
                            }
                            .onFailure { toast("Picture in Picture unavailable") }
                    2,
                    3 ->
                        input(
                            "Delay (ms)",
                            ((if (i == 2) vlc.audioDelay else vlc.spuDelay) / 1000).toString(),
                        ) {
                            val delay = (it.toLongOrNull() ?: 0).coerceIn(-60000, 60000) * 1000
                            if (i == 2) vlc.setAudioDelay(delay) else vlc.setSpuDelay(delay)
                        }
                    6 -> {
                        val presets =
                            List(MediaPlayer.Equalizer.getPresetCount()) {
                                MediaPlayer.Equalizer.getPresetName(it)
                            }
                        choose("Equalizer", listOf("Off") + presets) {
                            vlc.setEqualizer(
                                if (it == 0) null
                                else MediaPlayer.Equalizer.createFromPreset(it - 1)
                            )
                        }
                    }
                    else ->
                        playlist.getOrNull(playlist.indexOf(item) + (if (i == 4) 1 else -1))?.let {
                            play(it)
                        }
                }
            }
        }
}
