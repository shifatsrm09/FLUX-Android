package app.flux

import java.util.Locale

internal fun String.decodedTitle(): String =
    if ('%' !in this) this else runCatching {
        java.net.URLDecoder.decode(replace("+", "%2B"), "UTF-8")
    }.getOrDefault(this)

private val releaseTag = Regex(
    """(?i)(?:^|[\s\[(\-])(?:(?:NF|AMZN|DSNP|HMAX|ATVP|HULU)\s+)?(?:\d{3,4}x\d{3,4}|(?:480|576|720|1080|1440|2160|4320)[pi]|[48]k uhd|web[ -]?(?:dl|rip)|blu[ -]?ray|bd(?:rip|remux)|dvd(?:rip|scr)|hdtv|[xh][ -]?26[45]|hevc|av1|hdr10\+?|(?:aac|ddp|dts|ac3)\s*\d\s*[01])(?=$|[\s\])\-])"""
)
private val folderSeason = Regex("""(?i)^(?:season|s)[ ._:-]*(\d{1,2})\b""")
private val combined = Regex("""(?i)^(?:\p{L}|\s*(?:-\s*\d+|[-+&]?\s*(?:s\d+)?e(?:p(?:isode)?)?[ :_-]*\d+))""")
private val separators = Regex("""[._\s]+""")
private val extension = Regex("""(?i)\.(mp4|mkv|avi|mov|webm|wmv|m4v|ts|mpg|mpeg|flv|m2ts|iso)$""")

private fun String.baseName() = take(releaseTag.find(this)?.range?.first ?: length)
    .replace(Regex("""^\[[^]]+]\s*"""), "").trim(' ', '-', '|', ':', '[', '(')

private fun Item.parentPath() = url.substringBefore('?').substringBefore('#').substringBeforeLast('/', "")
private fun Item.folder() = parentPath().substringAfterLast('/').replace("%20", " ")

private fun Item.season(match: MatchResult) =
    match.groupValues[1].toIntOrNull() ?: match.groupValues[3].toIntOrNull()
        ?: listOf(detail, folder()).firstNotNullOfOrNull {
            folderSeason.find(it)?.groupValues?.get(1)?.toIntOrNull()
        }

fun Item.displayTitle(normalize: Boolean): String {
    val raw = title.replace(extension, "")
    if (!normalize) return raw
    val text = raw.decodedTitle().replace(separators, " ").trim()
    val match = episode.find(text)
    if (match == null) {
        if (!releaseTag.containsMatchIn(text) && kind == "video") return raw
        val base = text.baseName()
        if (kind != "video") {
            Regex("""(?i)^(?:season|s)\s*(\d{1,2})$""").matchEntire(base)?.let {
                return "Season " + it.groupValues[1].toInt()
            }
        }
        return base.replace(Regex("""(?i)\s+\((?:TV |Web )?(?:Mini[ -]?)?Series\s+((?:19|20)\d{2})[^)]*\)$"""), " ($1)")
            .replace(Regex("""(?i)(\((?:19|20)\d{2}\))\s+.+$"""), "$1").ifBlank { raw }
    }
    if (combined.containsMatchIn(text.drop(match.range.last + 1))) return raw
    val season = season(match) ?: return raw
    val number = match.groupValues[2].toIntOrNull() ?: match.groupValues[4].toInt()
    val series = text.take(match.range.first).baseName().ifBlank {
        if (!folderSeason.containsMatchIn(folder())) return raw
        parentPath().substringBeforeLast('/').substringAfterLast('/').replace("%20", " ").replace(separators, " ")
    }
    if (series.none(Char::isLetterOrDigit) || series.lowercase() in listOf("downloads", "documents", "flux downloads")) return raw
    val cleanSeries = series.replace(Regex("""(?i)\s+\((?:TV Series\s*)?(?:19|20)\d{2}[^)]*\)$"""), "")
    return cleanSeries + String.format(Locale.ROOT, " · S%02dE%02d", season, number)
}

fun Item.playbackKey(): String {
    val match = episode.find(title.decodedTitle())
    if (match != null && parentPath().isNotBlank()) {
        val season = season(match)
        val name = title.decodedTitle().take(match.range.first).lowercase().filter(Char::isLetterOrDigit)
        if (season != null && (name.isNotBlank() || folderSeason.containsMatchIn(folder())))
            return "season:" + parentPath() + "|" + name + "|" + season
    }
    return "video:" + url
}
