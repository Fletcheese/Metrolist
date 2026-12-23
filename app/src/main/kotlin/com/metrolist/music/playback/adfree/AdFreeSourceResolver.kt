/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.adfree

import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.innertubex.models.YouTubeClient.Companion.WEB
import com.metrolist.innertubex.models.YouTubeClient.Companion.WEB_REMIX
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.EpisodeReleaseDate
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * FletchTunes (row 258): decides, once per play, whether a feed episode plays from its channel
 * upload, and remembers the answer (an OK for 30 days, a miss for an hour) so the next play does not
 * ask again. Every failure is a quiet "play the feed audio".
 *
 * A decision is pinned while the episode is loaded, so the bytes of one play never come from two
 * sources; [release] unpins it when the player moves on.
 */
class AdFreeSourceResolver(
    context: Context,
    /** The per-show switch on the podcast page. */
    private val isShowEnabled: suspend (AdFreeShow) -> Boolean,
    /** The episode's metadata, from the player's queue or the database. */
    private val metadataFor: suspend (String) -> MediaMetadata?,
    /** The show of an episode whose metadata does not name one. */
    private val shows: EpisodeShowLookup,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val httpClient by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
                connectTimeoutMillis = 5_000
            }
        }
    }

    private sealed interface Decision {
        data class Upload(val swap: AdFreeSwap) : Decision

        data object Feed : Decision
    }

    private val pinned = ConcurrentHashMap<String, Decision>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Decision>>()

    private val _activeSwaps = MutableStateFlow<Map<String, AdFreeSwap>>(emptyMap())

    /** Episodes loaded right now that play from their upload, by feed episode id. */
    val activeSwaps: StateFlow<Map<String, AdFreeSwap>> = _activeSwaps.asStateFlow()

    /** The pinned swap for [episodeId], or null when it plays the feed or is not decided yet. */
    fun pinnedSwap(episodeId: String): AdFreeSwap? = (pinned[episodeId] as? Decision.Upload)?.swap

    /** Row 252: the ad-free upload of [episodeId], playing now or found before, if there is one. */
    fun knownUpload(episodeId: String): String? =
        pinnedSwap(episodeId)?.videoId ?: (load(episodeId) as? Stored.Ok)?.swap?.videoId

    /** Row 252: the lengths, in seconds, of the feed episodes found so far, by episode id. */
    fun feedLengths(): Map<String, Int> =
        prefs.all.keys
            .mapNotNull { id ->
                (load(id) as? Stored.Ok)?.swap?.feedDurationMs?.takeIf { it > 0 }?.let { id to (it / 1000).toInt() }
            }.toMap()

    fun isDecided(episodeId: String): Boolean = pinned.containsKey(episodeId)

    /**
     * The swap for [episodeId], deciding it now if needed. [downloaded] episodes always play the
     * download (feed audio). Never throws; null means "play the feed".
     */
    suspend fun decide(
        episodeId: String,
        downloaded: Boolean = false,
    ): AdFreeSwap? {
        pinned[episodeId]?.let { return (it as? Decision.Upload)?.swap }
        if (downloaded) return pin(episodeId, Decision.Feed).let { null }
        val mine = CompletableDeferred<Decision>()
        val running = inFlight.putIfAbsent(episodeId, mine)
        if (running != null) return (running.await() as? Decision.Upload)?.swap
        val decision =
            try {
                pinned[episodeId] ?: decideUncached(episodeId)
            } catch (e: CancellationException) {
                inFlight.remove(episodeId, mine)
                mine.complete(Decision.Feed)
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "ad-free lookup failed for $episodeId")
                Decision.Feed
            }
        pin(episodeId, decision)
        inFlight.remove(episodeId, mine)
        mine.complete(decision)
        return (decision as? Decision.Upload)?.swap
    }

    /** The player left [episodeId]: the next play decides again (from the stored answer). */
    fun release(episodeId: String) {
        if (pinned.remove(episodeId) != null) _activeSwaps.update { it - episodeId }
    }

    /** Forget every pin except [keep]'s, after a per-show switch changed. */
    fun releaseAllExcept(keep: String?) {
        pinned.keys.filter { it != keep }.forEach(::release)
    }

    /**
     * The upload failed to play: play the feed from now on (this play and, for an hour, the next).
     * Returns the swap that failed, or null when [episodeId] was not playing an upload.
     */
    fun markFailed(episodeId: String): AdFreeSwap? {
        val failed = pinnedSwap(episodeId) ?: return null
        Timber.tag(TAG).w("ad-free upload ${failed.videoId} failed for $episodeId; playing the feed")
        store(episodeId, Stored.Miss(nowMs(), MISS_LIFETIME_MS, "playback failed"))
        pin(episodeId, Decision.Feed)
        return failed
    }

    private fun pin(
        episodeId: String,
        decision: Decision,
    ): Decision {
        pinned[episodeId] = decision
        _activeSwaps.update { swaps ->
            if (decision is Decision.Upload) swaps + (episodeId to decision.swap) else swaps - episodeId
        }
        return decision
    }

    private suspend fun decideUncached(episodeId: String): Decision {
        val metadata = metadataFor(episodeId) ?: return Decision.Feed
        if (!metadata.isEpisode || metadata.uploadEntityId != null) return Decision.Feed
        val show = AdFreeShows.forEpisode(metadata) ?: storedShow(episodeId) ?: lookUpShow(metadata) ?: return Decision.Feed
        if (!isShowEnabled(show)) {
            Timber.tag(TAG).d("ad-free off for ${show.name}; $episodeId plays the feed")
            return Decision.Feed
        }
        when (val stored = load(episodeId)) {
            is Stored.Ok ->
                if (nowMs() - stored.checkedAtMs < OK_LIFETIME_MS && stored.swap.showKey == show.key) {
                    Timber.tag(TAG).i("ad-free: $episodeId plays upload ${stored.swap.videoId} (stored)")
                    return Decision.Upload(stored.swap)
                }

            is Stored.Miss ->
                if (nowMs() - stored.checkedAtMs < stored.lifetimeMs) {
                    Timber.tag(TAG).d("ad-free: $episodeId plays the feed (stored miss: ${stored.reason})")
                    return Decision.Feed
                }

            null -> Unit
        }
        val outcome =
            try {
                withTimeout(LOOKUP_TIMEOUT_MS) { lookup(episodeId, metadata, show) }
            } catch (e: TimeoutCancellationException) {
                Lookup.Miss("timed out", ERROR_MISS_LIFETIME_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Lookup.Miss("error: ${e::class.simpleName}: ${e.message}", ERROR_MISS_LIFETIME_MS)
            }
        return when (outcome) {
            is Lookup.Found -> {
                Timber.tag(TAG).i(
                    "ad-free: $episodeId (${show.name}) plays upload ${outcome.swap.videoId} " +
                        "[feed=${outcome.swap.feedDurationMs}ms upload=${outcome.swap.uploadDurationMs}ms map=${outcome.swap.map}]",
                )
                store(episodeId, Stored.Ok(outcome.swap, nowMs()))
                Decision.Upload(outcome.swap)
            }

            is Lookup.Miss -> {
                Timber.tag(TAG).i("ad-free: $episodeId (${show.name}) plays the feed: ${outcome.reason}")
                store(episodeId, Stored.Miss(nowMs(), outcome.lifetimeMs, outcome.reason))
                Decision.Feed
            }
        }
    }

    /** The show of a swap found earlier: the row may have lost it, but the answer was for this very episode. */
    private fun storedShow(episodeId: String): AdFreeShow? =
        (load(episodeId) as? Stored.Ok)?.takeIf { nowMs() - it.checkedAtMs < OK_LIFETIME_MS }?.let { AdFreeShows.byKey(it.swap.showKey) }

    /** Row 258: an episode stored without its show (New episodes, a synced queue): ask YouTube which show it is. */
    private suspend fun lookUpShow(metadata: MediaMetadata): AdFreeShow? {
        val named = metadata.album?.id
        return when (val result = shows.showOf(metadata)) {
            is EpisodeShowLookup.Result.Found -> {
                val show = AdFreeShows.forEpisode(metadata.copy(album = result.show))
                if (named != result.show.id) {
                    Timber.tag(TAG).i("ad-free: ${metadata.id} had no show; it is ${result.show.title} (${result.show.id}), ${if (show == null) "not swapped" else "ad-free show"}")
                }
                show
            }

            is EpisodeShowLookup.Result.Unknown -> {
                Timber.tag(TAG).i("ad-free: ${metadata.id} '${metadata.title}' plays the feed: show unknown (${result.reason})")
                null
            }
        }
    }

    /** What [releaseDate] found: the date, or null and whether asking again later could help. */
    data class ReleaseDate(val date: LocalDateTime?, val source: String, val retry: Boolean)

    /**
     * Row 257: when a feed episode came out, which YouTube does not say for the episode's own id. The
     * show's RSS first, then the date on the show's page. The swapped upload's date is not used: it is
     * when the video went up, not when the episode came out. Never throws.
     */
    suspend fun releaseDate(episodeId: String): ReleaseDate {
        val metadata = metadataFor(episodeId) ?: return ReleaseDate(null, "no metadata", retry = true)
        val album =
            when (val result = shows.showOf(metadata)) {
                is EpisodeShowLookup.Result.Found -> result.show
                is EpisodeShowLookup.Result.Unknown -> {
                    // Intentionally Blank and Hardcore History are known by title alone.
                    if (AdFreeShows.forEpisode(metadata) == null) return ReleaseDate(null, "show unknown (${result.reason})", result.retry)
                    null
                }
            }
        val withShow = if (album != null) metadata.copy(album = album) else metadata
        var failed = false
        AdFreeShows.forEpisode(withShow)?.let { show ->
            try {
                val items = show.datesRssUrl?.let { rssItems(it, chapters = show.rssUrl != null) }.orEmpty()
                if (items.isEmpty()) failed = true
                AdFreeMatching.rssReleaseDate(show, metadata.title, items)?.let { return ReleaseDate(it, "RSS of ${show.name}", retry = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "release date: no RSS for ${show.name}")
                failed = true
            }
        }
        if (album != null) {
            try {
                val text = shows.episodes(album.id).firstOrNull { it.id == episodeId }?.publishDateText
                EpisodeReleaseDate.parseListDate(text)?.let { return ReleaseDate(it, "show page '$text'", retry = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "release date: no page for ${album.id}")
                failed = true
            }
        }
        return ReleaseDate(null, "not in the show's RSS or page", retry = failed)
    }

    private sealed interface Lookup {
        data class Found(val swap: AdFreeSwap) : Lookup

        data class Miss(val reason: String, val lifetimeMs: Long = MISS_LIFETIME_MS) : Lookup
    }

    private suspend fun lookup(
        episodeId: String,
        metadata: MediaMetadata,
        show: AdFreeShow,
    ): Lookup {
        val feedTitle = metadata.title
        val fromFeed = channelUploads(show.channelId)
        var upload = AdFreeMatching.pick(show, feedTitle, fromFeed)
        if (upload == null) {
            val query = show.searchQuery(feedTitle) ?: return Lookup.Miss("no episode number in '$feedTitle'")
            Timber.tag(TAG).d("ad-free: ${show.name} upload not in the channel feed; searching '$query'")
            val found =
                YouTube
                    .search(query, YouTube.SearchFilter.FILTER_VIDEO)
                    .getOrNull()
                    ?.items
                    ?.filterIsInstance<SongItem>()
                    ?.map { item ->
                        ChannelVideo(item.id, item.title, null, item.artists.firstOrNull { it.id?.startsWith("UC") == true }?.id)
                    }.orEmpty()
            upload = AdFreeMatching.pick(show, feedTitle, found.filter { it.channelId == show.channelId })
        }
        if (upload == null) return Lookup.Miss("no matching upload on the channel yet")
        if (upload.videoId == episodeId) return Lookup.Miss("the episode is the upload itself", OK_LIFETIME_MS)

        val details = uploadDetails(upload.videoId) ?: return Lookup.Miss("no player answer for ${upload.videoId}", ERROR_MISS_LIFETIME_MS)
        if (details.channelId != show.channelId) return Lookup.Miss("upload ${upload.videoId} is on ${details.channelId}")
        val uploadSeconds = details.lengthSeconds.toLongOrNull()?.takeIf { it > 0 } ?: return Lookup.Miss("upload has no length")
        val uploadMs = uploadSeconds * 1000

        val rss = show.rssUrl?.let { rssEpisode(show, feedTitle) }
        if (show.rssUrl != null && rss == null) return Lookup.Miss("episode not in the show's RSS", ERROR_MISS_LIFETIME_MS)
        val feedSeconds = rss?.durationSeconds ?: metadata.duration.toLong().takeIf { it > 0 }
        if (feedSeconds != null && (uploadSeconds - feedSeconds) !in show.ytMinusFeedSeconds) {
            return Lookup.Miss("length check failed: upload ${uploadSeconds}s, feed ${feedSeconds}s")
        }
        if (show.translatePositions && feedSeconds == null) return Lookup.Miss("feed length unknown")

        val map =
            if (show.translatePositions) {
                AdFreeOffsetMap.build(
                    feedChapters = AdFreeMatching.parseChapters(rss?.description.orEmpty()),
                    uploadChapters = AdFreeMatching.parseChapters(details.shortDescription ?: upload.description.orEmpty()),
                    feedDurationMs = feedSeconds!! * 1000,
                    uploadDurationMs = uploadMs,
                ) ?: return Lookup.Miss("no usable offset map")
            } else {
                AdFreeOffsetMap.IDENTITY
            }
        return Lookup.Found(
            AdFreeSwap(
                episodeId = episodeId,
                videoId = upload.videoId,
                showKey = show.key,
                feedDurationMs = (feedSeconds ?: 0L) * 1000,
                uploadDurationMs = uploadMs,
                map = map,
                translate = show.translatePositions,
            ),
        )
    }

    private suspend fun uploadDetails(videoId: String): PlayerResponse.VideoDetails? {
        for (client in listOf(WEB_REMIX, WEB)) {
            val response = YouTube.player(videoId = videoId, client = client).getOrNull() ?: continue
            val details = response.videoDetails ?: continue
            if (response.playabilityStatus.status != "OK") {
                // Not fatal: playability is proven when the stream is extracted, and a failure there
                // falls back to the feed.
                Timber.tag(TAG).d("ad-free: player says ${response.playabilityStatus.status} for $videoId")
            }
            if (details.channelId.isNotBlank() && details.lengthSeconds.isNotBlank()) return details
        }
        return null
    }

    // ---- Channel feeds and RSS, cached in memory ----

    private data class Fetched<T>(val value: T, val atMs: Long)

    private val feedMutex = Mutex()

    /** Its own lock, so a release date's RSS download never holds up a play that needs a channel feed. */
    private val rssMutex = Mutex()
    private val channelFeeds = HashMap<String, Fetched<List<ChannelVideo>>>()
    private val rssEpisodes = HashMap<String, Fetched<List<RssEpisode>>>()

    private suspend fun channelUploads(channelId: String): List<ChannelVideo> =
        feedMutex.withLock {
            channelFeeds[channelId]?.takeIf { nowMs() - it.atMs < FEED_LIFETIME_MS }?.let { return@withLock it.value }
            val response = httpClient.get("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
            val uploads = if (response.status == HttpStatusCode.OK) AdFreeMatching.parseChannelFeed(response.bodyAsText()) else emptyList()
            channelFeeds[channelId] = Fetched(uploads, nowMs())
            uploads
        }

    private suspend fun rssEpisode(
        show: AdFreeShow,
        feedTitle: String,
    ): RssEpisode? {
        val url = show.rssUrl ?: return null
        return AdFreeMatching.rssMatches(show, feedTitle, rssItems(url, chapters = true)).firstOrNull()
    }

    /** A show's RSS items, without their show notes: only the chapter lines, and only when [chapters]. */
    private suspend fun rssItems(
        url: String,
        chapters: Boolean,
    ): List<RssEpisode> =
        rssMutex.withLock {
            rssEpisodes[url]?.takeIf { nowMs() - it.atMs < FEED_LIFETIME_MS }?.let { return@withLock it.value }
            val response = httpClient.get(url) { header("User-Agent", PUBLISHER_USER_AGENT) }
            val parsed = if (response.status == HttpStatusCode.OK) AdFreeMatching.parseRss(response.bodyAsText()) else emptyList()
            val slim =
                parsed.map { item ->
                    val outline = if (chapters) AdFreeMatching.parseChapters(item.description) else emptyList()
                    item.copy(description = outline.joinToString("\n") { c -> "${c.startSeconds.toTimestamp()} - ${c.title}" })
                }
            rssEpisodes[url] = Fetched(slim, nowMs())
            slim
        }

    // ---- Stored answers ----

    private sealed interface Stored {
        data class Ok(val swap: AdFreeSwap, val checkedAtMs: Long) : Stored

        data class Miss(val checkedAtMs: Long, val lifetimeMs: Long, val reason: String) : Stored
    }

    private fun load(episodeId: String): Stored? = decodeStored(episodeId, prefs.getString(episodeId, null))

    private fun store(
        episodeId: String,
        stored: Stored,
    ) {
        prefs.edit().putString(episodeId, encodeStored(stored)).apply()
    }

    companion object {
        private const val TAG = "AdFreeSource"
        private const val PREFS = "adfree_source_swaps"
        const val OK_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000
        const val MISS_LIFETIME_MS = 60L * 60 * 1000
        const val ERROR_MISS_LIFETIME_MS = 10L * 60 * 1000
        private const val FEED_LIFETIME_MS = 30L * 60 * 1000
        private const val LOOKUP_TIMEOUT_MS = 15_000L

        private val PUBLISHER_USER_AGENT: String get() = com.metrolist.music.utils.InnerTubeXPlayer.PUBLISHER_USER_AGENT

        private fun Long.toTimestamp(): String = "%d:%02d:%02d".format(this / 3600, (this / 60) % 60, this % 60)

        private fun encodeStored(stored: Stored): String =
            when (stored) {
                is Stored.Ok ->
                    listOf(
                        "OK",
                        stored.checkedAtMs,
                        stored.swap.videoId,
                        stored.swap.showKey,
                        stored.swap.feedDurationMs,
                        stored.swap.uploadDurationMs,
                        stored.swap.map.cutFeedStartMs,
                        stored.swap.map.preDeltaMs,
                        stored.swap.map.postDeltaMs,
                        stored.swap.translate,
                    ).joinToString("|")

                is Stored.Miss -> listOf("MISS", stored.checkedAtMs, stored.lifetimeMs, stored.reason.replace('|', '/')).joinToString("|")
            }

        /** Row 252: the upload found for each feed episode so far, by episode id. */
        fun storedUploads(context: Context): Map<String, String> =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .all
                .mapNotNull { (id, text) -> (decodeStored(id, text as? String) as? Stored.Ok)?.let { id to it.swap.videoId } }
                .toMap()

        private fun decodeStored(
            episodeId: String,
            text: String?,
        ): Stored? {
            val parts = text?.split('|') ?: return null
            return runCatching {
                when (parts[0]) {
                    "OK" ->
                        Stored.Ok(
                            AdFreeSwap(
                                episodeId = episodeId,
                                videoId = parts[2],
                                showKey = parts[3],
                                feedDurationMs = parts[4].toLong(),
                                uploadDurationMs = parts[5].toLong(),
                                map = AdFreeOffsetMap(parts[6].toLong(), parts[7].toLong(), parts[8].toLong()),
                                translate = parts[9].toBooleanStrict(),
                            ),
                            parts[1].toLong(),
                        )

                    "MISS" -> Stored.Miss(parts[1].toLong(), parts[2].toLong(), parts.drop(3).joinToString("|"))
                    else -> null
                }
            }.getOrNull()
        }
    }
}
