package app.flux

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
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

    private fun decodeDownsampled(bytes: ByteArray, maxDim: Int = 1800): Bitmap? {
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

/** Smooth multi-stop vertical gradient matching iOS LinearGradient(stops: ...). */
private fun verticalGradient(colors: IntArray, positions: FloatArray): PaintDrawable =
    PaintDrawable().apply {
        shape = RectShape()
        shaderFactory =
            object : ShapeDrawable.ShaderFactory() {
                override fun resize(width: Int, height: Int): Shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        height.toFloat(),
                        colors,
                        positions,
                        Shader.TileMode.CLAMP,
                    )
            }
    }

data class HomeBackdropViews(
    val root: FrameLayout,
    val fadeOverlay: View,
    val topHeaderScrim: View,
)

/**
 * Fixed top-aligned full-bleed backdrop matching FLUX-iOS HomeBackdrop.
 * Stays stationary while the page scrolls and gradually darkens via updateProgress(0..1).
 */
fun FLUXApp.homeBackdrop(movie: Item, upcoming: Item?, heightPx: Int): HomeBackdropViews {
    val allInfo = HomeFeatureStore.info(this)
    val info = allInfo[movie.title]
    val token = generation

    val container =
        FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
        }

    // Top-aligned scaled-to-fill poster ImageView (matches iOS overlay(alignment: .top) scaledToFill)
    val imageView =
        object : ImageView(this) {
                init {
                    scaleType = ScaleType.MATRIX
                    background =
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(Color.rgb(41, 41, 41), Color.rgb(46, 61, 82), Color.BLACK),
                        )
                }

                private fun updateTopCropMatrix() {
                    val d = drawable ?: return
                    val vw = width.toFloat()
                    val vh = height.toFloat()
                    val dw = d.intrinsicWidth.toFloat()
                    val dh = d.intrinsicHeight.toFloat()
                    if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return
                    val scale = maxOf(vw / dw, vh / dh)
                    val dx = (vw - dw * scale) * 0.5f
                    val m = Matrix()
                    m.setScale(scale, scale)
                    m.postTranslate(dx, 0f) // top-aligned crop
                    imageMatrix = m
                }

                override fun setImageBitmap(bm: Bitmap?) {
                    super.setImageBitmap(bm)
                    updateTopCropMatrix()
                }

                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    updateTopCropMatrix()
                }
            }
    // Fallback artwork shown only if all remote banner sources fail (matches FLUX-iOS FeaturedPoster -> wideArtwork -> PosterArtwork)
    val bannerFallback =
        fallback(movie).apply {
            visibility = View.GONE
        }
    container.addView(bannerFallback, FrameLayout.LayoutParams(MATCH, heightPx))
    container.addView(imageView, FrameLayout.LayoutParams(MATCH, heightPx))

    // Single smooth multi-stop scrim so artwork extends clearly behind logo, synopsis, and Play button,
    // fading seamlessly into pure black right where Continue Watching / Popular on FLUX starts.
    val mainScrim =
        View(this).apply {
            background =
                verticalGradient(
                    intArrayOf(
                        0x99000000.toInt(),
                        0x38000000,
                        0x00000000,
                        0x00000000,
                        0x66000000,
                        0xCC000000.toInt(),
                        Color.BLACK,
                    ),
                    floatArrayOf(0f, 0.14f, 0.28f, 0.48f, 0.70f, 0.88f, 1f),
                )
        }
    container.addView(mainScrim, FrameLayout.LayoutParams(MATCH, heightPx))

    // Dynamic scroll-fade black overlay: alpha = 1 - (1 - progress)^2
    val fadeOverlay =
        View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
        }
    container.addView(fadeOverlay, FrameLayout.LayoutParams(MATCH, heightPx))

    // Top 180dp header blackout gradient as user scrolls: alpha = t*t*(3 - 2*t)
    val topHeaderScrim =
        View(this).apply {
            background =
                verticalGradient(
                    intArrayOf(Color.BLACK, Color.BLACK, 0x00000000),
                    floatArrayOf(0f, 0.5f, 1f),
                )
            alpha = 0f
        }
    container.addView(topHeaderScrim, FrameLayout.LayoutParams(MATCH, dp(180), Gravity.TOP))

    images.execute {
        val posterUrl = movie.poster
        val bgUrl = info?.image("background").orEmpty()
        val posterBmp =
            (if (posterUrl.isNotBlank()) HomeFeatureStore.loadImage(this, posterUrl, info?.imdbId, isLogo = false) else null)
                ?: (if (bgUrl.isNotBlank()) HomeFeatureStore.loadImage(this, bgUrl, info?.imdbId, isLogo = false) else null)
                ?: info?.imdbId?.let { PosterEngine.imdbArtwork(this, it) }
        main.post {
            if (!isDestroyed && generation == token) {
                if (posterBmp != null) {
                    imageView.setImageBitmap(posterBmp)
                } else {
                    imageView.visibility = View.GONE
                    bannerFallback.visibility = View.VISIBLE
                }
            }
        }
        if (upcoming != null) {
            val nextInfo = allInfo[upcoming.title]
            if (upcoming.poster.isNotBlank() && upcoming.poster != movie.poster) {
                HomeFeatureStore.loadImage(this, upcoming.poster, nextInfo?.imdbId, isLogo = false)
            }
        }
    }

    return HomeBackdropViews(container, fadeOverlay, topHeaderScrim)
}

/**
 * Scrollable transparent hero foreground (Logo + Synopsis + Play button) matching FLUX-iOS HomeFeature.
 */
fun FLUXApp.homeHeroForeground(movie: Item, upcoming: Item?, minHeightPx: Int): FrameLayout {
    val allInfo = HomeFeatureStore.info(this)
    val info = allInfo[movie.title]
    val name = info?.displayName ?: movie.title
    val token = generation

    val wrapper =
        FrameLayout(this).apply {
            minimumHeight = minHeightPx
        }

    val foreground =
        column().apply {
            setPadding(dp(16), 0, dp(16), dp(12))
        }

    val logoHolder = FrameLayout(this)
    val titleFallback =
        label(name, 30, true, Color.WHITE).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(8f, 0f, 2f, 0xB3000000.toInt())
        }
    val logoView =
        ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_START
            adjustViewBounds = true
            maxWidth = dp(260)
            maxHeight = dp(78)
            visibility = View.GONE
            contentDescription = name
        }
    logoHolder.addView(titleFallback, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START))
    logoHolder.addView(logoView, FrameLayout.LayoutParams(dp(260), dp(78), Gravity.BOTTOM or Gravity.START))
    foreground.addView(logoHolder, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })

    if (info != null) {
        foreground.addView(
            label(info.synopsis, 15, false, Color.WHITE).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(dp(2).toFloat(), 1f)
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
                ImageView(this@homeHeroForeground).apply {
                    setImageResource(R.drawable.play)
                    setColorFilter(Color.BLACK)
                },
                LinearLayout.LayoutParams(dp(15), dp(15)).apply { rightMargin = dp(6) },
            )
            addView(label("Play", 15, true, Color.BLACK))
            setOnClickListener {
                if (resolving || wrapper.alpha < 0.05f) return@setOnClickListener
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

    wrapper.addView(
        foreground,
        FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM or Gravity.START),
    )

    images.execute {
        val logoUrl = info?.image("logo").orEmpty()
        val logoBmp =
            if (logoUrl.isNotBlank()) HomeFeatureStore.loadImage(this, logoUrl, info?.imdbId, isLogo = true)
            else null
        main.post {
            if (!isDestroyed && generation == token && logoBmp != null) {
                logoView.setImageBitmap(logoBmp)
                logoView.visibility = View.VISIBLE
                titleFallback.visibility = View.GONE
            }
        }
        if (upcoming != null) {
            allInfo[upcoming.title]?.image("logo")?.let {
                HomeFeatureStore.loadImage(this, it, allInfo[upcoming.title]?.imdbId, isLogo = true)
            }
        }
    }

    return wrapper
}
