/*
 * ************************************************************************
 *  SubtitleCue.kt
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

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToLong

/** A single subtitle line. Times are in milliseconds */
data class SubtitleCue(val start: Long, val end: Long, val text: String)

/** Linear time correction: newTime = time * ratio + offset (in milliseconds) */
data class TimeCorrection(val ratio: Double = 1.0, val offset: Long = 0L) {
    fun apply(time: Long) = (time * ratio).roundToLong() + offset
    fun apply(cues: List<SubtitleCue>) = cues
        .map { it.copy(start = apply(it.start), end = apply(it.end)) }
        .filter { it.end > 0 }
        .map { if (it.start < 0) it.copy(start = 0) else it }
}

/** Reads the text subtitle formats (SubRip, WebVTT, SSA/ASS, MicroDVD) and writes SubRip */
object SubtitleFormat {
    private val srtTiming = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3}).*""")
    private val assTime = Regex("""(\d+):(\d{1,2}):(\d{1,2})[.:](\d{1,2})""")
    private val microDvd = Regex("""\{(\d+)\}\{(\d+)\}(.*)""")
    private val tags = Regex("""<[^>]*>|\{[^}]*\}""")
    private val hearingImpaired = Regex("""\[[^\]]*\]|\([^)]*\)|[♪♫#]""")

    /** Decode the content of a subtitle file. Files that are not Unicode use the legacy charset of their language */
    fun decode(bytes: ByteArray, language: String): String {
        if (bytes.size >= 2) {
            val first = bytes[0].toInt() and 0xFF
            val second = bytes[1].toInt() and 0xFF
            if (first == 0xFF && second == 0xFE || first == 0xFE && second == 0xFF) return String(bytes, Charsets.UTF_16)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (e: CharacterCodingException) {
            val charset = when (SubtitleLanguage.normalize(language)) {
                "he" -> "windows-1255"
                "ko" -> "x-windows-949"
                "ru", "uk", "bg", "sr", "mk", "be" -> "windows-1251"
                "ar", "fa", "ur" -> "windows-1256"
                "el" -> "windows-1253"
                "tr" -> "windows-1254"
                "pl", "cs", "sk", "hu", "ro", "hr", "sl" -> "windows-1250"
                else -> "windows-1252"
            }
            String(bytes, if (Charset.isSupported(charset)) Charset.forName(charset) else Charsets.ISO_8859_1)
        }
    }

    /**
     * @param defaultFps the frame rate used by MicroDVD files that don't specify it
     * @return the cues sorted by time, or an empty list if the format is not supported
     */
    fun parse(content: String, defaultFps: Double = 23.976): List<SubtitleCue> {
        val lines = content.lines()
        val cues = when {
            lines.any { it.startsWith("Dialogue:") } -> parseAss(lines)
            lines.any { srtTiming.matches(it.trim()) } -> parseSrt(lines)
            lines.any { microDvd.matches(it.trim()) } -> parseMicroDvd(lines, defaultFps)
            else -> emptyList()
        }
        return cues.filter { it.text.isNotBlank() && it.end > it.start }.sortedBy { it.start }
    }

    private fun parseSrt(lines: List<String>): List<SubtitleCue> {
        val timings = lines.indices.mapNotNull { index -> srtTiming.matchEntire(lines[index].trim())?.let { index to it } }
        return timings.mapIndexed { i, (index, match) ->
            val next = timings.getOrNull(i + 1)?.first ?: lines.size
            val text = lines.subList(index + 1, next).toMutableList()
            // Drop the blank separator and the number belonging to the next cue
            if (next < lines.size && text.isNotEmpty() && text.last().trim().all { it.isDigit() }
                && (text.size == 1 || text[text.size - 2].isBlank())) text.removeAt(text.lastIndex)
            val values = match.groupValues
            SubtitleCue(
                time(values[1], values[2], values[3], values[4]),
                time(values[5], values[6], values[7], values[8]),
                text.filter { it.isNotBlank() }.joinToString("\n") { it.trim() }
            )
        }
    }

    private fun time(hours: String, minutes: String, seconds: String, fraction: String) =
        ((hours.toLongOrNull() ?: 0L) * 3600L + minutes.toLong() * 60L + seconds.toLong()) * 1000L + fraction.padEnd(3, '0').toLong()

    private fun parseAss(lines: List<String>) = lines.filter { it.startsWith("Dialogue:") }.mapNotNull { line ->
        val fields = line.removePrefix("Dialogue:").split(",", limit = 10)
        if (fields.size < 10) return@mapNotNull null
        val start = assTime(fields[1]) ?: return@mapNotNull null
        val end = assTime(fields[2]) ?: return@mapNotNull null
        SubtitleCue(start, end, cleanAss(fields[9]))
    }

    private fun assTime(value: String) = assTime.matchEntire(value.trim())?.destructured?.let { (hours, minutes, seconds, fraction) ->
        (hours.toLong() * 3600L + minutes.toLong() * 60L + seconds.toLong()) * 1000L + fraction.padEnd(3, '0').toLong()
    }

    /** Remove the SSA/ASS override tags from a dialogue text */
    fun cleanAss(text: String) = text.replace(Regex("""\{[^}]*\}"""), "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim()

    private fun parseMicroDvd(lines: List<String>, defaultFps: Double): List<SubtitleCue> {
        var fps = defaultFps
        return lines.mapNotNull { line ->
            val (start, end, text) = microDvd.matchEntire(line.trim())?.destructured ?: return@mapNotNull null
            if (start.toLong() <= 1L) text.trim().toDoubleOrNull()?.let {
                if (it > 1.0) fps = it
                return@mapNotNull null
            }
            SubtitleCue((start.toLong() * 1000 / fps).toLong(), (end.toLong() * 1000 / fps).toLong(), text.replace(tags, "").replace('|', '\n'))
        }
    }

    fun toSrt(cues: List<SubtitleCue>) = buildString {
        cues.forEachIndexed { index, cue ->
            append(index + 1).append("\r\n")
            append(srtTime(cue.start)).append(" --> ").append(srtTime(cue.end)).append("\r\n")
            append(cue.text.replace("\n", "\r\n")).append("\r\n\r\n")
        }
    }

    private fun srtTime(time: Long) = String.format(
        Locale.ROOT, "%02d:%02d:%02d,%03d", time / 3600000L, time / 60000L % 60L, time / 1000L % 60L, time % 1000L
    )

    /** The spoken text only: no formatting and no sound description */
    fun spokenText(text: String) = text.replace(tags, " ").replace(hearingImpaired, " ").trim()
}

object SubtitleLanguage {
    /** Convert the ISO 639-1, ISO 639-2 and regional codes to a base ISO 639-1 language when there is one */
    fun normalize(language: String): String {
        val base = language.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-')
        return when (base) {
            "iw" -> "he"
            "in" -> "id"
            "pb", "pob" -> "pt"
            "fre" -> "fr"
            "ger" -> "de"
            else -> if (base.length != 3) base else codes[base] ?: base
        }
    }

    /** The language code used as the extension of the saved file, like "heb" */
    fun iso3(language: String): String {
        val base = normalize(language)
        return try {
            Locale.forLanguageTag(base).isO3Language.ifEmpty { base }
        } catch (e: java.util.MissingResourceException) {
            base
        }
    }

    private val codes by lazy {
        Locale.getISOLanguages().mapNotNull { code ->
            try {
                Locale.forLanguageTag(code).isO3Language to when (code) {
                    "iw" -> "he"
                    "in" -> "id"
                    else -> code
                }
            } catch (e: java.util.MissingResourceException) {
                null
            }
        }.toMap()
    }
}
