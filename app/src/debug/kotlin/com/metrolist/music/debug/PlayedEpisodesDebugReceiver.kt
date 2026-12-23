/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.metrolist.innertube.YouTube
import com.metrolist.music.playback.WatchedReporter
import com.metrolist.music.playback.YouTubeWatchedSync
import com.metrolist.music.playback.checkQueuedEpisodesOnYouTube
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.playback.youTubeAccountKey
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.YouTubeMarks
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug builds only (row 252): lists, from a computer over adb, the played episodes the next
 * clear-out would take out of the queues, and releases the first one, which waits for that. Only
 * the adb shell can send it (it needs android.permission.DUMP). Results go to logcat under the tag
 * FT_PLAYED.
 *
 *   adb shell am broadcast -n com.metrolist.music.debug/com.metrolist.music.debug.PlayedEpisodesDebugReceiver
 *     lists them, and the episodes still to be reported to YouTube. Changes nothing.
 *   ... --ez release true
 *     lists them, then takes them out, and lets later ones go by themselves on this device.
 */
@AndroidEntryPoint
class PlayedEpisodesDebugReceiver : BroadcastReceiver() {
    @Inject
    lateinit var queueBoard: QueueBoard

    @Inject
    lateinit var watchedReporter: WatchedReporter

    @Inject
    lateinit var youTubeWatchedSync: YouTubeWatchedSync

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // A cold start sets the login cookie asynchronously; wait for it briefly.
                var waited = 0
                while (YouTube.cookie == null && waited < 5_000) {
                    delay(250)
                    waited += 250
                }
                val lists = checkQueuedEpisodesOnYouTube(queueBoard)
                Log.i(TAG, "signedIn=${YouTube.cookie != null}, $lists YouTube lists read; first clear-out ${if (queueBoard.sweepReleased()) "released" else "HELD, nothing goes until released"}")
                youTubeWatchedSync.readHistory()
                Log.i(TAG, "watch history: ${youTubeWatchedSync.lastHistory}")
                EpisodeMarks.dropped.forEach { (id, mark) -> Log.i(TAG, "taken away at this start: $id, finished only by YouTube's word (video ${mark.video}) in an older build") }
                youTubeAccountKey()?.let { account ->
                    val ledger = YouTubeMarks.ledger(account)
                    val seen = ledger.readings.values.groupingBy { it.seen }.eachCount()
                    Log.i(TAG, "YouTube's marks: $seen in ${ledger.shows.size} show(s); OLD ones were there first and do not count by themselves")
                    ledger.readings.filterValues { it.seen == YouTubeMarks.Seen.NEW }.forEach { (id, reading) ->
                        Log.i(TAG, "  new: $id ${ledger.uploads[id]?.let { "(video \"${it.title}\") " }.orEmpty()}seen ${java.util.Date(reading.at)}, not there ${java.util.Date(reading.after)}; ${YouTubeMarks.describe(account, id)}")
                    }
                    YouTubeMarks.disputed(account).forEach { id ->
                        Log.i(TAG, "  YouTube disagrees with itself: $id counts as ${ledger.readings[id]?.seen}; ${YouTubeMarks.describe(account, id)}")
                    }
                }
                val played = queueBoard.playedInQueues()
                Log.i(TAG, "${played.size} played episode(s) in queues")
                played.forEach {
                    Log.i(TAG, "  ${it.episodeId} \"${it.episodeTitle}\" in \"${it.queueTitle}\": ${it.reason}${if (it.loaded) " (loaded now: stays until playback moves on)" else ""}")
                }
                val kept = queueBoard.keptInQueues()
                Log.i(TAG, "${kept.size} episode(s) in queues that YouTube shows as played stay")
                kept.forEach { Log.i(TAG, "  stays: ${it.episodeId} \"${it.episodeTitle}\" in \"${it.queueTitle}\": ${it.reason}") }
                watchedReporter.pending().forEach { Log.i(TAG, "  to report: ${it.videoId} for ${it.episodeId}, ${it.failures} failure(s)") }
                if (intent.getBooleanExtra("release", false)) {
                    if (queueBoard.releaseSweep()) {
                        queueBoard.sweepPlayed("released over adb")
                        Log.i(TAG, "released: ${queueBoard.playedInQueues().size} left")
                    } else {
                        Log.e(TAG, "could not save the release: still held")
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "FT_PLAYED"
    }
}
