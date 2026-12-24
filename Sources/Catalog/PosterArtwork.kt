package app.flux

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.*

class PosterInfo(item: Item) {
    private val raw = item.posterTitle.ifBlank { item.title }.clean()
    val episode =
        Regex("""(?i)\b(?:s\d{1,2}\s*e\d{1,3}|(?:episode|ep|e)\s*\d{1,3})\b""")
            .find(raw)
            ?.value
            ?.uppercase()
    val series =
        episode != null ||
            (item.kind == "directory" && !item.url.contains("movie", true)) ||
            Regex("""(?i)\b(?:series|season|s\d{1,2})\b""").containsMatchIn(raw)
    private val title =
        raw.replace(
            Regex(
                """(?i)\b(?:s\d{1,2}\s*e\d{1,3}|(?:episode|ep|e)\s*\d{1,3}|(?:tv[ -]+)?(?:mini[ -]*)?series|season|s\d{1,2}|(?:480|720|1080|2160)p|4k|blu[- ]?ray|web[ -]?(?:rip|dl)|[xh]26[45]|hevc|dual audio)\b.*$"""
            ),
            "",
        )
    private val date =
        Regex("""\b(?:19|20)\d{2}(?=\s*[-–—]\s*(?:19|20)\d{2})""").find(title)
            ?: Regex("""\b(?:19|20)\d{2}\b""").findAll(title).lastOrNull()

    private fun String.trimTitle() = trim { it.isWhitespace() || it in "-()[]" }

    private val prefix = date?.let { title.take(it.range.first).trimTitle() }.orEmpty()
    val year = if (prefix.isNotEmpty()) date?.value else null
    val name = prefix.ifEmpty { title }.replace(Regex("""\[[^\]]*]"""), "").trimTitle()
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

fun FLUXApp.fallback(item: Item): LinearLayout {
    val info = PosterInfo(item)
    val folder = item.kind == "directory"
    val index = (kotlin.math.abs(item.title.hashCode().toLong()) % palette.size).toInt()
    val pair = if (folder) 0x383A40 to 0x313338 else palette[index]
    val colors =
        intArrayOf(
            pair.first or android.graphics.Color.BLACK,
            pair.second or android.graphics.Color.BLACK,
        )
    val box = column()
    box.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
    box.gravity = Gravity.CENTER
    val icon = ImageView(this)
    icon.setImageResource(
        if (folder) android.R.drawable.ic_menu_agenda
        else if (info.series) R.drawable.tv else R.drawable.library
    )
    icon.background = round(0x25ffffff, 16)
    icon.pad(12, 12)
    box.addView(icon, LinearLayout.LayoutParams(dp(if (folder) 72 else 48), dp(48)))
    if (!folder) {
        val badge =
            label(info.episode ?: info.year ?: if (info.series) "EPISODE" else "MOVIE", 10, true)
        badge.pad(6, 3)
        badge.background = round(0x20ffffff)
        box.addView(badge, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(9) })
    }
    return box
}
