package app.flux

import android.app.AlertDialog
import android.net.*
import android.os.SystemClock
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
    private var noticeDialog: AlertDialog? = null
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
        refreshRunnable?.let { app.main.removeCallbacks(it) }
        probes.values.forEach { it.cancel(true) }
        probes.clear()
        testing.clear()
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
        onChange?.invoke()
    }

    fun check(serverIndex: Int) {
        if (!testing.add(serverIndex)) return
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
                    onChange?.invoke()
                }
            }
        probes[serverIndex] = future
    }

    fun showOfflineNotice() {
        if (app.isDestroyed || !app.enabled("showBDIXWarning", true)) return
        noticeDialog?.dismiss()
        noticeDialog =
            AlertDialog.Builder(app)
                .setTitle("No BDIX connection")
                .setMessage(
                    "You may be offline or on a network without BDIX access. Streaming and search are disabled. You can still watch downloaded videos."
                )
                .setCancelable(false)
                .setNegativeButton("Ignore") { _, _ ->
                    warning = false
                    dismissNotice()
                }
                .setNeutralButton("Settings") { _, _ ->
                    warning = false
                    dismissNotice()
                    app.openServerSettings()
                }
                .setPositiveButton(if (testing.isEmpty()) "Retry" else "Checking…") { _, _ ->
                    checkAll()
                }
                .show()
    }

    fun dismissNotice() {
        noticeDialog?.dismiss()
        noticeDialog = null
    }

    fun shutdown() {
        dismissNotice()
        refreshRunnable?.let { app.main.removeCallbacks(it) }
        networkCallback?.let { cb ->
            runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        }
        probes.values.forEach { it.cancel(true) }
        probePool.shutdownNow()
    }
}
