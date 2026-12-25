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

    @Test
    fun seasonAndBareEpisodeInheritShowFromParents() {
        val show = Item("Dexter (2006)", "http://example.com/TV%20Shows/Dexter%20(2006)/", "directory")
        val season = Item("Season 02", "http://example.com/TV%20Shows/Dexter%20(2006)/Season%2002/", "directory").withPosterParent(show)
        val episode = Item("E06.mkv", "http://example.com/TV%20Shows/Dexter%20(2006)/Season%2002/E06.mkv", "video").withPosterParent(season)

        val seasonInfo = PosterInfo(season)
        assertEquals("Dexter", seasonInfo.name)
        assertEquals("2006", seasonInfo.year)
        assertTrue(seasonInfo.series)

        val epInfo = PosterInfo(episode)
        assertEquals("Dexter", epInfo.name)
        assertEquals("2006", epInfo.year)
        assertEquals("E06", epInfo.episode)
        assertTrue(epInfo.series)
    }

    @Test
    fun movieFolderIsNotMarkedAsSeries() {
        val movie = Item("Interstellar (2014)", "http://example.com/Movies/Interstellar%20(2014)/", "directory")
        val info = PosterInfo(movie)
        assertEquals("Interstellar", info.name)
        assertEquals("2014", info.year)
        assertFalse(info.series)
        assertFalse(info.unknownType)
    }
}
