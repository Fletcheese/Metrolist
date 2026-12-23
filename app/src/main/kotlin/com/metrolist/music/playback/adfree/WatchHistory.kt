/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.adfree

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.YouTubeMarks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.floor

// FletchTunes (row 252): the video version counts. The ad-free shows' uploads the account watched
// are read from its YouTube watch history, one request for all of them, and paired with the feed
// episodes the way the ad-free source pairs them. This is the pure part.

/** One page of the account's YouTube watch history, last watched first. */
data class WatchHistoryPage(
    val entries: List<Entry>,
    /** What the answer says of itself; null if it does not say. */
    val signedIn: Boolean?,
    val continuation: String?,
) {
    data class Entry(
        val videoId: String,
        val title: String,
        val channelId: String?,
        val channelName: String?,
        val seconds: Int?,
        /** How far the video was watched, 0 to 100, as its red bar shows; null without one. */
        val percent: Int?,
    )
}

/**
 * Reads YouTube's own (web) history answer. It is found by the names of the parts rather than by
 * their place, since YouTube moves the wrapping around; both of its current row forms are known.
 */
object WatchHistory {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): WatchHistoryPage {
        val root = json.parseToJsonElement(text).jsonObject
        val entries = mutableListOf<WatchHistoryPage.Entry>()
        root.filterKeys { it != "responseContext" }.values.forEach { collect(it, entries) }
        return WatchHistoryPage(entries, signedIn(root["responseContext"]), continuation(root))
    }

    /** The show [entry] is an upload of, by its channel. */
    fun showOf(entry: WatchHistoryPage.Entry): AdFreeShow? =
        AdFreeShows.all.firstOrNull { show ->
            if (entry.channelId != null) entry.channelId == show.channelId else entry.channelName.equals(show.channelName, ignoreCase = true)
        }

    fun row(entry: WatchHistoryPage.Entry): YouTubeMarks.HistoryRow =
        YouTubeMarks.HistoryRow(entry.videoId, entry.percent, showOf(entry)?.let { YouTubeMarks.Upload(entry.title, it.key, entry.seconds) })

    /**
     * The upload among [uploads] that is the video version of [episode], or null. [known] is the
     * upload the ad-free source found for it before; otherwise they are matched as it does, by the
     * number or the exact title, and by length where both are known.
     */
    fun uploadFor(
        episode: MediaMetadata,
        uploads: Map<String, YouTubeMarks.Upload>,
        known: String? = null,
    ): String? {
        if (uploads.isEmpty() || !episode.isEpisode) return null
        if (episode.id in uploads) return episode.id
        if (known != null) return known.takeIf { it in uploads }
        val show = AdFreeShows.forPodcast(episode.album?.id) ?: AdFreeShows.forEpisode(episode) ?: return null
        val candidates =
            uploads.filterValues { upload ->
                val seconds = upload.seconds ?: 0
                upload.showKey == show.key &&
                    if (episode.duration > 0 && seconds > 0) {
                        (seconds - episode.duration).toLong() in show.ytMinusFeedSeconds
                    } else {
                        // At least not a Short or a trailer.
                        seconds >= MIN_EPISODE_SECONDS
                    }
            }
        return AdFreeMatching.pick(show, episode.title, candidates.map { (id, upload) -> ChannelVideo(id, upload.title) })?.videoId
    }

    private const val MIN_EPISODE_SECONDS = 300

    private fun collect(
        node: JsonElement,
        into: MutableList<WatchHistoryPage.Entry>,
    ) {
        when (node) {
            is JsonArray -> node.forEach { collect(it, into) }
            is JsonObject ->
                node.forEach { (key, value) ->
                    when {
                        key == "lockupViewModel" && value is JsonObject -> lockup(value)?.let { into += it }
                        key == "videoRenderer" && value is JsonObject -> video(value)?.let { into += it }
                        else -> collect(value, into)
                    }
                }
            else -> Unit
        }
    }

    private fun lockup(node: JsonObject): WatchHistoryPage.Entry? {
        val type = node["contentType"].text()
        if (type != "LOCKUP_CONTENT_TYPE_VIDEO" && type != "LOCKUP_CONTENT_TYPE_SHORT") return null
        val meta = node.at("metadata", "lockupMetadataViewModel")
        val image = node["contentImage"]
        return WatchHistoryPage.Entry(
            videoId = node["contentId"].text() ?: return null,
            title = meta.at("title", "content").text().orEmpty(),
            channelId = meta?.let(::channelId),
            channelName = meta?.let { find(it, "metadataParts") }?.let { find(it, "content") }.text(),
            seconds = image?.let { findAll(it, "thumbnailBadgeViewModel") }.orEmpty().firstNotNullOfOrNull { it.at("text").text()?.let(::seconds) },
            percent = image?.let { find(it, "thumbnailOverlayProgressBarViewModel") }.at("startPercent").percent(),
        )
    }

    private fun video(node: JsonObject): WatchHistoryPage.Entry? {
        val byline = node["longBylineText"] ?: node["ownerText"] ?: node["shortBylineText"]
        return WatchHistoryPage.Entry(
            videoId = node["videoId"].text() ?: return null,
            title = node["title"]?.let { title -> title.at("simpleText").text() ?: findAll(title, "text").mapNotNull { it.text() }.joinToString("") }.orEmpty(),
            channelId = byline?.let(::channelId),
            channelName = byline?.let { find(it, "text") }.text(),
            seconds = node.at("lengthText", "simpleText").text()?.let(::seconds),
            percent = node["thumbnailOverlays"]?.let { find(it, "thumbnailOverlayResumePlaybackRenderer") }.at("percentDurationWatched").percent(),
        )
    }

    private fun channelId(node: JsonElement): String? =
        findAll(node, "browseId").firstNotNullOfOrNull { id -> id.text()?.takeIf { it.startsWith("UC") } }

    private fun seconds(text: String): Int? = text.takeIf { ':' in it }?.let(AdFreeMatching::parseDuration)?.toInt()

    /** Rounded down: 99.6 is not the end. */
    private fun JsonElement?.percent(): Int? = (this as? JsonPrimitive)?.doubleOrNull?.let { floor(it).toInt().coerceIn(0, 100) }

    private fun signedIn(context: JsonElement?): Boolean? {
        if (context == null) return null
        (find(context, "loggedOut") as? JsonPrimitive)?.booleanOrNull?.let { return !it }
        return findAll(context, "params")
            .flatMap { (it as? JsonArray).orEmpty() }
            .firstOrNull { it.at("key").text() == "logged_in" }
            ?.at("value")
            .text()
            ?.let { it == "1" }
    }

    private fun continuation(root: JsonObject): String? =
        findAll(root, "continuationItemRenderer").firstNotNullOfOrNull { item -> find(item, "continuationCommand").at("token").text() }

    private fun find(
        node: JsonElement,
        key: String,
    ): JsonElement? = findAll(node, key).firstOrNull()

    /** Every value under [key] in [node], in order. */
    private fun findAll(
        node: JsonElement,
        key: String,
    ): Sequence<JsonElement> =
        sequence {
            when (node) {
                is JsonArray -> node.forEach { yieldAll(findAll(it, key)) }
                is JsonObject ->
                    node.forEach { (name, value) ->
                        if (name == key) yield(value) else yieldAll(findAll(value, key))
                    }
                else -> Unit
            }
        }

    private fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { node, key -> (node as? JsonObject)?.get(key) }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
}
