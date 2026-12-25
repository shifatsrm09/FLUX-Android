package app.flux

import androidx.core.net.toUri
import java.net.*
import org.json.*

fun json(vararg fields: Pair<String, Any>) = JSONObject(mapOf(*fields))

fun JSONArray.rows() = List(length()) { getJSONObject(it) }

fun String.encoded() = URLEncoder.encode(this, "UTF-8").replace("+", "%20")

fun String.fileName() = this.toUri().lastPathSegment ?: this

fun String.clean() =
    replace(Regex("""(?i)\.(mp4|mkv|avi|mov|webm|wmv|m4v|ts|mpg|mpeg|flv|m2ts|iso)$"""), "")
        .replace(Regex("[._]+"), " ")
        .substringBefore(" 1080p")
        .substringBefore(" 720p")
        .trim()

data class EpisodeRef(
    val title: String,
    val url: String,
    val season: String = "",
) {
    fun save() = json("title" to title, "url" to url, "season" to season)

    constructor(
        row: JSONObject
    ) : this(
        row.getString("title"),
        row.getString("url"),
        row.optString("season"),
    )
}

data class PosterNode(
    val title: String,
    val url: String,
    val kind: String = "directory",
    val poster: String = "",
) {
    constructor(item: Item) : this(
        title = item.title,
        url = item.artworkSource.ifBlank { item.url },
        kind = item.kind,
        poster = item.poster,
    )

    val item: Item get() = Item(title = title, url = url, kind = kind, poster = poster)

    val id: String get() = url.substringBefore('?').substringBefore('#').trimEnd('/')
}

private val seasonTitleRegex = Regex("""(?i)^\s*(?:season|s)[ ._-]*\d{1,3}\b""")
private val bareEpisodeTitleRegex = Regex("""(?i)^(?:ep(?:isode)?|e)[ ._-]*\d+""")
private val episodicTitleRegex = Regex("""(?i)\b(?:s\d{1,2}\s*e|ep(?:isode)?|e)[ ._-]*\d+""")

data class Item(
    val title: String,
    val url: String,
    val kind: String = "video",
    val poster: String = "",
    val detail: String = "",
    val posterTitle: String = "",
    val episodes: List<EpisodeRef> = emptyList(),
    val artworkSource: String = "",
    val artworkParents: List<PosterNode> = emptyList(),
) {
    fun save(): JSONObject {
        val obj =
            json(
                "title" to title,
                "url" to url,
                "kind" to kind,
                "poster" to poster,
                "detail" to detail,
            )
        if (posterTitle.isNotEmpty()) obj.put("posterTitle", posterTitle)
        if (artworkSource.isNotEmpty()) obj.put("artworkSource", artworkSource)
        if (episodes.isNotEmpty()) obj.put("episodes", JSONArray(episodes.map { it.save() }))
        return obj
    }

    constructor(
        row: JSONObject
    ) : this(
        row.getString("title"),
        row.getString("url"),
        row.optString("kind", "video"),
        row.optString("poster"),
        row.optString("detail"),
        row.optString("posterTitle"),
        row.optJSONArray("episodes")?.rows()?.map(::EpisodeRef).orEmpty(),
        row.optString("artworkSource"),
    )

    /** Matches FLUX-iOS MediaItem.posterParents (PosterFamily.swift). */
    fun posterParents(): List<PosterNode> {
        if (artworkParents.isNotEmpty()) return artworkParents
        val source = artworkSource.ifBlank { url }
        if (kind != "video" && kind != "directory") return emptyList()
        val clean = source.substringBefore('?').substringBefore('#').trimEnd('/')
        val parentUrl = clean.substringBeforeLast('/', "")
        val parentName = parentUrl.substringAfterLast('/').decodedTitle()
        if (parentName.isBlank() || parentUrl.endsWith(":/")) return emptyList()
        fun folder(u: String, n: String) = PosterNode(title = n, url = u, kind = "directory")
        if (seasonTitleRegex.containsMatchIn(parentName)) {
            val grandUrl = parentUrl.substringBeforeLast('/', "")
            val grandName = grandUrl.substringAfterLast('/').decodedTitle()
            return buildList {
                add(folder(parentUrl, parentName))
                if (grandName.isNotBlank() && !grandUrl.endsWith(":/")) {
                    add(folder(grandUrl, grandName))
                }
            }
        }
        if (seasonTitleRegex.containsMatchIn(title) || (kind == "video" && bareEpisodeTitleRegex.containsMatchIn(title))) {
            if (parentName !in listOf("FLUX", "FLUX Downloads", "Downloads", "Imports")) {
                return listOf(folder(parentUrl, parentName))
            }
        }
        return emptyList()
    }

    /** Matches FLUX-iOS MediaItem.withPosterParent(_:) (PosterFamily.swift). */
    fun withPosterParent(parent: Item): Item {
        val episodic = episodicTitleRegex.containsMatchIn(title)
        val allow =
            parent.kind == "post" ||
                parent.kind == "icc" ||
                (parent.kind == "directory" &&
                    (seasonTitleRegex.containsMatchIn(title) ||
                        seasonTitleRegex.containsMatchIn(parent.title) ||
                        (kind == "video" && episodic && parent.detail.isBlank())))
        if (!allow) return this
        val inheritedPosterTitle =
            if (posterTitle.isBlank() && (parent.kind == "post" || parent.kind == "icc")) parent.title
            else posterTitle
        return copy(
            posterTitle = inheritedPosterTitle,
            artworkParents = listOf(PosterNode(parent)) + parent.posterParents(),
        )
    }
}

val servers = listOf("Dhaka Flix", "ICC FTP", "Circle FTP")

fun webUrlOrNull(address: String): String? {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return null
    val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrEmpty() || uri.userInfo != null) return null
    return trimmed
}

fun FLUXApp.asset(name: String) = assets.open("$name.json").bufferedReader().use { it.readText() }

fun FLUXApp.categories(): List<Item> {
    if (effectiveServer() != 0) return emptyList()
    return JSONArray(asset("media_library")).rows().map {
        Item(
            it.getString("name"),
            it.getString("url"),
            "directory",
            detail = it.optString("group"),
        )
    }
}

fun FLUXApp.serverConnectionUrl(index: Int): String? =
    when (index) {
        0 -> runCatching { JSONArray(asset("media_library")).getJSONObject(0).getString("url") }.getOrNull()
        1 -> "http://10.16.100.244/login.php"
        2 -> "http://new.circleftp.net:5000/api/posts?categoryExact=6"
        else -> null
    }

fun String.circle() = replace("://index.circleftp.net/", "://15.1.4.2/", ignoreCase = true)

fun FLUXApp.picks(forServer: Int = effectiveServer()) =
    JSONArray(asset("topPicks")).rows().mapNotNull {
        val field = listOf("url", "altUrl", "circleUrl")[forServer]
        if (it.isNull(field)) null
        else
            Item(
                it.getString("title"),
                it.getString(field).circle(),
                if (forServer == 1) "icc" else "video",
                it.optString("posterUrl"),
            )
    }

fun request(
    url: String,
    body: String? = null,
    key: String = "",
    form: Boolean = false,
    timeout: Int = 20000,
): ByteArray {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = minOf(15000, timeout)
        c.readTimeout = timeout
        if (key.isNotEmpty()) {
            c.instanceFollowRedirects = false
            c.setRequestProperty("Api-Key", key)
            c.setRequestProperty("User-Agent", "FLUX Android v0.1.0")
        }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty(
                "Content-Type",
                if (form) "application/x-www-form-urlencoded" else "application/json",
            )
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
        return c.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16384)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                check(out.size() + n <= 16 * 1024 * 1024) { "Response too large" }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    } finally {
        c.disconnect()
    }
}
