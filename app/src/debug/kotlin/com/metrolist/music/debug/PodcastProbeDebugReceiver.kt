/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.metrolist.innertube.YouTube
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.ContinueListening
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.episodeProgress
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug builds only: times a podcast show page's data path (the show's browse call, then the
 * listened-marker merge with local saved positions) from a computer over adb, with the screen
 * locked. Only the adb shell can send it (it needs android.permission.DUMP). Results go to
 * logcat under the tag FT_PROBE.
 *
 *   adb shell am broadcast -n com.metrolist.music.debug/com.metrolist.music.debug.PodcastProbeDebugReceiver \
 *     --es podcast MPSPPL... [--ei runs 3] [--ez newEpisodes true]
 *     [--ez continueListening true] [--ez history true]
 *
 * continueListening times the Library Podcasts tab's New Episodes load before (header browse) and
 * after (the same browse, also parsed for episodes) and logs what the Continue listening strip picks.
 * history fetches YouTube's own listening history (FEmusic_history), saves the raw JSON to the
 * app's external files dir, and logs which entries are podcast episodes and what progress they carry.
 */
@AndroidEntryPoint
class PodcastProbeDebugReceiver : BroadcastReceiver() {
    @Inject
    lateinit var database: MusicDatabase

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // A cold start sets the login cookie asynchronously; wait for it briefly.
                var waited = 0
                while (YouTube.cookie == null && waited < 10_000) {
                    delay(250)
                    waited += 250
                }
                Log.i(TAG, "signedIn=${YouTube.cookie != null} (waited $waited ms)")
                val runs = intent.getIntExtra("runs", 3)
                intent.getStringExtra("podcast")?.let { probePodcast(it, runs) }
                if (intent.getBooleanExtra("newEpisodes", false)) probeNewEpisodes(runs)
                if (intent.getBooleanExtra("continueListening", false)) probeContinueListening(runs)
                if (intent.getBooleanExtra("history", false)) probeHistory(context)
            } catch (e: Throwable) {
                Log.e(TAG, "probe failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun probePodcast(podcastId: String, runs: Int) {
        repeat(runs) { run ->
            val t0 = SystemClock.elapsedRealtime()
            val page = YouTube.podcast(podcastId).getOrThrow()
            val t1 = SystemClock.elapsedRealtime()
            val refs = page.episodes.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) }
            val progress = database.episodeProgress(refs).first()
            val t2 = SystemClock.elapsedRealtime()
            val youtube = page.episodes.count { it.playbackProgressPercent != null }
            val played = progress.values.count { EpisodeProgress.isPlayed(it) }
            Log.i(
                TAG,
                "podcast run ${run + 1}: fetch ${t1 - t0} ms, merge ${t2 - t1} ms, total ${t2 - t0} ms; " +
                    "${page.episodes.size} episodes, $youtube with YouTube progress, ${progress.size} with any progress, " +
                    "$played played (hidden), continuation=${page.continuation != null}",
            )
            if (run == 0) {
                page.episodes.forEach {
                    Log.i(TAG, "  ${it.id} yt=${it.playbackProgressPercent} merged=${progress[it.id]} dur=${it.duration} ${it.title.take(60)}")
                }
            }
        }
    }

    private suspend fun probeNewEpisodes(runs: Int) {
        repeat(runs) { run ->
            val t0 = SystemClock.elapsedRealtime()
            YouTube.newEpisodesPlaylistInfo()
            val t1 = SystemClock.elapsedRealtime()
            val episodes = YouTube.newEpisodes().getOrThrow()
            val t2 = SystemClock.elapsedRealtime()
            val missing = episodes.count { it.artists.isEmpty() }
            val filled = YouTube.fillEpisodeAuthors(episodes)
            val t3 = SystemClock.elapsedRealtime()
            Log.i(
                TAG,
                "newEpisodes run ${run + 1}: header browse alone ${t1 - t0} ms, list shown after newEpisodes() ${t2 - t1} ms, " +
                    "background show-name fill ${t3 - t2} ms ($missing missing, ${filled.count { it.artists.isEmpty() }} still missing); " +
                    "${episodes.size} episodes, ${episodes.count { it.playbackProgressPercent != null }} with YouTube progress",
            )
        }
    }

    private suspend fun probeContinueListening(runs: Int) {
        repeat(runs) { run ->
            val t0 = SystemClock.elapsedRealtime()
            YouTube.newEpisodesPlaylistInfo().getOrThrow()
            val t1 = SystemClock.elapsedRealtime()
            val feed = YouTube.newEpisodesFeed().getOrThrow()
            val t2 = SystemClock.elapsedRealtime()
            val local = database.episodesInProgress(ContinueListening.LOCAL_CANDIDATES).first()
            val t3 = SystemClock.elapsedRealtime()
            val picked = ContinueListening.pick(local, feed.episodes, EpisodeResumeHints::youtubePercent)
            val t4 = SystemClock.elapsedRealtime()
            Log.i(
                TAG,
                "continueListening run ${run + 1}: header only (old) ${t1 - t0} ms, header + episodes (new) ${t2 - t1} ms, " +
                    "local query ${t3 - t2} ms, pick ${t4 - t3} ms; ${feed.episodes.size} feed episodes " +
                    "(${feed.episodes.count { (it.playbackProgressPercent ?: 0) in 1..94 }} part-played on YouTube), ${local.size} local rows",
            )
            if (run == 0) {
                local.forEach {
                    Log.i(TAG, "  local ${it.id} pos=${it.playbackPosition} dur=${it.duration} lastPlayed=${it.lastPlayed} ${it.title.take(50)}")
                }
                feed.episodes.filter { it.playbackProgressPercent != null }.forEach {
                    Log.i(TAG, "  feed ${it.id} yt=${it.playbackProgressPercent} dur=${it.duration} ${it.title.take(50)}")
                }
                picked.forEach { Log.i(TAG, "  PICK ${it.item.id} ${it.percent}% ${it.item.title.take(50)}") }
            }
        }
    }

    private suspend fun probeHistory(context: Context) {
        val t0 = SystemClock.elapsedRealtime()
        val raw = YouTube.browseRawJson("FEmusic_history").getOrThrow()
        val t1 = SystemClock.elapsedRealtime()
        val file = java.io.File(context.getExternalFilesDir(null), "ft-history.json")
        file.writeText(raw)
        Log.i(
            TAG,
            "history raw: ${t1 - t0} ms, ${raw.length} chars, saved ${file.absolutePath}; " +
                "'playbackProgress' x${Regex("playbackProgress").findAll(raw).count()}, " +
                "'PODCAST_EPISODE' x${Regex("PODCAST_EPISODE").findAll(raw).count()}, " +
                "'continuation' x${Regex("continuation").findAll(raw).count()}",
        )
        val page = YouTube.musicHistory().getOrThrow()
        page.sections.orEmpty().forEach { section ->
            Log.i(TAG, "history section '${section.title}': ${section.songs.size} items, ${section.songs.count { it.isEpisode }} episodes")
            section.songs.filter { it.isEpisode }.forEach {
                Log.i(
                    TAG,
                    "  episode ${it.id} hint=${EpisodeResumeHints.youtubePercent(it.id)} dur=${it.duration} " +
                        "${it.artists.joinToString { a -> a.name }.take(30)} | ${it.title.take(50)}",
                )
            }
        }
    }

    private companion object {
        const val TAG = "FT_PROBE"
    }
}
