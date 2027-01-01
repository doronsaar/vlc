package org.videolan.vlc.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

/** Uses small files built here, with the same structure as the real ones */
class EmbeddedSubtitlesTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun number(value: Long, size: Int) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }
    private fun join(vararg parts: ByteArray) = parts.fold(ByteArray(0)) { all, part -> all + part }

    private fun ebml(id: Long, vararg content: ByteArray): ByteArray {
        val data = join(*content)
        val idSize = (4 downTo 1).first { id shr (8 * (it - 1)) != 0L }
        return number(id, idSize) + number(data.size.toLong() or (1L shl 28), 4) + data
    }

    private fun box(type: String, vararg content: ByteArray) = join(*content).let { number(it.size + 8L, 4) + type.toByteArray() + it }

    private fun read(content: ByteArray): List<EmbeddedTrack> {
        val file = File.createTempFile("embedded", null)
        return try {
            file.writeBytes(content)
            EmbeddedSubtitles.read(file)
        } finally {
            file.delete()
        }
    }

    private fun deflate(text: String) = Deflater().run {
        setInput(text.toByteArray())
        finish()
        val buffer = ByteArray(1000)
        buffer.copyOf(deflate(buffer))
    }

    @Test
    fun matroskaTracksAreRead() {
        fun track(number: Int, type: Int, codec: String, vararg more: ByteArray) =
            ebml(0xAE, ebml(0xD7, bytes(number)), ebml(0x83, bytes(type)), ebml(0x86, codec.toByteArray()), *more)
        fun block(track: Int, time: Long, data: ByteArray) = join(bytes(0x80 or track), number(time, 2), bytes(0), data)

        val compressed = ebml(0x6D80, ebml(0x6240, ebml(0x5034, ebml(0x4254, bytes(0)))))
        val file = join(
            ebml(0x1A45DFA3, ebml(0x4282, "matroska".toByteArray())),
            ebml(0x18538067,
                ebml(0x1549A966, ebml(0x2AD7B1, number(1_000_000, 4))),
                ebml(0x1654AE6B,
                    track(1, 1, "V_MPEG4/ISO/AVC"),
                    track(2, 0x11, "S_TEXT/UTF8", ebml(0x22B59C, "heb".toByteArray()), compressed),
                    track(3, 0x11, "S_TEXT/ASS"),
                    track(4, 0x11, "S_HDMV/PGS")),
                ebml(0x1F43B675, ebml(0xE7, number(60_000, 4)),
                    ebml(0xA3, block(1, 0, ByteArray(9000))),
                    ebml(0xA0, ebml(0xA1, block(2, 500, deflate("שלום"))), ebml(0x9B, number(1500, 2))),
                    ebml(0xA0, ebml(0xA1, block(3, 1000, "0,0,Default,,0,0,0,,{\\i1}Hi,\\Nyou".toByteArray())), ebml(0x9B, number(2000, 2))))))
        val tracks = read(file)
        assertEquals(listOf("heb", "eng"), tracks.map { it.language })
        assertEquals(listOf(SubtitleCue(60_500, 62_000, "שלום")), tracks[0].cues)
        assertEquals(listOf(SubtitleCue(61_000, 63_000, "Hi,\nyou")), tracks[1].cues)
    }

    @Test
    fun imageTrackTimesAreRead() {
        fun screen(time: Long, state: Int, pictures: Int) = ebml(0xA3, join(bytes(0x81), number(time, 2), bytes(0),
            bytes(0x16, 0, 11, 0, 0, 0, 0, 0, 0, 0, state, 0, 0, pictures), ByteArray(3000)))
        val tracks = read(join(ebml(0x1A45DFA3, ebml(0x4282, "matroska".toByteArray())), ebml(0x18538067,
            ebml(0x1654AE6B, ebml(0xAE, ebml(0xD7, bytes(1)), ebml(0x83, bytes(0x11)), ebml(0x86, "S_HDMV/PGS".toByteArray()))),
            ebml(0x1F43B675, ebml(0xE7, bytes(0)), screen(1000, 0x80, 1), screen(1500, 0x40, 1), screen(3000, 0, 0),
                screen(4000, 0x80, 1), screen(6000, 0x80, 2), screen(7000, 0, 0)))))
        assertTrue(tracks.single().image)
        assertEquals(listOf(1000L to 3000L, 4000L to 6000L, 6000L to 7000L), tracks.single().cues.map { it.start to it.end })
    }

    @Test
    fun mp4TracksAreRead() {
        val samples = listOf(bytes(0, 0), join(bytes(0, 5), "Hello".toByteArray()), bytes(0, 0), join(bytes(0, 3), "You".toByteArray()))
        val data = box("mdat", *samples.toTypedArray())
        val start = box("ftyp", "isom".toByteArray(), number(0, 4))
        fun table(vararg values: Long) = join(number(0, 4), *values.map { number(it, 4) }.toTypedArray())
        val file = join(start, data, box("moov", box("trak", box("mdia",
            box("mdhd", number(0, 12), number(1000, 4), number(9000, 4), number(0x15C7, 2), number(0, 2)),
            box("hdlr", number(0, 8), "sbtl".toByteArray(), number(0, 12)),
            box("minf", box("stbl",
                box("stsd", table(1), box("tx3g", number(0, 8))),
                box("stts", table(2, 2, 1000, 2, 3000)),
                box("stsz", table(0, 4, 2, 7, 2, 5)),
                box("stsc", table(1, 1, 4, 1)),
                box("stco", table(1, start.size + 8L))))))))
        val track = read(file).single()
        assertEquals("eng", track.language)
        assertEquals(listOf(SubtitleCue(1000, 2000, "Hello"), SubtitleCue(5000, 8000, "You")), track.cues)
    }

    @Test
    fun otherFilesAreIgnored() {
        assertTrue(read(ByteArray(0)).isEmpty())
        assertTrue(read(ByteArrayOutputStream().apply { repeat(5000) { write(it) } }.toByteArray()).isEmpty())
        assertTrue(read(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x80, 0, 0, 0, 0, 0, 0, 0, 0)).isEmpty())
    }
}
