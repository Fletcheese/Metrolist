/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.sponsorblock

import androidx.annotation.StringRes
import com.metrolist.music.R
import com.metrolist.music.models.MediaMetadata
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.security.MessageDigest

// FletchTunes: podcast SponsorBlock, ported from upstream Metrolist v14
// (shared/.../playback/sponsorblock/SponsorBlock.kt). Episodes only, at first the same three categories,
// the hash-prefix route and the same cache lifetimes. Adapted to this fork's MediaMetadata and
// OkHttp-backed ktor client. Row 256 (12-22) added intro, outro and preview, each switchable.

/**
 * The SponsorBlock categories episodes can skip, in request order. [defaultOn] is the setting's
 * value until the listener changes it (Settings > Player and audio > Podcasts).
 */
enum class SponsorBlockCategory(
    val apiName: String,
    val defaultOn: Boolean,
    @StringRes val label: Int,
    @StringRes val description: Int,
) {
    INTRO("intro", true, R.string.sponsorblock_category_intro, R.string.sponsorblock_category_intro_desc),
    SPONSOR("sponsor", true, R.string.sponsorblock_category_sponsor, R.string.sponsorblock_category_sponsor_desc),
    SELFPROMO("selfpromo", true, R.string.sponsorblock_category_selfpromo, R.string.sponsorblock_category_selfpromo_desc),
    INTERACTION("interaction", true, R.string.sponsorblock_category_interaction, R.string.sponsorblock_category_interaction_desc),
    OUTRO("outro", false, R.string.sponsorblock_category_outro, R.string.sponsorblock_category_outro_desc),
    PREVIEW("preview", false, R.string.sponsorblock_category_preview, R.string.sponsorblock_category_preview_desc),
    ;

    companion object {
        fun fromApiName(name: String?): SponsorBlockCategory? = entries.firstOrNull { it.apiName == name }

        /** The categories switched on, given each one's stored setting (null when never set). */
        fun enabled(stored: (SponsorBlockCategory) -> Boolean?): Set<SponsorBlockCategory> =
            entries.filterTo(LinkedHashSet()) { stored(it) ?: it.defaultOn }
    }
}

internal val defaultSponsorBlockCategories: Set<SponsorBlockCategory> = SponsorBlockCategory.enabled { null }
private const val MAX_RESPONSE_CHARS = 1024 * 1024
private const val MAX_SEGMENTS_PER_VIDEO = 1000
private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")

/** Only YouTube podcast episodes: not music, not uploads, not local files. */
internal fun canSkipPodcastSegments(
    metadata: MediaMetadata?,
    enabled: Boolean,
): Boolean =
    enabled && metadata != null && metadata.isEpisode && metadata.uploadEntityId == null &&
        videoIdPattern.matches(metadata.id)

/** [categories] is more than one when overlapping segments of different categories were merged. */
internal data class SponsorBlockSegment(
    val startMs: Long,
    val endMs: Long,
    val categories: Set<SponsorBlockCategory>,
)

/**
 * Parses a `/api/skipSegments/{prefix}` answer: an array of videos, each with its segments.
 * Keeps only [videoId]'s skip segments in [categories], sorted, with overlaps merged.
 */
internal fun parseSponsorBlockSegments(
    body: String,
    videoId: String,
    categories: Set<SponsorBlockCategory> = defaultSponsorBlockCategories,
): List<SponsorBlockSegment> {
    if (body.length > MAX_RESPONSE_CHARS) return emptyList()
    val videos = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonArray ?: return emptyList()
    val video = videos.filterIsInstance<JsonObject>().firstOrNull { (it["videoID"] as? JsonPrimitive)?.contentOrNull == videoId }
    val segments = video?.get("segments") as? JsonArray ?: return emptyList()
    if (segments.size > MAX_SEGMENTS_PER_VIDEO) return emptyList()
    val valid =
        segments
            .mapNotNull { element ->
                val segment = element as? JsonObject ?: return@mapNotNull null
                val category =
                    SponsorBlockCategory.fromApiName((segment["category"] as? JsonPrimitive)?.contentOrNull)
                        ?.takeIf { it in categories } ?: return@mapNotNull null
                if ((segment["actionType"] as? JsonPrimitive)?.contentOrNull != "skip") return@mapNotNull null
                val range = segment["segment"] as? JsonArray ?: return@mapNotNull null
                if (range.size != 2) return@mapNotNull null
                val start = (range[0] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                val end = (range[1] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start || end * 1000 >= Long.MAX_VALUE.toDouble()) {
                    return@mapNotNull null
                }
                SponsorBlockSegment((start * 1000).toLong(), (end * 1000).toLong(), setOf(category)).takeIf { it.endMs > it.startMs }
            }.sortedBy { it.startMs }
    val merged = mutableListOf<SponsorBlockSegment>()
    for (segment in valid) {
        val previous = merged.lastOrNull()
        if (previous != null && segment.startMs <= previous.endMs) {
            merged[merged.lastIndex] =
                previous.copy(endMs = maxOf(previous.endMs, segment.endMs), categories = previous.categories + segment.categories)
        } else {
            merged += segment
        }
    }
    return merged
}

/**
 * Where to seek to if [positionMs] is inside a segment, or null. A segment that runs past the
 * known duration is ignored, so a stale segment never skips to the end of a shorter upload.
 */
internal fun List<SponsorBlockSegment>.skipTarget(
    positionMs: Long,
    durationMs: Long,
): Long? = firstOrNull { positionMs >= it.startMs && positionMs < it.endMs && (durationMs <= 0 || it.endMs <= durationMs) }?.endMs

/** The categories of the segment a skip to [target] passes over, for the "Skipped intro" toast. */
internal fun List<SponsorBlockSegment>.categoriesSkippedTo(target: Long): Set<SponsorBlockCategory> =
    firstOrNull { it.endMs == target }?.categories.orEmpty()

/** The first 4 hex characters of the video id's SHA-256, for the privacy-preserving route. */
internal fun sponsorBlockHashPrefix(videoId: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(videoId.toByteArray(Charsets.UTF_8))
        .take(2)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

class SponsorBlockClient internal constructor(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://sponsor.ajay.app",
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class CachedSegments(
        val segments: List<SponsorBlockSegment>,
        val fetchedAtMs: Long,
    )

    private val cache = LinkedHashMap<String, CachedSegments>()
    private val mutex = Mutex()

    internal suspend fun segments(
        metadata: MediaMetadata?,
        enabled: Boolean,
        categories: Set<SponsorBlockCategory> = defaultSponsorBlockCategories,
    ): List<SponsorBlockSegment> {
        if (!canSkipPodcastSegments(metadata, enabled) || categories.isEmpty()) return emptyList()
        val videoId = requireNotNull(metadata).id
        // In request order, so the same choice always gives the same request and cache entry.
        val requested = SponsorBlockCategory.entries.filter { it in categories }
        // The categories are part of the key: changing the setting fetches afresh.
        val cacheKey = videoId + "|" + requested.joinToString(",") { it.apiName }
        return mutex.withLock {
            cache[cacheKey]?.let {
                val lifetimeMs = if (it.segments.isEmpty()) EMPTY_LIFETIME_MS else LIFETIME_MS
                if (nowMs() - it.fetchedAtMs < lifetimeMs) return@withLock it.segments
                cache.remove(cacheKey)
            }
            val segments =
                try {
                    withTimeout(TIMEOUT_MS) {
                        val response =
                            httpClient.get("$baseUrl/api/skipSegments/${sponsorBlockHashPrefix(videoId)}") {
                                requested.forEach { parameter("category", it.apiName) }
                                parameter("actionType", "skip")
                            }
                        // 404 is SponsorBlock's "no segments", not an error.
                        if (response.status == HttpStatusCode.OK) {
                            parseSponsorBlockSegments(response.bodyAsText(), videoId, categories)
                        } else {
                            emptyList()
                        }
                    }
                } catch (e: CancellationException) {
                    // withTimeout's own cancellation is a timeout: cache nothing-found briefly.
                    if (e is kotlinx.coroutines.TimeoutCancellationException) emptyList() else throw e
                } catch (_: Exception) {
                    emptyList()
                }
            if (cache.size >= MAX_CACHED_VIDEOS) cache.remove(cache.keys.first())
            cache[cacheKey] = CachedSegments(segments, nowMs())
            segments
        }
    }

    companion object {
        private const val TIMEOUT_MS = 5_000L
        internal const val LIFETIME_MS = 60 * 60 * 1000L
        internal const val EMPTY_LIFETIME_MS = 5 * 60 * 1000L
        private const val MAX_CACHED_VIDEOS = 64

        val shared: SponsorBlockClient by lazy {
            SponsorBlockClient(HttpClient(OkHttp) { expectSuccess = false })
        }
    }
}
