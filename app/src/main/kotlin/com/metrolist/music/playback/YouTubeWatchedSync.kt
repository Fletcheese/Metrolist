/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.adfree.AdFreeShows
import com.metrolist.music.playback.adfree.AdFreeSourceResolver
import com.metrolist.music.playback.adfree.WatchHistory
import com.metrolist.music.playback.adfree.WatchHistoryPage
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.YouTubeMarks
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Names the signed-in YouTube account without saying who it is; null when signed out. */
fun youTubeAccountKey(): String? {
    if (YouTube.cookie.isNullOrBlank()) return null
    val digest = MessageDigest.getInstance("SHA-256").digest("${YouTube.dataSyncId}|${YouTube.authUser}".toByteArray())
    return digest.joinToString("") { "%02x".format(it) }.take(16)
}

/**
 * FletchTunes (row 252): an episode finished in a YouTube app counts as played here. It sees every
 * answer YouTube gives with episodes in it, whoever asked, and the account's watch history for the
 * shows whose uploads are matched to feed episodes ([AdFreeShows]). [YouTubeMarks] says which marks are new, and
 * each new one becomes an [EpisodeMarks] mark, which the lists, the queues and the sync follow.
 */
@Singleton
class YouTubeWatchedSync @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val database: Lazy<MusicDatabase>,
    private val queueBoard: Lazy<QueueBoard>,
) {
    private val reading = Mutex()

    @Volatile private var historyReadAt = 0L

    /** Tests move it on, since YouTube's answers only count hours apart. */
    internal var clock: () -> Long = System::currentTimeMillis

    /** Episodes of the matched shows seen in a list; those not in a queue or the library are nowhere else. */
    private val listed = ConcurrentHashMap<String, MediaMetadata>()

    /** What the last look at the watch history found, for the debug listing. */
    @Volatile var lastHistory: String = "not read yet"
        private set

    fun start() {
        YouTube.episodesListener =
            object : YouTube.EpisodesListener {
                override fun account() = youTubeAccountKey()

                override fun onEpisodes(account: String?, show: String?, signedIn: Boolean?, episodes: List<SongItem>) {
                    if (account != null && account == youTubeAccountKey()) onEpisodesRead(account, show, signedIn, episodes)
                }
            }
    }

    private fun playing(): String? = queueBoard.get().run { loadedSongId.takeIf { playerPlaying } }

    private fun onEpisodesRead(
        account: String,
        show: String?,
        signedIn: Boolean?,
        episodes: List<SongItem>,
    ) {
        val playing = playing()
        val source = if (show != null) YouTubeMarks.Source.SHOW_PAGE else YouTubeMarks.Source.NEW_EPISODES
        val rows = episodes.map { YouTubeMarks.Row(it.id, it.playbackProgressPercent, show ?: it.album?.id) }
        if (!YouTubeMarks.observeEpisodes(account, source, rows, signedIn, playing, clock())) {
            if (rows.isNotEmpty()) Timber.tag(TAG).i("Not going by YouTube's progress for ${rows.size} episodes in ${source.label}: signedIn=$signedIn")
            return
        }
        episodes.forEach { episode ->
            val percent = episode.playbackProgressPercent ?: return@forEach
            val mark = EpisodeMarks.get(episode.id)
            val seen = YouTubeMarks.reading(account, episode.id)
            if (YouTubeMarks.counts(seen, mark)) {
                if (episode.id != playing) finished(account, episode.id, episode.id, seen!!, episode.title)
            } else if (seen?.seen == YouTubeMarks.Seen.UNPLAYED && !EpisodeProgress.isPlayed(percent) &&
                mark?.state == EpisodeMarks.State.FINISHED && mark.video == episode.id
            ) {
                // It counted only because YouTube said so, and YouTube no longer does.
                Timber.tag(TAG).i("YouTube no longer shows ${episode.id} as played: ${YouTubeMarks.describe(account, episode.id)}")
                EpisodeMarks.set(episode.id, EpisodeMarks.State.OPEN)
            }
        }
        val matched =
            episodes
                .map { it.toMediaMetadata().let { m -> if (show != null && m.album == null) m.copy(album = MediaMetadata.Album(show, "")) else m } }
                .filter { AdFreeShows.forPodcast(it.album?.id) != null || AdFreeShows.forEpisode(it) != null }
        if (matched.isEmpty()) return
        matched.forEach { listed[it.id] = it }
        matchUploads(account, matched)
        // A list is being looked at: was the video version watched since?
        if (System.currentTimeMillis() - historyReadAt > HISTORY_MIN_AGE_MS) {
            scope.launch(Dispatchers.IO) { readHistory() }
        }
    }

    /** Marks those of [episodes] whose video version was watched to its end. */
    private fun matchUploads(
        account: String,
        episodes: List<MediaMetadata>,
    ) {
        val uploads = YouTubeMarks.ledger(account).uploads
        if (uploads.isEmpty()) return
        val known = AdFreeSourceResolver.storedUploads(context)
        val playing = playing()
        for (episode in episodes) {
            val upload = WatchHistory.uploadFor(episode, uploads, known[episode.id]) ?: continue
            val seen = YouTubeMarks.reading(account, upload)
            if (episode.id != playing && YouTubeMarks.counts(seen, EpisodeMarks.get(episode.id))) finished(account, episode.id, upload, seen!!, episode.title)
        }
    }

    private fun finished(
        account: String,
        episodeId: String,
        videoId: String,
        seen: YouTubeMarks.Reading,
        title: String,
    ) {
        Timber.tag(TAG).i("Watched on YouTube${if (videoId != episodeId) " as the video $videoId" else ""}: $episodeId \"$title\". ${YouTubeMarks.describe(account, videoId)}")
        // Dated when it was last known not to be played, so a listen begun since on another device stands.
        EpisodeMarks.set(episodeId, EpisodeMarks.State.FINISHED, at = seen.after, video = videoId)
    }

    /**
     * Reads the newest part of the account's watch history: one request, up to [HISTORY_PAGES] the
     * first time or after a lot of watching. A failed or signed-out answer changes nothing.
     */
    suspend fun readHistory(): Unit =
        withContext(Dispatchers.IO) {
            reading.withLock {
                val account = youTubeAccountKey() ?: return@withLock
                historyReadAt = System.currentTimeMillis()
                try {
                    val last = YouTubeMarks.ledger(account).history?.ids.orEmpty().toHashSet()
                    val entries = mutableListOf<WatchHistoryPage.Entry>()
                    var signedIn: Boolean? = null
                    var continuation: String? = null
                    var pages = 0
                    do {
                        val answer = YouTube.watchHistoryJson(continuation)
                        // Later pages only add to the first: without one there are fewer entries, not a gap.
                        val page = (if (pages == 0) answer.getOrThrow() else answer.getOrNull())?.let(WatchHistory::parse) ?: break
                        if (pages == 0) signedIn = page.signedIn
                        entries += page.entries
                        continuation = page.continuation
                        pages++
                    } while (continuation != null && pages < HISTORY_PAGES && entries.count { it.videoId in last } < 3)
                    if (account != youTubeAccountKey()) return@withLock
                    val rows = entries.map(WatchHistory::row)
                    val used = YouTubeMarks.observeHistory(account, rows, signedIn)
                    val uploads = entries.filter { WatchHistory.showOf(it) != null }
                    lastHistory =
                        "$pages page(s), ${entries.size} entries, ${entries.count { it.percent != null }} with progress, signedIn=$signedIn, used=$used; " +
                            "the shows' uploads: " + uploads.joinToString { "${it.videoId} ${it.percent}% ${YouTubeMarks.reading(account, it.videoId)?.seen}" }.ifEmpty { "none" }
                    Timber.tag(TAG).i("Watch history: $lastHistory")
                    if (used && YouTubeMarks.ledger(account).uploads.isNotEmpty()) {
                        val stored = database.get().podcastEpisodesByCreateDateAsc().first().map { it.toMediaMetadata() }
                        matchUploads(account, listed.values + stored)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastHistory = "failed: ${e::class.simpleName}: ${e.message}"
                    Timber.tag(TAG).w(e, "Could not read the watch history")
                }
            }
        }

    private companion object {
        const val TAG = "YouTubeWatched"
        const val HISTORY_PAGES = 3
        const val HISTORY_MIN_AGE_MS = 15 * 60_000L
    }
}
