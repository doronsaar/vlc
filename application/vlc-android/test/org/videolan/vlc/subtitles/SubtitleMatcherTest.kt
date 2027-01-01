package org.videolan.vlc.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SubtitleMatcherTest {
    private val dictionary = SubtitleTestData.dictionary
    private val matcher = SubtitleMatcher(dictionary)
    private val movie = SubtitleTestData.Movie(1)

    /** Check that the corrected times are the ones of the video, whatever the ratio and the offset are */
    private fun assertInSync(expected: SubtitleTrack, track: SubtitleTrack, match: SubtitleMatch?) {
        assertNotNull(match)
        expected.cues.zip(track.cues).forEach { (right, cue) ->
            val difference = abs(match!!.correction.apply(cue.start) - right.start)
            assertTrue("Off by $difference ms with ${match.correction}", difference < 300)
        }
    }

    @Test
    fun everyLanguagePairMatchesWithoutCorrection() {
        for (from in SubtitleDictionary.LANGUAGES) for (to in SubtitleDictionary.LANGUAGES) if (from != to) {
            val match = matcher.match(movie.subtitle(from), movie.subtitle(to, jitter = 200, missing = 0.1))
            assertNotNull("$from -> $to", match)
            assertEquals("$from -> $to", TimeCorrection(), match!!.correction)
        }
    }

    @Test
    fun anotherMovieNeverMatches() {
        for (seed in 2..6) for (language in listOf("he", "es", "ko"))
            assertNull("$seed $language", matcher.match(movie.subtitle("en"), SubtitleTestData.Movie(seed).subtitle(language)))
    }

    @Test
    fun sameTimesWithOtherTextDoNotMatch() {
        val reference = movie.subtitle("en")
        val other = SubtitleTestData.Movie(9).subtitle("he")
        val wrongText = SubtitleTrack(reference.cues.zip(other.cues) { cue, text -> cue.copy(text = text.text) }, "he")
        assertNull(matcher.match(reference, wrongText))
    }

    @Test
    fun delaysAreFound() {
        for (delay in listOf(-45_000L, -2_300L, 1_500L, 120_000L)) {
            val expected = SubtitleTrack(movie.subtitle("he").cues.filter { it.start > 50_000 }, "he")
            val track = expected.corrected(TimeCorrection(offset = delay))
            val match = matcher.match(movie.subtitle("en"), track)
            assertInSync(expected, track, match)
            assertEquals(1.0, match!!.correction.ratio, 0.0)
        }
    }

    @Test
    fun frameRateConversionsAreFound() {
        for (ratio in listOf(25 / 23.976, 23.976 / 25, 24 / 23.976, 24 / 25.0)) {
            val expected = movie.subtitle("he", jitter = 150)
            val track = expected.corrected(TimeCorrection(ratio, 3_000L))
            assertInSync(movie.subtitle("he", jitter = 150), track, matcher.match(movie.subtitle("en"), track))
        }
    }

    @Test
    fun unusualRatioIsFound() {
        val track = movie.subtitle("he").corrected(TimeCorrection(1.0173, -4_000L))
        assertInSync(movie.subtitle("he"), track, matcher.match(movie.subtitle("en"), track))
    }

    @Test
    fun unsupportedLanguageNeedsTheSameTimes() {
        val russian = SubtitleTrack(movie.subtitle("he", jitter = 200).cues, "ru")
        assertNotNull(matcher.match(movie.subtitle("en"), russian))
        assertNull(matcher.match(movie.subtitle("en"), SubtitleTrack(SubtitleTestData.Movie(2).subtitle("he").cues, "ru")))
    }

    @Test
    fun imageTracksAreMatchedOnTimes() {
        val pictures = SubtitleTrack(movie.subtitle("en").cues.map { it.copy(text = "(picture)") }, "en", image = true)
        val track = movie.subtitle("he", jitter = 600, missing = 0.2).corrected(TimeCorrection(offset = 2_500))
        assertEquals(-2_500.0, matcher.match(pictures, track)!!.correction.offset.toDouble(), 150.0)
        for (seed in 2..8) assertNull(matcher.match(pictures, SubtitleTestData.Movie(seed).subtitle("he")))
    }

    @Test
    fun anotherCutDoesNotMatch() {
        // A scene of 40 s is missing in the middle: no single correction can fix it
        val cues = movie.subtitle("he").cues
        val cut = cues.filterIndexed { index, _ -> index < 320 || index > 380 }.mapIndexed { index, cue ->
            if (index < 320) cue else cue.copy(start = cue.start - 40_000, end = cue.end - 40_000)
        }
        assertNull(matcher.match(movie.subtitle("en"), SubtitleTrack(cut, "he")))
    }

    @Test
    fun languagesAreDetected() {
        SubtitleDictionary.LANGUAGES.forEach { assertEquals(it, dictionary.detectLanguage(movie.subtitle(it).cues)) }
        val italian = "Non lo so, ma dobbiamo andare via subito. Mio fratello è ancora a casa e la polizia sta arrivando. Che cosa vuoi fare adesso?"
        assertNull(dictionary.detectLanguage(List(5) { SubtitleCue(it * 1000L, it * 1000L + 900, italian) }))
    }
}
