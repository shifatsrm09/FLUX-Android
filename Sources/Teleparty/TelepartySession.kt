package app.flux

import android.os.SystemClock
import java.util.UUID
import org.json.JSONObject

class TelepartySession(val app: FLUXApp, val code: String, val host: Boolean) {
    var status = "Connecting securely…"
    private var member = "FX_" + UUID.randomUUID().toString().replace("-", "").take(12).uppercase()
    private val decoder = TelepartyDecoder()
    private val peers = mutableMapOf<String, Long>()
    val count
        get() = peers.size + 1

    private var leader = ""
    var active = false
        private set

    var shared: Item? = null
        private set

    private var suspended = false

    fun suspendPlayback() {
        suspended = true
    }

    fun sync() {
        suspended = false
        event("syncme")
    }

    private var sequence = 0
    private var frame = 0
    private var revision = 0
    private var ticks = 0
    private var media = ""
    private var currentUrl = ""
    private var offset = 0L
    private var ping = 0L
    private var readiness: Boolean? = null
    private val seen = mutableMapOf<String, MutableSet<Int>>()
    private val now
        get() = SystemClock.elapsedRealtime()

    private val transport =
        TelepartyTransport(
            { msg -> dispatch { receive(msg) } },
            { message -> dispatch { leave(message) } },
        )

    private fun dispatch(block: () -> Unit) {
        app.main.post { if (app.party === this) block() }
    }

    fun connect() {
        app.party = this
        app.toast(status)
        transport.connect(member, TelepartyProtocol.room(code))
    }

    fun leave(message: String = "Left Teleparty") {
        if (active) publish("bye")
        active = false
        app.party = null
        app.player?.vlc?.rate = app.pref("defaultSpeed", "1").toFloat()
        transport.close()
        if (app.player?.minimized == true && !app.isDestroyed) app.closePlayer()
        if (!app.isDestroyed) app.toast(message)
    }

    private fun publish(type: String, name: String = "", data: JSONObject = JSONObject()) {
        val obj = json("v" to 1, "t" to type, "f" to member)
        if (host && type in listOf("hello", "presence")) obj.put("h", 1)
        if (name.isNotEmpty()) obj.put("i", ++sequence).put("e", name).put("d", data)
        runCatching { TelepartyProtocol.frames(obj, (++frame).toString(36)) }
            .onSuccess { frames -> frames.forEach { transport.send(json("Chat" to it)) } }
            .onFailure { app.toast("Teleparty message too large") }
    }

    private fun event(name: String, data: JSONObject = JSONObject()) {
        if (active) publish("event", name, data)
    }

    private fun heartbeat(echo: Double = 0.0) {
        val p =
            json(
                "clientLatencyCalculation" to System.currentTimeMillis() / 1000.0,
                "clientRtt" to 0,
            )
        if (echo > 0) p.put("latencyCalculation", echo)
        transport.send(
            json(
                "State" to
                    json(
                        "ping" to p,
                        "playstate" to json("position" to 0, "paused" to true, "doSeek" to false),
                    )
            )
        )
    }

    private fun tick() {
        if (app.party !== this) return
        heartbeat()
        ticks++
        if (ticks % 10 == 0) publish("presence")
        if (!host && ticks % 3 == 0) clockPing()
        if (!host && ticks % 30 == 0 && app.player != null) event("syncme")
        peers.filterValues { now - it > 32000 }.keys.toList().forEach { remove(it) }
        app.main.postDelayed({ tick() }, 1000)
    }

    private fun remove(sender: String) {
        peers.remove(sender)
        seen.remove(sender)
        if (!host && sender == leader) leave("Host disconnected")
    }

    private fun clockPing() {
        if (!host && active) {
            ping = now
            event("ts", json("q" to ping))
        }
    }

    private fun joined() {
        if (active) return
        active = true
        status = if (host) "Hosting" else "Joined"
        app.put(
            "rooms",
            (listOf(code) + app.pref("rooms").split(",")).distinct().take(3).joinToString(","),
        )
        app.toast("$status • $code")
        publish("presence")
        event("syncme")
        clockPing()
        app.player?.vlc?.rate = 1f
        if (host)
            app.player?.let {
                opened(it.item)
                state()
            }
    }

    private fun receive(msg: JSONObject) {
        msg.optJSONObject("Hello")?.let {
            member = it.optString("username", member)
            publish("hello")
            status = "Finding room members…"
            tick()
            app.main.postDelayed(
                {
                    if (app.party === this && !active) {
                        if (host) joined() else leave("No FLUX host found in this room")
                    }
                },
                if (host) 1200 else 3500,
            )
        }
        msg.optJSONObject("State")?.optJSONObject("ping")?.let {
            if (it.has("latencyCalculation")) heartbeat(it.optDouble("latencyCalculation", 0.0))
        }
        val chat = msg.optJSONObject("Chat") ?: return
        val sender = chat.optString("username")
        if (sender == member) return
        val data = decoder.receive(sender, chat.optString("message")) ?: return
        val type = data.optString("t")
        if (type == "bye") {
            remove(sender)
            return
        }
        if (type !in listOf("event", "hello", "presence")) return
        if (host && !active) {
            leave("Room occupied. Try hosting again.")
            return
        }
        peers[sender] = now
        if (!host && (leader.isEmpty() || data.optInt("h") == 1)) leader = sender
        when (type) {
            "hello" -> {
                seen.remove(sender)
                publish("presence")
                state()
            }
            "presence" -> joined()
            "event" ->
                if (active) {
                    val seq = data.optInt("i")
                    val ids = seen.getOrPut(sender) { linkedSetOf() }
                    if (seq > 0 && !ids.add(seq)) return
                    if (ids.size > 256) ids.remove(ids.first())
                    handle(sender, data.optString("e"), data.optJSONObject("d") ?: JSONObject())
                }
        }
    }

    private fun timeline(t: Long) =
        json("rev" to revision, "t" to t.coerceAtLeast(0), "ht" to now + offset)

    fun opened(item: Item) {
        if (!active) return
        suspended = false
        if (shared?.url == item.url) {
            sync()
            return
        }
        media = TelepartyMedia.encode(item.url).orEmpty()
        shared = item.takeIf { media.isNotEmpty() }
        currentUrl = item.url
        if (media.isEmpty()) {
            app.toast("Choose a media-server stream to share")
            return
        }
        revision++
        event("open", timeline(0).put("id", media).put("n", item.title.take(300)))
    }

    fun control(name: String, t: Long) {
        if (!active || media.isEmpty() || currentUrl != app.player?.item?.url) return
        revision++
        event(name, timeline(t))
    }

    private fun state() {
        val p = app.player ?: return
        if (suspended || media.isEmpty() || currentUrl != p.item.url) return
        event(
            "state",
            timeline(p.vlc.time)
                .put("id", media)
                .put("n", p.item.title.take(300))
                .put("d", p.vlc.length)
                .put("p", if (p.vlc.isPlaying) 1 else 0),
        )
    }

    fun ready(value: Boolean) {
        if (value == readiness || !active) return
        readiness = value
        event("rd", timeline(app.player?.vlc?.time ?: 0).put("s", if (value) "r" else "b"))
    }

    private fun handle(sender: String, name: String, data: JSONObject) {
        if (name == "syncme") {
            state()
            return
        }
        if (name == "ts") {
            val q = data.optLong("q")
            if (host && !data.has("r"))
                event("ts", json("p" to sender, "q" to q, "r" to now, "s" to now))
            else if (
                !host &&
                    sender == leader &&
                    data.optString("p") == member &&
                    q == ping &&
                    now - q in 0..9999
            ) {
                offset = ((data.optLong("r") - q) + (data.optLong("s") - now)) / 2
                ping = 0
            }
            return
        }
        if (name == "lopen") {
            media = ""
            shared = null
            app.player?.vlc?.pause()
            app.toast("Local file sharing is unavailable")
            return
        }
        if (data.has("mid") || name !in listOf("open", "state", "play", "pause", "seek")) return
        val rev = data.optInt("rev", revision + 1)
        val time = data.optLong("t", if (name == "open") 0 else -1)
        if (rev < revision || time !in 0L..604800000L) return
        val id = data.optString("id", media)
        val item =
            if (name == "state" || name == "open")
                app.decodeMedia(id, data.optString("n")) ?: return
            else null
        if (item == null && (media.isEmpty() || currentUrl != app.player?.item?.url)) return
        revision = rev
        val playing =
            when (name) {
                "pause" -> false
                "state" -> data.optInt("p") == 1
                "seek" -> app.player?.vlc?.isPlaying == true
                else -> true
            }
        val stamp =
            if (name == "seek" || (!host && offset == 0L)) now + offset
            else data.optLong("ht", now + offset)
        fun apply(video: Item?) {
            if (app.party !== this || revision != rev) return
            if (suspended && name != "open" && video == null) return
            if (
                video != null &&
                    (name == "open" || id != media || app.player?.item?.url != currentUrl)
            ) {
                shared = video
                if (suspended && name == "state") {
                    media = id
                    currentUrl = video.url
                    return
                }
                suspended = false
                media = id
                currentUrl = video.url
                app.playlist = listOf(video)
                app.play(video, true)
            }
            val player = app.player ?: return
            val t = time + if (playing) (now + offset - stamp).coerceIn(0, 60000) else 0
            if (
                name != "state" ||
                    player.vlc.isPlaying != playing ||
                    kotlin.math.abs(player.vlc.time - t) > 1500
            )
                player.align(t, playing)
        }
        if (item != null && item.kind != "video") {
            app.async({
                app.listing(item).firstOrNull {
                    TelepartyMedia.encode(it.url)
                        ?.startsWith(if (item.kind == "icc") "icc:" else "circle:") == true
                }
            }) {
                if (it != null) apply(it) else event("mismatch", json("s" to "media server"))
            }
        } else if (name == "play" && stamp > now + offset)
            app.main.postDelayed({ apply(null) }, (stamp - now - offset).coerceIn(0, 2000))
        else apply(item)
    }
}
