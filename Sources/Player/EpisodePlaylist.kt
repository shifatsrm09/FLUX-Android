package app.flux

private val episode =
    Regex(
        """(?i)(?<![\p{L}\d])(?:(?:s(?:eason)?[ ._-]*(\d{1,2})[ ._-]*)?e(?:p(?:isode)?)?[ ._-]*(\d{1,3})|(\d{1,2})x(\d{1,3}))(?!\d)"""
    )

private class Episode(val item: Item) {
    private val match = episode.find(item.title)

    private fun number(i: Int) = match?.groupValues?.get(i)?.toIntOrNull()

    val season = Regex("""\d+""").find(item.detail)?.value?.toIntOrNull() ?: number(1) ?: number(3)
    val index = number(2) ?: number(4)
    val series =
        match
            ?.let { item.title.take(it.range.first).lowercase().filter(Char::isLetterOrDigit) }
            .orEmpty()
}

fun episodes(current: Item, all: List<Item>): List<Item> {
    val anchor = Episode(current)
    return (listOf(current) + all)
        .distinctBy { it.url }
        .filter { it.kind == "video" }
        .map(::Episode)
        .filter {
            it.item == current ||
                (anchor.series.isNotBlank() && it.series == anchor.series) ||
                (anchor.series.isEmpty() &&
                    it.series.isEmpty() &&
                    !current.url.startsWith("file:") &&
                    ((anchor.index != null &&
                        it.index != null &&
                        it.item.url.substringBeforeLast('/') ==
                            current.url.substringBeforeLast('/')) ||
                        (anchor.season != null &&
                            it.season != null &&
                            current.detail.isNotBlank() &&
                            it.item.detail.isNotBlank())))
        }
        .sortedWith(
            compareBy(
                { it.season ?: 0 },
                { it.index ?: Int.MAX_VALUE },
                { it.item.title.lowercase() },
            )
        )
        .map { it.item }
}
