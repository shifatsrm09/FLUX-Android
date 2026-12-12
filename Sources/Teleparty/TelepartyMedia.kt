package app.flux

import java.net.URI
import org.json.JSONObject

object TelepartyMedia {
    private fun prefix(host: String): String? {
        if (Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)*circleftp\.net""").matches(host))
            return "circle:node:"
        val labels = host.split('.')
        if (
            labels.size != 4 ||
                labels.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }
        )
            return null
        return when (host.substringBeforeLast('.')) {
            "10.16.100" -> "icc:node:"
            "172.16.50" -> "df:node:"
            "15.1.4" -> "circle:node:"
            else -> null
        }
    }

    fun encode(url: String): String? {
        if (url.toByteArray().size > 2048) return null
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        val type = prefix(u.host?.lowercase() ?: return null) ?: return null
        if (
            u.scheme != "http" ||
                u.userInfo != null ||
                u.query != null ||
                u.fragment != null ||
                u.path.isEmpty() ||
                u.path.endsWith('/') ||
                u.path.any { it.isISOControl() || it == '\\' } ||
                u.path.split('/').any { it == "." || it == ".." } ||
                (u.port !in listOf(-1, 80) && !(type == "circle:node:" && u.port == 5000))
        )
            return null
        if (u.rawAuthority != u.host + (if (u.port == -1) "" else ":${u.port}")) return null
        return type + u.rawAuthority + u.rawPath
    }

    fun node(id: String): String? {
        val url = "http://" + id.substringAfter(":node:", id.removePrefix("bdix:"))
        val canonical = encode(url) ?: return null
        return url.takeIf { canonical == id || id == "bdix:" + canonical.substringAfter(":node:") }
    }
}

fun FLUXApp.decodeMedia(id: String, title: String): Item? {
    if (id.length !in 1..2048) return null
    val name = title.take(300).ifBlank { "Teleparty video" }
    if (id.matches(Regex("icc:play:[0-9]+")))
        return Item(
            name,
            "http://10.16.100.244/player.php?play=" + id.substringAfterLast(':'),
            "icc",
        )
    if (id.matches(Regex("circle:post:[0-9]+")))
        return Item(
            name,
            "http://new.circleftp.net:5000/api/posts/" + id.substringAfterLast(':'),
            "post",
        )
    val url =
        TelepartyMedia.node(id)
            ?: if (':' in id) {
                val path = id.substringAfter(':')
                if (path.startsWith("/") || ':' in android.net.Uri.decode(path)) return null
                val root =
                    org.json.JSONArray(asset("media_library")).rows().find {
                        it.getString("id") == id.substringBefore(':')
                    } ?: return null
                root.getString("url") + path
            } else JSONObject(asset("teleparty_builtin")).optString(id)
    return if (TelepartyMedia.encode(url) != null) Item(name, url) else null
}
