/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.JsonFile
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * FletchTunes (row 252): the finished episodes YouTube has still to be told about, kept in [store]
 * until it has been, so one finished offline is reported later, after a restart too.
 *
 * [account] names the signed-in account, or is null when nothing may be reported (signed out, or
 * listening history paused); each report waits for the account it was made under.
 */
class WatchedReports(
    private val store: JsonFile<List<Report>>,
    private val account: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val send: suspend (Report) -> Sent,
) {
    @Serializable
    data class Report(
        val episodeId: String,
        /** The episode itself, or the ad-free upload it plays from. */
        val videoId: String,
        val account: String,
        val at: Long,
        val notBefore: Long,
        val failures: Int = 0,
        /** The episode's length, if known: YouTube gives none for a podcast-feed episode. */
        val lengthSeconds: Long? = null,
    )

    enum class Sent {
        DONE,

        /** No connection, or not allowed now: does not count against it. */
        LATER,

        /** YouTube refused it: tried again a few times. */
        FAILED,
    }

    private val sending = Mutex()
    private var reports: List<Report> = store.read().orEmpty()

    @Synchronized
    fun pending(): List<Report> = reports

    /** Queues [episodeId]'s report, one for each of [videoIds]. False if nothing may be reported. */
    @Synchronized
    fun add(
        episodeId: String,
        videoIds: List<String>,
        delayMs: Long,
        lengthSeconds: Long? = null,
    ): Boolean {
        val account = account() ?: return false
        val at = now()
        save(reports.filter { it.videoId !in videoIds } + videoIds.map { Report(episodeId, it, account, at, at + delayMs, lengthSeconds = lengthSeconds) })
        return true
    }

    /** Takes back [episodeId]'s report. False if none was waiting: it may already have been sent. */
    @Synchronized
    fun cancel(episodeId: String): Boolean {
        val left = reports.filter { it.episodeId != episodeId }
        if (left.size == reports.size) return false
        save(left)
        return true
    }

    /** How long until the next report is due, or null if there is none for this account. */
    fun nextDueInMs(): Long? {
        val account = account() ?: return null
        return pending().filter { it.account == account }.minOfOrNull { it.notBefore }?.let { (it - now()).coerceAtLeast(0) }
    }

    /** Sends what is due. False if it stopped because nothing can be sent now. */
    suspend fun sendDue(): Boolean =
        sending.withLock {
            val expired = pending().filter { now() - it.at > MAX_AGE_MS }
            if (expired.isNotEmpty()) update { it - expired.toSet() }
            val account = account() ?: return@withLock false
            for (report in pending().filter { it.account == account && it.notBefore <= now() }) {
                if (report !in pending()) continue // Taken back meanwhile.
                when (send(report)) {
                    Sent.DONE -> update { it - report }
                    Sent.LATER -> return@withLock false
                    Sent.FAILED ->
                        update { all ->
                            if (report.failures + 1 >= MAX_FAILURES) {
                                Timber.tag(TAG).w("Giving up reporting ${report.videoId} as watched")
                                all - report
                            } else {
                                val failures = report.failures + 1
                                all.map { if (it == report) it.copy(failures = failures, notBefore = now() + failures * RETRY_MS) else it }
                            }
                        }
                }
            }
            true
        }

    @Synchronized
    private fun update(change: (List<Report>) -> List<Report>) = save(change(reports))

    private fun save(next: List<Report>) {
        reports = next
        store.write(next)
    }

    companion object {
        const val MAX_FAILURES = 8
        const val RETRY_MS = 5 * 60_000L
        const val MAX_AGE_MS = 30 * 24 * 60 * 60_000L
        private const val TAG = "WatchedReporter"
    }
}

/**
 * Tells YouTube that an episode was watched to its end: what finishing it in FletchTunes, or
 * "Mark watched", does there. It registers a play of the video and then its whole length as
 * watched, on the account's own tracking URLs (InnerTube.WatchtimeSession.markWatched).
 *
 * An episode playing its ad-free upload is reported under both ids: the podcast-feed one his lists
 * and queues hold, and the upload the play itself was reported on.
 */
@Singleton
class WatchedReporter @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val reports by lazy {
        WatchedReports(
            store = JsonFile(File(context.filesDir, "watched_reports.json"), ListSerializer(WatchedReports.Report.serializer())),
            account = ::account,
            send = ::send,
        )
    }

    private var job: Job? = null

    fun report(
        episodeId: String,
        videoIds: List<String>,
        delayMs: Long,
        lengthSeconds: Long? = null,
    ) {
        scope.launch(Dispatchers.IO) {
            if (reports.add(episodeId, videoIds, delayMs, lengthSeconds)) {
                kick()
            } else {
                Timber.tag(TAG).i("Not telling YouTube $episodeId was watched: signed out, or listening history is paused")
            }
        }
    }

    /** Undo: false if the report is no longer waiting, so YouTube may already have it. */
    suspend fun cancel(episodeId: String): Boolean = withContext(Dispatchers.IO) { reports.cancel(episodeId) }

    suspend fun pending(): List<WatchedReports.Report> = withContext(Dispatchers.IO) { reports.pending() }

    /** Sends what is waiting; call when that may have become possible (started, back online). */
    @Synchronized
    fun kick() {
        job?.cancel()
        job =
            scope.launch(Dispatchers.IO) {
                while (true) {
                    delay(reports.nextDueInMs() ?: return@launch)
                    if (!reports.sendDue()) return@launch
                }
            }
    }

    private fun account(): String? {
        if (YouTube.cookie.isNullOrBlank() || context.dataStore.get(PauseListenHistoryKey, false)) return null
        val digest = MessageDigest.getInstance("SHA-256").digest("${YouTube.dataSyncId}|${YouTube.authUser}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    private suspend fun send(report: WatchedReports.Report): WatchedReports.Sent {
        val videoId = report.videoId
        val account = account() ?: return WatchedReports.Sent.LATER
        val result =
            YouTube.registerPlayback(videoId, generateClientPlaybackNonce(), finishing = true) { account == account() }
                .mapCatching { session ->
                    when {
                        session == null -> WatchedReports.Sent.LATER
                        session.markWatched(report.lengthSeconds) -> WatchedReports.Sent.DONE
                        else -> WatchedReports.Sent.FAILED
                    }
                }
        result.exceptionOrNull()?.let {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Timber.tag(TAG).w(it, "Could not report $videoId as watched")
        }
        val sent = result.getOrElse { if (it is IOException) WatchedReports.Sent.LATER else WatchedReports.Sent.FAILED }
        Timber.tag(TAG).i("Reporting $videoId as watched: $sent")
        return sent
    }

    private companion object {
        const val TAG = "WatchedReporter"
    }
}

/** How many of the queued episodes' show pages one check reads. */
private const val MAX_SHOW_PAGES = 8

/**
 * Asks YouTube how far the queued episodes were listened to, from New episodes and the pages of
 * their shows, for [QueueBoard.sweepPlayed]. The answers go to [EpisodeResumeHints]; a failed or
 * empty one changes nothing. Returns how many lists answered.
 */
suspend fun checkQueuedEpisodesOnYouTube(queueBoard: QueueBoard): Int =
    withContext(Dispatchers.IO) {
        if (YouTube.cookie.isNullOrBlank()) return@withContext 0
        val shows = queueBoard.queuedEpisodeShows() ?: return@withContext 0
        var answered = 0
        YouTube.newEpisodesFeed().onSuccess { feed ->
            EpisodeResumeHints.remember(feed.episodes.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) })
            answered++
        }
        shows.take(MAX_SHOW_PAGES).forEach { show ->
            YouTube.podcast(show).onSuccess { page ->
                EpisodeResumeHints.remember(page.episodes.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) })
                answered++
            }
        }
        checkWhoHostsPlayedEpisodes(queueBoard)
        answered
    }

/** When each episode was last asked about, so an answer that does not say is not asked for again at once. */
private val hostAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

/**
 * Asks YouTube who holds the queued episodes it shows as played, where that decides whether they
 * leave the queues (QueueBoard.playedForRemoval). Usually none. The answers go to [EpisodeResumeHints].
 */
suspend fun checkWhoHostsPlayedEpisodes(queueBoard: QueueBoard) =
    withContext(Dispatchers.IO) {
        if (YouTube.cookie.isNullOrBlank()) return@withContext
        val now = System.currentTimeMillis()
        queueBoard
            .hostUnknown()
            .filter { now - (hostAskedAt[it] ?: 0L) > 60 * 60_000L }
            .take(20)
            .forEach { id ->
                hostAskedAt[id] = now
                YouTube.isPublisherHosted(id).getOrNull()?.let { EpisodeResumeHints.rememberHosting(id, it) }
            }
    }
