package app.flux

import org.junit.Assert.*
import org.junit.Test

class MediaTitleTest {
    private fun video(title: String) = Item(title, "https://host/show/$title")

    @Test fun normalizesOnlyWhenEnabled() {
        val clip = video("Example.Show.S02E03.1080p.WEB-DL.mkv")
        assertEquals("Example Show · S02E03", clip.displayTitle(true))
        assertEquals("Example.Show.S02E03.1080p.WEB-DL", clip.displayTitle(false))
        assertEquals("Film (2024)", video("Film.(2024).2160p.BluRay.mkv").displayTitle(true))
    }

    @Test fun ambiguousTitlesStayIntact() {
        for (name in listOf("Example.S01E02E03", "Example.S01E01-02", "E04", "Dr.No", "1917")) {
            assertEquals(name, video("$name.mp4").displayTitle(true))
        }
    }

    @Test fun iosCatalogExamples() {
        for (name in listOf("Dexter.S1.Episode:1", "Dexter Season: 1 Episode: 01.mkv", "Dexter.S01.Ep%3A1.1080p.mkv"))
            assertEquals("Dexter · S01E01", video(name).displayTitle(true))
        val double = "Dexter.S1.Episode:1-Episode:2"
        assertEquals(double, video(double).displayTitle(true))
        assertEquals("Season 2", Item("S02", "folder", "folder").displayTitle(true))
        assertEquals("Dexter (2006)", Item("Dexter (TV Series 2006–2013)", "folder", "folder").displayTitle(true))
    }

    @Test fun folderFallback() {
        val item = Item("E03.mkv", "https://host/Example.Show/Season%202/E03.mkv")
        assertEquals("Example Show · S02E03", item.displayTitle(true))
    }

    @Test fun scopesPreferencesToSeasonAndLocation() {
        val key = video("Example.S01E01").playbackKey()
        assertEquals(key, video("Example 1x02").playbackKey())
        assertNotEquals(key, video("Example.S02E01").playbackKey())
        assertNotEquals(key, Item("Example.S01E01", "https://host/other/1").playbackKey())
        assertNotEquals(video("Movie").playbackKey(), video("Movie Two").playbackKey())
    }
}
