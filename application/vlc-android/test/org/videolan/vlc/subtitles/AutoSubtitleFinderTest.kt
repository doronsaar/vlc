package org.videolan.vlc.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSubtitleFinderTest {
    @Test
    fun savedSubtitlesAreRecognized() {
        for (name in listOf("My.Movie.2020.heb.srt", "My.Movie.2020.he.sub", "my.movie.2020.HEB.SRT"))
            assertTrue(name, AutoSubtitleFinder.isSubtitleOf(name, "My.Movie.2020", "he"))
        for (name in listOf("My.Movie.2020.eng.srt", "My.Movie.2020.srt", "My.Movie.2020.heb.mkv", "My.Movie.2020.part2.heb.srt", "Other.heb.srt"))
            assertTrue(name, !AutoSubtitleFinder.isSubtitleOf(name, "My.Movie.2020", "he"))
    }

    @Test
    fun languagesAreConvertedForTheSearch() {
        assertEquals(listOf("he"), AutoSubtitleFinder.apiLanguages("iw"))
        assertEquals(listOf("pt-br"), AutoSubtitleFinder.apiLanguages("pt-BR"))
        assertEquals(listOf("pt-br", "pt-pt"), AutoSubtitleFinder.apiLanguages("pt"))
    }

    @Test
    fun otherShowsHaveALowerScore() {
        val score = AutoSubtitleFinder::titleScore
        val discovery = "Star Trek Discovery S01E12"
        assertEquals(1.0, score(discovery, "Star Trek: Discovery"), 0.001)
        assertEquals(1.0, score(discovery, "Star.Trek.Discovery.S01E12.Vaulting.Ambition.WEBRip.x264-TBS.Hebsub"), 0.001)
        listOf("Star Trek", "Star Trek: Voyager", "Star", "Star Wars: The Clone Wars").forEach {
            assertEquals(it, true, score(discovery, it) < 0.85)
        }
        val tng = "Star.Trek.Tng.S04e21.The.Drumhead.1080p.Bluray.AV1.OPUS.5.1-UH"
        assertEquals(1.0, score(tng, "Star Trek: The Next Generation"), 0.001)
        assertEquals(1.0, score(tng, "Star.Trek.TNG.S04E21 - The Drumhead"), 0.001)
        listOf("star_trek_voyager.4x21", "Star Trek: Deep Space Nine", "Star Trek: Enterprise").forEach {
            assertEquals(it, true, score(tng, it) < 0.85)
        }
        assertEquals(1.0, score("Home Alone 1990 REMASTERED 1080p BluRay", "Home Alone"), 0.001)
        assertEquals(1.0, score("2012.2009.1080p.BluRay", "2012"), 0.001)
    }
}
