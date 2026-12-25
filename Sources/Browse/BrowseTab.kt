package app.flux

import android.graphics.*
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import org.json.*

fun FLUXApp.buildBrowseRoot(): View {
    val activeServer = effectiveServer()
    val showPicks = enabled("showTopPicks")
    val hasSearch = browseSearchOpen && !connections.offline
    val feature =
        if (showPicks && !hasSearch) HomeFeatureStore.movie(this, activeServer, nextLaunch = false)
        else null
    val upcoming =
        if (feature != null) HomeFeatureStore.movie(this, activeServer, nextLaunch = true)
        else null

    val screenHeight = resources.displayMetrics.heightPixels
    val usableHeight = maxOf(dp(420), screenHeight - topInset - bottomInset - dp(70))
    // Matches iOS BrowseTab: hero foreground fills down to Continue Watching / Popular on FLUX
    val heroHeight = maxOf(dp(260), usableHeight - dp(52) - dp(215))
    val backdropHeight = topInset + dp(52) + heroHeight + dp(40)

    val root =
        FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

    // Layer 0: Fixed full-bleed HomeBackdrop extending behind status bar (y = 0)
    val backdropViews =
        if (feature != null) {
            homeBackdrop(feature, upcoming, backdropHeight).also {
                root.addView(it.root, FrameLayout.LayoutParams(MATCH, backdropHeight, Gravity.TOP))
            }
        } else null

    // Layer 1: Pinned Header + Search Header + ScrollView
    val foregroundCol =
        column().apply {
            setPadding(leftInset, topInset, rightInset, 0)
        }

    // Pinned Header: FLUX | Teleparty | Search/Close
    val activeParty = party?.active == true
    val titleView =
        label("FLUX", 22, true, Color.WHITE).apply {
            if (feature != null) setShadowLayer(6f, 0f, 2f, 0xE6000000.toInt())
        }
    val partyBtn =
        FrameLayout(this).apply {
            contentDescription = "Teleparty"
            addView(
                ImageView(this@buildBrowseRoot).apply {
                    setImageResource(R.drawable.people)
                    setColorFilter(if (activeParty) Color.rgb(48, 209, 88) else Color.WHITE)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
            )
            setOnClickListener { teleparty() }
        }
    val searchBtn =
        FrameLayout(this).apply {
            contentDescription = if (hasSearch) "Close search" else "Search"
            addView(
                ImageView(this@buildBrowseRoot).apply {
                    setImageResource(if (hasSearch) R.drawable.ic_xmark else R.drawable.search)
                    setColorFilter(Color.WHITE)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
            )
            setOnClickListener {
                if (connections.offline) {
                    toast("No BDIX connection. Search is unavailable while offline.")
                    return@setOnClickListener
                }
                if (browseSearchOpen) {
                    browseSearchOpen = false
                    browseSearchQuery = ""
                    getSystemService(InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(windowToken, 0)
                    render()
                } else {
                    browseSearchOpen = true
                    render()
                }
            }
            fun applyOfflineState() {
                alpha = if (connections.offline) 0.35f else 1f
            }
            applyOfflineState()
            connections.onChange = { applyOfflineState() }
        }

    val headerRow =
        row().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(partyBtn, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(8) })
            addView(searchBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
    foregroundCol.addView(headerRow, LinearLayout.LayoutParams(MATCH, WRAP))

    // Inline Search Header (matches iOS BrowseTab.searchHeader)
    val searchResultsContainer = column()
    val homeShelvesContainer = column()

    if (hasSearch) {
        val secondary = Color.argb(153, 235, 235, 245)
        val searchBox =
            row().apply {
                background = round(Color.argb(20, 255, 255, 255), 10)
                setPadding(dp(12), dp(9), dp(10), dp(9))
            }
        val field =
            EditText(this).apply {
                setSingleLine()
                background = null
                setPadding(0, 0, 0, 0)
                textSize = 16f
                hint = "Search movies and shows"
                setText(browseSearchQuery)
                setSelection(text.length)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.argb(128, 235, 235, 245))
                imeOptions = EditorInfo.IME_ACTION_SEARCH
            }
        val clearBtn =
            FrameLayout(this).apply {
                visibility = if (browseSearchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                addView(
                    ImageView(this@buildBrowseRoot).apply {
                        setImageResource(R.drawable.ic_xmark_circle_fill)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
                )
                setOnClickListener { field.setText("") }
            }
        searchBox.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.search)
                setColorFilter(secondary)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(8) },
        )
        searchBox.addView(field, LinearLayout.LayoutParams(0, WRAP, 1f))
        searchBox.addView(clearBtn, LinearLayout.LayoutParams(dp(28), dp(28)))
        foregroundCol.addView(
            searchBox,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(16), 0, dp(16), dp(6))
            },
        )

        // Media server dropdown row matching iOS SearchServerPicker:
        // "Media server" (secondary)    Spacer    "Dhaka Flix" (white) + chevron.down (secondary)
        val availableServers = connections.available.ifEmpty { servers.indices.toList() }
        val serverValueLabel = label(servers[effectiveServer()], 15, false, Color.WHITE)
        val serverPickerRow =
            row().apply {
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(44)
                addView(
                    label("Media server", 15, false, secondary),
                    LinearLayout.LayoutParams(0, WRAP, 1f),
                )
                addView(
                    serverValueLabel,
                    LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) },
                )
                addView(
                    ImageView(this@buildBrowseRoot).apply {
                        setImageResource(R.drawable.ic_chevron_down)
                        setColorFilter(secondary)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },
                    LinearLayout.LayoutParams(dp(14), dp(14)),
                )
            }
        foregroundCol.addView(
            serverPickerRow,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(4) },
        )

        var serial = 0
        val screenGen = generation

        fun addSearchCategoryHeader(iconRes: Int, title: String, topDp: Int) {
            val h =
                row().apply {
                    setPadding(dp(16), dp(topDp), dp(16), dp(10))
                    addView(
                        ImageView(this@buildBrowseRoot).apply {
                            setImageResource(iconRes)
                            setColorFilter(Color.WHITE)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(19), dp(19)).apply { rightMargin = dp(8) },
                    )
                    addView(label(title, 16, false, Color.WHITE))
                }
            searchResultsContainer.addView(h, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        fun runBrowseSearch() {
            val q = field.text.toString().trim()
            browseSearchQuery = q
            clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
            val id = ++serial
            searchResultsContainer.removeAllViews()
            if (q.isBlank()) {
                homeShelvesContainer.visibility = View.VISIBLE
                searchResultsContainer.visibility = View.GONE
                return
            }
            homeShelvesContainer.visibility = View.GONE
            searchResultsContainer.visibility = View.VISIBLE
            val loading =
                row().apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(24), dp(16), dp(24))
                    addView(
                        ProgressBar(this@buildBrowseRoot),
                        LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) },
                    )
                    addView(label("Searching ${servers[effectiveServer()]}", 14, false, secondary))
                }
            searchResultsContainer.addView(loading, LinearLayout.LayoutParams(MATCH, WRAP))
            main.postDelayed(
                {
                    if (screenGen == generation && serial == id) {
                        async({ runCatching { search(q, null) } }) { result ->
                            if (serial != id) return@async
                            searchResultsContainer.removeAllViews()
                            val prevBody = body
                            body = searchResultsContainer
                            try {
                                result.fold(
                                    { list ->
                                        if (list.isEmpty()) {
                                            searchResultsContainer.addView(
                                                label("No matching titles", 15, false, secondary)
                                                    .apply {
                                                        gravity = Gravity.CENTER
                                                        setPadding(dp(16), dp(28), dp(16), dp(16))
                                                    },
                                                LinearLayout.LayoutParams(MATCH, WRAP),
                                            )
                                        }
                                        val folders = list.filter { it.kind != "video" }
                                        val videos = list.filter { it.kind == "video" }
                                        if (folders.isNotEmpty()) {
                                            addSearchCategoryHeader(
                                                R.drawable.ic_folder,
                                                "Folders & Series",
                                                topDp = 4,
                                            )
                                            homeGrid(searchResultsContainer, folders, personal = false)
                                        }
                                        if (videos.isNotEmpty()) {
                                            addSearchCategoryHeader(
                                                R.drawable.ic_play_rect,
                                                "Movies & Episodes",
                                                topDp = 12,
                                            )
                                            homeGrid(searchResultsContainer, videos, personal = false)
                                        }
                                    },
                                    {
                                        searchResultsContainer.addView(
                                            label(it.message ?: "Search unavailable", 15, false, secondary)
                                                .apply {
                                                    gravity = Gravity.CENTER
                                                    setPadding(dp(16), dp(24), dp(16), dp(12))
                                                },
                                            LinearLayout.LayoutParams(MATCH, WRAP),
                                        )
                                        body = searchResultsContainer
                                        option("Retry") { runBrowseSearch() }
                                    },
                                )
                            } finally {
                                body = prevBody
                            }
                        }
                    }
                },
                if (q.length < 4) 550L else 300L,
            )
        }

        serverPickerRow.setOnClickListener {
            getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(field.windowToken, 0)
            val currentIdx = availableServers.indexOf(effectiveServer()).coerceAtLeast(0)
            choose(
                title = "Media server",
                items = availableServers.map { servers[it] },
                selectedIndex = currentIdx,
            ) { chosen ->
                val serverIdx = availableServers[chosen]
                put("server", serverIdx.toString())
                serverValueLabel.text = servers[effectiveServer()]
                if (field.text.isBlank()) {
                    render()
                } else {
                    runBrowseSearch()
                }
            }
        }

        field.doAfterTextChanged { runBrowseSearch() }
        field.setOnEditorActionListener { _, _, _ ->
            getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(field.windowToken, 0)
            true
        }
        if (browseSearchQuery.isNotEmpty()) runBrowseSearch()
        field.post {
            field.requestFocus()
            getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // Scrollable content area
    val scrollContent = column()
    var heroForeground: FrameLayout? = null
    if (feature != null) {
        heroForeground =
            homeHeroForeground(feature, upcoming, heroHeight).also {
                scrollContent.addView(it, LinearLayout.LayoutParams(MATCH, WRAP))
            }
    }

    scrollContent.addView(searchResultsContainer, LinearLayout.LayoutParams(MATCH, WRAP))
    scrollContent.addView(homeShelvesContainer, LinearLayout.LayoutParams(MATCH, WRAP))

    // Populate Home Shelves matching iOS BrowseTab.homeSections
    val history = items("history")
    val hasHistory = enabled("showContinueWatching") && history.isNotEmpty()
    if (hasHistory) {
        homeSectionHeading(homeShelvesContainer, "Continue Watching", topDp = 4)
        homeHorizontalStrip(homeShelvesContainer, history.take(20))
    }
    if (showPicks) {
        val list = picks(activeServer)
        if (list.isNotEmpty()) {
            homeSectionHeading(
                homeShelvesContainer,
                "Popular on FLUX",
                topDp = if (hasHistory) 12 else 4,
            )
            homeGrid(
                homeShelvesContainer,
                if (allPicks) list else list.take(6),
                personal = true,
            )
            if (list.size > 6) {
                val pill =
                    row().apply {
                        gravity = Gravity.CENTER
                        background = round(0x245865F2, 20)
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        addView(
                            label(if (allPicks) "Show Less" else "Show More", 12, false, blue).apply {
                                typeface = semibold()
                            }
                        )
                        addView(
                            label(if (allPicks) " ⌃" else " ⌄", 12, false, blue).apply {
                                typeface = semibold()
                            }
                        )
                        setOnClickListener {
                            allPicks = !allPicks
                            render()
                        }
                    }
                val wrap =
                    row().apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(8), 0, dp(4))
                        addView(pill)
                    }
                homeShelvesContainer.addView(wrap, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }
    }

    // Packages section (padded to 16dp horizontal)
    val pkgWrap = column().apply { setPadding(dp(12), 0, dp(12), 0) }
    body = pkgWrap
    packageSection()
    if (pkgWrap.childCount > 0) {
        homeShelvesContainer.addView(pkgWrap, LinearLayout.LayoutParams(MATCH, WRAP))
    }
    body = homeShelvesContainer

    val scroll =
        ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(84) + bottomInset)
            addView(scrollContent, FrameLayout.LayoutParams(MATCH, WRAP))
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                if (backdropViews != null && heroForeground != null && heroHeight > 0) {
                    val progress = (scrollY.toFloat() / heroHeight.toFloat()).coerceIn(0f, 1f)
                    val fade = 1f - (1f - progress) * (1f - progress)
                    val t = ((fade - 0.1f) / 0.9f).coerceIn(0f, 1f)
                    backdropViews.fadeOverlay.alpha = fade
                    backdropViews.topHeaderScrim.alpha = t * t * (3f - 2f * t)
                    heroForeground!!.alpha = maxOf(0f, 1f - progress / 0.64f)
                }
            }
        }
    foregroundCol.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    root.addView(foregroundCol, FrameLayout.LayoutParams(MATCH, MATCH))

    // Layer 2: Floating bottom tab bar over scrolling content (matches iOS Liquid Glass tab bar)
    root.addView(
        buildBottomChrome(),
        FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM),
    )

    return root
}

private fun FLUXApp.homeSectionHeading(parent: LinearLayout, title: String, topDp: Int) {
    parent.addView(
        label(title, 17, true, Color.WHITE).apply {
            setPadding(dp(16), dp(topDp), dp(16), dp(10))
        },
        LinearLayout.LayoutParams(MATCH, WRAP),
    )
}

private fun FLUXApp.homeHorizontalStrip(parent: LinearLayout, data: List<Item>) {
    val cardW = dp(116)
    val cardH = dp(174)
    val gap = dp(12)
    val strip =
        row().apply {
            gravity = Gravity.TOP
            setPadding(dp(16), 0, dp(16), dp(6))
        }
    data.forEachIndexed { idx, item ->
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
        val position = pref("pos:" + item.url).toLongOrNull() ?: 0L
        val length = pref("duration:" + item.url).toLongOrNull() ?: 0L
        if (position > 0 && length > 0) {
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.progress = (position * 1000 / length).toInt()
            bar.progressTintList = android.content.res.ColorStateList.valueOf(blue)
            frame.addView(bar, FrameLayout.LayoutParams(MATCH, dp(4), Gravity.BOTTOM))
        }
        card.addView(frame, LinearLayout.LayoutParams(cardW, cardH))
        card.addView(
            label(item.displayTitle(enabled("mediaTitleNormalization")), 12, false, Color.WHITE)
                .apply {
                    typeface = semibold()
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(dp(2).toFloat(), 1f)
                },
            LinearLayout.LayoutParams(cardW, WRAP).apply { topMargin = dp(7) },
        )
        card.setOnClickListener { open(item, data) }
        card.setOnLongClickListener {
            actions(item)
            true
        }
        strip.addView(
            card,
            LinearLayout.LayoutParams(cardW, WRAP).apply {
                if (idx > 0) leftMargin = gap
            },
        )
    }
    parent.addView(
        HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        },
        LinearLayout.LayoutParams(MATCH, WRAP),
    )
}

private fun FLUXApp.homeGrid(parent: LinearLayout, data: List<Item>, personal: Boolean) {
    val hPad = dp(16)
    val colGap = dp(12)
    val rowGap = dp(14)
    val cardWidth = (resources.displayMetrics.widthPixels - hPad * 2 - colGap * 2) / 3
    val posterHeight = cardWidth * 3 / 2
    val container = column().apply { setPadding(hPad, 0, hPad, dp(6)) }
    data.chunked(3).forEachIndexed { rowIdx, rowItems ->
        val line = row().apply { gravity = Gravity.TOP }
        rowItems.forEachIndexed { colIdx, item ->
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
            card.addView(frame, LinearLayout.LayoutParams(cardWidth, posterHeight))
            card.addView(
                label(
                        if (personal) item.displayTitle(enabled("mediaTitleNormalization"))
                        else item.title.clean(),
                        12,
                        false,
                        Color.WHITE,
                    )
                    .apply {
                        typeface = semibold()
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setLineSpacing(dp(2).toFloat(), 1f)
                    },
                LinearLayout.LayoutParams(cardWidth, WRAP).apply { topMargin = dp(7) },
            )
            card.setOnClickListener { open(item, data) }
            card.setOnLongClickListener {
                actions(item)
                true
            }
            line.addView(
                card,
                LinearLayout.LayoutParams(cardWidth, WRAP).apply {
                    if (colIdx < 2) rightMargin = colGap
                },
            )
        }
        container.addView(
            line,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                if (rowIdx > 0) topMargin = rowGap
            },
        )
    }
    parent.addView(container, LinearLayout.LayoutParams(MATCH, WRAP))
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
                        ellipsize = TextUtils.TruncateAt.END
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
