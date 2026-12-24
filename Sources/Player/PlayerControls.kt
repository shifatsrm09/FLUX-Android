package app.flux

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*
import androidx.core.graphics.PathParser

// A common 24-unit coordinate space keeps the controls independent of installed fonts.
enum class PlayerGlyph(val path: String, val solid: Boolean = false) {
    CLOSE("M6 6L18 18M6 18L18 6"),
    ROTATE("M6 5H17Q21 5 21 10M9 2L6 5L9 8M18 19H7Q3 19 3 14M15 16L18 19L15 22M8 11H16V14H8Z"),
    MORE("M5 12h0.1M12 12h0.1M19 12h0.1"),
    LOCK("M6 10H18Q20 10 20 12V19Q20 21 18 21H6Q4 21 4 19V12Q4 10 6 10M8 10V7A4 4 0 0 1 16 7V10M12 14V17"),
    TRACKS("M5 4H19Q22 4 22 7V15Q22 18 19 18H11L6 21V18H5Q2 18 2 15V7Q2 4 5 4M6 10H9M12 10H18M6 14H14"),
    PREVIOUS("M4 5H6V19H4ZM19 5L7 12L19 19Z", true),
    NEXT("M18 5H20V19H18ZM5 5L17 12L5 19Z", true),
    PLAY("M7 4L20 12L7 20Z", true),
    PAUSE("M6 5H10V19H6ZM14 5H18V19H14Z", true),
    ASPECT("M3 10V5H9M15 5H21V10M21 14V19H15M9 19H3V14M8 10H16V14H8Z"),
    LIST("M3 6H4M8 6H21M3 12H4M8 12H21M3 18H4M8 18H21")
}

class PlayerButton(context: Context, glyph: PlayerGlyph, name: String, action: () -> Unit) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var shape = PathParser.createPathFromPathData(glyph.path)
    var symbol = glyph
        set(value) {
            if (field == value) return
            field = value
            shape = PathParser.createPathFromPathData(value.path)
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
        val unit = resources.displayMetrics.density.coerceAtMost(width / 42f)
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(unit, unit)
        ink.color = tint
        ink.alpha = if (isPressed) 130 else if (!isEnabled) 90 else 255
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.8f
        if (symbol == PlayerGlyph.PLAY || symbol == PlayerGlyph.PAUSE)
            canvas.drawCircle(0f, 0f, 21f, ink)
        if (symbol == PlayerGlyph.MORE) ink.strokeWidth = 4f
        if (symbol.solid) ink.style = Paint.Style.FILL
        canvas.translate(-12f, -12f)
        shape?.let { canvas.drawPath(it, ink) }
    }
}

fun FLUXApp.playerPanel(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit): PopupWindow {
    val layout = column().apply {
        setBackgroundColor(0xf51c1c1e.toInt())
        pad(16, 12)
    }
    val window = PopupWindow(layout, minOf(dp(350), resources.displayMetrics.widthPixels * 9 / 10), MATCH, true)
    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
    window.isOutsideTouchable = true
    window.animationStyle = android.R.style.Animation_Dialog
    val header = row()
    header.addView(label(title, 21, true), LinearLayout.LayoutParams(0, WRAP, 1f))
    header.addView(PlayerButton(this, PlayerGlyph.CLOSE, "Close panel") { window.dismiss() }, dp(44), dp(44))
    layout.addView(header)
    val list = column()
    val scroll = ScrollView(this)
    scroll.addView(list)
    layout.addView(scroll)
    options.forEachIndexed { index, name ->
        val current = index == selected
        val line = label(if (current) "✓   " + name else name, 16, current).apply {
            pad(14, 15)
            if (current) background = round(0xff39393d.toInt(), 13)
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

class LevelBar(context: Context, private val brightness: Boolean, private val setLevel: (Float) -> Unit) : View(context) {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
    private val topInset = if (brightness) 27f else 40f

    init {
        contentDescription = if (brightness) "Brightness" else "Volume"
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, 0f)
        canvas.scale(density, density)
        brush.color = Color.WHITE
        brush.style = Paint.Style.FILL
        if (brightness) {
            canvas.drawCircle(0f, 10f, 4f, brush)
            brush.strokeWidth = 1.5f
            repeat(8) {
                canvas.drawLine(0f, 3f, 0f, 1.5f, brush)
                canvas.rotate(45f, 0f, 10f)
            }
        } else {
            canvas.drawPath(speaker, brush)
            brush.textSize = 10f
            if (level > 1f) brush.color = 0xffff9500.toInt()
            canvas.drawText("${(level * 100).toInt()}%", 0f, 31f, brush)
        }
        val bottom = height / density - 3
        brush.strokeWidth = 3f
        brush.alpha = 75
        canvas.drawLine(0f, topInset, 0f, bottom, brush)
        brush.alpha = 255
        canvas.drawLine(0f, bottom, 0f, bottom - (bottom - topInset) * level / maximum, brush)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            level = maximum * ((height - event.y - density * 3) / (height - density * (topInset + 3))).coerceIn(0f, 1f)
            setLevel(level)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    private val speaker = PathParser.createPathFromPathData(
        "M-9 7H-5L0 3V17L-5 13H-9ZM3 6Q8 10 3 14L2 13Q5 10 2 7ZM6 3Q14 10 6 17L5 16Q11 10 5 4Z"
    )!!
}
