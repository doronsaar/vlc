/*
 * ************************************************************************
 *  EmbeddedSubtitles.kt
 * *************************************************************************
 * Copyright © 2027 VLC authors and VideoLAN
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 */

package org.videolan.vlc.subtitles

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.Inflater

/**
 * A subtitle track of a video file
 * @param image true if the subtitles are pictures: the cues only have times
 */
class EmbeddedTrack(val language: String, val forced: Boolean, val cues: List<SubtitleCue>, val image: Boolean = false)

/**
 * Reads the text subtitle tracks of the Matroska and MP4 files, as libvlc doesn't expose their content.
 * The times of the Matroska image tracks (Blu-ray and DVD) are read when there is no full text track.
 * Only the subtitles are read: the audio and video data is skipped.
 */
object EmbeddedSubtitles {

    /**
     * @param checkCancelled called regularly, and expected to throw to interrupt the reading
     * @return the tracks, or an empty list if there is none or if the container is not supported
     */
    fun read(file: File, checkCancelled: () -> Unit = {}): List<EmbeddedTrack> = try {
        BufferedFile(file).use { input ->
            when {
                input.length < 12 -> emptyList()
                input.uint32() == 0x1A45DFA3L -> MatroskaReader(input, checkCancelled).read()
                input.run { seek(4); string(4) } in listOf("ftyp", "moov", "mdat", "free", "skip", "wide") -> Mp4Reader(input, checkCancelled).read()
                else -> emptyList()
            }
        }
    } catch (e: IOException) {
        emptyList()
    } catch (e: IndexOutOfBoundsException) { // malformed file
        emptyList()
    }.filter { it.cues.isNotEmpty() }
}

/** Random access with a small buffer: most of the reads are a few bytes, far from each other */
internal class BufferedFile(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val buffer = ByteArray(4096)
    private var bufferStart = 0L
    private var bufferSize = 0
    val length = input.length()
    var position = 0L
        private set

    fun seek(target: Long) {
        if (target < 0) throw EOFException()
        position = target
    }

    fun byte(): Int {
        if (position < bufferStart || position >= bufferStart + bufferSize) {
            input.seek(position)
            bufferStart = position
            bufferSize = input.read(buffer).coerceAtLeast(0)
            if (bufferSize == 0) throw EOFException()
        }
        return buffer[(position++ - bufferStart).toInt()].toInt() and 0xFF
    }

    fun bytes(size: Long): ByteArray {
        if (size < 0 || size > MAX_BLOCK || position + size > length) throw EOFException()
        val result = ByteArray(size.toInt())
        input.seek(position)
        input.readFully(result)
        position += size
        return result
    }

    fun uint(size: Int): Long {
        var result = 0L
        repeat(size) { result = result shl 8 or byte().toLong() }
        return result
    }

    fun uint32() = uint(4)
    fun string(size: Int) = String(CharArray(size) { byte().toChar() })
    override fun close() = input.close()

    companion object {
        private const val MAX_BLOCK = 64L * 1024 * 1024
    }
}

private class MatroskaReader(private val input: BufferedFile, private val checkCancelled: () -> Unit) {
    private class Element(val id: Long, val start: Long, val end: Long)
    private class Track(val number: Long, val codec: String, val language: String, val forced: Boolean, val compression: Int, val settings: ByteArray) {
        val cues = ArrayList<SubtitleCue>()
        val image get() = codec in IMAGE_CODECS
    }

    private class CuePoint(val time: Long, val track: Long, val cluster: Long, val position: Long)

    private var timeScale = 1_000_000L
    private var segmentStart = 0L
    private val tracks = HashMap<Long, Track>()
    private val cuePoints = ArrayList<CuePoint>()

    private fun element(limit: Long): Element {
        val first = input.byte()
        val idSize = first.countLeadingZeroBits() - 24 + 1
        if (idSize > 4) throw IOException("Invalid element id")
        var id = first.toLong()
        repeat(idSize - 1) { id = id shl 8 or input.byte().toLong() }
        val sizeFirst = input.byte()
        val sizeSize = sizeFirst.countLeadingZeroBits() - 24 + 1
        if (sizeSize > 8) throw IOException("Invalid element size")
        var size = (sizeFirst and ((1 shl (8 - sizeSize)) - 1)).toLong()
        var unknown = size == ((1 shl (8 - sizeSize)) - 1).toLong()
        repeat(sizeSize - 1) {
            val value = input.byte()
            unknown = unknown && value == 0xFF
            size = size shl 8 or value.toLong()
        }
        val start = input.position
        return Element(id, start, if (unknown || size > limit - start) limit else start + size)
    }

    private inline fun children(parent: Element, block: (Element) -> Unit) {
        input.seek(parent.start)
        while (input.position < parent.end) {
            val child = element(parent.end)
            block(child)
            input.seek(child.end)
        }
    }

    private fun uint(element: Element): Long {
        input.seek(element.start)
        return input.uint((element.end - element.start).toInt().coerceIn(0, 8))
    }

    private fun data(element: Element): ByteArray {
        input.seek(element.start)
        return input.bytes(element.end - element.start)
    }

    fun read(): List<EmbeddedTrack> {
        input.seek(0)
        var segment: Element
        do {
            segment = element(input.length)
            if (segment.id != SEGMENT) input.seek(segment.end)
        } while (segment.id != SEGMENT)
        segmentStart = segment.start

        // The headers are before the first cluster, and the index may be at the end
        var cues: Element? = null
        var firstCluster = -1L
        input.seek(segment.start)
        while (input.position < segment.end && firstCluster == -1L) {
            val position = input.position
            val child = element(segment.end)
            when (child.id) {
                SEEK_HEAD -> cues = findCues(child) ?: cues
                INFO -> children(child) { if (it.id == TIMESTAMP_SCALE) timeScale = uint(it).coerceAtLeast(1) }
                TRACKS -> children(child) { if (it.id == TRACK_ENTRY) readTrack(it) }
                CUES -> cues = child
                CLUSTER -> firstCluster = position
            }
            input.seek(child.end)
        }
        if (tracks.values.any { !it.image && !it.forced }) tracks.values.removeAll { it.image }
        if (tracks.isEmpty() || firstCluster == -1L) return emptyList()

        cues?.let { readCues(it) }
        val indexed = cuePoints.filter { it.position >= 0 }.map { it.track }.toSet()
        // Seek directly to the subtitles when all of them are indexed, as it avoids reading the whole file
        if (!indexed.containsAll(tracks.keys) || !readIndexed()) {
            tracks.values.forEach { it.cues.clear() }
            readClusters(firstCluster, segment.end)
        }
        return tracks.values.sortedBy { it.number }.map {
            EmbeddedTrack(it.language, it.forced, fixDurations(if (it.codec == PGS) joinPictures(it.cues) else it.cues), it.image)
        }
    }

    /**
     * A Blu-ray subtitle is a sequence of screens: the first one shows it, some others may update it, and an empty one hides it
     */
    private fun joinPictures(screens: List<SubtitleCue>): List<SubtitleCue> {
        val result = ArrayList<SubtitleCue>()
        var shown: SubtitleCue? = null
        screens.sortedBy { it.start }.forEach { screen ->
            val current = shown
            if (current == null) {
                if (screen.text != SCREEN_EMPTY) shown = screen
            } else if (screen.text != SCREEN_UPDATE) {
                result.add(current.copy(end = screen.start, text = PICTURE))
                shown = screen.takeIf { it.text == SCREEN_NEW }
            }
        }
        shown?.let { result.add(it.copy(text = PICTURE)) }
        return result
    }

    /** Some muxers don't write the duration */
    private fun fixDurations(cues: List<SubtitleCue>): List<SubtitleCue> {
        val sorted = cues.filter { it.text.isNotBlank() }.sortedBy { it.start }
        return sorted.mapIndexed { index, cue ->
            if (cue.end > cue.start) cue
            else cue.copy(end = minOf(cue.start + 3000L, sorted.getOrNull(index + 1)?.start?.takeIf { it > cue.start } ?: Long.MAX_VALUE))
        }
    }

    private fun findCues(seekHead: Element): Element? {
        var position = -1L
        children(seekHead) { seek ->
            var id = 0L
            var target = -1L
            children(seek) {
                if (it.id == SEEK_ID) id = uint(it)
                if (it.id == SEEK_POSITION) target = uint(it)
            }
            if (id == CUES) position = target
        }
        if (position < 0 || segmentStart + position >= input.length) return null
        input.seek(segmentStart + position)
        return element(input.length).takeIf { it.id == CUES }
    }

    private fun readTrack(entry: Element) {
        var number = 0L
        var type = 0L
        var codec = ""
        var language = "eng" // default value of the format
        var bcp47: String? = null
        var forced = false
        var compression = NO_COMPRESSION
        var settings = ByteArray(0)
        children(entry) {
            when (it.id) {
                TRACK_NUMBER -> number = uint(it)
                TRACK_TYPE -> type = uint(it)
                CODEC_ID -> codec = String(data(it)).trimEnd('\u0000')
                LANGUAGE -> language = String(data(it)).trimEnd('\u0000')
                LANGUAGE_BCP47 -> bcp47 = String(data(it)).trimEnd('\u0000')
                FLAG_FORCED -> forced = uint(it) == 1L
                CONTENT_ENCODINGS -> children(it) { encoding ->
                    children(encoding) { content ->
                        if (content.id == CONTENT_ENCRYPTION) compression = UNSUPPORTED
                        if (content.id == CONTENT_COMPRESSION) {
                            if (compression == NO_COMPRESSION) compression = ZLIB // default value of the format
                            children(content) { item ->
                                if (item.id == COMPRESSION_ALGORITHM) compression = uint(item).toInt()
                                if (item.id == COMPRESSION_SETTINGS) settings = data(item)
                            }
                        }
                    }
                }
            }
        }
        if (type == SUBTITLE_TRACK && (codec.startsWith("S_TEXT/") || codec in IMAGE_CODECS) && compression in listOf(NO_COMPRESSION, ZLIB, HEADER_STRIPPING))
            tracks[number] = Track(number, codec, bcp47 ?: language, forced, compression, settings)
    }

    private fun readCues(cues: Element) = children(cues) { point ->
        if (point.id == CUE_POINT) {
            var time = 0L
            children(point) { item ->
                if (item.id == CUE_TIME) time = uint(item)
                if (item.id == CUE_TRACK_POSITIONS) {
                    var track = 0L
                    var cluster = -1L
                    var position = -1L
                    children(item) {
                        when (it.id) {
                            CUE_TRACK -> track = uint(it)
                            CUE_CLUSTER_POSITION -> cluster = uint(it)
                            CUE_RELATIVE_POSITION -> position = uint(it)
                        }
                    }
                    if (track in tracks) cuePoints.add(CuePoint(time, track, cluster, position))
                }
            }
        }
    }

    /** @return false if the index is wrong */
    private fun readIndexed(): Boolean {
        cuePoints.forEachIndexed { index, point ->
            if (index % 64 == 0) checkCancelled()
            input.seek(segmentStart + point.cluster)
            val cluster = element(input.length)
            if (cluster.id != CLUSTER || point.position < 0) return false
            input.seek(cluster.start + point.position)
            val block = element(cluster.end)
            when (block.id) {
                SIMPLE_BLOCK -> readBlock(block, 0L, 0L, point)
                BLOCK_GROUP -> readBlockGroup(block, 0L, point)
                else -> return false
            }
        }
        // An index with very few entries is not a complete one
        return tracks.values.all { it.cues.size >= MIN_INDEXED || it.forced }
    }

    private fun readClusters(firstCluster: Long, end: Long) {
        input.seek(firstCluster)
        var time = 0L
        var count = 0
        while (input.position < end) {
            if (count++ % 256 == 0) checkCancelled()
            val child = try {
                element(end)
            } catch (e: IOException) { // truncated file
                return
            }
            when (child.id) {
                // Continue with the children. This also works for the clusters of unknown size
                CLUSTER -> input.seek(child.start)
                CLUSTER_TIMESTAMP -> {
                    time = uint(child)
                    input.seek(child.end)
                }
                SIMPLE_BLOCK -> {
                    readBlock(child, time, 0L)
                    input.seek(child.end)
                }
                BLOCK_GROUP -> {
                    readBlockGroup(child, time)
                    input.seek(child.end)
                }
                else -> input.seek(child.end)
            }
        }
    }

    private fun readBlockGroup(group: Element, clusterTime: Long, point: CuePoint? = null) {
        var block: Element? = null
        var duration = 0L
        children(group) {
            if (it.id == BLOCK) {
                block = it
                // Don't read the details of the audio and video blocks
                input.seek(it.start)
                if (vint() !in tracks) return
            }
            if (it.id == BLOCK_DURATION) duration = uint(it)
        }
        block?.let { readBlock(it, clusterTime, duration, point) }
    }

    private fun vint(): Long {
        val first = input.byte()
        val size = first.countLeadingZeroBits() - 24 + 1
        if (size > 8) throw IOException("Invalid number")
        var value = (first and ((1 shl (8 - size)) - 1)).toLong()
        repeat(size - 1) { value = value shl 8 or input.byte().toLong() }
        return value
    }

    /** @param point the index entry of this block, that gives the absolute time */
    private fun readBlock(block: Element, clusterTime: Long, duration: Long, point: CuePoint? = null) {
        input.seek(block.start)
        val track = tracks[vint()] ?: return
        val relative = input.uint(2).toShort()
        input.byte() // flags: the subtitles don't use lacing
        // The beginning is enough to know if there is a picture
        val size = block.end - input.position
        var data = input.bytes(if (track.image && track.compression != ZLIB) minOf(size, PICTURE_HEADER) else size)
        data = when (track.compression) {
            ZLIB -> inflate(data, track.image) ?: return
            HEADER_STRIPPING -> track.settings + data
            else -> data
        }
        val start = (point?.time ?: (clusterTime + relative)) * timeScale / 1_000_000L
        if (track.image) {
            track.cues.add(SubtitleCue(start, start + duration * timeScale / 1_000_000L, if (track.codec == PGS) screenType(data) ?: return else PICTURE))
            return
        }
        val text = String(data, Charsets.UTF_8).trimEnd('\u0000')
        track.cues.add(SubtitleCue(start, start + duration * timeScale / 1_000_000L, when (track.codec) {
            // ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            "S_TEXT/ASS", "S_TEXT/SSA" -> SubtitleFormat.cleanAss(text.split(",", limit = 9).last())
            else -> text.trim()
        }))
    }

    /** Read the presentation composition, that is always the first segment of a Blu-ray screen */
    private fun screenType(data: ByteArray) = when {
        data.size < 14 || data[0].toInt() != 0x16 -> null
        data[13].toInt() == 0 -> SCREEN_EMPTY // number of pictures
        data[10].toInt() and 0xFF == 0x80 -> SCREEN_NEW // start of an epoch
        else -> SCREEN_UPDATE
    }

    private fun inflate(data: ByteArray, headerOnly: Boolean): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!inflater.finished()) {
                val size = inflater.inflate(buffer)
                if (size == 0) break
                output.write(buffer, 0, size)
                if (headerOnly) break
                if (output.size() > MAX_TEXT) return null
            }
            output.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    companion object {
        private const val SEGMENT = 0x18538067L
        private const val SEEK_HEAD = 0x114D9B74L
        private const val SEEK_ID = 0x53ABL
        private const val SEEK_POSITION = 0x53ACL
        private const val INFO = 0x1549A966L
        private const val TIMESTAMP_SCALE = 0x2AD7B1L
        private const val TRACKS = 0x1654AE6BL
        private const val TRACK_ENTRY = 0xAEL
        private const val TRACK_NUMBER = 0xD7L
        private const val TRACK_TYPE = 0x83L
        private const val CODEC_ID = 0x86L
        private const val LANGUAGE = 0x22B59CL
        private const val LANGUAGE_BCP47 = 0x22B59DL
        private const val FLAG_FORCED = 0x55AAL
        private const val CONTENT_ENCODINGS = 0x6D80L
        private const val CONTENT_COMPRESSION = 0x5034L
        private const val CONTENT_ENCRYPTION = 0x5035L
        private const val COMPRESSION_ALGORITHM = 0x4254L
        private const val COMPRESSION_SETTINGS = 0x4255L
        private const val CUES = 0x1C53BB6BL
        private const val CUE_POINT = 0xBBL
        private const val CUE_TIME = 0xB3L
        private const val CUE_TRACK_POSITIONS = 0xB7L
        private const val CUE_TRACK = 0xF7L
        private const val CUE_CLUSTER_POSITION = 0xF1L
        private const val CUE_RELATIVE_POSITION = 0xF0L
        private const val CLUSTER = 0x1F43B675L
        private const val CLUSTER_TIMESTAMP = 0xE7L
        private const val SIMPLE_BLOCK = 0xA3L
        private const val BLOCK_GROUP = 0xA0L
        private const val BLOCK = 0xA1L
        private const val BLOCK_DURATION = 0x9BL

        private const val PGS = "S_HDMV/PGS"
        private val IMAGE_CODECS = listOf(PGS, "S_VOBSUB")
        private const val PICTURE_HEADER = 32L
        private const val PICTURE = "(picture)"
        private const val SCREEN_NEW = "new"
        private const val SCREEN_UPDATE = "update"
        private const val SCREEN_EMPTY = "empty"

        private const val SUBTITLE_TRACK = 0x11L
        private const val UNSUPPORTED = -2
        private const val NO_COMPRESSION = -1
        private const val ZLIB = 0
        private const val HEADER_STRIPPING = 3
        private const val MAX_TEXT = 1024 * 1024
        private const val MIN_INDEXED = 15
    }
}

private class Mp4Reader(private val input: BufferedFile, private val checkCancelled: () -> Unit) {
    private class Box(val type: String, val start: Long, val end: Long)

    private fun boxes(start: Long, end: Long): List<Box> {
        val result = ArrayList<Box>()
        var position = start
        while (position + 8 <= end) {
            input.seek(position)
            var size = input.uint32()
            val type = input.string(4)
            if (size == 1L) size = input.uint(8) else if (size == 0L) size = end - position
            val content = input.position
            if (size < content - position) break
            result.add(Box(type, content, minOf(end, position + size)))
            position += size
        }
        return result
    }

    private fun Box.child(type: String) = boxes(start, end).firstOrNull { it.type == type }

    fun read(): List<EmbeddedTrack> {
        val moov = boxes(0, input.length).firstOrNull { it.type == "moov" } ?: return emptyList()
        return boxes(moov.start, moov.end).filter { it.type == "trak" }.mapNotNull { readTrack(it) }
    }

    private fun readTrack(track: Box): EmbeddedTrack? {
        val media = track.child("mdia") ?: return null
        val handler = media.child("hdlr") ?: return null
        input.seek(handler.start + 8)
        if (input.string(4) !in listOf("sbtl", "text", "subt")) return null
        val header = media.child("mdhd") ?: return null
        input.seek(header.start)
        val version = input.byte()
        input.seek(header.start + if (version == 1) 20 else 12)
        val timeScale = input.uint32().coerceAtLeast(1)
        input.uint(if (version == 1) 8 else 4)
        val packed = input.uint(2).toInt()
        val language = String(intArrayOf(10, 5, 0).map { 0x60 + (packed shr it and 0x1F) }.map { it.toChar() }.toCharArray())

        val table = media.child("minf")?.child("stbl") ?: return null
        val description = table.child("stsd") ?: return null
        input.seek(description.start + 12)
        if (input.string(4) !in listOf("tx3g", "text")) return null

        val durations = ArrayList<Long>()
        entries(table.child("stts") ?: return null) { count ->
            repeat(count) {
                val samples = input.uint32()
                val duration = input.uint32()
                if (durations.size + samples > MAX_SAMPLES) throw IOException("Too many samples")
                repeat(samples.toInt()) { durations.add(duration) }
            }
        }
        val sizeBox = table.child("stsz") ?: return null
        input.seek(sizeBox.start + 4)
        val fixedSize = input.uint32()
        val count = input.uint32()
        if (count > MAX_SAMPLES) return null
        val sizes = LongArray(count.toInt()) { if (fixedSize != 0L) fixedSize else input.uint32() }
        val chunks = ArrayList<Long>()
        val offsets = table.child("stco")
        entries(offsets ?: table.child("co64") ?: return null) { chunkCount ->
            repeat(chunkCount) { chunks.add(input.uint(if (offsets != null) 4 else 8)) }
        }
        val runs = ArrayList<Pair<Long, Long>>() // first chunk, samples per chunk
        entries(table.child("stsc") ?: return null) { runCount ->
            repeat(runCount) {
                runs.add(input.uint32() to input.uint32())
                input.uint32()
            }
        }

        val cues = ArrayList<SubtitleCue>()
        var sample = 0
        var time = 0L
        var run = 0
        chunks.forEachIndexed { index, offset ->
            if (index % 64 == 0) checkCancelled()
            while (run + 1 < runs.size && runs[run + 1].first <= index + 1) run++
            var position = offset
            repeat((runs.getOrNull(run)?.second ?: 0L).coerceAtMost(MAX_SAMPLES).toInt()) {
                if (sample >= sizes.size || sample >= durations.size) return@forEachIndexed
                val end = time + durations[sample]
                if (sizes[sample] > 2) {
                    input.seek(position)
                    val length = input.uint(2)
                    if (length in 1..sizes[sample] - 2) {
                        val data = input.bytes(length)
                        val utf16 = data.size > 1 && (data[0].toInt() and 0xFF) in 0xFE..0xFF
                        val text = String(data, if (utf16) Charsets.UTF_16 else Charsets.UTF_8).trim()
                        if (text.isNotEmpty()) cues.add(SubtitleCue(time * 1000 / timeScale, end * 1000 / timeScale, text))
                    }
                }
                position += sizes[sample]
                time = end
                sample++
            }
        }
        return EmbeddedTrack(language, false, cues)
    }

    private inline fun entries(box: Box, block: (Int) -> Unit) {
        input.seek(box.start + 4)
        val count = input.uint32()
        if (count > MAX_SAMPLES) throw IOException("Too many entries")
        block(count.toInt())
    }

    companion object {
        private const val MAX_SAMPLES = 1_000_000L
    }
}
