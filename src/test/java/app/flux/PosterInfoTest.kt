package app.flux

import org.junit.Assert.*
import org.junit.Test

class PosterInfoTest {
    @Test
    fun extractsMovieYear() {
        val info = PosterInfo(Item("2001.A.Space.Odyssey.(1968).1080p.BluRay.mkv", ""))
        assertEquals("2001 A Space Odyssey", info.name)
        assertEquals("1968", info.year)
        assertFalse(info.series)
    }

    @Test
    fun episodeMetadata() {
        val info = PosterInfo(Item("Example.Show.S01E03.720p.mkv", ""))
        assertEquals("Example Show", info.name)
        assertEquals("S01E03", info.episode)
        assertTrue(info.series)
    }
}
