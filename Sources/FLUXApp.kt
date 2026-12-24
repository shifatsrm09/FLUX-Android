package app.flux

import android.app.*
import android.content.*
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import java.util.concurrent.Executors
import org.json.*

const val MATCH = -1
const val WRAP = -2
val blue = Color.rgb(80, 101, 255)
val panel = Color.rgb(28, 28, 30)

class FLUXApp : Activity() {
    val prefs by lazy { getSharedPreferences("FLUX", MODE_PRIVATE) }

    fun pref(k: String, d: String = "") = prefs.getString(k, d) ?: d

    fun put(k: String, v: String) = prefs.edit { putString(k, v) }

    fun enabled(k: String, d: Boolean = true) = pref(k, d.toString()).toBoolean()

    val server
        get() = pref("server", "0").toIntOrNull()?.coerceIn(servers.indices) ?: 0

    fun effectiveServer(): Int {
        val preferred = server
        return if (preferred in connections.available) preferred
        else connections.available.firstOrNull() ?: preferred
    }

    val connections by lazy { ServerConnections(this) }
    val downloader by lazy { RangeDownloader(this) }
    val sync by lazy { DeviceSync(this) }

    val io = Executors.newFixedThreadPool(5)
    val images = Executors.newFixedThreadPool(5)
    val main = Handler(Looper.getMainLooper())
    var openSearch: (() -> Unit)? = null
    var allPicks = false
    var libraryQuery = ""
    var importingFolderName: String? = null
    var cancelFolderImport: (() -> Unit)? = null
    var tab = 0
    @Volatile var generation = 0
    @Volatile var collecting: Item? = null
    val stack = mutableListOf<() -> Unit>()
    lateinit var body: LinearLayout
    var sleepDeadline = 0L
    var player: PlayerScreen? = null
    var party: TelepartySession? = null
    var playlist = listOf<Item>()
    val posters = android.util.LruCache<String, Bitmap>(60)

    private var hasStartedOnce = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.setBackgroundDrawable(Color.BLACK.toDrawable())
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, i ->
            val bars =
                i.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout() or
                        androidx.core.view.WindowInsetsCompat.Type.ime()
                )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        render()
        connections.startOnce()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.dataString ?: return
        sync.openDeepLink(uri)
    }

    fun onOfflineDetected() {
        val active = player
        if (active != null && !active.item.url.startsWith("file:")) {
            closePlayer()
        } else if (player == null) {
            render()
        }
    }

    fun openServerSettings() {
        if (player != null) closePlayer()
        tab = 3
        stack.clear()
        stack.add {
            heading("Media Servers")
            serverSettings()
        }
        render()
    }

    fun openSyncSettings() {
        if (player != null) closePlayer()
        tab = 3
        stack.clear()
        stack.add {
            heading("Sync Devices")
            syncDevicesScreen()
        }
        render()
    }

    fun render() {
        generation++
        connections.onChange = null
        sync.onChange = null
        val root = column().apply { setBackgroundColor(Color.BLACK) }
        body = column().apply { pad(12, 8) }
        val scroll =
            ScrollView(this).apply {
                addView(body)
                var startY = 0f

                setOnTouchListener { view, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN)
                        startY = if (scrollY == 0) e.y else Float.MAX_VALUE
                    if (
                        e.actionMasked == MotionEvent.ACTION_UP &&
                            e.y - startY > dp(72) &&
                            tab == 0 &&
                            stack.isEmpty() &&
                            !connections.offline
                    ) {
                        view.performClick()
                        openSearch?.invoke()
                    }
                    false
                }
            }
        openSearch = null
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        player
            ?.takeIf { it.minimized }
            ?.let {
                root.addView(
                    it.miniBar(),
                    LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        setMargins(dp(10), 0, dp(10), dp(4))
                    },
                )
            }
        val nav =
            row().apply { background = round(panel, 34).apply { setStroke(dp(1), Color.DKGRAY) } }
        listOf("Browse", "Bookmarks", "Library", "Settings").forEachIndexed { i, name ->
            val cell = column().apply { gravity = Gravity.CENTER }
            val color = if (tab == i) blue else Color.WHITE
            if (tab == i) cell.background = round(Color.rgb(49, 49, 53), 30)
            cell.addView(
                ImageView(this).apply {
                    setImageResource(
                        listOf(
                            R.drawable.browse,
                            R.drawable.bookmark,
                            R.drawable.library,
                            R.drawable.gear,
                        )[i]
                    )
                    setColorFilter(color)
                },
                LinearLayout.LayoutParams(dp(28), dp(28)),
            )
            cell.addView(label(name, 11, true, color).apply { gravity = 17 })
            cell.setOnClickListener {
                tab = i
                stack.clear()
                if (i == 0) allPicks = false
                render()
            }
            nav.addView(cell, LinearLayout.LayoutParams(0, dp(58), 1f))
        }
        root.addView(
            nav,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(14), dp(4), dp(14), dp(8))
            },
        )
        setContentView(root)
        stack.lastOrNull()?.invoke()
            ?: when (tab) {
                0 -> browse()
                1 -> collection("Bookmarks", "marks")
                2 -> library()
                else -> settings()
            }
    }

    fun push(screen: () -> Unit) {
        stack.add(screen)
        render()
    }

    override fun onBackPressed() {
        when {
            player?.closePanel() == true -> Unit
            player?.minimized == false -> dismissPlayer()
            stack.isNotEmpty() -> {
                stack.removeAt(stack.lastIndex)
                render()
            }
            tab != 0 -> {
                tab = 0
                render()
            }
            else -> super.onBackPressed()
        }
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (player?.minimized != false) render() else player?.restoreAspect()
    }

    override fun onPictureInPictureModeChanged(pip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(pip, config)
        player?.pictureMode(pip)
    }

    var stopped = false
        private set

    override fun onStart() {
        super.onStart()
        stopped = false
        if (hasStartedOnce) connections.scheduleRefresh()
        hasStartedOnce = true
        sync.setActive(true)
    }

    override fun onStop() {
        stopped = true
        sync.setActive(false)
        player?.let {
            it.save()
            if (!isInPictureInPictureMode && !enabled("backgroundPlay") && it.vlc.isPlaying)
                it.vlc.pause()
        }
        super.onStop()
    }

    override fun onDestroy() {
        collecting = null
        player?.release()
        player = null
        party?.leave()
        connections.shutdown()
        downloader.shutdown()
        sync.shutdown()
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        images.shutdownNow()
        super.onDestroy()
    }

    fun <T> async(task: () -> T, done: (T) -> Unit) {
        val token = generation
        io.execute {
            val result = runCatching(task)
            main.post {
                if (!isDestroyed && token == generation)
                    result.fold(done) { toast(it.message ?: "Unable to load") }
            }
        }
    }

    fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    fun View.pad(x: Int, y: Int) = setPadding(dp(x), dp(y), dp(x), dp(y))

    fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

    fun round(color: Int, r: Int = 18) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(r).toFloat()
        }

    fun label(s: String, size: Int = 16, bold: Boolean = false, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = s
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    fun icon(resource: Int, name: String, action: () -> Unit) =
        ImageView(this).apply {
            setImageResource(resource)
            contentDescription = name
            pad(10, 10)
            setOnClickListener { action() }
        }

    fun button(s: String, action: () -> Unit) =
        label(s, 18, true).apply {
            gravity = 17
            pad(10, 8)
            minHeight = dp(45)
            minWidth = dp(44)
            setOnClickListener { action() }
        }

    fun heading(title: String, vararg actions: View) {
        val bar = row()
        if (stack.isNotEmpty()) bar.addView(button("‹") { onBackPressed() })
        bar.addView(
            label(title, if (stack.isEmpty()) 30 else 17, true).apply {
                pad(4, 10)
                maxLines = 2
            },
            LinearLayout.LayoutParams(0, WRAP, 1f),
        )
        actions.forEach { bar.addView(it) }
        body.addView(bar)
    }

    fun section(s: String) {
        body.addView(label(s, 17, true).apply { pad(4, 15) })
    }

    fun option(name: String, value: String = "›", click: () -> Unit): View {
        val line =
            row().apply {
                pad(17, 19)
                background = round(panel, 12)
                setOnClickListener { click() }
            }
        line.addView(label(name), LinearLayout.LayoutParams(0, WRAP, 1f))
        line.addView(label(value, 15, false, Color.LTGRAY))
        body.addView(line, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(1) })
        return line
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    fun choose(title: String, items: List<String>, action: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, i -> action(i) }
            .show()
    }

    fun input(
        title: String,
        initial: String = "",
        secret: Boolean = false,
        action: (String) -> Unit,
    ) {
        val field =
            EditText(this).apply {
                setSingleLine()
                if (secret) inputType = 129
                setText(initial)
            }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ -> action(field.text.toString().trim()) }
            .show()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (result != RESULT_OK || data == null) return
        when (code) {
            2 -> data.data?.let { player?.subtitle(it) }
            3 -> data.data?.let { promptImportAction(listOf(it), isFolder = true) }
            1 -> {
                val uris = mutableListOf<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
                } else {
                    data.data?.let { uris.add(it) }
                }
                if (uris.isNotEmpty()) promptImportAction(uris, isFolder = false)
            }
        }
    }
}
