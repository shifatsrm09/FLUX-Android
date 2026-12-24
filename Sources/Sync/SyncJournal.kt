package app.flux

import org.json.JSONArray
import org.json.JSONObject

data class SyncRow(
    val k: String,
    val t: Long,
    val data: String,
    val rev: Long? = null,
) {
    fun toJson(): JSONObject =
        json("k" to k, "t" to t, "data" to data).apply {
            if (rev != null) put("rev", rev)
        }

    companion object {
        fun fromJson(obj: JSONObject) =
            SyncRow(
                k = obj.getString("k"),
                t = obj.getLong("t"),
                data = obj.getString("data"),
                rev = if (obj.has("rev") && !obj.isNull("rev")) obj.getLong("rev") else null,
            )
    }
}

data class SyncMedia(
    val type: String,
    val url: String,
    val title: String? = null,
    val folder: Boolean? = null,
    val providerKind: String? = null,
    val added: Long? = null,
    val played: Long? = null,
    val position: Long? = null,
    val duration: Long? = null,
    val deleted: Boolean? = null,
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("type", type)
        obj.put("url", url)
        title?.let { obj.put("title", it) }
        folder?.let { obj.put("folder", it) }
        providerKind?.let { obj.put("providerKind", it) }
        added?.let { obj.put("added", it) }
        played?.let { obj.put("played", it) }
        position?.let { obj.put("position", it) }
        duration?.let { obj.put("duration", it) }
        deleted?.let { obj.put("deleted", it) }
        return obj
    }

    companion object {
        fun fromJson(obj: JSONObject) =
            SyncMedia(
                type = obj.getString("type"),
                url = obj.getString("url"),
                title = obj.optString("title").takeIf { obj.has("title") && !obj.isNull("title") },
                folder = if (obj.has("folder") && !obj.isNull("folder")) obj.getBoolean("folder") else null,
                providerKind =
                    obj.optString("providerKind").takeIf { obj.has("providerKind") && !obj.isNull("providerKind") },
                added = if (obj.has("added") && !obj.isNull("added")) obj.getLong("added") else null,
                played = if (obj.has("played") && !obj.isNull("played")) obj.getLong("played") else null,
                position = if (obj.has("position") && !obj.isNull("position")) obj.getLong("position") else null,
                duration = if (obj.has("duration") && !obj.isNull("duration")) obj.getLong("duration") else null,
                deleted = if (obj.has("deleted") && !obj.isNull("deleted")) obj.getBoolean("deleted") else null,
            )
    }
}

class SyncJournal(
    var cursor: Long = 0L,
    val pending: MutableMap<String, SyncRow> = mutableMapOf(),
    val versions: MutableMap<String, Long> = mutableMapOf(),
    val history: MutableMap<String, String> = mutableMapOf(),
) {
    fun toJson(): String {
        val pObj = JSONObject()
        for ((k, v) in pending) pObj.put(k, v.toJson())
        val vObj = JSONObject()
        for ((k, v) in versions) vObj.put(k, v)
        val hObj = JSONObject()
        for ((k, v) in history) hObj.put(k, v)
        return json("cursor" to cursor, "pending" to pObj, "versions" to vObj, "history" to hObj).toString()
    }

    fun save(app: FLUXApp, group: SyncLink) {
        val sealed = group.cipher.sealString(toJson(), group.id)
        app.put(STORAGE_KEY, sealed)
    }

    companion object {
        const val STORAGE_KEY = "flux.sync.journal"

        fun load(app: FLUXApp, group: SyncLink): SyncJournal {
            val raw = app.pref(STORAGE_KEY, "")
            if (raw.isBlank()) return SyncJournal()
            return runCatching {
                    val obj = JSONObject(group.cipher.openString(raw, group.id))
                    val j = SyncJournal(cursor = obj.optLong("cursor", 0L))
                    obj.optJSONObject("pending")?.let { p ->
                        val keys = p.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            j.pending[k] = SyncRow.fromJson(p.getJSONObject(k))
                        }
                    }
                    obj.optJSONObject("versions")?.let { v ->
                        val keys = v.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            j.versions[k] = v.getLong(k)
                        }
                    }
                    obj.optJSONObject("history")?.let { h ->
                        val keys = h.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            j.history[k] = h.getString(k)
                        }
                    }
                    j
                }
                .getOrElse { SyncJournal() }
        }
    }
}

private fun androidKindToIos(kind: String): String =
    when (kind) {
        "category" -> "circleCategory"
        "post" -> "circlePost"
        else -> kind
    }

private fun iosKindToAndroid(kind: String?, folder: Boolean?, url: String): String {
    when (kind) {
        "circleCategory" -> return "category"
        "circlePost" -> return "post"
        "icc", "directory", "video" -> return kind
    }
    if (folder == true) return "directory"
    if (url.contains("10.16.100.244") && url.contains(".php")) return "icc"
    if (url.contains("new.circleftp.net") && url.contains("/api/posts/")) return "post"
    return "video"
}

fun DeviceSync.stage(record: SyncMedia, group: SyncLink, initial: Long? = null) {
    if (webUrlOrNull(record.url) == null) return
    val key = group.cipher.recordID(record.type, record.url)
    if (initial != null && journal.versions.containsKey(key)) return
    val time = initial ?: maxOf(System.currentTimeMillis(), (journal.versions[key] ?: 0L) + 1L)
    val sealed = group.cipher.sealString(record.toJson().toString(), "$key:$time")
    if (sealed.length > 18000) throw SyncFailure("invalid")
    journal.versions[key] = time
    journal.pending[key] = SyncRow(k = key, t = time, data = sealed)
    if (record.type == "history") {
        if (record.deleted == true) journal.history.remove(key)
        else journal.history[key] = record.url
    }
}

fun DeviceSync.seed(group: SyncLink) {
    val marks = app.items("marks")
    marks.forEachIndexed { idx, item ->
        val date = (marks.size - idx).toLong()
        bookmark(item, removed = false, initial = date)
    }
    if (app.enabled("saveWatchHistory")) {
        val hist = app.items("history")
        hist.forEachIndexed { idx, item ->
            val date = (hist.size - idx).toLong()
            val pos = app.pref("pos:" + item.url, "0").toLongOrNull() ?: 0L
            val dur = app.pref("duration:" + item.url, "0").toLongOrNull() ?: 0L
            checkpoint(item.url, item.title, pos, dur, finished = false, initial = date)
        }
    }
    runCatching { journal.save(app, group) }.onFailure { status = "Couldn’t save pending changes." }
}

fun DeviceSync.bookmark(item: Item, removed: Boolean, initial: Long? = null) {
    val group = link ?: return
    if (item.url.startsWith("file:")) return
    val record =
        SyncMedia(
            type = "bookmark",
            url = item.url,
            title = item.title,
            folder = item.kind != "video",
            providerKind = androidKindToIos(item.kind),
            added = initial ?: System.currentTimeMillis(),
            deleted = removed,
        )
    queue(record, group, initial)
}

fun DeviceSync.checkpoint(
    sourceUrl: String,
    title: String,
    positionMs: Long,
    durationMs: Long,
    finished: Boolean,
    initial: Long? = null,
) {
    if (!app.enabled("saveWatchHistory")) return
    val group = link ?: return
    if (webUrlOrNull(sourceUrl) == null || durationMs < 0L) return
    val complete = finished || (durationMs > 0 && positionMs >= durationMs)
    val record =
        SyncMedia(
            type = "history",
            url = sourceUrl,
            title = title,
            played = initial ?: System.currentTimeMillis(),
            position = if (complete) 0L else positionMs.coerceAtLeast(0L),
            duration = durationMs.coerceAtLeast(0L),
        )
    queue(record, group, initial)
}

fun DeviceSync.removeHistoryItem(sourceUrl: String) {
    val group = link ?: return
    if (webUrlOrNull(sourceUrl) == null) return
    queue(SyncMedia(type = "history", url = sourceUrl, deleted = true), group, null)
}

private fun DeviceSync.queue(record: SyncMedia, group: SyncLink, initial: Long?) {
    runCatching {
            stage(record, group, initial)
            if (initial == null) {
                journal.save(app, group)
                exchange()
            }
        }
        .onFailure { status = "Couldn’t queue this item for sync." }
}

fun DeviceSync.historyPreferenceChanged(enabled: Boolean) {
    val group = link ?: return
    if (enabled) {
        journal.cursor = 0L
        seed(group)
    } else {
        for (key in journal.history.keys.toList()) {
            if (journal.pending.containsKey(key)) {
                journal.pending.remove(key)
                journal.versions.remove(key)
            }
        }
        runCatching { journal.save(app, group) }
    }
    exchange()
}

fun DeviceSync.clearHistory() {
    val group = link ?: return
    runCatching {
            for (url in journal.history.values.toList()) {
                stage(SyncMedia(type = "history", url = url, deleted = true), group)
            }
            journal.save(app, group)
            exchange()
        }
        .onFailure { status = "Couldn’t sync history removal." }
}

fun DeviceSync.mergeRows(rows: List<SyncRow>, group: SyncLink) {
    if (rows.isEmpty()) return
    val recording = app.enabled("saveWatchHistory")
    val changes = mutableListOf<Pair<SyncRow, SyncMedia>>()
    for (row in rows) {
        if (row.t <= (journal.versions[row.k] ?: 0L)) continue
        val record =
            SyncMedia.fromJson(JSONObject(group.cipher.openString(row.data, "${row.k}:${row.t}")))
        if (record.type != "history" && record.type != "bookmark") throw SyncFailure("invalid")
        if (group.cipher.recordID(record.type, record.url) != row.k) throw SyncFailure("invalid")
        if (webUrlOrNull(record.url) == null) throw SyncFailure("invalid")
        if (record.type == "history" && !recording) continue
        changes.add(row to record)
    }

    for (kind in listOf("bookmark", "history")) {
        val updates = changes.filter { it.second.type == kind }
        if (updates.isEmpty()) continue
        val isHistory = kind == "history"
        val storageKey = if (isHistory) "history" else "marks"
        val list = app.items(storageKey).toMutableList()
        fun identity(item: Item): String {
            val url = if (isHistory) app.pref("source:" + item.url, item.url) else item.url
            return group.cipher.recordID(kind, url)
        }
        val changedKeys = updates.map { it.first.k }.toSet()
        val existing = mutableMapOf<String, Item>()
        val iter = list.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            val key = identity(item)
            if (key in changedKeys) {
                existing[key] = item
                iter.remove()
            }
        }
        for ((row, record) in updates) {
            val deleted = record.deleted == true
            val url = record.url
            if (isHistory) {
                val dur = if (deleted) 0L else (record.duration ?: 0L).coerceAtLeast(0L)
                val pos = if (deleted) 0L else (record.position ?: 0L).coerceAtLeast(0L)
                app.put("pos:$url", pos.toString())
                if (deleted) app.prefs.edit().remove("duration:$url").apply()
                else if (dur > 0) app.put("duration:$url", dur.toString())
                if (deleted) journal.history.remove(row.k) else journal.history[row.k] = url
            }
            val pos = record.position ?: 0L
            val dur = record.duration ?: 0L
            val resumable = pos > 0 && (dur <= 0 || pos < dur)
            if (!deleted && (!isHistory || resumable)) {
                val itemKind =
                    if (isHistory) "video"
                    else iosKindToAndroid(record.providerKind, record.folder, url)
                val item =
                    existing[row.k]
                        ?: Item(title = record.title ?: url.fileName(), url = url, kind = itemKind)
                list.add(0, item)
            }
            journal.versions[row.k] = row.t
            journal.pending.remove(row.k)
        }
        val ranked = list.sortedByDescending { journal.versions[identity(it)] ?: Long.MAX_VALUE }
        app.store(storageKey, if (isHistory) ranked.take(30) else ranked)
    }
    rows.mapNotNull { it.rev }.maxOrNull()?.let { if (it > journal.cursor) journal.cursor = it }
}
