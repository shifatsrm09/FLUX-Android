package app.flux

import java.net.URL
import java.util.concurrent.Executors
import org.json.*
import org.jsoup.Jsoup

private val video =
    Regex("""(?i).*\.(mp4|mkv|avi|mov|webm|wmv|m4v|ts|mpg|mpeg|flv|m3u8|rmvb|ogv)$""")

private fun Item.child(link: String, folder: Boolean, search: Boolean = false): Item? {
    val base = URL(url)
    val dest = runCatching { URL(base, link.replace(" ", "%20")) }.getOrNull() ?: return null
    if (dest.protocol != base.protocol || dest.authority != base.authority || dest.ref != null)
        return null
    val path = dest.path.trimEnd('/')
    if (!search && path.substringBeforeLast('/') != base.path.trimEnd('/')) return null
    if (!folder && !video.matches(path)) return null
    return Item(dest.toString().fileName(), dest.toString(), if (folder) "directory" else "video")
}

fun Item.h5ai(pattern: String? = null): List<Item> {
    val key = if (pattern == null) "items" else "search"
    val opts = json("href" to URL(url).path)
    if (pattern == null) opts.put("what", 1)
    else opts.put("pattern", pattern).put("ignorecase", true)
    val body = json("action" to "get", key to opts)
    return JSONObject(String(request(url, body.toString()))).getJSONArray(key).rows().mapNotNull {
        child(it.optString("href"), it.isNull("size"), pattern != null)
    }
}

fun FLUXApp.listing(item: Item): List<Item> {
    if (item.url.startsWith("flux-package://")) {
        return mediaPackageListing(item.url) ?: error("Package folder not found")
    }
    return with(item) {
        val token = pref("iccSession")
        val target =
            if (kind == "icc" && token.isNotBlank() && URL(url).host == "10.16.100.244")
                url + (if ('?' in url) "&" else "?") + "session=" + token.encoded()
            else url
        fun html() = Jsoup.parse(String(request(target)), url)
        fun obj() = JSONObject(String(request(target)))
        when (kind) {
                "directory" ->
                    runCatching { h5ai() }
                        .getOrNull()
                        .orEmpty()
                        .ifEmpty {
                            html().select("a[href]").mapNotNull {
                                child(it.attr("href"), it.attr("href").endsWith('/'))
                            }
                        }
                "icc" ->
                    if (url.contains("player.php"))
                        html().select("a[download],source[src]").map {
                            val src = it.absUrl(if (it.tagName() == "a") "href" else "src")
                            Item(src.fileName(), src, poster = poster, posterTitle = title)
                        }
                    else
                        html().select("a[href*=play=] img").map {
                            Item(
                                it.attr("alt"),
                                it.closest("a")!!.absUrl("href"),
                                "icc",
                                it.absUrl("src"),
                            )
                        }
                "category" ->
                    obj().getJSONArray("posts").rows().map {
                        Item(
                            it.getString("title"),
                            url.substringBefore('?') + "/" + it.getInt("id"),
                            "post",
                        )
                    }
                "post" -> {
                    val post = obj()
                    fun link(s: String) = URL(URL(url), s).toString().circle().replace(" ", "%20")
                    val postTitle = post.getString("title")
                    when (val content = post.get("content")) {
                        is JSONArray ->
                            content.rows().flatMap { season ->
                                season
                                    .getJSONArray("episodes")
                                    .rows()
                                    .filter { !it.isNull("link") }
                                    .map {
                                        val src = link(it.getString("link"))
                                        Item(
                                            it.optString("title").ifBlank { src.fileName() },
                                            src,
                                            detail = season.optString("seasonName"),
                                            posterTitle = postTitle,
                                        )
                                    }
                            }
                        else -> listOf(Item(postTitle, link(content.toString())))
                    }
                }
                else -> emptyList()
            }
            .filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
            .distinctBy { it.url }
            .map { it.withPosterParent(item) }
            .also { PosterEngine.registerChildren(it, item) }
            .sortedBy {
                it.title.lowercase().replace(Regex("[0-9]+")) { n -> n.value.padStart(9, '0') }
            }
    }
}

private val searches = Executors.newFixedThreadPool(4)

fun FLUXApp.search(query: String, root: Item?): List<Item> {
    val provider = effectiveServer()
    val key = query.filter(Char::isLetterOrDigit).lowercase()
    if (key.isEmpty()) return emptyList()
    val gap = "[- ._’'():&+–—,!?]*"
    val letters = key.map { it.toString() }
    val fuzzy =
        if (key.length in 5..24 && key.count(Char::isLetter) >= 4)
            key.indices
                .filter { key[it].isLetter() }
                .flatMap { i ->
                    buildList {
                        add(letters.toMutableList().apply { set(i, "[a-z]?") })
                        add(letters.toMutableList().apply { add(i, "[a-z]") })
                        if (i > 0 && key[i - 1].isLetter())
                            add(
                                letters.toMutableList().apply {
                                    java.util.Collections.swap(this, i, i - 1)
                                }
                            )
                    }
                }
                .joinToString("|", "(?:", ")") { it.joinToString(gap) }
        else null
    fun fetch(terms: List<String>): List<Item> {
        val jobs =
            if (provider == 0)
                (root?.let { listOf(it) } ?: categories()).map {
                    searches.submit<List<Item>> { it.h5ai(terms.first()) }
                }
            else
                terms.distinct().map { term ->
                    searches.submit<List<Item>> {
                        if (provider == 2)
                            listing(
                                Item(
                                    term,
                                    "http://new.circleftp.net:5000/api/posts?searchTerm=" +
                                        term.encoded(),
                                    "category",
                                )
                            )
                        else {
                            val base = "http://10.16.100.244/"
                            JSONArray(
                                    String(
                                        request(
                                            base + "command.php",
                                            "cSearch=" + term.encoded(),
                                            form = true,
                                        )
                                    )
                                )
                                .rows()
                                .map {
                                    Item(
                                        it.getString("name"),
                                        base + "player.php?play=" + it.get("id"),
                                        "icc",
                                    )
                                }
                        }
                    }
                }
        val results = jobs.mapNotNull { runCatching { it.get() }.getOrNull() }
        check(results.isNotEmpty()) { "Could not reach ${servers[provider]}" }
        return results.flatten().distinctBy { it.url }.sortedBy { it.title.lowercase() }
    }
    if (provider == 0)
        return fetch(listOf(letters.joinToString(gap))).ifEmpty {
            if (fuzzy != null) fetch(listOf(fuzzy)) else emptyList()
        }
    val hits = fetch(listOf(query, key, query.replace(' ', '-'), key.take(4)))
    fun Item.normal() = title.lowercase().filter(Char::isLetterOrDigit)
    return hits
        .filter { key in it.normal() }
        .ifEmpty {
            if (fuzzy == null) emptyList()
            else {
                val pattern = Regex(fuzzy)
                (hits + fetch(listOf(key.take(3), key.takeLast(4), key.drop(1).take(5))))
                    .distinctBy { it.url }
                    .filter { pattern.containsMatchIn(it.normal()) }
            }
        }
}
