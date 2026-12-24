package app.flux

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.LruCache
import android.view.*
import android.widget.*
import java.io.File
import org.json.JSONObject

data class FeatureInfo(
    val imdbId: String,
    val displayName: String,
    val synopsis: String,
) {
    fun image(kind: String) = "https://images.metahub.space/$kind/medium/$imdbId/img"
}

object HomeFeatureStore {
    @Volatile private var features: Map<String, FeatureInfo>? = null
    @Volatile private var selectedIndex: Int = -1
    private val memory = LruCache<String, Bitmap>(8)

    fun info(app: FLUXApp): Map<String, FeatureInfo> {
        features?.let { return it }
        val loaded =
            runCatching {
                    val obj = JSONObject(app.asset("features"))
                    buildMap {
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = obj.getJSONObject(k)
                            put(
                                k,
                                FeatureInfo(
                                    v.getString("imdbId"),
                                    v.getString("displayName"),
                                    v.getString("synopsis"),
                                ),
                            )
                        }
                    }
                }
                .getOrDefault(emptyMap())
        features = loaded
        return loaded
    }

    private fun selection(app: FLUXApp): Int {
        if (selectedIndex >= 0) return selectedIndex
        val count = maxOf(1, app.picks(0).size)
        val last = app.pref("home.lastFeatured", "").toIntOrNull()
        val next =
            if (last != null) (last + 1) % count
            else kotlin.random.Random.nextInt(count)
        app.put("home.lastFeatured", next.toString())
        selectedIndex = next
        return next
    }

    fun movie(app: FLUXApp, forServer: Int, nextLaunch: Boolean = false): Item? {
        val items = app.picks(forServer)
        if (items.isEmpty()) return null
        val count = maxOf(1, app.picks(0).size)
        val index = if (nextLaunch) (selection(app) + 1) % count else selection(app)
        return items[index % items.size]
    }

    private fun cacheDir(app: FLUXApp): File =
        File(app.cacheDir, "FeaturedPosters").apply { mkdirs() }

    private fun decodeDownsampled(bytes: ByteArray, maxDim: Int = 1440): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }

    fun loadImage(app: FLUXApp, url: String, imdbId: String? = null, isLogo: Boolean = false): Bitmap? {
        if (url.isBlank()) return null
        memory.get(url)?.let { return it }
        val dir = cacheDir(app)
        val oldName =
            if (isLogo && imdbId != null) "logo-$imdbId"
            else url.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        val legacy = File(dir, oldName)
        val primary = if (!isLogo && imdbId != null) File(dir, "original-$imdbId") else legacy

        if (primary.exists()) {
            decodeDownsampled(primary.readBytes())?.let {
                memory.put(url, it)
                return it
            }
        }

        val sources = mutableListOf(url)
        if (!isLogo && imdbId != null) {
            val original =
                if ("image.tmdb.org" in url) url.replace("/t/p/w500/", "/t/p/original/")
                else "https://images.metahub.space/poster/original/$imdbId/img"
            sources.add(0, original)
        }

        sources.forEachIndexed { index, source ->
            if (index > 0 && legacy.exists()) {
                decodeDownsampled(legacy.readBytes())?.let {
                    memory.put(url, it)
                    return it
                }
            }
            val bytes = runCatching { request(source, timeout = 10000) }.getOrNull() ?: return@forEachIndexed
            val bmp = decodeDownsampled(bytes) ?: return@forEachIndexed
            runCatching { (if (index == 0) primary else legacy).writeBytes(bytes) }
            memory.put(url, bmp)
            return bmp
        }
        return null
    }
}

fun FLUXApp.homeHero(movie: Item, upcoming: Item?, heightPx: Int): View {
    val allInfo = HomeFeatureStore.info(this)
    val info = allInfo[movie.title]
    val name = info?.displayName ?: movie.title
    val token = generation

    val hero =
        FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, heightPx)
            clipChildren = true
            clipToOutline = true
        }

    val backdrop =
        ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background =
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.rgb(41, 41, 41), Color.rgb(46, 61, 82), Color.BLACK),
                )
        }
    hero.addView(backdrop, FrameLayout.LayoutParams(MATCH, MATCH))

    // Dark gradient scrims matching iOS HomeBackdrop
    val scrim =
        View(this).apply {
            background =
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        0xAD000000.toInt(),
                        0x33000000,
                        0x00000000,
                        0x99000000.toInt(),
                        Color.BLACK,
                    ),
                )
        }
    hero.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))

    val foreground =
        column().apply {
            setPadding(dp(16), 0, dp(16), dp(14))
        }

    val logoHolder = FrameLayout(this)
    val titleFallback =
        label(name, 28, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(8f, 0f, 2f, 0xB3000000.toInt())
        }
    val logoView =
        ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_START
            adjustViewBounds = true
            visibility = View.GONE
            contentDescription = name
        }
    logoHolder.addView(titleFallback, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START))
    logoHolder.addView(logoView, FrameLayout.LayoutParams(dp(240), dp(74), Gravity.BOTTOM or Gravity.START))
    foreground.addView(logoHolder, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })

    if (info != null) {
        foreground.addView(
            label(info.synopsis, 14, false, Color.WHITE).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(8f, 0f, 2f, 0xB3000000.toInt())
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) },
        )
    }

    var resolving = false
    val playBtn =
        row().apply {
            gravity = Gravity.CENTER
            background = round(Color.WHITE, 4)
            contentDescription = "Play $name"
            addView(
                ImageView(this@homeHero).apply {
                    setImageResource(R.drawable.play)
                    setColorFilter(Color.BLACK)
                },
                LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) },
            )
            addView(label("Play", 15, true, Color.BLACK))
            setOnClickListener {
                if (resolving) return@setOnClickListener
                if (movie.kind == "video") {
                    open(movie)
                } else {
                    resolving = true
                    alpha = 0.6f
                    async({ runCatching { listing(movie) } }) { res ->
                        resolving = false
                        alpha = 1f
                        val video = res.getOrNull()?.firstOrNull { it.kind == "video" }
                        if (video != null) open(video) else open(movie)
                    }
                }
            }
        }
    foreground.addView(playBtn, LinearLayout.LayoutParams(dp(108), dp(44)))

    hero.addView(
        foreground,
        FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM or Gravity.START),
    )

    // Load poster & logo asynchronously, prefetch next launch's artwork
    images.execute {
        val posterUrl = movie.poster.ifBlank { info?.image("background").orEmpty() }
        val posterBmp = HomeFeatureStore.loadImage(this, posterUrl, info?.imdbId, isLogo = false)
        val logoUrl = info?.image("logo").orEmpty()
        val logoBmp =
            if (logoUrl.isNotBlank()) HomeFeatureStore.loadImage(this, logoUrl, info?.imdbId, isLogo = true)
            else null

        main.post {
            if (!isDestroyed && generation == token) {
                if (posterBmp != null) backdrop.setImageBitmap(posterBmp)
                if (logoBmp != null) {
                    logoView.setImageBitmap(logoBmp)
                    logoView.visibility = View.VISIBLE
                    titleFallback.visibility = View.GONE
                }
            }
        }

        if (upcoming != null) {
            val nextInfo = allInfo[upcoming.title]
            if (upcoming.poster.isNotBlank() && upcoming.poster != movie.poster) {
                HomeFeatureStore.loadImage(this, upcoming.poster, nextInfo?.imdbId, isLogo = false)
            }
            nextInfo?.image("logo")?.let {
                HomeFeatureStore.loadImage(this, it, nextInfo.imdbId, isLogo = true)
            }
        }
    }

    return hero
}
