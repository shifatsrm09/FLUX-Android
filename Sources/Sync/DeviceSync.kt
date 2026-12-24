package app.flux

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class SyncMember(val id: String)

class DeviceSync(val app: FLUXApp) {
    companion object {
        private const val ENDPOINT = "flux-sync.flux-desktop.workers.dev/v1/"
        private val JSON_MEDIA = "application/json".toMediaType()

        fun valid(code: String): Boolean = code.length == 10 && code.all { it in '0'..'9' }
    }

    var link: SyncLink? = null
    var members: List<SyncMember> = emptyList()
    var status: String = ""
    var pairing: Boolean = false
    var code: String = ""
    var comparison: String = ""
    var canApprove: Boolean = false
    var pairStatus: String = ""
    var hosting: Boolean = false
        private set
    var journal = SyncJournal()

    var onChange: (() -> Unit)? = null

    private val client =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    private val worker = Executors.newSingleThreadExecutor()

    private var pairSocket: WebSocket? = null
    private var peerId: String = ""
    private var agreed: Boolean = false
    private var secret: SyncKey? = null
    private var candidate: SyncLink? = null
    private var eventsSocket: WebSocket? = null
    private var retryRunnable: Runnable? = null
    private var delaySeconds: Int = 2
    private var active: Boolean = false
    private var busy: Boolean = false
    private var again: Boolean = false

    init {
        runCatching {
                val saved = SyncLink.load(app)
                if (saved != null) {
                    link = saved
                    journal = SyncJournal.load(app, saved)
                    if (journal.cursor == 0L) seed(saved)
                }
            }
            .onFailure { status = "Unable to load Sync credentials." }
    }

    private fun notifyUI() {
        app.main.post { if (!app.isDestroyed) onChange?.invoke() }
    }

    private fun buildRequest(path: String, group: SyncLink? = null, socket: Boolean = false): Request.Builder {
        val builder = Request.Builder().url((if (socket) "wss://" else "https://") + ENDPOINT + path)
        if (group != null) {
            builder.header("X-Room", group.room)
            builder.header("Authorization", "Bearer " + group.token)
        }
        return builder
    }

    private fun postSync(path: String, group: SyncLink, body: JSONObject): JSONObject {
        val req =
            buildRequest(path, group)
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = if (raw.isNotBlank()) JSONObject(raw) else JSONObject()
            if (obj.optBoolean("revoked", false)) {
                if (link?.id == group.id) disconnect()
                throw SyncFailure("revoked")
            }
            if (resp.code != 200) throw SyncFailure("unavailable")
            return obj
        }
    }

    fun openDeepLink(url: String): Boolean {
        val prefix = "flux://sync/pair?code="
        if (!url.startsWith(prefix)) return false
        val pin = url.removePrefix(prefix)
        if (!valid(pin)) return false
        if (link != null) {
            status = "Already linked. Disconnect before joining a different group."
        } else if (!pairing) {
            start(pin)
        }
        app.openSyncSettings()
        return true
    }

    fun start(input: String? = null) {
        if (pairing) return
        if (input != null && (!valid(input) || link != null)) return
        val pin = input ?: (0 until 10).joinToString("") { kotlin.random.Random.nextInt(10).toString() }
        val token = link?.token ?: randomBytes(32).toSyncHex()
        val group =
            link
                ?: SyncLink(
                    room = ("flux:$token").toByteArray(Charsets.UTF_8).sha256().toSyncHex(),
                    token = token,
                    key = randomBytes(32),
                )
        candidate = group
        hosting = input == null
        pairing = true
        pairStatus = "Connecting…"
        notifyUI()

        val localPriv = X25519.generatePrivateKey()
        val localPub = X25519.publicFromPrivate(localPriv)

        worker.execute {
            try {
                if (hosting && link == null) {
                    postSync("create", group, JSONObject())
                }
                if (!pairing || candidate !== group) return@execute

                val wsReq =
                    buildRequest(if (hosting) "pair/host" else "pair/join", socket = true)
                        .header("X-Room", pin)
                        .header("X-Public", localPub.toSyncHex())
                        .header("X-Device", group.id)
                        .build()

                val ws =
                    client.newWebSocket(
                        wsReq,
                        object : WebSocketListener() {
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                if (pairSocket !== webSocket) return
                                handlePairMessage(webSocket, text, pin, token, group, localPriv, localPub)
                            }

                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                if (pairSocket === webSocket) {
                                    cancel("Pairing ended. Check the code or create a new one.")
                                }
                            }

                            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                                if (pairSocket === webSocket && pairing) {
                                    cancel("Pairing ended. Check the code or create a new one.")
                                }
                            }
                        },
                    )
                pairSocket = ws
            } catch (_: Exception) {
                cancel("Pairing ended. Check the code or create a new one.")
            }
        }
    }

    private fun handlePairMessage(
        socket: WebSocket,
        message: String,
        pin: String,
        token: String,
        group: SyncLink,
        localPriv: ByteArray,
        localPub: ByteArray,
    ) {
        worker.execute {
            try {
                if (pairSocket !== socket) return@execute
                if (hosting && message == "ready") {
                    code = pin
                    pairStatus = "Enter this code on your other device within five minutes."
                    notifyUI()
                } else if (secret != null) {
                    val key = secret!!
                    if (hosting && message == "confirmed" && !agreed) {
                        canApprove = true
                        pairStatus = "The other device confirmed. Check the characters before approving."
                        notifyUI()
                    } else if (hosting && agreed && message == "sent") {
                        cancel()
                        exchange()
                    } else if (!hosting && agreed) {
                        val invite = JSONObject(key.openString(message, pin))
                        val invRoom = invite.getString("room")
                        invRoom.fromSyncHex(32)
                        val invKey = invite.getString("key").fromSyncHex(32)
                        val joined = SyncLink(room = invRoom, token = token, key = invKey)
                        postSync("sync", joined, json("since" to 0, "rows" to JSONArray()))
                        if (pairSocket !== socket) return@execute
                        install(joined)
                        cancel()
                    } else {
                        throw SyncFailure("invalid")
                    }
                } else {
                    val other = JSONObject(message)
                    val otherId = other.getString("id")
                    otherId.fromSyncHex(32)
                    val remotePub = other.getString("pub").fromSyncHex(32)
                    val shared = X25519.sharedSecret(localPriv, remotePub)
                    val ctx =
                        "FLUX/link/v1".toByteArray(Charsets.UTF_8) +
                            shared +
                            pin.toByteArray(Charsets.UTF_8) +
                            (if (hosting) localPub + remotePub else remotePub + localPub) +
                            (if (hosting) group.id + otherId else otherId + group.id).toByteArray(Charsets.UTF_8)
                    val ctxHash = ctx.sha256()
                    peerId = otherId
                    secret = SyncKey(ctxHash)
                    val matchHex = ("compare".toByteArray(Charsets.UTF_8) + ctxHash).sha256().toSyncHex()
                    comparison =
                        listOf(0, 4, 8).joinToString(" ") { matchHex.substring(it, it + 4) }.uppercase()
                    pairStatus =
                        if (hosting) "Compare both screens. Confirm on the joining device first."
                        else "Confirm only if both screens match."
                    canApprove = !hosting
                    notifyUI()
                }
            } catch (_: Exception) {
                if (pairSocket === socket) cancel("Pairing ended. Check the code or create a new one.")
            }
        }
    }

    fun approve() {
        val socket = pairSocket ?: return
        val group = candidate ?: return
        val key = secret ?: return
        if (!canApprove) return
        canApprove = false
        agreed = true
        pairStatus = if (hosting) "Linking…" else "Waiting for approval on the other device…"
        notifyUI()

        worker.execute {
            try {
                if (hosting) {
                    postSync("add", group, json("id" to peerId))
                    if (pairSocket !== socket) return@execute
                    if (link == null) install(group)
                    val invite = json("room" to group.room, "key" to group.key.toSyncHex()).toString()
                    socket.send(key.sealString(invite, code))
                } else {
                    socket.send("confirmed")
                }
            } catch (_: Exception) {
                if (pairSocket === socket) cancel("Couldn’t complete pairing. Try again.")
            }
        }
    }

    fun cancel(reason: String = "") {
        pairSocket?.close(1001, null)
        pairSocket = null
        secret = null
        candidate = null
        agreed = false
        canApprove = false
        peerId = ""
        comparison = ""
        code = ""
        pairing = false
        status = reason
        notifyUI()
    }

    private fun install(group: SyncLink) {
        SyncLink.save(app, group)
        link = group
        journal = SyncJournal()
        seed(group)
        listen()
        exchange()
        notifyUI()
    }

    fun remove(id: String) {
        val group = link ?: return
        worker.execute {
            try {
                val res = postSync("remove", group, json("id" to id))
                if (link?.id != group.id) return@execute
                if (id == group.id) {
                    disconnect()
                } else {
                    members = parseMembers(res.optJSONArray("members"))
                    notifyUI()
                }
            } catch (_: Exception) {
                if (link != null) {
                    status = "Couldn’t remove device. Try again."
                    notifyUI()
                }
            }
        }
    }

    private fun disconnect() {
        SyncLink.erase(app)
        cancel()
        stopListening()
        link = null
        members = emptyList()
        journal = SyncJournal()
        app.prefs.edit().remove(SyncJournal.STORAGE_KEY).apply()
        status = "Disconnected. Local media data was kept."
        notifyUI()
    }

    fun setActive(value: Boolean) {
        active = value
        if (value) listen() else stopListening()
    }

    private fun stopListening() {
        retryRunnable?.let { app.main.removeCallbacks(it) }
        retryRunnable = null
        eventsSocket?.close(1001, null)
        eventsSocket = null
    }

    private fun listen() {
        val group = link ?: return
        if (!active || eventsSocket != null) return
        val ws =
            client.newWebSocket(
                buildRequest("events", group, socket = true).build(),
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (eventsSocket !== webSocket) return
                        if (text == "ready" || text == "changed") {
                            delaySeconds = 2
                            exchange()
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (eventsSocket !== webSocket) return
                        eventsSocket = null
                        exchange()
                        scheduleRetry()
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (eventsSocket !== webSocket) return
                        eventsSocket = null
                        scheduleRetry()
                    }
                },
            )
        eventsSocket = ws
    }

    private fun scheduleRetry() {
        if (!active || link == null) return
        retryRunnable?.let { app.main.removeCallbacks(it) }
        val wait = delaySeconds
        delaySeconds = minOf(60, delaySeconds * 2)
        val task = Runnable {
            retryRunnable = null
            if (eventsSocket == null) listen() else exchange()
        }
        retryRunnable = task
        app.main.postDelayed(task, wait * 1000L)
    }

    fun exchange() {
        val group = link ?: return
        if (busy) {
            again = true
            return
        }
        busy = true
        worker.execute {
            try {
                do {
                    again = false
                    val rows = journal.pending.values.take(25)
                    val payload =
                        json(
                            "since" to journal.cursor,
                            "rows" to JSONArray(rows.map { it.toJson() }),
                        )
                    val res = postSync("sync", group, payload)
                    if (link?.id != group.id) return@execute
                    members = parseMembers(res.optJSONArray("members"))
                    val incoming = res.optJSONArray("rows")?.rows()?.map(SyncRow::fromJson).orEmpty()
                    mergeRows(incoming, group)
                    for (r in rows) {
                        if (journal.pending[r.k]?.t == r.t) journal.pending.remove(r.k)
                    }
                    journal.save(app, group)
                    again = again || res.optBoolean("more", false) || journal.pending.isNotEmpty()
                } while (again)
                status = "Up to date"
                notifyUI()
                app.main.post {
                    if (!app.isDestroyed && app.player == null && (app.tab == 0 || app.tab == 1)) {
                        app.render()
                    }
                }
            } catch (_: Exception) {
                if (link?.id == group.id) {
                    status = "Sync paused. Changes will retry when connected."
                    notifyUI()
                    scheduleRetry()
                }
            } finally {
                busy = false
                if (again) {
                    again = false
                    exchange()
                }
            }
        }
    }

    private fun parseMembers(arr: JSONArray?): List<SyncMember> =
        arr?.rows()?.map { SyncMember(it.getString("id")) }.orEmpty()

    fun shutdown() {
        cancel()
        stopListening()
        worker.shutdownNow()
    }
}
