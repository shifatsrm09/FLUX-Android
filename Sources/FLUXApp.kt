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
val blue = Color.rgb(88, 101, 242)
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
    var browseSearchOpen = false
    var browseSearchQuery = ""
    var topInset = 0
    var bottomInset = 0
    var leftInset = 0
    var rightInset = 0
    var libraryQuery = ""
    var downloadsQuery = ""
    var libraryFolder: String? = null
    var librarySelecting = false
    val librarySelected = mutableSetOf<String>()
    var downloadsSelecting = false
    val downloadsSelected = mutableSetOf<String>()
    var onCameraPermissionResult: ((Boolean) -> Unit)? = null
    var importingFolderName: String? = null
    var cancelFolderImport: (() -> Unit)? = null
    var tab = 0
    @Volatile var generation = 0
    @Volatile var collecting: Item? = null
    val stack = mutableListOf<() -> Unit>()
    lateinit var body: LinearLayout
    private var appShell: FrameLayout? = null
    private var pageHost: FrameLayout? = null
    private var miniHost: LinearLayout? = null
    private var glassTabBar: LiquidGlassTabBar? = null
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
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { _, i ->
            val bars =
                i.getInsetsIgnoringVisibility(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                )
            val changed =
                bars.top != topInset ||
                    bars.bottom != bottomInset ||
                    bars.left != leftInset ||
                    bars.right != rightInset
            topInset = bars.top
            bottomInset = bars.bottom
            leftInset = bars.left
            rightInset = bars.right
            if (changed) {
                val active = player
                if (active == null || active.minimized) render()
                else active.updateSystemBars()
            }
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
        browseSearchOpen = false
        browseSearchQuery = ""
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
        stack.add { serverSettings() }
        render()
    }

    fun openSyncSettings() {
        if (player != null) closePlayer()
        tab = 3
        stack.clear()
        stack.add { syncDevicesScreen() }
        render()
    }

    private fun ensureShell(): FrameLayout {
        appShell?.let { return it }
        val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val mini = column()
        val bar =
            LiquidGlassTabBar(this) { i ->
                tab = i
                stack.clear()
                if (i == 0) {
                    allPicks = false
                    browseSearchOpen = false
                    browseSearchQuery = ""
                }
                if (i != 2) {
                    librarySelecting = false
                    librarySelected.clear()
                }
                render()
            }.apply {
                backdropSource = host
                setActiveTab(tab, animate = false)
            }
        val chrome =
            column().apply {
                clipChildren = false
                clipToPadding = false
                addView(mini, LinearLayout.LayoutParams(MATCH, WRAP))
                addView(
                    bar,
                    LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        setMargins(dp(14), 0, dp(14), bottomInset)
                    },
                )
            }
        val shell =
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                clipChildren = false
                clipToPadding = false
                addView(host, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(chrome, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            }
        pageHost = host
        miniHost = mini
        glassTabBar = bar
        appShell = shell
        return shell
    }

    fun render() {
        generation++
        connections.onChange = null
        sync.onChange = null
        openSearch = null

        val shell = ensureShell()
        val host = pageHost!!
        val mini = miniHost!!
        val bar = glassTabBar!!

        (bar.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = bottomInset
        bar.setActiveTab(tab, animate = true)

        mini.removeAllViews()
        player
            ?.takeIf { it.minimized }
            ?.let {
                mini.addView(
                    it.miniBar(),
                    LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        setMargins(dp(10), 0, dp(10), dp(4))
                    },
                )
            }

        host.removeAllViews()
        if (tab == 0 && stack.isEmpty()) {
            host.addView(buildBrowseRoot(), FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            val pageRoot =
                column().apply {
                    setBackgroundColor(Color.BLACK)
                    setPadding(leftInset, topInset, rightInset, 0)
                }
            body = column().apply { pad(12, 8) }
            val scroll =
                ScrollView(this).apply {
                    clipToPadding = false
                    setPadding(0, 0, 0, dp(88) + bottomInset)
                    addView(body)
                }
            pageRoot.addView(scroll, LinearLayout.LayoutParams(MATCH, MATCH))
            host.addView(pageRoot, FrameLayout.LayoutParams(MATCH, MATCH))
            stack.lastOrNull()?.invoke()
                ?: when (tab) {
                    0 -> Unit
                    1 -> collection("Bookmarks", "marks")
                    2 -> library()
                    else -> settings()
                }
        }
        if (shell.parent == null) {
            setContentView(shell)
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
            tab == 0 && browseSearchOpen -> {
                browseSearchOpen = false
                browseSearchQuery = ""
                render()
            }
            tab == 2 && librarySelecting -> {
                librarySelecting = false
                librarySelected.clear()
                render()
            }
            tab == 2 && libraryFolder != null -> {
                libraryFolder = null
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
        player?.onForeground()
    }

    override fun onStop() {
        stopped = true
        sync.setActive(false)
        player?.let {
            it.save()
            if (!isInPictureInPictureMode) {
                if (!enabled("backgroundPlay") && it.vlc.isPlaying) it.vlc.pause()
                it.onBackground()
            }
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

    fun semibold(): Typeface =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            Typeface.create(Typeface.SANS_SERIF, 600, false)
        else Typeface.create("sans-serif-medium", Typeface.NORMAL)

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

    private fun fluxPopupRowBackground(selected: Boolean): android.graphics.drawable.Drawable {
        val base = if (selected) Color.rgb(37, 37, 37) else Color.TRANSPARENT // #252525 vs transparent
        val pressed = Color.rgb(29, 29, 29) // #1D1D1D
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(pressed))
            addState(intArrayOf(), android.graphics.drawable.ColorDrawable(base))
        }
    }

    private fun fluxPopupRowTextColor(selected: Boolean, destructive: Boolean): android.content.res.ColorStateList {
        val normal =
            when {
                destructive -> Color.rgb(255, 69, 58)
                selected -> Color.WHITE
                else -> Color.rgb(204, 204, 204) // #CCCCCC
            }
        val pressed = if (destructive) Color.rgb(255, 105, 97) else Color.WHITE
        return android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(pressed, normal),
        )
    }

    private fun showFluxDialog(content: View): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val wrapper =
            FrameLayout(this).apply {
                setPadding(dp(24), dp(24), dp(24), dp(24))
                val maxW = minOf(dp(320), resources.displayMetrics.widthPixels - dp(48))
                addView(content, FrameLayout.LayoutParams(maxW, WRAP, Gravity.CENTER))
            }
        dialog.setContentView(wrapper)
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setDimAmount(0.4f) // #66000000 scrim per Agents/design.md
            setLayout(MATCH, WRAP)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
        return dialog
    }

    fun choose(
        title: String,
        items: List<String>,
        subtitle: String? = null,
        selectedIndex: Int = -1,
        action: (Int) -> Unit,
    ) {
        val panelBg = Color.argb(245, 18, 18, 18) // #F5121212 per Agents/design.md
        val box =
            column().apply {
                setBackgroundColor(panelBg)
                setPadding(0, 0, 0, dp(6))
            }
        val header =
            column().apply {
                setPadding(dp(18), dp(18), dp(18), dp(10))
                addView(label(title, 17, true, Color.WHITE).apply { maxLines = 2 })
                if (!subtitle.isNullOrBlank()) {
                    addView(
                        label(subtitle, 13, false, Color.rgb(166, 166, 166)).apply {
                            setLineSpacing(dp(2).toFloat(), 1f)
                        },
                        LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) },
                    )
                }
            }
        box.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

        lateinit var dialog: Dialog
        items.forEachIndexed { i, text ->
            val isSelected = i == selectedIndex
            val isDestructive =
                text.equals("Delete", true) ||
                    text.startsWith("Delete ", true) ||
                    text.startsWith("Remove ", true)
            val itemRow =
                row().apply {
                    background = fluxPopupRowBackground(isSelected)
                    minimumHeight = dp(46)
                    setPadding(dp(18), dp(10), dp(18), dp(10))
                    isClickable = true
                    isFocusable = true
                    addView(
                        TextView(this@FLUXApp).apply {
                            this.text = text
                            textSize = 15f
                            typeface = if (isSelected) semibold() else Typeface.SANS_SERIF
                            setTextColor(fluxPopupRowTextColor(isSelected, isDestructive))
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(0, WRAP, 1f),
                    )
                    if (isSelected) {
                        addView(
                            ImageView(this@FLUXApp).apply {
                                setImageResource(R.drawable.ic_checkmark)
                                setColorFilter(Color.WHITE)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                            },
                            LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(10) },
                        )
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        action(i)
                    }
                }
            box.addView(itemRow, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        dialog = showFluxDialog(box)
    }

    fun input(
        title: String,
        initial: String = "",
        secret: Boolean = false,
        subtitle: String? = null,
        hint: String? = null,
        confirmLabel: String = "OK",
        action: (String) -> Unit,
    ) {
        val panelBg = Color.argb(245, 18, 18, 18) // #F5121212 per Agents/design.md
        val box =
            column().apply {
                setBackgroundColor(panelBg)
                setPadding(0, 0, 0, dp(6))
            }
        val header =
            column().apply {
                setPadding(dp(18), dp(18), dp(18), dp(10))
                addView(label(title, 17, true, Color.WHITE))
                if (!subtitle.isNullOrBlank()) {
                    addView(
                        label(subtitle, 13, false, Color.rgb(166, 166, 166)).apply {
                            setLineSpacing(dp(2).toFloat(), 1f)
                        },
                        LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) },
                    )
                }
            }
        box.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

        val field =
            EditText(this).apply {
                setSingleLine()
                if (secret) inputType = 129
                setText(initial)
                setSelection(text.length)
                if (!hint.isNullOrBlank()) this.hint = hint
                textSize = 15f
                setTextColor(Color.WHITE)
                setHintTextColor(Color.rgb(122, 122, 122))
                setBackgroundColor(Color.rgb(29, 29, 29)) // #1D1D1D flat sharp field
                setPadding(dp(12), dp(11), dp(12), dp(11))
            }
        box.addView(
            field,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(18), dp(2), dp(18), dp(10))
            },
        )

        lateinit var dialog: Dialog
        val confirmRow =
            row().apply {
                background = fluxPopupRowBackground(selected = false)
                minimumHeight = dp(46)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                isClickable = true
                addView(
                    TextView(this@FLUXApp).apply {
                        text = confirmLabel
                        textSize = 15f
                        typeface = semibold()
                        setTextColor(blue)
                    },
                    LinearLayout.LayoutParams(MATCH, WRAP),
                )
                setOnClickListener {
                    val value = field.text.toString().trim()
                    dialog.dismiss()
                    action(value)
                }
            }
        val cancelRow =
            row().apply {
                background = fluxPopupRowBackground(selected = false)
                minimumHeight = dp(46)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                isClickable = true
                addView(
                    TextView(this@FLUXApp).apply {
                        text = "Cancel"
                        textSize = 15f
                        setTextColor(fluxPopupRowTextColor(selected = false, destructive = false))
                    },
                    LinearLayout.LayoutParams(MATCH, WRAP),
                )
                setOnClickListener { dialog.dismiss() }
            }
        box.addView(confirmRow, LinearLayout.LayoutParams(MATCH, WRAP))
        box.addView(cancelRow, LinearLayout.LayoutParams(MATCH, WRAP))

        dialog = showFluxDialog(box)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        field.requestFocus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 42) {
            val granted =
                grantResults.isNotEmpty() &&
                    grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            val cb = onCameraPermissionResult
            onCameraPermissionResult = null
            cb?.invoke(granted)
        }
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
