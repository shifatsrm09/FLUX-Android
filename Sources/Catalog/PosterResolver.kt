package app.flux

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.ImageView
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

sealed class PosterDecision {
    data class Matched(val url: String) : PosterDecision()
    data object Ambiguous : PosterDecision()
}

private val metahubImdbRegex = Regex("""^tt[0-9]{7,10}$""")
private val localImageExts = listOf("jpg", "jpeg", "png", "webp")

/**
 * Full port of FLUX-iOS PosterResolver + PosterIndex + imdbArtwork + localCover + importedPoster.
 */
object PosterEngine {
    private val decisionCache = ConcurrentHashMap<String, PosterDecision>()
    private val directIndex = ConcurrentHashMap<String, String>()
    private val descendantIndex = ConcurrentHashMap<String, String>()
    private val childrenIndex = ConcurrentHashMap<String, List<PosterNode>>()
    @Volatile private var indexLoaded = false
    @Volatile private var catalogPosters: Map<String, String>? = null

    fun registerChildren(items: List<Item>, parent: Item) {
        val parentId = PosterNode(parent).id
        val related = items.filter { it.artworkParents.firstOrNull()?.id == parentId }
        if (related.isEmpty()) return
        if (childrenIndex.size >= 256) {
            childrenIndex.keys.firstOrNull()?.let { childrenIndex.remove(it) }
        }
        childrenIndex[parentId] =
            (related.filter { it.poster.isNotBlank() } + related.filter { it.poster.isBlank() })
                .take(3)
                .map(::PosterNode)
    }

    fun knownChildren(node: PosterNode): List<PosterNode> = childrenIndex[node.id].orEmpty()

    private fun bundledPosters(app: FLUXApp): Map<String, String> {
        catalogPosters?.let { return it }
        val map = mutableMapOf<String, String>()
        for (s in servers.indices) {
            for (pick in app.picks(s)) {
                if (pick.poster.isNotBlank()) map[pick.url.circle()] = pick.poster
            }
        }
        catalogPosters = map
        return map
    }

    private fun indexFile(app: FLUXApp): File = File(app.cacheDir, "poster-links-v2.json")
    private fun libraryPosterDir(app: FLUXApp): File =
        File(app.cacheDir, "LibraryPosters").apply { mkdirs() }

    private fun ensureIndexLoaded(app: FLUXApp) {
        if (indexLoaded) return
        synchronized(this) {
            if (indexLoaded) return
            indexLoaded = true
            runCatching {
                val f = indexFile(app)
                if (!f.isFile) return@runCatching
                val obj = JSONObject(f.readText())
                val now = System.currentTimeMillis()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val entry = obj.optJSONObject(k) ?: continue
                    val updated = entry.optLong("updated", 0L)
                    if (now - updated > 7L * 86_400_000L) continue
                    entry.optString("direct").takeIf { it.isNotBlank() }?.let { directIndex[k] = it }
                    entry.optString("descendant").takeIf { it.isNotBlank() }?.let { descendantIndex[k] = it }
                }
            }
        }
    }

    private fun saveIndex(app: FLUXApp) {
        runCatching {
            val now = System.currentTimeMillis()
            val out = JSONObject()
            val allKeys = (directIndex.keys + descendantIndex.keys).take(1024)
            for (k in allKeys) {
                val entry = JSONObject()
                directIndex[k]?.let { entry.put("direct", it) }
                descendantIndex[k]?.let { entry.put("descendant", it) }
                entry.put("updated", now)
                out.put(k, entry)
            }
            indexFile(app).writeText(out.toString())
        }
    }

    private fun normalizeNodeId(url: String): String =
        url.substringBefore('?').substringBefore('#').trimEnd('/')

    private fun remember(app: FLUXApp, imageUrl: String, item: Item) {
        val node = PosterNode(item)
        if (node.id.isBlank()) return
        val info = PosterInfo(item)
        val relatedParents = item.posterParents().filter { info.relatedTo(PosterInfo(it.item)) }
        val changed =
            directIndex[node.id] != imageUrl ||
                relatedParents.any { !descendantIndex.containsKey(it.id) }
        if (!changed) return
        directIndex[node.id] = imageUrl
        for (parent in relatedParents) {
            if (!descendantIndex.containsKey(parent.id)) {
                descendantIndex[parent.id] = imageUrl
            }
        }
        saveIndex(app)
    }

    private fun decodeThumbnail(bytes: ByteArray, maxPixelSize: Int = 720): Bitmap? {
        val opts =
            BitmapFactory.Options().apply {
                inSampleSize = 1
                inJustDecodeBounds = true
            }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > maxPixelSize) {
            opts.inSampleSize *= 2
        }
        opts.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Port of FLUX-iOS imdbArtwork(_ id:):
     * MetaHub can serve unrelated or broken artwork for a valid IMDb ID.
     * Resolve via IMDb suggestion API -> m.media-amazon.com and cache on disk.
     */
    fun imdbArtwork(app: FLUXApp, id: String): Bitmap? {
        val dir = libraryPosterDir(app)
        val file = File(dir, "imdb-$id.jpg")
        if (file.isFile) {
            runCatching { decodeThumbnail(file.readBytes()) }.getOrNull()?.let { return it }
        }
        return runCatching {
                val apiUrl = "https://v3.sg.media-imdb.com/suggestion/t/$id.json"
                val obj = JSONObject(String(request(apiUrl, timeout = 8000)))
                val results = obj.optJSONArray("d") ?: return@runCatching null
                var imageUrl: String? = null
                for (i in 0 until results.length()) {
                    val rec = results.optJSONObject(i) ?: continue
                    if (rec.optString("id") == id) {
                        imageUrl = rec.optJSONObject("i")?.optString("imageUrl")
                        break
                    }
                }
                val rawAddr = imageUrl?.takeIf { it.isNotBlank() } ?: return@runCatching null
                val sized = rawAddr.replace("._V1_.jpg", "._V1_QL85_UX500_.jpg")
                val parsed = URL(sized)
                if (parsed.protocol != "https" || parsed.host != "m.media-amazon.com") {
                    return@runCatching null
                }
                val bytes = request(sized, timeout = 12000)
                val bmp = decodeThumbnail(bytes) ?: return@runCatching null
                runCatching { file.writeBytes(bytes) }
                bmp
            }
            .getOrNull()
    }

    private fun localCover(app: FLUXApp, item: Item): Bitmap? {
        if (!item.url.startsWith("file:")) return null
        val path = runCatching { Uri.parse(item.url).path }.getOrNull() ?: return null
        val f = File(path)
        val dir = if (item.kind == "directory") f else f.parentFile ?: return null
        val stems = mutableListOf<File>()
        if (item.kind == "video") {
            val baseName = f.nameWithoutExtension
            stems.add(File(dir, baseName))
        }
        for (name in listOf("poster", "cover", "folder")) {
            stems.add(File(dir, name))
        }
        for (stem in stems) {
            for (ext in localImageExts) {
                val candidate = File(stem.parentFile, "${stem.name}.$ext")
                if (candidate.isFile) {
                    runCatching { decodeThumbnail(candidate.readBytes()) }.getOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    private fun loadPosterUrl(app: FLUXApp, url: String, imported: Boolean): Bitmap? {
        val cacheKey = (if (imported) "library:" else "") + url
        app.posters.get(cacheKey)?.let { return it }

        // Intercept images.metahub.space/poster/... and resolve via IMDb suggestion API
        val parsed = runCatching { URL(url) }.getOrNull()
        if (parsed != null && parsed.host == "images.metahub.space" && parsed.path.startsWith("/poster/")) {
            val id = parsed.path.split('/').firstOrNull { metahubImdbRegex.matches(it) }
            if (id != null) {
                val imdbKey = "imdb-art:$id"
                app.posters.get(imdbKey)?.let { return it }
                return imdbArtwork(app, id)?.also { app.posters.put(imdbKey, it) }
            }
            return null
        }

        if (imported) {
            val file = File(libraryPosterDir(app), sha256Hex(url) + ".jpg")
            if (file.isFile) {
                runCatching { decodeThumbnail(file.readBytes()) }
                    .getOrNull()
                    ?.let {
                        app.posters.put(cacheKey, it)
                        return it
                    }
            }
            val bytes = runCatching { request(url, timeout = 15000) }.getOrNull() ?: return null
            val bmp = decodeThumbnail(bytes) ?: return null
            runCatching { file.writeBytes(bytes) }
            app.posters.put(cacheKey, bmp)
            return bmp
        }

        val bytes = runCatching { request(url, timeout = 15000) }.getOrNull() ?: return null
        return decodeThumbnail(bytes)?.also { app.posters.put(cacheKey, it) }
    }

    private fun posterDecision(app: FLUXApp, info: PosterInfo): PosterDecision? {
        if (!app.enabled("posterLookup")) return null
        if (info.conflicting) return PosterDecision.Ambiguous
        info.imdbID?.let { id ->
            return PosterDecision.Matched("https://images.metahub.space/poster/medium/$id/img")
        }
        val key = PosterInfo.key(info.name)
        if (key.isEmpty()) return null
        val typeTag = if (info.unknownType) "unknown" else if (info.series) "series" else "movie"
        val cacheKey = "$typeTag:$key:${info.year.orEmpty()}"
        decisionCache[cacheKey]?.let { return it }

        val types =
            if (info.unknownType) listOf("series", "movie")
            else listOf(if (info.series) "series" else "movie")
        val identities = mutableSetOf<String>()
        var matchedUrl: String? = null
        var incomplete = false

        for (type in types) {
            val api = "https://v3-cinemeta.strem.io/catalog/$type/top/search=${info.name.encoded()}.json"
            val metas =
                runCatching { JSONObject(String(request(api, timeout = 10000))).optJSONArray("metas") }
                    .getOrNull()
            if (metas == null) {
                incomplete = true
                continue
            }
            for (i in 0 until metas.length()) {
                val meta = metas.optJSONObject(i) ?: continue
                val title = meta.optString("name")
                if (PosterInfo.key(title) != key) continue
                val metaType = meta.optString("type", type)
                if (metaType != type) continue
                val release = meta.optString("releaseInfo")
                if (info.year != null && !release.startsWith(info.year!!)) continue
                val address = meta.optString("poster").takeIf { it.isNotBlank() }
                val id =
                    meta.optString("imdb_id").takeIf { it.isNotBlank() }
                        ?: meta.optString("id").takeIf { it.isNotBlank() }
                        ?: address
                if (id == null) {
                    decisionCache[cacheKey] = PosterDecision.Ambiguous
                    return PosterDecision.Ambiguous
                }
                identities.add(id)
                if (identities.size > 1) {
                    decisionCache[cacheKey] = PosterDecision.Ambiguous
                    return PosterDecision.Ambiguous
                }
                if (address != null && webUrlOrNull(address) != null) {
                    val parsed = runCatching { URL(address) }.getOrNull()
                    if (
                        parsed?.host == "images.metahub.space" &&
                            id.startsWith("tt") &&
                            !parsed.path.split('/').contains(id)
                    ) {
                        continue
                    }
                    matchedUrl = address
                }
            }
        }
        if (incomplete && info.unknownType) return null
        val result = matchedUrl?.let { PosterDecision.Matched(it) } ?: return null
        decisionCache[cacheKey] = result
        return result
    }

    fun resolve(app: FLUXApp, rawItem: Item): Bitmap? {
        ensureIndexLoaded(app)
        // Attach original remote URL for downloaded local files (matches OfflineLibrary artworkSource)
        val savedSource =
            if (rawItem.artworkSource.isBlank() && rawItem.url.startsWith("file:"))
                app.pref("source:" + rawItem.url)
            else ""
        val item = if (savedSource.isNotBlank()) rawItem.copy(artworkSource = savedSource) else rawItem
        val effectiveSource = item.artworkSource.ifBlank { item.url }
        val imported = effectiveSource.startsWith("file:")
        if (imported) {
            localCover(app, item)?.let { return it }
        }
        val info = PosterInfo(item)
        val tried = mutableSetOf<String>()
        fun fetch(url: String?): Bitmap? {
            if (url.isNullOrBlank() || !tried.add(url)) return null
            return loadPosterUrl(app, url, imported)
        }

        // 1. Direct provider/catalog poster URL attached to item or bundled catalog
        val directUrl =
            item.poster.ifBlank {
                bundledPosters(app)[effectiveSource.circle()] ?: bundledPosters(app)[effectiveSource].orEmpty()
            }
        if (directUrl.isNotBlank()) {
            fetch(directUrl)?.let { bmp ->
                remember(app, directUrl, item)
                return bmp
            }
        }

        // 2. Online lookup via IMDb / Cinemeta with strict ambiguity checking
        if (app.enabled("posterLookup") && !info.conflicting) {
            when (val decision = posterDecision(app, info)) {
                is PosterDecision.Ambiguous -> return null
                is PosterDecision.Matched -> {
                    fetch(decision.url)?.let { bmp ->
                        remember(app, decision.url, item)
                        return bmp
                    }
                    return null
                }
                null -> Unit
            }
        }

        // 3. Persistent index & family borrowing (own -> related parents -> descendant -> related children)
        val node = PosterNode(item)
        fetch(directIndex[node.id])?.let { return it }
        for (parent in item.posterParents()) {
            if (!info.relatedTo(PosterInfo(parent.item))) continue
            fetch(parent.poster)?.let { return it }
            fetch(directIndex[parent.id])?.let { return it }
        }
        fetch(descendantIndex[node.id])?.let { return it }
        for (child in knownChildren(node).take(3)) {
            if (!info.relatedTo(PosterInfo(child.item))) continue
            fetch(child.poster)?.let { return it }
            fetch(directIndex[child.id])?.let { return it }
        }
        return null
    }
}

fun FLUXApp.poster(item: Item, view: ImageView) {
    val fastKey =
        if (item.poster.isNotBlank()) {
            if (item.url.startsWith("file:")) "library:${item.poster}" else item.poster
        } else null
    if (fastKey != null) {
        posters.get(fastKey)?.let {
            view.setImageBitmap(it)
            return
        }
    }
    val token = generation
    images.execute {
        if (token != generation) return@execute
        runCatching {
                val bitmap = PosterEngine.resolve(this, item) ?: return@execute
                main.post { if (token == generation) view.setImageBitmap(bitmap) }
            }
            .onFailure {
                android.util.Log.w(
                    "FLUX",
                    "Artwork unavailable: ${it.javaClass.simpleName} ${it.cause?.javaClass?.simpleName}",
                )
            }
    }
}
