package app.flux

import android.graphics.*
import android.view.*
import android.widget.*
import org.json.*

fun FLUXApp.browse() {
    val activeParty = party?.active == true
    val searchBtn =
        icon(R.drawable.search, "Search") {
                if (!connections.offline) openSearch?.invoke()
            }
            .apply { alpha = if (connections.offline) 0.35f else 1f }
    heading(
        "FLUX",
        icon(R.drawable.people, "Teleparty") { teleparty() }
            .apply { if (activeParty) setColorFilter(Color.GREEN) },
        searchBtn,
    )
    val home = body
    val header = column()
    home.addView(header)
    val content = column()
    home.addView(content)
    body = content
    openSearch = { if (!connections.offline) showSearch(header, content) }

    val activeServer = effectiveServer()
    val showPicks = enabled("showTopPicks")
    if (showPicks) {
        val feature = HomeFeatureStore.movie(this, activeServer, nextLaunch = false)
        val upcoming = HomeFeatureStore.movie(this, activeServer, nextLaunch = true)
        if (feature != null) {
            val heroHeight = maxOf(dp(260), (resources.displayMetrics.heightPixels * 0.56f).toInt())
            content.addView(
                homeHero(feature, upcoming, heroHeight),
                LinearLayout.LayoutParams(MATCH, heroHeight).apply {
                    setMargins(-dp(12), -dp(8), -dp(12), dp(8))
                },
            )
        }
    }

    val history = items("history")
    if (enabled("showContinueWatching") && history.isNotEmpty()) {
        section("Continue Watching")
        grid(history.take(20), true)
    }
    if (showPicks) {
        val list = picks(activeServer)
        if (list.isNotEmpty()) {
            section("Popular on FLUX")
            grid(if (allPicks) list else list.take(6), personal = true)
            if (list.size > 6) {
                val pill =
                    button(if (allPicks) "Show Less ⌃" else "Show More ⌄") {
                            allPicks = !allPicks
                            render()
                        }
                        .apply {
                            setTextColor(blue)
                            textSize = 13f
                            background = round(0x245065FF, 20)
                            setPadding(dp(14), dp(6), dp(14), dp(6))
                            minHeight = dp(34)
                        }
                val wrap =
                    row().apply {
                        gravity = Gravity.CENTER
                        pad(0, 6)
                        addView(pill)
                    }
                body.addView(wrap)
            }
        }
    }
    packageSection()
}

fun FLUXApp.find(root: Item? = null) {
    if (connections.offline) {
        toast("No BDIX connection")
        return
    }
    input("Search ${root?.title ?: servers[effectiveServer()]}") { q ->
        if (q.isNotBlank()) results(q) { search(q, root) }
    }
}

fun FLUXApp.open(item: Item, list: List<Item> = listOf(item)) {
    if (item.kind == "video") {
        if (!item.url.startsWith("file:") && connections.offline) {
            toast("No BDIX connection")
            return
        }
        val pool =
            if (item.episodes.isNotEmpty())
                item.episodes.map {
                    Item(
                        it.title,
                        it.url,
                        "video",
                        item.poster,
                        it.season,
                        item.posterTitle,
                    )
                }
            else list
        playlist = episodes(item, pool)
        play(item)
    } else results(item.title, item) { listing(item) }
}

fun FLUXApp.results(title: String, parent: Item? = null, load: () -> List<Item>) {
    var cached: List<Item>? = null
    push {
        heading(title, button("⌕") { find(parent?.takeIf { it.kind == "directory" }) })
        fun show(data: List<Item>) {
            cached = data
            if (data.isEmpty()) section("No results")
            val folders = data.filter { it.kind != "video" }
            if (folders.isNotEmpty()) {
                section("Folders")
                grid(folders)
            }
            data
                .filter { it.kind == "video" }
                .groupBy { it.detail }
                .forEach { (name, videos) ->
                    section(name.ifBlank { "Movies & Episodes" })
                    grid(videos)
                }
        }
        cached?.let(::show)
            ?: run {
                val spinner = ProgressBar(this)
                body.addView(spinner)
                async({ runCatching(load) }) { result ->
                    body.removeView(spinner)
                    result.fold(
                        { data ->
                            if (
                                parent?.kind in listOf("icc", "post") &&
                                    data.singleOrNull()?.kind == "video"
                            ) {
                                stack.removeAt(stack.lastIndex)
                                open(data.first())
                            } else show(data)
                        },
                        {
                            section(it.message ?: "Unable to load")
                            option("Retry") { render() }
                        },
                    )
                }
            }
    }
}

fun FLUXApp.grid(data: List<Item>, horizontal: Boolean = false, personal: Boolean = horizontal) {
    val container = body
    val width = (resources.displayMetrics.widthPixels - dp(24)) / 3
    val strip = row()
    if (horizontal) container.addView(HorizontalScrollView(this).apply { addView(strip) })
    fun page(start: Int) {
        var line = strip
        data.drop(start).take(48).forEachIndexed { i, item ->
            if (!horizontal && i % 3 == 0) {
                line = row().apply { gravity = Gravity.TOP }
                container.addView(line)
            }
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
            if (horizontal) {
                val position = pref("pos:" + item.url).toLongOrNull() ?: 0L
                val length = pref("duration:" + item.url).toLongOrNull() ?: 0L
                if (position > 0 && length > 0) {
                    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
                    bar.max = 1000
                    bar.progress = (position * 1000 / length).toInt()
                    bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
                    frame.addView(bar, FrameLayout.LayoutParams(MATCH, dp(6), Gravity.BOTTOM))
                }
            }
            card.addView(frame, LinearLayout.LayoutParams(MATCH, (width - dp(8)) * 3 / 2))
            card.addView(
                label(
                        if (personal) item.displayTitle(enabled("mediaTitleNormalization"))
                        else item.title.clean(),
                        13,
                        true,
                    )
                    .apply {
                        maxLines = 2
                        minLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        pad(0, 6)
                    }
            )
            card.setOnClickListener { open(item, data) }
            card.setOnLongClickListener {
                actions(item)
                true
            }
            line.addView(
                card,
                LinearLayout.LayoutParams(width - dp(8), WRAP).apply {
                    setMargins(dp(4), 0, dp(4), dp(6))
                },
            )
        }
        if (start + 48 < data.size) {
            val more = button("Show More") {}
            more.setOnClickListener {
                container.removeView(more)
                page(start + 48)
            }
            container.addView(more)
        }
    }
    page(0)
}
