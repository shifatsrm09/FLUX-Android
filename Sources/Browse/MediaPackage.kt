package app.flux

import android.graphics.*
import android.text.TextUtils
import android.view.*
import android.widget.*
import org.json.*

data class PackageEpisode(
    val season: Int,
    val number: Int,
    val dhk: String?,
    val circle: String?,
    val icc: String?,
) {
    val sources: List<String> get() = listOfNotNull(dhk, circle, icc).filter { it.isNotBlank() }
}

data class PackageEntry(
    val id: Int,
    val title: String,
    val date: String,
    val poster: String,
    val season: Int?,
    val series: Boolean,
    val short: Boolean,
    val comingSoon: Boolean,
    val dhkFiles: List<String>,
    val circleFiles: List<String>,
    val iccFiles: List<String>,
    val episodes: List<PackageEpisode>?,
) {
    val sourceGroups: List<List<String>>
        get() {
            if (comingSoon) return emptyList()
            if (episodes != null) return episodes.map { it.sources }
            val lists = listOf(dhkFiles, circleFiles, iccFiles)
            val count = lists.maxOfOrNull { it.size } ?: 0
            if (count == 0) return emptyList()
            val aligned = lists.filter { it.size == count }
            return (0 until count).map { idx -> aligned.map { it[idx] } }
        }

    val available: Boolean
        get() =
            !comingSoon &&
                (!episodes.isNullOrEmpty() ||
                    dhkFiles.isNotEmpty() ||
                    circleFiles.isNotEmpty() ||
                    iccFiles.isNotEmpty())

    val label: String
        get() =
            when {
                season != null -> "$title · Season $season"
                short -> "$title · One-shot"
                else -> title
            }

    val videos: List<Item>
        get() {
            if (episodes != null) {
                return episodes.mapNotNull { ep ->
                    val url = ep.sources.firstOrNull() ?: return@mapNotNull null
                    Item(
                        title = url.fileName(),
                        url = url,
                        kind = "video",
                        poster = poster,
                        detail = "Season ${ep.season}",
                        posterTitle = title,
                    )
                }
            }
            val detail = if (series) "Season ${season ?: 1}" else ""
            return sourceGroups.mapNotNull { it.firstOrNull() }.map { url ->
                Item(
                    title = url.fileName(),
                    url = url,
                    kind = "video",
                    poster = poster,
                    detail = detail,
                    posterTitle = title,
                )
            }
        }

    val singleVideo: Item?
        get() {
            val count = episodes?.size ?: sourceGroups.size
            if (count != 1) return null
            val video = videos.firstOrNull() ?: return null
            return playable(video)
        }

    fun playable(video: Item, queue: List<Item>? = null): Item {
        if (!series) return video
        val refs = (queue ?: videos).map { EpisodeRef(it.title, it.url, it.detail) }
        return video.copy(episodes = refs)
    }
}

data class PackagePhase(
    val title: String,
    val poster: String,
    val entries: List<PackageEntry>,
    val sections: List<PackagePhase>? = null,
) {
    val allEntries: List<PackageEntry>
        get() = entries + sections.orEmpty().flatMap { it.allEntries }
}

data class MediaPackage(
    val title: String,
    val poster: String,
    val phases: List<PackagePhase>,
) {
    val root: Item
        get() =
            Item(
                title = title,
                url = "flux-package://catalog/${title.encoded()}",
                kind = "directory",
                poster = poster,
            )
}

object MediaPackageCatalog {
    @Volatile private var loaded: List<MediaPackage>? = null
    @Volatile private var sourceMap: Map<String, List<String>>? = null
    @Volatile private var listingMap: Map<String, () -> List<Item>>? = null
    private val covers = mutableMapOf<String, Bitmap>()

    fun catalogs(app: FLUXApp): List<MediaPackage> {
        loaded?.let { return it }
        val result = mutableListOf<MediaPackage>()
        runCatching { parsePackage(JSONObject(app.asset("mcu"))) }.getOrNull()?.let { result.add(it) }
        runCatching { parsePackage(JSONObject(app.asset("dcu"))) }
            .getOrNull()
            ?.let { dc ->
                val animation = PackagePhase("Animation", dc.poster, emptyList(), dc.phases)
                val live = runCatching { parsePhase(JSONObject(app.asset("dcu-live"))) }.getOrNull()
                result.add(MediaPackage(dc.title, dc.poster, listOfNotNull(animation, live)))
            }
        loaded = result
        return result
    }

    fun sources(app: FLUXApp): Map<String, List<String>> {
        sourceMap?.let { return it }
        val map = mutableMapOf<String, List<String>>()
        for (pkg in catalogs(app)) {
            for (phase in pkg.phases) {
                for (entry in phase.allEntries) {
                    for (group in entry.sourceGroups) {
                        val first = group.firstOrNull() ?: continue
                        map[first] = group
                    }
                }
            }
        }
        sourceMap = map
        return map
    }

    fun folderNode(title: String, poster: String, parent: Item, key: String? = null): Item =
        Item(
            title = title,
            url = parent.url.trimEnd('/') + "/" + (key ?: title).encoded(),
            kind = "directory",
            poster = poster,
        )

    fun entryFolder(entry: PackageEntry, parent: Item): Item =
        folderNode(entry.label, entry.poster, parent, key = "entry-${entry.id}")

    fun listings(app: FLUXApp): Map<String, () -> List<Item>> {
        listingMap?.let { return it }
        val index = mutableMapOf<String, () -> List<Item>>()
        fun register(phases: List<PackagePhase>, parent: Item) {
            val folders = mutableListOf<Item>()
            for (phase in phases) {
                val node = folderNode(phase.title, phase.poster, parent)
                folders.add(node)
                if (phase.sections != null) {
                    register(phase.sections, node)
                    continue
                }
                val titles = mutableListOf<Item>()
                for (entry in phase.entries) {
                    if (!entry.available) continue
                    val single = entry.singleVideo
                    if (single != null) {
                        titles.add(single)
                        continue
                    }
                    val series = entryFolder(entry, node)
                    titles.add(series)
                    val seasons = entry.episodes?.map { it.season }?.distinct()?.sorted().orEmpty()
                    if (seasons.size > 1) {
                        val children =
                            seasons.map { num ->
                                val season = folderNode("Season $num", entry.poster, series)
                                index[season.url] = { entry.videos.filter { it.detail == season.title } }
                                season
                            }
                        index[series.url] = { children }
                    } else {
                        index[series.url] = { entry.videos }
                    }
                }
                index[node.url] = { titles }
            }
            index[parent.url] = { folders }
        }
        for (pkg in catalogs(app)) register(pkg.phases, pkg.root)
        listingMap = index
        return index
    }

    fun cover(app: FLUXApp, title: String): Bitmap? {
        covers[title]?.let { return it }
        val file =
            when (title) {
                "MCU" -> "marvel_vertical.jpg"
                "DCU" -> "DCEU_vertical.jpg"
                else -> return null
            }
        val bmp =
            runCatching { app.assets.open(file).use { BitmapFactory.decodeStream(it) } }.getOrNull()
        if (bmp != null) covers[title] = bmp
        return bmp
    }

    private fun parsePackage(obj: JSONObject): MediaPackage =
        MediaPackage(
            title = obj.getString("title"),
            poster = obj.getString("poster"),
            phases = obj.getJSONArray("phases").rows().map(::parsePhase),
        )

    private fun parsePhase(obj: JSONObject): PackagePhase =
        PackagePhase(
            title = obj.getString("title"),
            poster = obj.getString("poster"),
            entries = obj.optJSONArray("entries")?.rows()?.map(::parseEntry).orEmpty(),
            sections = obj.optJSONArray("sections")?.rows()?.map(::parsePhase),
        )

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else List(length()) { getString(it).circle() }

    private fun parseEntry(obj: JSONObject): PackageEntry {
        val eps =
            obj.optJSONArray("episodes")?.rows()?.map { ep ->
                PackageEpisode(
                    season = ep.getInt("season"),
                    number = ep.getInt("number"),
                    dhk = ep.optString("dhk").takeIf { it.isNotBlank() && it != "null" }?.circle(),
                    circle = ep.optString("circle").takeIf { it.isNotBlank() && it != "null" }?.circle(),
                    icc = ep.optString("icc").takeIf { it.isNotBlank() && it != "null" }?.circle(),
                )
            }
        return PackageEntry(
            id = obj.getInt("id"),
            title = obj.getString("title"),
            date = obj.optString("date"),
            poster = obj.optString("poster"),
            season = if (obj.has("season") && !obj.isNull("season")) obj.getInt("season") else null,
            series = obj.optBoolean("series", false),
            short = obj.optBoolean("short", false),
            comingSoon = obj.optBoolean("comingSoon", false),
            dhkFiles = obj.optJSONArray("dhkFiles").strings(),
            circleFiles = obj.optJSONArray("circleFiles").strings(),
            iccFiles = obj.optJSONArray("iccFiles").strings(),
            episodes = eps,
        )
    }
}

fun FLUXApp.mediaPackageListing(url: String): List<Item>? =
    MediaPackageCatalog.listings(this)[url]?.invoke()

fun FLUXApp.packageSection() {
    val catalogs = MediaPackageCatalog.catalogs(this)
    if (catalogs.isEmpty()) return
    section("Package")
    val width = (resources.displayMetrics.widthPixels - dp(24)) / 3
    var line = row().apply { gravity = Gravity.TOP }
    body.addView(line)
    catalogs.forEachIndexed { i, pkg ->
        if (i > 0 && i % 3 == 0) {
            line = row().apply { gravity = Gravity.TOP }
            body.addView(line)
        }
        val card = column()
        val frame =
            FrameLayout(this).apply {
                background = round(panel, 0)
                clipToOutline = true
            }
        val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val cover = MediaPackageCatalog.cover(this, pkg.title)
        if (cover != null) {
            art.setImageBitmap(cover)
            frame.addView(art)
        } else {
            val root = pkg.root
            frame.addView(fallback(root))
            frame.addView(art)
            poster(root, art)
        }
        card.addView(frame, LinearLayout.LayoutParams(MATCH, (width - dp(8)) * 3 / 2))
        card.addView(
            label(pkg.title, 13, true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                pad(0, 6)
            }
        )
        card.setOnClickListener { push { openPackageGroups(pkg.root, pkg.phases) } }
        card.setOnLongClickListener {
            actions(pkg.root)
            true
        }
        line.addView(
            card,
            LinearLayout.LayoutParams(width - dp(8), WRAP).apply {
                setMargins(dp(4), 0, dp(4), dp(8))
            },
        )
    }
}

private fun FLUXApp.openPackageGroups(parent: Item, phases: List<PackagePhase>) {
    heading(parent.title)
    val width = (resources.displayMetrics.widthPixels - dp(24)) / 3
    var line = row().apply { gravity = Gravity.TOP }
    phases.forEachIndexed { i, phase ->
        if (i % 3 == 0) {
            line = row().apply { gravity = Gravity.TOP }
            body.addView(line)
        }
        val node = MediaPackageCatalog.folderNode(phase.title, phase.poster, parent)
        val card = packagePosterCard(node, width)
        card.setOnClickListener {
            if (phase.sections != null) push { openPackageGroups(node, phase.sections) }
            else push { openPackageTitles(phase, node) }
        }
        card.setOnLongClickListener {
            actions(node)
            true
        }
        line.addView(
            card,
            LinearLayout.LayoutParams(width - dp(8), WRAP).apply {
                setMargins(dp(4), 0, dp(4), dp(8))
            },
        )
    }
}

private fun FLUXApp.openPackageTitles(phase: PackagePhase, parent: Item) {
    heading(phase.title)
    val width = (resources.displayMetrics.widthPixels - dp(24)) / 3
    var line = row().apply { gravity = Gravity.TOP }
    phase.entries.forEachIndexed { i, entry ->
        if (i % 3 == 0) {
            line = row().apply { gravity = Gravity.TOP }
            body.addView(line)
        }
        val card = column()
        val displayItem = Item(entry.title, entry.poster, "directory", entry.poster)
        val frame =
            FrameLayout(this).apply {
                background = round(panel, 0)
                clipToOutline = true
            }
        frame.addView(fallback(displayItem))
        val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(art)
        poster(displayItem, art)
        val badge =
            label(entry.id.toString(), 11, true, Color.WHITE).apply {
                typeface = Typeface.MONOSPACE
                background = round(0xBF000000.toInt(), 4)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
        frame.addView(
            badge,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(5), dp(5), 0, 0)
            },
        )
        card.addView(frame, LinearLayout.LayoutParams(MATCH, (width - dp(8)) * 3 / 2))
        card.addView(
            label(entry.title, 13, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, dp(2))
            }
        )
        when {
            entry.season != null -> card.addView(label("Season ${entry.season}", 11, true))
            entry.short -> card.addView(label("One-shot", 11, true))
        }
        if (entry.date.isNotBlank()) {
            card.addView(label(entry.date, 11, false, Color.LTGRAY))
        }
        if (entry.comingSoon && entry.date != "Coming Soon") {
            card.addView(label("Coming Soon", 11, true, Color.LTGRAY))
        } else if (!entry.available && !entry.comingSoon) {
            card.addView(label("Unavailable", 11, true, Color.LTGRAY))
        }

        if (entry.available) {
            val single = entry.singleVideo
            if (single != null) {
                card.setOnClickListener { open(single) }
                card.setOnLongClickListener {
                    actions(single)
                    true
                }
            } else {
                val node = MediaPackageCatalog.entryFolder(entry, parent)
                card.setOnClickListener { push { openPackageSeries(entry, node) } }
                card.setOnLongClickListener {
                    actions(node)
                    true
                }
            }
        }
        line.addView(
            card,
            LinearLayout.LayoutParams(width - dp(8), WRAP).apply {
                setMargins(dp(4), 0, dp(4), dp(10))
            },
        )
    }
}

private fun FLUXApp.openPackageSeries(entry: PackageEntry, parent: Item) {
    val videos = entry.videos
    val seasons = entry.episodes?.map { it.season }?.distinct()?.sorted().orEmpty()
    if (seasons.size > 1) {
        heading(entry.title)
        val width = (resources.displayMetrics.widthPixels - dp(24)) / 3
        var line = row().apply { gravity = Gravity.TOP }
        seasons.forEachIndexed { i, num ->
            if (i % 3 == 0) {
                line = row().apply { gravity = Gravity.TOP }
                body.addView(line)
            }
            val title = "Season $num"
            val node = MediaPackageCatalog.folderNode(title, entry.poster, parent)
            val card = packagePosterCard(node, width)
            card.setOnClickListener {
                push {
                    openPackageEpisodes(entry, title, videos.filter { it.detail == title })
                }
            }
            card.setOnLongClickListener {
                actions(node)
                true
            }
            line.addView(
                card,
                LinearLayout.LayoutParams(width - dp(8), WRAP).apply {
                    setMargins(dp(4), 0, dp(4), dp(8))
                },
            )
        }
    } else {
        openPackageEpisodes(entry, entry.label, videos)
    }
}

private fun FLUXApp.openPackageEpisodes(entry: PackageEntry, title: String, videos: List<Item>) {
    heading(title)
    val prepared = videos.map { entry.playable(it, videos) }
    grid(prepared, personal = true)
}

private fun FLUXApp.packagePosterCard(item: Item, width: Int): LinearLayout {
    val card = column()
    val frame =
        FrameLayout(this).apply {
            background = round(panel, 0)
            clipToOutline = true
        }
    frame.addView(fallback(item))
    val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    frame.addView(art)
    poster(item, art)
    card.addView(frame, LinearLayout.LayoutParams(MATCH, (width - dp(8)) * 3 / 2))
    card.addView(
        label(item.title, 13, true).apply {
            maxLines = 2
            minLines = 2
            ellipsize = TextUtils.TruncateAt.END
            pad(0, 6)
        }
    )
    return card
}
