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

data class Item(
    val title: String,
    val url: String,
    val kind: String = "video",
    val poster: String = "",
    val detail: String = "",
) {
    fun save() =
        json("title" to title, "url" to url, "kind" to kind, "poster" to poster, "detail" to detail)

    constructor(
        row: JSONObject
    ) : this(
        row.getString("title"),
        row.getString("url"),
        row.optString("kind", "video"),
        row.optString("poster"),
        row.optString("detail"),
    )
}

val servers = listOf("Dhaka Flix", "ICC FTP", "Circle FTP")

fun FLUXApp.asset(name: String) = assets.open("$name.json").bufferedReader().use { it.readText() }

fun FLUXApp.categories() =
    JSONArray(asset(listOf("media_library", "icc_library", "circle_library")[server])).rows().map {
        Item(
            it.getString("name"),
            it.getString("url"),
            listOf("directory", "icc", "category")[server],
            detail = it.optString("group"),
        )
    }

fun String.circle() = replace("://index.circleftp.net/", "://15.1.4.2/")

fun FLUXApp.picks() =
    JSONArray(asset("topPicks")).rows().mapNotNull {
        val field = listOf("url", "altUrl", "circleUrl")[server]
        if (it.isNull(field)) null
        else
            Item(
                it.getString("title"),
                it.getString(field).circle(),
                if (server == 1) "icc" else "video",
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
