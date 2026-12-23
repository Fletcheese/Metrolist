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
import com.metrolist.music.playback.checkQueuedEpisodesOnYouTube
import com.metrolist.music.playback.queue.QueueBoard
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject

/**
 * Debug builds only (row 252): lists, from a computer over adb, the played episodes the next
 * clear-out would take out of the queues, and lets the first one start before its day is up. Only
 * the adb shell can send it (it needs android.permission.DUMP). Results go to logcat under the tag
 * FT_PLAYED.
 *
 *   adb shell am broadcast -n com.metrolist.music.debug/com.metrolist.music.debug.PlayedEpisodesDebugReceiver
 *     lists them, and the episodes still to be reported to YouTube. Changes nothing.
 *   ... --ez release true
 *     lists them, then takes them out.
 */
@AndroidEntryPoint
class PlayedEpisodesDebugReceiver : BroadcastReceiver() {
    @Inject
    lateinit var queueBoard: QueueBoard

    @Inject
    lateinit var watchedReporter: WatchedReporter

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
                // Both read before YouTube is asked: its answers can start a clear-out once that is due.
                val opensAt = queueBoard.sweepOpensAt()
                val lists = checkQueuedEpisodesOnYouTube(queueBoard)
                Log.i(TAG, "signedIn=${YouTube.cookie != null}, $lists YouTube lists read; clear-out from ${Date(opensAt)}")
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
                    queueBoard.releaseSweep()
                    queueBoard.sweepPlayed("released over adb")
                    Log.i(TAG, "released: ${queueBoard.playedInQueues().size} left")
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
