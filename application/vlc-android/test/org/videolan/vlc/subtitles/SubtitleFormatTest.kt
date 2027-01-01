package org.videolan.vlc.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFormatTest {
    @Test
    fun srtIsParsedAndWritten() {
        val cues = SubtitleFormat.parse("1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nyou\r\n\r\n2\r\n01:02:03,004 --> 01:02:05,000\r\n1984\r\n\r\n")
        assertEquals(listOf(SubtitleCue(1500, 3000, "<i>Hello</i>\nyou"), SubtitleCue(3723004, 3725000, "1984")), cues)
        assertEquals(cues, SubtitleFormat.parse(SubtitleFormat.toSrt(cues)))
    }

    @Test
    fun otherFormatsAreParsed() {
        assertEquals(listOf(SubtitleCue(1000, 2500, "Hi\nthere, you")),
            SubtitleFormat.parse("[Events]\nDialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,{\\b1}Hi\\Nthere, you"))
        assertEquals(listOf(SubtitleCue(1000, 2000, "Hi\nyou")), SubtitleFormat.parse("{1}{1}25.000\n{25}{50}Hi|you"))
        assertEquals(listOf(SubtitleCue(61000, 62000, "Hi")), SubtitleFormat.parse("WEBVTT\n\n01:01.000 --> 01:02.000 align:start\nHi"))
        assertTrue(SubtitleFormat.parse("<html>error</html>").isEmpty())
    }

    @Test
    fun legacyCharsetsAreDecoded() {
        assertEquals("שלום", SubtitleFormat.decode("שלום".toByteArray(charset("windows-1255")), "he"))
        assertEquals("שלום", SubtitleFormat.decode("\uFEFFשלום".toByteArray(), "he"))
        assertEquals("mañana", SubtitleFormat.decode("mañana".toByteArray(Charsets.ISO_8859_1), "es"))
    }

    @Test
    fun correctionMovesAndScalesTheCues() {
        val cues = listOf(SubtitleCue(1000, 2000, "gone"), SubtitleCue(4000, 6000, "cut"), SubtitleCue(10000, 11000, "ok"))
        assertEquals(listOf(SubtitleCue(0, 500, "cut"), SubtitleCue(2500, 3000, "ok")), TimeCorrection(0.5, -2500).apply(cues))
    }

    @Test
    fun languageCodesAreNormalized() {
        assertEquals("he", SubtitleLanguage.normalize("iw"))
        assertEquals("he", SubtitleLanguage.normalize("heb"))
        assertEquals("pt", SubtitleLanguage.normalize("pt-BR"))
        assertEquals("fr", SubtitleLanguage.normalize("fre"))
        assertEquals("heb", SubtitleLanguage.iso3("he"))
        assertEquals("por", SubtitleLanguage.iso3("pt-br"))
    }
}
