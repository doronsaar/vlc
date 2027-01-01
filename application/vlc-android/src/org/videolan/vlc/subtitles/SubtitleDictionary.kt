/*
 * ************************************************************************
 *  SubtitleDictionary.kt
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

import java.io.Reader
import java.text.Normalizer
import java.util.Locale

/**
 * The most common words, translated to all the supported languages.
 * A concept is a line of the dictionary file, and is identified by its index.
 */
class SubtitleDictionary(reader: Reader) {
    private val words: Map<String, Map<String, List<Int>>>

    init {
        val maps = LANGUAGES.associateWith { HashMap<String, MutableList<Int>>() }
        reader.useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.forEachIndexed { concept, line ->
                line.split('|').zip(LANGUAGES).forEach { (translations, language) ->
                    translations.split('/').flatMap { tokenize(it, language) }.distinct().forEach { word ->
                        maps.getValue(language).getOrPut(word) { ArrayList() }.add(concept)
                    }
                }
            }
        }
        words = maps
    }

    /** All the concepts found in a text */
    fun concepts(text: String, language: String): Set<Int> {
        val dictionary = words[language] ?: return emptySet()
        val result = HashSet<Int>()
        tokenize(SubtitleFormat.spokenText(text), language).forEach { token ->
            variants(token, language).forEach { variant -> dictionary[variant]?.let { result.addAll(it) } }
        }
        return result
    }

    private fun variants(token: String, language: String): List<String> = when (language) {
        // Hebrew prefixes are attached to the word (and, the, in, to, from, that, as)
        "he" -> {
            val variants = arrayListOf(token)
            var rest = token
            while (variants.size < 4 && rest.length > 2 && rest[0] in HEBREW_PREFIXES) {
                rest = rest.substring(1)
                variants.add(rest)
            }
            variants
        }
        // Korean particles and verb endings follow the word
        "ko" -> (token.length downTo 1).map { token.substring(0, it) }
            .filter { it.length > 1 || token.length == 1 || token.length == 2 && token[1] in KOREAN_PARTICLES }
        else -> if (token.length > 4 && token.endsWith("s")) listOf(token, token.dropLast(1)) else listOf(token)
    }

    /**
     * Find the language of a subtitle from its content, as the language of a track is often missing or wrong
     * @return null if this is not a supported language
     */
    fun detectLanguage(cues: List<SubtitleCue>): String? {
        val sample = cues.asSequence().map { SubtitleFormat.spokenText(it.text) }.filter { it.isNotEmpty() }.take(400).joinToString(" ")
        val letters = sample.filter { it.isLetter() }
        if (letters.length < 40) return null
        if (letters.count { it in '\u05D0'..'\u05EA' } > letters.length / 2) return "he"
        if (letters.count { it in '\uAC00'..'\uD7A3' } > letters.length / 2) return "ko"
        if (letters.count { it < '\u0250' } < letters.length / 2) return null
        return LANGUAGES.filter { it != "he" && it != "ko" }.map { language ->
            val tokens = tokenize(sample, language)
            language to tokens.count { words.getValue(language).containsKey(it) }.toDouble() / tokens.size
        }.maxByOrNull { it.second }?.takeIf { it.second >= MIN_KNOWN_WORDS }?.first
    }

    companion object {
        /** Same order as the columns of the file */
        val LANGUAGES = listOf("en", "he", "es", "pt", "fr", "de", "ko")
        private const val HEBREW_PREFIXES = "והבלמשכ"
        private const val KOREAN_PARTICLES = "은는이가을를의에도로과와만야"
        private const val MIN_KNOWN_WORDS = 0.4
        private val marks = Regex("\\p{Mn}+")
        private val separators = Regex("[^\\p{L}\\p{N}]+")

        fun isSupported(language: String) = language in LANGUAGES

        private fun tokenize(text: String, language: String): List<String> {
            var normalized = text.lowercase(Locale.ROOT)
            normalized = when (language) {
                "ko" -> Normalizer.normalize(normalized, Normalizer.Form.NFC)
                // Remove the accents, and the Hebrew vowel points
                else -> Normalizer.normalize(normalized, Normalizer.Form.NFD).replace(marks, "").replace("ß", "ss")
            }
            if (language == "en" || language == "he") normalized = normalized.replace(Regex("['’\"״׳]"), "")
            return normalized.split(separators).filter { it.isNotEmpty() }
        }
    }
}
