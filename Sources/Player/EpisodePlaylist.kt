package app.flux

import android.net.Uri
import androidx.core.net.toUri

internal val episode =
    Regex(
        """(?i)(?<![\p{L}\d])(?:(?:s(?:eason)?[ ._:-]*(\d{1,2})[ ._:-]*)?e(?:p(?:isode)?)?[ ._:-]*(\d{1,3})|(\d{1,2})x(\d{1,3}))(?!\d)"""
    )

private val seasonFolderRegex =
    Regex("""(?i)(?<![a-z0-9])s(?:eason)?[ ._:-]*\d{1,3}(?![a-z0-9])""")

private val bareEpisodeRegex =
    Regex("""(?i)^\s*(?:e(?:p(?:isode)?)?[ ._:-]*)?\d{1,3}(?!\d)""")

private class Episode(val item: Item) {
    private val decoded = item.title.decodedTitle()
    private val match = episode.find(decoded)

    private fun number(i: Int) = match?.groupValues?.get(i)?.toIntOrNull()

    val season =
        number(1)
            ?: number(3)
            ?: Regex("""(?i)^(?:season|s)[ ._:-]*(\d+)""")
                .find(item.detail)
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
    val index =
        number(2)
            ?: number(4)
            ?: bareEpisodeRegex.find(decoded)?.value?.filter(Char::isDigit)?.toIntOrNull()
    val series =
        match
            ?.let { decoded.take(it.range.first).lowercase().filter(Char::isLetterOrDigit) }
            .orEmpty()
}

fun canonicalEpisodeKey(item: Item, sourceLookup: (String) -> String = { it }): String {
    val raw =
        item.artworkSource.ifBlank {
            if (item.url.startsWith("file:")) sourceLookup(item.url) else item.url
        }
    return raw.circle()
}

fun episodes(
    current: Item,
    all: List<Item>,
    sourceLookup: (String) -> String = { it },
): List<Item> {
    val anchor = Episode(current)
    val currentKey = canonicalEpisodeKey(current, sourceLookup)
    val currentParent = currentKey.substringBeforeLast('/', "")
    val anchorSeason = seasonFolderRegex.find(currentParent.substringAfterLast('/'))?.value
    val bare = bareEpisodeRegex.containsMatchIn(current.title.decodedTitle())

    return (listOf(current) + all)
        .distinctBy { canonicalEpisodeKey(it, sourceLookup) }
        .filter { it.kind == "video" }
        .map(::Episode)
        .filter { candidate ->
            val key = canonicalEpisodeKey(candidate.item, sourceLookup)
            val sameKey = key == currentKey
            val sameDir =
                !currentKey.startsWith("file:") &&
                    currentParent.isNotEmpty() &&
                    key.substringBeforeLast('/', "") == currentParent
            sameKey ||
                (anchor.series.isNotBlank() && candidate.series == anchor.series) ||
                (sameDir && anchorSeason != null) ||
                (sameDir &&
                    anchor.index != null &&
                    candidate.index != null &&
                    (bare ||
                        bareEpisodeRegex.containsMatchIn(candidate.item.title.decodedTitle()) ||
                        (anchor.series.isEmpty() && candidate.series.isEmpty()))) ||
                (anchor.series.isEmpty() &&
                    candidate.series.isEmpty() &&
                    !currentKey.startsWith("file:") &&
                    anchor.season != null &&
                    candidate.season != null &&
                    current.detail.isNotBlank() &&
                    candidate.item.detail.isNotBlank())
        }
        .sortedWith(
            compareBy(
                { it.season ?: 0 },
                { it.index ?: Int.MAX_VALUE },
                { it.item.title.lowercase() },
            )
        )
        .map { it.item }
}

fun FLUXApp.resolveEpisodes(
    current: Item,
    listing: List<Item> = emptyList(),
    offline: Boolean = connections.offline,
    preferLocal: Boolean = party?.active != true,
): List<Item> {
    val sourceOf = { url: String -> pref("source:$url", url) }
    val localCopies = mutableMapOf<String, Item>()
    for (local in items("files")) {
        if (!local.file.exists()) continue
        val src = pref("source:" + local.url, local.url).circle()
        localCopies[src] = local.copy(artworkSource = src)
    }
    val currentKey = canonicalEpisodeKey(current, sourceOf)
    val pool = linkedMapOf<String, Item>()
    pool[currentKey] = current

    // Saved episode references (e.g. from MediaPackage)
    for (ref in current.episodes) {
        val key = ref.url.circle()
        if (key !in pool) {
            pool[key] =
                Item(
                    title = ref.title,
                    url = key,
                    kind = "video",
                    poster = current.poster,
                    detail = ref.season.ifBlank { current.detail },
                    posterTitle = current.posterTitle,
                )
        }
    }

    // Local downloaded copies
    for ((src, local) in localCopies) {
        if (src !in pool) pool[src] = local
    }

    // Live listing (only if it contains the current episode to guard against redirects)
    if (listing.any { it.kind == "video" && canonicalEpisodeKey(it, sourceOf) == currentKey }) {
        for (video in listing) {
            if (video.kind == "video") {
                val key = canonicalEpisodeKey(video, sourceOf)
                pool[key] = video
            }
        }
    }

    val ordered = episodes(current, pool.values.toList(), sourceOf)
    return ordered.mapNotNull { item ->
        val key = canonicalEpisodeKey(item, sourceOf)
        val chosen =
            when {
                key == currentKey -> current
                (preferLocal || offline) && localCopies[key] != null -> localCopies[key]!!
                else -> item
            }
        if (offline && !chosen.url.startsWith("file:") && key != currentKey) null
        else chosen
    }
}

fun parentDirectoryItem(item: Item, sourceLookup: (String) -> String = { it }): Item? {
    val remote = canonicalEpisodeKey(item, sourceLookup)
    if (!remote.startsWith("http://") && !remote.startsWith("https://")) return null
    val uri = runCatching { remote.toUri() }.getOrNull() ?: return null
    val path = uri.path ?: return null
    val slash = path.lastIndexOf('/')
    if (slash <= 0) return null
    val parentUrl = remote.substringBeforeLast('/') + "/"
    val title = Uri.decode(parentUrl.trimEnd('/').substringAfterLast('/'))
    return Item(title.ifBlank { "Folder" }, parentUrl, "directory")
}
