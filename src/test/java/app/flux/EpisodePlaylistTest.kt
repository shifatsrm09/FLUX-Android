package app.flux

import org.junit.Assert.*
import org.junit.Test

class EpisodePlaylistTest {
    private fun item(title: String) = Item(title, "http://example.org/videos/$title")

    @Test
    fun moviesStaySeparate() {
        val movie = item("Film (2001)")
        assertEquals(listOf(movie), episodes(movie, listOf(item("Film (2002)"), item("Other"))))
    }

    @Test
    fun orderAndDeduplicate() {
        val one = item("Show S01E01")
        val two = item("Show 1x2")
        val next = item("Show S02E01")
        assertEquals(
            listOf(one, two, next),
            episodes(two, listOf(next, one, two, one, item("Other S01E03"))),
        )
    }

    @Test
    fun avoidMixingLocalFolders() {
        val one = Item("E01", "file:///Downloads/01.mp4")
        assertEquals(listOf(one), episodes(one, listOf(Item("E02", "file:///Downloads/02.mp4"))))
    }
}
