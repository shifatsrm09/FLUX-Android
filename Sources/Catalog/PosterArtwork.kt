package app.flux

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import java.net.URLDecoder
import kotlin.math.abs

private val mediaExtRegex =
    Regex("""(?i)\.(mp4|mkv|avi|mov|webm|wmv|m4v|ts|mpg|mpeg|flv|m2ts|iso)$""")
private val imdbIdRegex = Regex("""(?i)(?<![a-z0-9])tt\d{7,10}(?![a-z0-9])""")
private val seasonFolderRegex = Regex("""(?i)^(?:season|s)[ ._-]*\d+""")
private val episodeRegex = Regex("""(?i)\b(?:s\d{1,2}\s*e\d{1,3}|(?:episode|ep|e)\s*\d{1,3})\b""")
private val suffixRegex =
    Regex(
        """(?i)\b(?:(?:tv[ -]+)?(?:mini[ -]*)?series|season|s\d{1,2}|(?:480|720|1080|2160)p|4k|blu[- ]?ray|web[ -]?(?:rip|dl)|[xh]26[45]|hevc|dual audio)\b.*$"""
    )
private val rangeYearRegex = Regex("""\b(?:19|20)\d{2}(?=\s*[-–—]\s*(?:19|20)\d{2})""")
private val singleYearRegex = Regex("""\b(?:19|20)\d{2}\b""")
private val seriesYearRegex = Regex("""(?i)(?:mini[ -]*)?series[ ,:(]+((?:19|20)\d{2})\b""")

private fun String.decodePercent(): String =
    if ('%' !in this) this
    else runCatching { URLDecoder.decode(replace("+", "%2B"), "UTF-8") }.getOrDefault(this)

private fun String.trimPosterTitle() = trim { it.isWhitespace() || it in "-()[]" }

/**
 * Full port of FLUX-iOS PosterInfo (PosterArtwork.swift):
 * extracts normalized name, year, IMDb ID, episode, series/unknownType, and conflict detection.
 */
class PosterInfo private constructor(
    var name: String,
    var year: String?,
    var imdbID: String?,
    var unknownType: Boolean,
    var conflicting: Boolean,
    val episode: String?,
    var series: Boolean,
) {
    companion object {
        fun key(text: String): String =
            text.lowercase().filter { it.isLetterOrDigit() }

        private fun parseSingle(item: Item): PosterInfo {
            val sourceUrl = item.artworkSource.ifBlank { item.url }
            val local = sourceUrl.startsWith("file:")
            val lastSegment = sourceUrl.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
            val source = if (local && item.kind == "video" && lastSegment.isNotBlank()) lastSegment else item.title
            val identifiers = "$source $lastSegment"
            val imdbID = imdbIdRegex.find(identifiers)?.value?.lowercase()

            var raw =
                source
                    .decodePercent()
                    .replace(mediaExtRegex, "")
                    .replace(Regex("[._]+"), " ")
                    .replace(Regex("""(?i)\bTV[ -]+mini[ -]*series\b"""), "series")

            if (local) {
                raw =
                    raw
                        .replace(
                            Regex("""(?i)^\s*(?:\[[^\]]+]\s*|(?:www\s+)?[\w-]+\s+(?:com|net|org|to|in|cc|xyz|me|io)\s*[-–|:]\s*)+"""),
                            "",
                        )
                        .replace(Regex("""(?i)\s*[-–|]+\s*"""), " ")
                        .replace(
                            Regex("""(?i)\s+(?:\d{3,4}x\d{3,4}|(?:480|576|720|1080|1440|2160|4320)[pi]|4K|HDR10|BDRip|BRRip|DVDRip|HDTV|WEB\s*(?:DL|Rip)|H\s*26[45]|AAC|DTS|10bit|REMUX)\b.*$"""),
                            "",
                        )
                        .replace(Regex("""\s+"""), " ")
                        .replace(Regex("""^\s*\[[^\]]+]\s*"""), "")
                        .replace(Regex("""\s+\(\d{1,2}\)$"""), "")
                        .replace(
                            Regex("""(?i)\bs(\d{1,2})\s*[-:]?\s*(?:episode|ep|e)\s*[:_-]?\s*(\d{1,3})\b"""),
                            "S$1E$2",
                        )
                        .replace(
                            Regex("""(?i)\s+(?:complete|remastered|extended|multi audio|2160p|uhd)\b.*$"""),
                            "",
                        )
            }

            val episode = episodeRegex.find(raw)?.value?.uppercase()
            val parentPath = sourceUrl.substringBefore('?').substringBefore('#').trimEnd('/').substringBeforeLast('/', "")
            val movieFolder = Regex("""(?i)\bmovies?\b""").containsMatchIn(parentPath)
            val seriesFolder = Regex("""(?i)\b(?:series|tv shows|season[ ._-]*\d+)\b""").containsMatchIn(parentPath)
            val series =
                episode != null ||
                    seriesFolder ||
                    Regex("""(?i)\b(?:series|season|s\d{1,2})\b""").containsMatchIn(raw)
            val unknownType = !series && !movieFolder && item.kind != "video"

            val title =
                raw
                    .replace(Regex("""(?i)\b(?:s\d{1,2}\s*e\d{1,3}|(?:episode|ep|e)\s*\d{1,3})\b.*$"""), "")
                    .replace(suffixRegex, "")
            val rangeYear = rangeYearRegex.find(raw)?.value
            val dateMatch = rangeYearRegex.find(title) ?: singleYearRegex.findAll(title).lastOrNull()
            val prefix = dateMatch?.let { title.take(it.range.first).trimPosterTitle() }.orEmpty()
            val seriesYear = seriesYearRegex.find(raw)?.groupValues?.getOrNull(1)
            val premiere = rangeYear ?: seriesYear
            val year = premiere ?: if (prefix.isNotEmpty()) dateMatch?.value else null
            val name =
                (if (prefix.isEmpty()) title else prefix)
                    .replace(Regex("""\[[^\]]*]"""), "")
                    .trimPosterTitle()

            return PosterInfo(
                name = name,
                year = year,
                imdbID = imdbID,
                unknownType = unknownType,
                conflicting = false,
                episode = episode,
                series = series,
            )
        }
    }

    constructor(item: Item) : this(parseSingle(item)) {
        val sourceUrl = item.artworkSource.ifBlank { item.url }
        val parents = item.posterParents()
        if (unknownType) {
            val children = PosterEngine.knownChildren(PosterNode(item))
            if (children.any { Regex("""(?i)\b(?:season[ ._-]*\d+|s\d+e\d+)\b""").containsMatchIn(it.title) }) {
                series = true
                unknownType = false
            }
        }
        val firstParentTitle = parents.firstOrNull()?.title.orEmpty()
        if (seasonFolderRegex.containsMatchIn(firstParentTitle) || item.detail.startsWith("Season ")) {
            series = true
            unknownType = false
        }
        val relatives = parents.map { it.item }.toMutableList()
        if (parents.isEmpty() && item.kind == "video") {
            val folderUrl = sourceUrl.substringBefore('?').substringBefore('#').trimEnd('/').substringBeforeLast('/', "")
            val folderName = folderUrl.substringAfterLast('/').decodePercent()
            if (folderName.isNotBlank() && !folderUrl.endsWith(":/")) {
                relatives.add(Item(folderName, folderUrl, "directory"))
            }
        }
        if (item.posterTitle.isNotBlank()) {
            relatives.add(0, Item(item.posterTitle, sourceUrl, "directory"))
        }
        val ignoredFolders = setOf("documents", "downloads", "movies", "tvshows", "flux", "imports", "viewingcache")
        for (rel in relatives) {
            val other = parseSingle(rel)
            val otherKey = key(other.name)
            if (otherKey.isEmpty() || otherKey in ignoredFolders) continue
            if (
                series &&
                    (parents.isNotEmpty() || rel.title == item.posterTitle) &&
                    (name.isEmpty() || (episode != null && name.all(Char::isDigit)))
            ) {
                name = other.name
            }
            if (otherKey != key(name)) continue
            if (other.series) {
                series = true
                unknownType = false
            }
            if (year != null && other.year != null && year != other.year) conflicting = true
            if (imdbID != null && other.imdbID != null && imdbID != other.imdbID) conflicting = true
            year = year ?: other.year
            imdbID = imdbID ?: other.imdbID
        }
    }

    private constructor(copy: PosterInfo) : this(
        copy.name,
        copy.year,
        copy.imdbID,
        copy.unknownType,
        copy.conflicting,
        copy.episode,
        copy.series,
    )

    fun relatedTo(other: PosterInfo): Boolean {
        if (conflicting || other.conflicting) return false
        if (imdbID != null && other.imdbID != null) return imdbID == other.imdbID
        if (year != null && other.year != null && year != other.year) return false
        if (!(series || unknownType) || !(other.series || other.unknownType)) return false
        val k = key(name)
        return k.isNotEmpty() && k == key(other.name)
    }
}

private val palette =
    listOf(
        0x8A1C2B to 0x16070B,
        0x1F3A6E to 0x070B16,
        0x4B2380 to 0x0C0716,
        0x0E5A57 to 0x041211,
        0x8A4B14 to 0x150B04,
        0x7A1F5C to 0x14060F,
        0x1B5E86 to 0x06111A,
        0x6B6A12 to 0x121105,
        0x2C6B2A to 0x08130A,
        0x8C2A3F to 0x150810,
        0x3A3F9E to 0x0A0B1A,
        0xA0521C to 0x180B04,
    )

/**
 * Exact port of FLUX-iOS PosterArtwork.fallback(_ info:) (Issue #14):
 * Dynamically computes size = min(w * 0.44, h * 0.34, 64dp) just like SwiftUI GeometryReader.
 * - Folder: slate gradient + stacked -9deg rotated rounded cards (1.48*size x size) + outlined folder icon
 * - Video/Episode: deterministic 12-color gradient + 2.2*size halo centered behind frosted icon badge + uppercase capsule pill
 */
fun FLUXApp.fallback(item: Item): FrameLayout {
    val info = PosterInfo(item)
    val folder = item.kind == "directory"
    var hash = 0
    for (ch in item.title) hash = (hash * 31) + ch.code
    val index = (abs(hash.toLong()) % palette.size).toInt()
    val pair = if (folder) 0x383A40 to 0x313338 else palette[index]
    val colors = intArrayOf(pair.first or Color.BLACK, pair.second or Color.BLACK)
    val d = resources.displayMetrics.density
    val fgColor = Color.argb(224, 255, 255, 255) // .white.opacity(0.88)

    val content =
        column().apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

    var backCard: View? = null
    var frontCard: FrameLayout? = null
    var folderIcon: ImageView? = null
    var folderStack: FrameLayout? = null

    var haloView: View? = null
    var iconBadge: FrameLayout? = null
    var videoIcon: ImageView? = null
    var iconHost: FrameLayout? = null
    var pillView: TextView? = null

    if (folder) {
        val stack =
            FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
        backCard =
            View(this).apply {
                background = round(Color.argb(20, 255, 255, 255), 6)
                rotation = -9f
            }
        folderIcon =
            ImageView(this).apply {
                setImageResource(R.drawable.ic_folder)
                setColorFilter(fgColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
        frontCard =
            FrameLayout(this).apply {
                background =
                    round(Color.argb(28, 255, 255, 255), 6).apply {
                        setStroke(maxOf(1, (1f * d).toInt()), Color.argb(48, 255, 255, 255))
                    }
                addView(folderIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }
        stack.addView(backCard, FrameLayout.LayoutParams(dp(64), dp(44), Gravity.CENTER))
        stack.addView(frontCard, FrameLayout.LayoutParams(dp(64), dp(44), Gravity.CENTER))
        folderStack = stack
        content.addView(stack, LinearLayout.LayoutParams(dp(74), dp(54)))
    } else {
        // Host holds both the 2.2*size halo AND the size*size icon badge centered together
        val host =
            FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
        haloView =
            View(this).apply {
                background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(18, 255, 255, 255)) // .white.opacity(0.07)
                    }
            }
        videoIcon =
            ImageView(this).apply {
                setImageResource(if (info.series) R.drawable.tv else R.drawable.ic_film)
                setColorFilter(fgColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
        iconBadge =
            FrameLayout(this).apply {
                addView(videoIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }
        host.addView(haloView, FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER))
        host.addView(iconBadge, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER))
        iconHost = host
        content.addView(host, LinearLayout.LayoutParams(dp(46), dp(46)))

        val pillText = info.episode ?: info.year ?: if (info.series) "EPISODE" else "MOVIE"
        pillView =
            label(pillText, 10, true, fgColor).apply {
                letterSpacing = 0.08f
                maxLines = 1
                setPadding(dp(6), dp(3), dp(6), dp(3))
                background =
                    round(Color.argb(31, 255, 255, 255), 12).apply {
                        setStroke(maxOf(1, (1f * d).toInt()), Color.argb(46, 255, 255, 255))
                    }
            }
        content.addView(pillView, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
    }

    fun applyGeometry(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val sizePx = minOf(w * 0.44f, h * 0.34f, 64f * d).coerceAtLeast(16f * d)
        val sizeInt = sizePx.toInt()
        if (folder) {
            val cardW = (sizePx * 1.48f).toInt()
            val cardH = sizeInt
            val iconPx = (sizePx * 0.44f).toInt()
            backCard?.apply {
                layoutParams = FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER)
                translationY = -sizePx * 0.12f
            }
            frontCard?.layoutParams = FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER)
            folderIcon?.layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
            folderStack?.layoutParams = LinearLayout.LayoutParams(cardW + dp(12), cardH + dp(12))
        } else {
            val haloSize = (sizePx * 2.2f).toInt()
            val iconPx = (sizePx * 0.48f).toInt()
            val cornerPx = sizePx * 0.32f
            haloView?.layoutParams = FrameLayout.LayoutParams(haloSize, haloSize, Gravity.CENTER)
            iconBadge?.apply {
                layoutParams = FrameLayout.LayoutParams(sizeInt, sizeInt, Gravity.CENTER)
                background =
                    GradientDrawable().apply {
                        setColor(Color.argb(26, 255, 255, 255)) // .white.opacity(0.1)
                        cornerRadius = cornerPx
                        setStroke(maxOf(1, (1f * d).toInt()), Color.argb(41, 255, 255, 255))
                    }
            }
            videoIcon?.layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
            iconHost?.layoutParams = LinearLayout.LayoutParams(sizeInt, sizeInt)
            pillView?.apply {
                val sp = minOf(10f, (sizePx / d) * 0.3f).coerceAtLeast(7f)
                textSize = sp
                layoutParams =
                    LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        topMargin = (sizePx * 0.18f).toInt()
                    }
            }
        }
    }

    val root =
        object : FrameLayout(this) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                applyGeometry(w, h)
            }
        }.apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
            clipChildren = true
            clipToPadding = true
        }

    root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
    return root
}
