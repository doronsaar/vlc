/*
 * ************************************************************************
 *  AutoSubtitleFinder.kt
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

import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import main.java.org.videolan.resources.opensubtitles.OpenSubtitlesLimit
import main.java.org.videolan.resources.opensubtitles.OpenSubtitlesUtils
import org.videolan.libvlc.util.Extensions
import org.videolan.resources.opensubtitles.Data
import org.videolan.resources.opensubtitles.OpenSubtitleClient
import org.videolan.resources.opensubtitles.OpenSubtitleRepository
import org.videolan.tools.FileUtils
import org.videolan.tools.Settings
import org.videolan.vlc.gui.dialogs.State
import org.videolan.vlc.gui.dialogs.SubtitleItem
import org.videolan.vlc.util.VLCDownloadManager
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.ln

/**
 * Finds the best online subtitle for a video, using the built-in OpenSubtitles download.
 *
 * All the versions found are downloaded to "(video name)/subtitles", next to the video, as long as the download allowance
 * permits it. They are compared to a reference known to be in sync: a built-in subtitle track or, when there is none, a
 * subtitle made for this exact file in another language, then the times of a built-in image track. The best one is synchronized if needed, and saved next to the video.
 */
class AutoSubtitleFinder(private val activity: FragmentActivity) {
    private val settings = Settings.getInstance(activity)

    /** Set when the server refuses a download, usually because the allowance is reached: the next ones would be refused too */
    private var downloadRefused = false

    /**
     * @param language the wanted language, as an ISO 639-1 code with an optional region
     * @return the saved subtitle, or null if no subtitle is good enough
     * @throws IOException if the search is not possible, when there is no connection for example
     */
    suspend fun find(video: File, language: String): File? = withContext(Dispatchers.IO) {
        restoreUser()
        val hash = FileUtils.computeHash(video)
        val results = search(video, hash, apiLanguages(language))
        if (results.isEmpty()) return@withContext null
        val folder = File(writableFolder(video), "${video.nameWithoutExtension}/subtitles")

        val builtIn = builtInReference(video) { ensureActive() }
        if (builtIn == null || builtIn.image) {
            // This subtitle has been made for this file: there is nothing to check
            results.filter { it.isExactMatch() }.forEach { result ->
                download(video, folder, result)?.let { file -> read(file, language) }?.takeIf { it.cues.isNotEmpty() }?.let {
                    return@withContext save(video, folder, language, it.cues)
                }
            }
        }
        val references = if (builtIn != null && !builtIn.image) listOf(builtIn)
        else listOfNotNull(otherLanguageReference(video, folder, hash, language), builtIn)
        if (references.isEmpty()) return@withContext null

        val matcher = SubtitleMatcher(dictionary()) { ensureActive() }
        suspend fun saveBest(versions: List<Data>): File? {
            val candidates = versions.mapNotNull { download(video, folder, it) }.map { it.name to read(it, language) }
            references.forEach { reference ->
                candidates.mapNotNull { (name, candidate) ->
                    matcher.match(reference, candidate).also { Log.i(TAG, "$name: $it") }?.let { candidate to it }
                }.maxByOrNull { it.second.score }?.let { (candidate, match) ->
                    return save(video, folder, language, match.correction.apply(candidate.cues))
                }
            }
            return null
        }

        // The server also returns other shows and movies. The title is not enough to reject them, as it may be written in another
        // way: they are tried last, one by one to spare the download allowance
        val bestTitle = results.maxOf { it.titleScore(video) }
        val (sameTitle, otherTitles) = results.partition { it.isExactMatch() || it.titleScore(video) >= bestTitle - TITLE_MARGIN }
        saveBest(sameTitle)?.let { return@withContext it }
        otherTitles.take(MAX_OTHER_TITLES).forEach { result -> saveBest(listOf(result))?.let { return@withContext it } }
        null
    }

    /** The same log in as the download dialog, for the allowance of the user */
    private fun restoreUser() {
        val account = OpenSubtitlesUtils.getUser(settings).account
        account?.token?.takeIf { it.isNotEmpty() }?.let { OpenSubtitleClient.authorizationToken = it }
        OpenSubtitleClient.userDomain = account?.baseUrl
    }

    private fun dictionary() = SubtitleDictionary(activity.assets.open(DICTIONARY).reader())

    private fun builtInReference(video: File, checkCancelled: () -> Unit): SubtitleTrack? {
        val dictionary = dictionary()
        return EmbeddedSubtitles.read(video, checkCancelled)
            .filter { !it.forced && it.cues.size >= MIN_REFERENCE_CUES }
            .map { SubtitleTrack(it.cues, dictionary.detectLanguage(it.cues) ?: SubtitleLanguage.normalize(it.language), it.image) }
            .maxWithOrNull(compareBy({ !it.image }, { SubtitleDictionary.isSupported(it.language) }, { it.language == "en" }, { it.cues.size }))
    }

    private suspend fun otherLanguageReference(video: File, folder: File, hash: String?, language: String): SubtitleTrack? {
        if (hash == null) return null
        val wanted = SubtitleLanguage.normalize(language)
        // The translations can't be compared
        if (!SubtitleDictionary.isSupported(wanted)) return null
        val languages = SubtitleDictionary.LANGUAGES.filter { it != wanted }
        val results = OpenSubtitleRepository.getInstance().queryWithHash(hash, languages.flatMap { apiLanguages(it) }, false).data
            .filter { it.isUsable(video) && it.isExactMatch() }
            .sortedWith(compareByDescending<Data> { SubtitleLanguage.normalize(it.attributes.language) == "en" }.thenByDescending { it.attributes.downloadCount })
        results.take(MAX_REFERENCES).forEach { result ->
            val track = download(video, folder, result)?.let { read(it, result.attributes.language) }
            if (track != null && track.cues.size >= MIN_REFERENCE_CUES) return track
        }
        return null
    }

    private suspend fun search(video: File, hash: String?, languages: List<String>): List<Data> {
        val repository = OpenSubtitleRepository.getInstance()
        val byHash = if (hash != null) repository.queryWithHash(hash, languages, false).data else emptyList()
        val byName = repository.queryWithName(video.nameWithoutExtension, null, null, languages, false).data
        val usable = (byHash + byName).filter { it.isUsable(video) }.distinctBy { it.attributes.files.first().fileId }
        return usable
            .sortedByDescending { it.rank(video) }
    }

    private fun Data.titleScore(video: File) = with(attributes) {
        listOf(featureDetails.parentTitle, featureDetails.title, release).maxOf { titleScore(video.nameWithoutExtension, it.orEmpty()) }
    }

    private fun Data.isExactMatch() = attributes.moviehashMatch == true

    private fun Data.isUsable(video: File): Boolean {
        // The subtitles in several parts are for other files
        if (attributes.files.size != 1 || attributes.foreignPartsOnly == true) return false
        if (isExactMatch()) return true
        val (season, episode) = episodePattern.find(video.name)?.destructured ?: return true
        val details = attributes.featureDetails
        return (details.seasonNumber ?: season.toInt()) == season.toInt() && (details.episodeNumber ?: episode.toInt()) == episode.toInt()
    }

    /** The download allowance is limited: start with the most promising ones */
    private fun Data.rank(video: File): Double {
        val name = words(video.nameWithoutExtension)
        val release = words(attributes.release.orEmpty()) + words(attributes.files.first().fileName)
        var rank = 10.0 * name.intersect(release).size / name.size.coerceAtLeast(1) + 10 * titleScore(video)
        rank += ln(1.0 + attributes.downloadCount.coerceAtLeast(0)) / 10
        if (attributes.machineTranslated == true || attributes.aiTranslated == true) rank -= 5
        if (isExactMatch()) rank += 100
        return rank
    }

    /** @return the file, or null if it can't be downloaded */
    private suspend fun download(video: File, folder: File, result: Data): File? {
        val attributes = result.attributes
        val file = attributes.files.first()
        val prefix = "${SubtitleLanguage.iso3(attributes.language)}_${file.fileId}_"
        folder.listFiles()?.firstOrNull { it.name.startsWith(prefix) && it.length() > 0 }?.let { return it }
        if (downloadRefused || OpenSubtitlesUtils.getLimit(settings).getRemaining() <= 0) return null
        return try {
            val link = OpenSubtitleRepository.getInstance().getDownloadLink(file.fileId)
            OpenSubtitlesUtils.saveLimit(settings, OpenSubtitlesLimit(link.requests, link.requests + link.remaining, link.resetTimeUtc))
            var name = link.fileName.replace(Regex("[\\\\/:*?\"<>|#%\\p{Cntrl}]"), "_").takeLast(MAX_NAME_LENGTH)
            if (Extensions.SUBTITLES.none { name.lowercase(Locale.ROOT).endsWith(it) }) name += ".srt"
            val item = SubtitleItem(attributes.subtitleId, file.fileId, video.toUri(), attributes.language, "auto_${file.fileId}",
                State.NotDownloaded, link.link, attributes.hearingImpaired, attributes.ratings, attributes.downloadCount, prefix + name)
            val path = withTimeoutOrNull(DOWNLOAD_TIMEOUT) {
                withContext(Dispatchers.Main) { VLCDownloadManager.download(activity, item, true, folder.path) }
            }
            path?.let { File(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // no connection, server error, or download allowance reached
            downloadRefused = true
            Log.w(TAG, "Can't download the subtitle ${file.fileId}", e)
            null
        }
    }

    private fun read(file: File, language: String): SubtitleTrack {
        val cues = if (file.length() > MAX_FILE_SIZE) emptyList() else SubtitleFormat.parse(SubtitleFormat.decode(file.readBytes(), language))
        return SubtitleTrack(cues, SubtitleLanguage.normalize(language))
    }

    private fun save(video: File, folder: File, language: String, cues: List<SubtitleCue>): File {
        // folder is (destination)/(video name)/subtitles
        val destination = folder.parentFile!!.parentFile!!
        val file = File(destination, "${video.nameWithoutExtension}.${SubtitleLanguage.iso3(language)}.srt")
        try {
            file.writeText(SubtitleFormat.toSrt(cues))
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        return file
    }

    /** The folder of the video or, when it is read only, a private one */
    private fun writableFolder(video: File): File {
        val parent = video.parentFile ?: return privateFolder(video)
        val probe = File(parent, ".vlc_subtitles.srt")
        return try {
            probe.createNewFile()
            parent
        } catch (e: IOException) {
            privateFolder(video)
        } finally {
            probe.delete()
        }
    }

    private fun privateFolder(video: File) = File(activity.getExternalFilesDir("subs") ?: activity.filesDir, Integer.toHexString(video.path.hashCode()))

    /** Find the subtitle saved by [find], or any one following the same naming, like "movie.heb.srt" or "movie.he.sub" */
    suspend fun findSaved(video: File, language: String): File? = withContext(Dispatchers.IO) {
        listOfNotNull(video.parentFile, privateFolder(video)).firstNotNullOfOrNull { folder ->
            folder.listFiles()?.firstOrNull { isSubtitleOf(it.name, video.nameWithoutExtension, language) && it.length() > 0 }
        }
    }

    companion object {
        private const val TAG = "VLC/AutoSubtitleFinder"
        private const val DICTIONARY = "subtitle_dictionary.txt"
        private const val MIN_REFERENCE_CUES = 50
        private const val MAX_REFERENCES = 2
        private const val MAX_FILE_SIZE = 5L * 1024 * 1024
        private const val MAX_NAME_LENGTH = 100
        private const val DOWNLOAD_TIMEOUT = 60_000L
        private val episodePattern = Regex("""(?i)\bS(\d{1,2})[ ._-]?E(\d{1,3})""")

        /** The title ends where the episode, the year or the resolution starts */
        private val titleEnd = Regex("""(?i)(?<=.)[ ._(\[-]+(S\d{1,2}[ ._-]?E\d{1,3}|\d{1,2}x\d{2}|(19|20)\d{2}|\d{3,4}[pi])(?![\p{L}\p{N}]).*""")
        private const val TITLE_MARGIN = 0.1
        private const val MAX_OTHER_TITLES = 20

        private fun words(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

        /** @return from 0 to 1, how much the title of a release or a show looks like the one of the video */
        fun titleScore(videoName: String, title: String): Double {
            val wanted = words(titleEnd.replace(videoName, ""))
            val found = words(titleEnd.replace(title, "")).toMutableList()
            if (wanted.isEmpty() || found.isEmpty()) return 0.0
            // "TNG" stands for "The Next Generation"
            (found.size downTo 2).forEach { length ->
                found.windowed(length).firstOrNull { part -> part.joinToString("") { it.take(1) } in wanted }?.let { part ->
                    val start = found.indexOf(part.first())
                    repeat(length) { found.removeAt(start) }
                    found.add(start, part.joinToString("") { it.take(1) })
                }
            }
            return 2.0 * wanted.intersect(found.toSet()).size / (wanted.size + found.size)
        }

        fun isSubtitleOf(name: String, videoName: String, language: String): Boolean {
            if (!name.startsWith("$videoName.", true)) return false
            val parts = name.substring(videoName.length + 1).split('.')
            return parts.size == 2 && Extensions.SUBTITLES.contains(".${parts[1].lowercase(Locale.ROOT)}")
                    && SubtitleLanguage.normalize(parts[0]) == SubtitleLanguage.normalize(language)
        }

        /** OpenSubtitles only knows the regional versions of some languages */
        fun apiLanguages(language: String): List<String> {
            val code = language.lowercase(Locale.ROOT).replace('_', '-')
            return when (val base = SubtitleLanguage.normalize(language)) {
                "pt" -> if (code == "pt-br" || code == "pt-pt") listOf(code) else listOf("pt-br", "pt-pt")
                "zh" -> if (code == "zh-cn" || code == "zh-tw") listOf(code) else listOf("zh-cn", "zh-tw")
                else -> listOf(base)
            }
        }
    }
}
