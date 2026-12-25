package app.flux

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*
import androidx.core.graphics.PathParser

enum class PlayerGlyph {
    CLOSE,
    ROTATE,
    MORE,
    LOCK,
    LOCK_FILLED,
    TRACKS,
    PREVIOUS,
    NEXT,
    PLAY,
    PAUSE,
    ASPECT,
    LIST,
}

/**
 * Pixel-faithful port of FLUX-iOS PlayerControlViews.swift glyphs.
 * All geometry is drawn in dp units centered inside the button bounds.
 */
class PlayerButton(context: Context, glyph: PlayerGlyph, name: String, action: () -> Unit) :
    View(context) {
    private val ink =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val rect = RectF()
    private val path = Path()

    var symbol = glyph
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var tint: Int = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        contentDescription = name
        setOnClickListener { action() }
        isFocusable = true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(d, d)
        ink.color = tint
        ink.alpha = if (isPressed) 130 else if (!isEnabled) 90 else 255

        when (symbol) {
            PlayerGlyph.CLOSE -> {
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.8f
                val r = 7.2f
                canvas.drawLine(-r, -r, r, r, ink)
                canvas.drawLine(r, -r, -r, r, ink)
            }
            PlayerGlyph.ROTATE -> {
                // Exact port of VLCRotateIcon in FLUX-iOS PlayerControlViews.swift
                canvas.save()
                val s = 18f / 432f
                canvas.scale(s, s)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 33f
                path.reset()
                rect.set(-190f, -190f, 190f, 190f)
                path.addArc(rect, 109f, 142f)
                path.moveTo(-111f, -198f)
                path.lineTo(-61f, -180f)
                path.lineTo(-80f, -130f)
                canvas.drawPath(path, ink)
                canvas.rotate(180f)
                canvas.drawPath(path, ink)
                canvas.rotate(37f)
                ink.style = Paint.Style.FILL
                rect.set(-70f, -117f, 70f, 117f)
                canvas.drawRoundRect(rect, 17f, 17f, ink)
                canvas.restore()
            }
            PlayerGlyph.MORE -> {
                ink.style = Paint.Style.FILL
                val r = 1.75f
                canvas.drawCircle(-6.2f, 0f, r, ink)
                canvas.drawCircle(0f, 0f, r, ink)
                canvas.drawCircle(6.2f, 0f, r, ink)
            }
            PlayerGlyph.LOCK,
            PlayerGlyph.LOCK_FILLED -> {
                // Exact port of VLCLockIcon (SF Symbol lock / lock.fill, 18pt, 1.08x wide)
                canvas.save()
                canvas.scale(1.08f, 1f)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.65f
                // Shackle arch
                path.reset()
                path.moveTo(-3.8f, -1.2f)
                path.lineTo(-3.8f, -4.4f)
                rect.set(-3.8f, -8.2f, 3.8f, -0.6f)
                path.arcTo(rect, 180f, 180f, false)
                path.lineTo(3.8f, -1.2f)
                canvas.drawPath(path, ink)
                // Body
                rect.set(-6.2f, -1.2f, 6.2f, 7.6f)
                if (symbol == PlayerGlyph.LOCK_FILLED) {
                    ink.style = Paint.Style.FILL
                    canvas.drawRoundRect(rect, 2.2f, 2.2f, ink)
                } else {
                    canvas.drawRoundRect(rect, 2.2f, 2.2f, ink)
                }
                canvas.restore()
            }
            PlayerGlyph.TRACKS -> {
                // Exact port of VLCSpeechBubbleIcon (SF Symbol bubble.right)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.6f
                path.reset()
                path.moveTo(-6.5f, -7.2f)
                path.lineTo(6.5f, -7.2f)
                path.quadTo(9.0f, -7.2f, 9.0f, -4.7f)
                path.lineTo(9.0f, 2.8f)
                path.quadTo(9.0f, 5.3f, 6.5f, 5.3f)
                path.lineTo(4.2f, 5.3f)
                path.lineTo(4.2f, 8.4f)
                path.lineTo(0.2f, 5.3f)
                path.lineTo(-6.5f, 5.3f)
                path.quadTo(-9.0f, 5.3f, -9.0f, 2.8f)
                path.lineTo(-9.0f, -4.7f)
                path.quadTo(-9.0f, -7.2f, -6.5f, -7.2f)
                path.close()
                canvas.drawPath(path, ink)
            }
            PlayerGlyph.PREVIOUS -> {
                ink.style = Paint.Style.FILL
                rect.set(-8.0f, -6.8f, -5.8f, 6.8f)
                canvas.drawRoundRect(rect, 0.8f, 0.8f, ink)
                path.reset()
                path.moveTo(7.4f, -6.8f)
                path.lineTo(-4.8f, 0f)
                path.lineTo(7.4f, 6.8f)
                path.close()
                canvas.drawPath(path, ink)
            }
            PlayerGlyph.NEXT -> {
                ink.style = Paint.Style.FILL
                rect.set(5.8f, -6.8f, 8.0f, 6.8f)
                canvas.drawRoundRect(rect, 0.8f, 0.8f, ink)
                path.reset()
                path.moveTo(-7.4f, -6.8f)
                path.lineTo(4.8f, 0f)
                path.lineTo(-7.4f, 6.8f)
                path.close()
                canvas.drawPath(path, ink)
            }
            PlayerGlyph.PLAY -> {
                // 44dp diameter circle (1.8dp stroke) + solid play triangle shifted +1dp right
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.8f
                canvas.drawCircle(0f, 0f, 21.1f, ink)
                ink.style = Paint.Style.FILL
                path.reset()
                path.moveTo(-4.8f, -7.2f)
                path.lineTo(7.4f, 0f)
                path.lineTo(-4.8f, 7.2f)
                path.close()
                canvas.drawPath(path, ink)
            }
            PlayerGlyph.PAUSE -> {
                // 44dp diameter circle (1.8dp stroke) + solid pause bars
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.8f
                canvas.drawCircle(0f, 0f, 21.1f, ink)
                ink.style = Paint.Style.FILL
                rect.set(-5.4f, -6.8f, -1.6f, 6.8f)
                canvas.drawRoundRect(rect, 0.9f, 0.9f, ink)
                rect.set(1.6f, -6.8f, 5.4f, 6.8f)
                canvas.drawRoundRect(rect, 0.9f, 0.9f, ink)
            }
            PlayerGlyph.ASPECT -> {
                // Exact port of VLCAspectRatioIcon: 20x14 outer (r=2, stroke=1.5), 9x7 inner (r=1, stroke=1.2, 2dp inset)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.5f
                rect.set(-10f, -7f, 10f, 7f)
                canvas.drawRoundRect(rect, 2f, 2f, ink)
                ink.strokeWidth = 1.2f
                rect.set(-1f, -2f, 8f, 5f)
                canvas.drawRoundRect(rect, 1f, 1f, ink)
            }
            PlayerGlyph.LIST -> {
                // Exact port of VLCPlaylistIcon: 3 bars (11, 18, 18 x 1.7, spacing 3.5) + top-right play triangle
                ink.style = Paint.Style.FILL
                rect.set(-9f, -5.2f, 2f, -3.5f)
                canvas.drawRect(rect, ink)
                rect.set(-9f, 0f, 9f, 1.7f)
                canvas.drawRect(rect, ink)
                rect.set(-9f, 5.2f, 9f, 6.9f)
                canvas.drawRect(rect, ink)
                path.reset()
                path.moveTo(4.6f, -7.2f)
                path.lineTo(9.8f, -4.3f)
                path.lineTo(4.6f, -1.4f)
                path.close()
                canvas.drawPath(path, ink)
            }
        }
        canvas.restore()
    }
}

/**
 * Exact port of VLCScrubber in FLUX-iOS PlayerControlViews.swift:
 * 3dp capsule track (white 0.32 unfilled, #5865F2 filled) + 14dp white circular thumb (16dp dragging).
 */
class VLCScrubber(
    context: Context,
    private val onEditingChanged: (Boolean, Float) -> Unit,
    private val onValueChanged: (Float) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    var value: Float = 0f
        set(v) {
            val clamped = v.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var dragging = false
        private set

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.45f
    }

    init {
        contentDescription = "Playback position"
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat().coerceAtLeast(1f)
        val cy = height / 2f
        val trackH = 3f * density
        val trackR = trackH / 2f
        val thumbR = (if (dragging) 8f else 7f) * density
        val xPos = value * w
        val thumbX = xPos.coerceIn(thumbR, (w - thumbR).coerceAtLeast(thumbR))

        // Unfilled track: white opacity 0.32
        paint.color = Color.argb(82, 255, 255, 255)
        rect.set(0f, cy - trackR, w, cy + trackR)
        canvas.drawRoundRect(rect, trackR, trackR, paint)

        // Filled track: #5865F2 (fluxAccent)
        paint.color = blue
        rect.set(0f, cy - trackR, xPos.coerceAtLeast(0f), cy + trackR)
        canvas.drawRoundRect(rect, trackR, trackR, paint)

        // Pure white circular thumb
        paint.color = Color.WHITE
        canvas.drawCircle(thumbX, cy, thumbR, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val w = width.toFloat().coerceAtLeast(1f)
        val frac = (event.x / w).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                value = frac
                onEditingChanged(true, value)
                onValueChanged(value)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    value = frac
                    onValueChanged(value)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    value = frac
                    dragging = false
                    onEditingChanged(false, value)
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}

fun FLUXApp.playerPanel(
    title: String,
    options: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
): PopupWindow {
    val layout =
        column().apply {
            setBackgroundColor(Color.argb(245, 18, 18, 18)) // #F5121212 per Agents/design.md
            setPadding(0, dp(12), 0, dp(12))
        }
    val window =
        PopupWindow(
            layout,
            minOf(dp(340), resources.displayMetrics.widthPixels * 9 / 10),
            MATCH,
            true,
        )
    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
    window.isOutsideTouchable = true
    window.animationStyle = android.R.style.Animation_Dialog
    val header =
        row().apply {
            setPadding(dp(20), dp(4), dp(8), dp(8))
        }
    header.addView(label(title, 17, true, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
    header.addView(
        PlayerButton(this, PlayerGlyph.CLOSE, "Close panel") { window.dismiss() },
        dp(44),
        dp(44),
    )
    layout.addView(header)
    val list = column()
    val scroll = ScrollView(this)
    scroll.addView(list)
    layout.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    options.forEachIndexed { index, name ->
        val current = index == selected
        val line =
            row().apply {
                setBackgroundColor(if (current) Color.rgb(37, 37, 37) else Color.TRANSPARENT)
                minimumHeight = dp(48)
                setPadding(dp(18), dp(12), dp(18), dp(12))
                addView(
                    label(
                            name,
                            15,
                            false,
                            if (current) Color.WHITE else Color.rgb(204, 204, 204),
                        )
                        .apply {
                            if (current) typeface = semibold()
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        },
                    LinearLayout.LayoutParams(0, WRAP, 1f),
                )
                if (current) {
                    addView(
                        ImageView(this@playerPanel).apply {
                            setImageResource(R.drawable.ic_checkmark)
                            setColorFilter(Color.WHITE)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(10) },
                    )
                }
                setOnClickListener {
                    window.dismiss()
                    onPick(index)
                }
            }
        list.addView(line, MATCH, WRAP)
        if (current) scroll.post { scroll.scrollTo(0, (line.top - scroll.height / 3).coerceAtLeast(0)) }
    }
    window.showAtLocation(this.window.decorView, Gravity.END or Gravity.CENTER_VERTICAL, 0, 0)
    return window
}

/**
 * Exact port of VLCVerticalBar in FLUX-iOS PlayerControlViews.swift:
 * 14dp icon, optional 10sp semibold % label, 3dp vertical capsule track (white 0.28) + fill (white or #5865F2 >100%).
 */
class LevelBar(
    context: Context,
    private val brightness: Boolean,
    private val setLevel: (Float) -> Unit,
) : View(context) {
    private val brush =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            textAlign = Paint.Align.CENTER
        }
    private val density = resources.displayMetrics.density
    var level = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val maximum = if (brightness) 1f else 2f
    private val topInset = if (brightness) 28f else 42f

    init {
        contentDescription = if (brightness) "Brightness" else "Volume"
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(width / 2f, 0f)
        canvas.scale(density, density)
        brush.color = Color.WHITE
        brush.alpha = 255
        brush.style = Paint.Style.FILL
        if (brightness) {
            // Crisp sun.max.fill icon
            canvas.drawCircle(0f, 10f, 3.6f, brush)
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 1.45f
            repeat(8) {
                canvas.drawLine(0f, 4.2f, 0f, 2.2f, brush)
                canvas.rotate(45f, 0f, 10f)
            }
        } else {
            canvas.drawPath(speaker, brush)
            brush.textSize = 10f
            brush.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            brush.color = if (level > 1f) blue else Color.argb(217, 255, 255, 255)
            canvas.drawText("${(level * 100).toInt()}%", 0f, 31f, brush)
        }
        val bottom = height / density - 3f
        val clamped = level.coerceIn(0f, maximum)
        val fillH = (bottom - topInset) * (clamped / maximum)

        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 3f
        brush.color = Color.WHITE
        brush.alpha = 71 // white.opacity(0.28)
        canvas.drawLine(0f, topInset, 0f, bottom, brush)

        if (fillH > 0.5f) {
            brush.color = if (!brightness && level > 1f) blue else Color.WHITE
            brush.alpha = 255
            canvas.drawLine(0f, bottom, 0f, bottom - fillH, brush)
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            parent?.requestDisallowInterceptTouchEvent(true)
            level =
                maximum *
                    ((height - event.y - density * 3) / (height - density * (topInset + 3)))
                        .coerceIn(0f, 1f)
            setLevel(level)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private val speaker =
        PathParser.createPathFromPathData(
            "M-7.5 6.8H-4.2L0 3.2V16.8L-4.2 13.2H-7.5ZM2.5 6.4Q6.5 10 2.5 13.6L1.6 12.6Q4.6 10 1.6 7.4ZM4.8 4.0Q11.2 10 4.8 16.0L3.9 15.0Q9.2 10 3.9 5.0Z"
        )!!
}
