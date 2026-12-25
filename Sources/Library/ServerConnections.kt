package app.flux

import android.app.Dialog
import android.graphics.Color
import android.net.*
import android.os.SystemClock
import android.view.*
import android.widget.*
import androidx.core.graphics.drawable.toDrawable
import java.util.concurrent.Executors
import java.util.concurrent.Future

sealed class ServerResult {
    data class Connected(val ms: Int) : ServerResult()
    data object Unavailable : ServerResult()

    val label: String
        get() =
            when (this) {
                is Connected -> "$ms ms"
                is Unavailable -> "Unavailable"
            }
}

class ServerConnections(private val app: FLUXApp) {
    val results = mutableMapOf<Int, ServerResult>()
    val testing = mutableSetOf<Int>()
    // Commit availability only when the batch finishes. Launch is optimistic.
    var available: List<Int> = servers.indices.toList()
        private set
    var warning: Boolean = false
    val offline: Boolean
        get() = available.isEmpty()

    var onChange: (() -> Unit)? = null

    private val probePool = Executors.newFixedThreadPool(3)
    private val probes = mutableMapOf<Int, Future<*>>()
    private var started = false
    private var receivedInitialNetwork = false
    private var notifyOnFailure = false
    private var refreshRunnable: Runnable? = null
    private var noticeDialog: Dialog? = null
    private var retryButton: TextView? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun startOnce() {
        if (started) return
        started = true
        runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val cb =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = onNetworkChange()
                    override fun onLost(network: Network) = onNetworkChange()
                }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        }
        notifyOnFailure = true
        checkAll()
    }

    private fun onNetworkChange() {
        app.main.post {
            if (!receivedInitialNetwork) {
                receivedInitialNetwork = true
                return@post
            }
            scheduleRefresh()
        }
    }

    fun scheduleRefresh() {
        if (!started || app.isDestroyed) return
        // Keep the last committed availability while the route settles. Results
        // from a request on the previous network must never replace it.
        refreshRunnable?.let { app.main.removeCallbacks(it) }
        probes.values.forEach { it.cancel(true) }
        probes.clear()
        testing.clear()
        updateNoticeState()
        val task = Runnable {
            refreshRunnable = null
            checkAll()
        }
        refreshRunnable = task
        app.main.postDelayed(task, 1500)
    }

    fun checkAll() {
        if (testing.isNotEmpty()) return
        refreshRunnable?.let { app.main.removeCallbacks(it) }
        refreshRunnable = null
        servers.indices.forEach { check(it) }
        updateNoticeState()
        onChange?.invoke()
    }

    fun check(serverIndex: Int) {
        if (!testing.add(serverIndex)) return
        updateNoticeState()
        onChange?.invoke()
        val endpoint = app.serverConnectionUrl(serverIndex)
        val future =
            probePool.submit {
                val res =
                    if (endpoint == null) ServerResult.Unavailable
                    else {
                        val start = SystemClock.elapsedRealtime()
                        runCatching {
                                request(endpoint, timeout = 4000)
                                ServerResult.Connected((SystemClock.elapsedRealtime() - start).toInt())
                            }
                            .getOrDefault(ServerResult.Unavailable)
                    }
                app.main.post {
                    if (app.isDestroyed) return@post
                    if (probes[serverIndex] == null) return@post
                    probes.remove(serverIndex)
                    results[serverIndex] = res
                    testing.remove(serverIndex)
                    if (testing.isEmpty()) {
                        val wasOffline = offline
                        available = servers.indices.filter { results[it] != ServerResult.Unavailable }
                        val showSetting = app.enabled("showBDIXWarning", true)
                        warning = offline && showSetting && (warning || notifyOnFailure)
                        notifyOnFailure = false
                        if (offline && !wasOffline) app.onOfflineDetected()
                        if (warning) showOfflineNotice()
                        else if (!offline) dismissNotice()
                    }
                    updateNoticeState()
                    onChange?.invoke()
                }
            }
        probes[serverIndex] = future
    }

    private fun updateNoticeState() {
        val btn = retryButton ?: return
        val busy = testing.isNotEmpty()
        btn.text = if (busy) "Checking…" else "Retry"
        btn.isEnabled = !busy
        btn.alpha = if (busy) 0.6f else 1f
    }

    /** Matches FLUX-iOS OfflineNotice in ServerConnections.swift. */
    fun showOfflineNotice() {
        if (app.isDestroyed || !app.enabled("showBDIXWarning", true)) return
        if (noticeDialog?.isShowing == true) {
            updateNoticeState()
            return
        }

        val secondary = Color.argb(153, 235, 235, 245) // iOS .secondary
        val card =
            app.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                background =
                    app.round(Color.argb(240, 30, 30, 32), 20).apply {
                        setStroke(app.dp(1), Color.argb(50, 255, 255, 255))
                    }
                setPadding(app.dp(22), app.dp(22), app.dp(22), app.dp(22))
            }

        card.addView(
            app.label("No BDIX connection", 17, true, Color.WHITE).apply {
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(MATCH, WRAP),
        )

        card.addView(
            app.label(
                    "You may be offline or on a network without BDIX access. Streaming and search are disabled. You can still watch downloaded videos.",
                    15,
                    false,
                    secondary,
                )
                .apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(app.dp(2).toFloat(), 1f)
                },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = app.dp(14) },
        )

        val btnRow =
            app.row().apply {
                gravity = Gravity.CENTER
            }
        val ignoreBtn =
            app.label("Ignore", 15, false, Color.WHITE).apply {
                typeface = app.semibold()
                gravity = Gravity.CENTER
                background = app.round(Color.argb(36, 255, 255, 255), 10)
                setPadding(app.dp(18), app.dp(10), app.dp(18), app.dp(10))
                minimumHeight = app.dp(40)
                setOnClickListener {
                    warning = false
                    dismissNotice()
                }
            }
        val retryBtn =
            app.label(if (testing.isEmpty()) "Retry" else "Checking…", 15, false, Color.WHITE).apply {
                typeface = app.semibold()
                gravity = Gravity.CENTER
                background = app.round(blue, 10)
                setPadding(app.dp(18), app.dp(10), app.dp(18), app.dp(10))
                minimumHeight = app.dp(40)
                setOnClickListener {
                    if (testing.isEmpty()) checkAll()
                }
            }
        retryButton = retryBtn

        btnRow.addView(
            ignoreBtn,
            LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = app.dp(12) },
        )
        btnRow.addView(retryBtn, LinearLayout.LayoutParams(WRAP, WRAP))
        card.addView(btnRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = app.dp(14) })

        card.addView(
            app.label("Turn off this message in Settings", 13, false, secondary).apply {
                gravity = Gravity.CENTER
                setPadding(app.dp(8), app.dp(6), app.dp(8), app.dp(2))
                setOnClickListener {
                    warning = false
                    dismissNotice()
                    app.openServerSettings()
                }
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = app.dp(12) },
        )

        val dialog = Dialog(app)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        val wrapper =
            FrameLayout(app).apply {
                setPadding(app.dp(24), app.dp(24), app.dp(24), app.dp(24))
                val maxW = minOf(app.dp(340), app.resources.displayMetrics.widthPixels - app.dp(48))
                addView(card, FrameLayout.LayoutParams(maxW, WRAP, Gravity.CENTER))
            }
        dialog.setContentView(wrapper)
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setDimAmount(0.5f)
            setLayout(MATCH, WRAP)
            setGravity(Gravity.CENTER)
        }
        noticeDialog = dialog
        updateNoticeState()
        dialog.show()
    }

    fun dismissNotice() {
        noticeDialog?.dismiss()
        noticeDialog = null
        retryButton = null
    }

    fun shutdown() {
        dismissNotice()
        refreshRunnable?.let { app.main.removeCallbacks(it) }
        networkCallback?.let { cb ->
            runCatching {
                app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb)
            }
        }
        probes.values.forEach { it.cancel(true) }
        probePool.shutdownNow()
    }
}
