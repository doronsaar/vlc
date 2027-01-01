/*
 * ************************************************************************
 *  SubtitleMatcher.kt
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

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Cues and their language (ISO 639-1)
 * @param image true if the text is unknown, and only the times can be compared
 */
class SubtitleTrack(val cues: List<SubtitleCue>, val language: String, val image: Boolean = false)

/**
 * @param timing the part of the lines starting at the same time, from 0 to 1
 * @param translation the part of the known words whose translation is found at the same time, from 0 to 1.
 * null when it can't be checked because one of the languages is not in the dictionary
 */
data class SubtitleMatch(val correction: TimeCorrection, val timing: Double, val translation: Double?) {
    val score = if (translation == null) timing / 2 else (timing + translation) / 2
    val needsSync = correction != TimeCorrection()
}

/**
 * Checks that a subtitle is the translation of a reference one that is known to be in sync with the video,
 * and finds the time correction it needs: a delay, a speed ratio, or both.
 *
 * @param checkCancelled called regularly, and expected to throw to interrupt the matching
 */
class SubtitleMatcher(private val dictionary: SubtitleDictionary, private val checkCancelled: () -> Unit = {}) {

    /** @return null if the candidate doesn't match well enough, whatever the time correction is */
    fun match(reference: SubtitleTrack, candidate: SubtitleTrack): SubtitleMatch? {
        val ref = reference.spoken()
        val cand = candidate.spoken()
        if (ref.size < MIN_CUES || cand.size < MIN_CUES) return null
        if (max(ref.size, cand.size) > MAX_SIZE_RATIO * min(ref.size, cand.size)) return null

        val translation = if (!reference.image && SubtitleDictionary.isSupported(reference.language) && SubtitleDictionary.isSupported(candidate.language))
            TranslationScorer(ref, reference.language, cand, candidate.language) else null
        return best(ref, cand, translation, COMMON_RATIOS.flatMap { vote(ref, cand, it) })
            // Not a usual frame rate conversion: look for any other ratio
            ?: best(ref, cand, translation, (0..RATIO_STEPS).flatMap { vote(ref, cand, MIN_RATIO + it * RATIO_STEP) })
    }

    private fun SubtitleTrack.spoken() = cues.filter { image || SubtitleFormat.spokenText(it.text).any { char -> char.isLetterOrDigit() } }.sortedBy { it.start }

    private fun best(ref: List<SubtitleCue>, cand: List<SubtitleCue>, translation: TranslationScorer?, votes: List<Vote>) = votes
        .sortedByDescending { it.count }.take(MAX_HYPOTHESES)
        .map { refine(ref, cand, it.correction) }.distinct()
        .mapNotNull { correction ->
            checkCancelled()
            val pairs = pairs(ref, cand, correction, START_TOLERANCE)
            val timing = pairs.size.toDouble() / min(ref.size, cand.size)
            when {
                !isSteady(ref, cand, correction, pairs) -> null
                translation == null -> SubtitleMatch(correction, timing, null).takeIf { timing >= MIN_TIMING_ALONE }
                timing < MIN_TIMING -> null
                else -> translation.score(correction)?.let { SubtitleMatch(correction, timing, it) }
            }
        }.maxByOrNull { it.score }

    /** The lines have to be in sync during the whole video. They aren't after a scene that is only in one of the versions */
    private fun isSteady(ref: List<SubtitleCue>, cand: List<SubtitleCue>, correction: TimeCorrection, pairs: List<Pair<SubtitleCue, SubtitleCue>>): Boolean {
        val length = ref.last().start + 1
        fun count(times: List<Long>) = IntArray(SECTIONS).also { counts ->
            times.forEach { if (it in 0 until length) counts[(it * SECTIONS / length).toInt()]++ }
        }
        val refCounts = count(ref.map { it.start })
        val candCounts = count(cand.map { correction.apply(it.start) })
        val pairCounts = count(pairs.map { it.first.start })
        return (0 until SECTIONS).all {
            val lines = min(refCounts[it], candCounts[it])
            lines < MIN_SECTION_LINES || pairCounts[it] >= lines * MIN_SECTION_TIMING
        }
    }

    private class Vote(val correction: TimeCorrection, val count: Int)

    /**
     * For a given ratio, all the pairs of lines vote for the delay between them: the right one stands out.
     * @return the best delays
     */
    private fun vote(ref: List<SubtitleCue>, cand: List<SubtitleCue>, ratio: Double): List<Vote> {
        checkCancelled()
        val bins = IntArray((2 * MAX_OFFSET / BIN).toInt() + 1)
        var first = 0
        cand.forEach { cue ->
            val time = (cue.start * ratio).roundToLong()
            while (first < ref.size && ref[first].start < time - MAX_OFFSET) first++
            var i = first
            while (i < ref.size && ref[i].start <= time + MAX_OFFSET) {
                bins[((ref[i].start - time + MAX_OFFSET) / BIN).toInt()]++
                i++
            }
        }
        val sums = IntArray(bins.size) { i -> (max(0, i - 2)..min(bins.lastIndex, i + 2)).sumOf { bins[it] } }
        return (1..2).map {
            val peak = sums.indices.maxByOrNull { sums[it] }!!
            val vote = Vote(TimeCorrection(ratio, peak * BIN - MAX_OFFSET + BIN / 2), sums[peak])
            for (i in max(0, peak - 10)..min(sums.lastIndex, peak + 10)) sums[i] = 0
            vote
        }
    }

    /** Fit the correction to the lines it pairs */
    private fun refine(ref: List<SubtitleCue>, cand: List<SubtitleCue>, initial: TimeCorrection): TimeCorrection {
        var ratio = initial.ratio
        var offset = initial.offset.toDouble()
        for (tolerance in longArrayOf(1000L, 700L, 500L, 500L)) {
            val pairs = pairs(ref, cand, TimeCorrection(ratio, offset.roundToLong()), tolerance)
            if (pairs.size < MIN_CUES) return initial
            val meanX = pairs.sumOf { it.second.start.toDouble() } / pairs.size
            val meanY = pairs.sumOf { it.first.start.toDouble() } / pairs.size
            val variance = pairs.sumOf { (it.second.start - meanX) * (it.second.start - meanX) }
            if (variance == 0.0) return initial
            ratio = pairs.sumOf { (it.second.start - meanX) * (it.first.start - meanY) } / variance
            offset = meanY - ratio * meanX
        }
        // Prefer the exact usual ratio when the difference can't be seen
        val length = cand.last().start
        COMMON_RATIOS.firstOrNull { abs(it - ratio) * length < SNAP }?.let { common ->
            val delays = pairs(ref, cand, TimeCorrection(ratio, offset.roundToLong()), START_TOLERANCE)
                .map { it.first.start - it.second.start * common }.sorted()
            if (delays.isNotEmpty()) {
                val delay = delays[delays.size / 2].roundToLong()
                return if (common == 1.0 && abs(delay) < MIN_DELAY) TimeCorrection() else TimeCorrection(common, delay)
            }
        }
        return TimeCorrection(ratio, offset.roundToLong())
    }

    /** Pair the lines starting at the same time. A line is used only once */
    private fun pairs(ref: List<SubtitleCue>, cand: List<SubtitleCue>, correction: TimeCorrection, tolerance: Long): List<Pair<SubtitleCue, SubtitleCue>> {
        val result = ArrayList<Pair<SubtitleCue, SubtitleCue>>()
        var i = 0
        var j = 0
        while (i < ref.size && j < cand.size) {
            val difference = correction.apply(cand[j].start) - ref[i].start
            if (abs(difference) <= tolerance) {
                // The next line may be closer
                if (j + 1 < cand.size && abs(correction.apply(cand[j + 1].start) - ref[i].start) < abs(difference)) j++
                else if (i + 1 < ref.size && abs(correction.apply(cand[j].start) - ref[i + 1].start) < abs(difference)) i++
                else result.add(ref[i++] to cand[j++])
            } else if (difference < 0) j++ else i++
        }
        return result
    }

    private inner class TranslationScorer(private val ref: List<SubtitleCue>, refLanguage: String, private val cand: List<SubtitleCue>, candLanguage: String) {
        private val refConcepts = ref.map { dictionary.concepts(it.text, refLanguage) }
        private val candConcepts = cand.map { dictionary.concepts(it.text, candLanguage) }

        /** Rare words are a much better evidence than the ones found in most of the lines */
        private val weights = HashMap<Int, Double>().apply {
            val counts = HashMap<Int, Int>()
            candConcepts.forEach { concepts -> concepts.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
            refConcepts.forEach { concepts -> concepts.forEach { concept ->
                // Words that are never in the candidate say more about the dictionary than about the translation
                put(concept, counts[concept]?.let { -ln((it.toDouble() / cand.size).coerceIn(0.01, 0.95)) } ?: 1.0)
            } }
        }

        /** @return null if the texts don't match clearly better than they do at unrelated times */
        fun score(correction: TimeCorrection): Double? {
            val score = rawScore(correction)
            val unrelated = UNRELATED_SHIFTS.map { rawScore(correction.copy(offset = correction.offset + it)) }.average()
            return score.takeIf { it >= MIN_TRANSLATION && it >= unrelated * MIN_TRANSLATION_GAIN }
        }

        private fun rawScore(correction: TimeCorrection): Double {
            var found = 0.0
            var total = 0.0
            var first = 0
            ref.forEachIndexed { index, cue ->
                while (first < cand.size && correction.apply(cand[first].end) < cue.start - LINE_MARGIN) first++
                var last = first
                while (last < cand.size && correction.apply(cand[last].start) <= cue.end + LINE_MARGIN) last++
                if (last == first) return@forEachIndexed
                refConcepts[index].forEach { concept ->
                    val weight = weights.getValue(concept)
                    total += weight
                    if ((first until last).any { concept in candConcepts[it] }) found += weight
                }
            }
            return if (total == 0.0) 0.0 else found / total
        }
    }

    companion object {
        private const val MIN_CUES = 15
        private const val MAX_SIZE_RATIO = 2.5
        private const val MAX_OFFSET = 300_000L
        private const val BIN = 100L
        private const val MAX_HYPOTHESES = 8
        private const val START_TOLERANCE = 500L
        private const val LINE_MARGIN = 300L

        /** A difference that is too small to be seen, over the whole video */
        private const val SNAP = 400L
        private const val MIN_DELAY = 100L

        private const val SECTIONS = 6
        private const val MIN_SECTION_LINES = 10
        private const val MIN_SECTION_TIMING = 0.4

        private const val MIN_TIMING = 0.5

        /** The best alignment of unrelated subtitles is under 0.4 */
        private const val MIN_TIMING_ALONE = 0.55
        private const val MIN_TRANSLATION = 0.2
        private const val MIN_TRANSLATION_GAIN = 2.0
        private val UNRELATED_SHIFTS = listOf(-90_000L, -60_000L, -30_000L, 30_000L, 60_000L, 90_000L)

        private const val MIN_RATIO = 0.94
        private const val RATIO_STEP = 0.0002
        private val RATIO_STEPS = (0.12 / RATIO_STEP).roundToInt()

        /** No change, and the conversions between the 23.976, 24 and 25 fps frame rates */
        private val COMMON_RATIOS = listOf(23.976, 24.0, 25.0).let { rates ->
            listOf(1.0) + rates.flatMap { from -> rates.filter { it != from }.map { from / it } }
        }
    }
}
