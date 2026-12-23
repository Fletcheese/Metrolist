/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.adfree

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.EpisodeReleaseDate
import java.time.LocalDateTime

// FletchTunes (row 258): the "ad-free source" swap. A podcast-feed episode keeps its feed identity
// (queue, listened marker, synced position), but its audio is played from the show's own YouTube
// channel upload when a confident match exists. Design:
// fletcheese-dev/apps/fletchtunes/ad-skip/2026-12-22-humans-lex/README.md.
// This file is the pure part: the show list, matching and position translation.

/** How a feed episode is paired with its channel upload. */
enum class AdFreeMatch {
    /** `#507` in both titles (Lex: the title text itself differs between the two). */
    EPISODE_NUMBER,

    /** The same title once normalised (Intentionally Blank, 99% Invisible). */
    TITLE,
}

/**
 * A show whose feed episodes can play from its channel uploads.
 *
 * [podcastIds] and [artistIds] recognise its episodes in the app (the YouTube Music `MPSP…` id and the
 * channel id YouTube Music gives as the episode's artist); [feedTitlePattern] recognises episodes
 * whose rows carry neither. [ytMinusFeedSeconds] is the sanity range for (upload length − feed length)
 * when the feed length is known. [translatePositions] is true only where the offset between the two
 * timelines is proven (Lex); elsewhere positions are the upload's own timeline.
 *
 * For [AdFreeMatch.EPISODE_NUMBER] shows, [feedNumberPattern] and [uploadNumberPattern] take the number
 * (group 1) from the feed and upload titles (the last match wins on an upload), an upload must also
 * contain [uploadMarker] when it is set, and [numberQueryPrefix] plus the number is the search.
 * [idAndTitleRequired] recognises an episode only when both its id and its title say so (Lex, whose
 * channel uploads list under the same artist); otherwise either is enough.
 */
data class AdFreeShow(
    val key: String,
    val name: String,
    val podcastIds: Set<String>,
    val artistIds: Set<String>,
    val feedTitlePattern: Regex?,
    val channelId: String,
    val match: AdFreeMatch,
    val translatePositions: Boolean,
    val rssUrl: String?,
    val ytMinusFeedSeconds: LongRange,
    val feedNumberPattern: Regex = AdFreeMatching.HASH_FEED_NUMBER,
    val uploadNumberPattern: Regex = AdFreeMatching.HASH_UPLOAD_NUMBER,
    val uploadMarker: String? = name,
    val numberQueryPrefix: String = "$name #",
    val idAndTitleRequired: Boolean = match == AdFreeMatch.EPISODE_NUMBER,
    /** The show's RSS, for release dates only (row 257); [rssUrl] also takes part in matching. */
    val datesRssUrl: String? = rssUrl,
    /** What the channel is called, for a watch history row that does not carry [channelId]. */
    val channelName: String = name,
) {
    /** The episode number in a feed title, or null. */
    fun feedNumber(feedTitle: String): Int? =
        feedNumberPattern.find(AdFreeMatching.decodeEntities(feedTitle))?.groupValues?.get(1)?.toIntOrNull()

    /** The episode number in one of the channel's upload titles, or null when it is not an episode. */
    fun uploadNumber(uploadTitle: String): Int? {
        val title = AdFreeMatching.decodeEntities(uploadTitle)
        if (uploadMarker != null && !title.contains(uploadMarker, ignoreCase = true)) return null
        return uploadNumberPattern.findAll(title).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
    }

    /** What to search YouTube Music for when the channel feed's 15 latest uploads do not have it. */
    fun searchQuery(feedTitle: String): String? =
        when (match) {
            AdFreeMatch.EPISODE_NUMBER -> feedNumber(feedTitle)?.let { "$numberQueryPrefix$it" }
            AdFreeMatch.TITLE -> feedTitle
        }
}

object AdFreeShows {
    val LEX_FRIDMAN =
        AdFreeShow(
            key = "lex_fridman",
            name = "Lex Fridman Podcast",
            podcastIds = setOf("MPSPPLWyYktBs6x7bbMLd1DDvFn-yJ9Amcatgq"),
            artistIds = setOf("UCSHZKyawb77ixDdsGog4iWA"),
            // Feed titles start "#507 – …"; the channel's own uploads ("… | Lex Fridman Podcast #507")
            // list under the same artist and must not be swapped.
            feedTitlePattern = Regex("^#\\d+\\s"),
            channelId = "UCSHZKyawb77ixDdsGog4iWA",
            channelName = "Lex Fridman",
            match = AdFreeMatch.EPISODE_NUMBER,
            translatePositions = true,
            rssUrl = "https://lexfridman.com/feed/podcast/",
            // The upload drops the 6 to 8 minute sponsor block: 344 to 493 s shorter on #501 to #507.
            ytMinusFeedSeconds = -900L..0L,
        )

    val INTENTIONALLY_BLANK =
        AdFreeShow(
            key = "intentionally_blank",
            name = "Intentionally Blank",
            podcastIds = setOf("MPSPPLgD5Ghm7-H5QC-jQG5-IV8alQ8qLPDRnJ"),
            artistIds = emptySet(),
            feedTitlePattern = Regex("Intentionally Blank Ep\\.? ?\\d+"),
            channelId = "UC3g-w83Cb5pEAu5UmRrge-A",
            channelName = "Brandon Sanderson",
            match = AdFreeMatch.TITLE,
            translatePositions = false,
            rssUrl = null,
            // A different, longer edit: 113 to 162 s longer on Ep. 288 and 289.
            ytMinusFeedSeconds = -30L..600L,
            datesRssUrl = "https://rss.buzzsprout.com/1796140.rss",
        )

    val NINETY_NINE_PERCENT_INVISIBLE =
        AdFreeShow(
            key = "99_percent_invisible",
            name = "99% Invisible",
            podcastIds = setOf("MPSPPLjsnJ9c55CYDTzYMTUozaR70w-rw3WIuA"),
            artistIds = emptySet(),
            feedTitlePattern = null,
            channelId = "UCVMF2HD4ZgC0QHpU9Yq5Xrw",
            match = AdFreeMatch.TITLE,
            translatePositions = false,
            rssUrl = null,
            // Same length as the feed's declared duration; the served feed carries ~5 min of inserted ads.
            ytMinusFeedSeconds = -600L..30L,
            datesRssUrl = "https://feeds.simplecast.com/BqbsxVfO",
        )

    // Row 258, second pass (2026-12-22): the other subscriptions were checked against their channels.
    // Evidence: fletcheese-dev/apps/fletchtunes/adfree-source/2026-12-22-more/.

    val HARDCORE_HISTORY =
        AdFreeShow(
            key = "hardcore_history",
            name = "Dan Carlin's Hardcore History",
            podcastIds = setOf("MPSPPLUnh6n4ekMK-mq_-vFeuR3LaCdGA52OXZ"),
            artistIds = emptySet(),
            // Feed titles: "Show 74 - Mania for Subjugation IV".
            feedTitlePattern = Regex("^\\s*Show\\s+\\d{1,3}\\s*[-–—:]"),
            channelId = "UC3RcjbuyF5M1U4R62zjE3hg",
            channelName = "Dan Carlin",
            match = AdFreeMatch.EPISODE_NUMBER,
            translatePositions = false,
            rssUrl = null,
            // The same edit: shows 62 to 74 are within 2 s of the feed, except 68 (+7 s), 70 (+77 s)
            // and 69 (+209 s), which are longer.
            ytMinusFeedSeconds = -30L..300L,
            feedNumberPattern = Regex("^\\s*Show\\s+(\\d{1,3})\\b", RegexOption.IGNORE_CASE),
            // The channel titles them "Show 74 - …", "Dan Carlin's Hardcore History 72 …",
            // "… Hardcore History Episode 64 …" or "Hardcore History Ep68 – …". Its Addendum uploads
            // ("EP34 Atomic Accountability") have none of these and never match.
            uploadNumberPattern =
                Regex("(?:^\\s*Show\\s+|Hardcore History\\s*(?:Episode|Ep\\.?)?\\s*)(\\d{1,3})\\b", RegexOption.IGNORE_CASE),
            uploadMarker = null,
            numberQueryPrefix = "Hardcore History ",
            idAndTitleRequired = false,
            datesRssUrl = "https://feeds.feedburner.com/dancarlin/history?format=xml",
        )

    val SCIENCE_VS =
        AdFreeShow(
            key = "science_vs",
            name = "Science Vs",
            podcastIds = setOf("MPSPPLvWz7pvh4Qq_jCIbzEk0eNPOhWNLBMntX"),
            artistIds = emptySet(),
            feedTitlePattern = null,
            channelId = "UCrI5P30o8eLX6W3laJCpk3A",
            match = AdFreeMatch.TITLE,
            translatePositions = false,
            rssUrl = null,
            // The upload is 149 to 150 s shorter than the feed's itunes:duration on every exact match,
            // and the served feed adds about 250 s of inserted ads on top. Some uploads are retitled
            // ("What REALLY Makes Your Muscles Grow"); those episodes play the feed.
            ytMinusFeedSeconds = -400L..30L,
            datesRssUrl = "https://feeds.megaphone.fm/sciencevs",
        )

    val all: List<AdFreeShow> =
        listOf(LEX_FRIDMAN, INTENTIONALLY_BLANK, NINETY_NINE_PERCENT_INVISIBLE, HARDCORE_HISTORY, SCIENCE_VS)

    fun byKey(key: String?): AdFreeShow? = all.firstOrNull { it.key == key }

    /** The show for a podcast page, by its browse id or, failing that, its title. */
    fun forPodcast(
        podcastId: String?,
        title: String? = null,
    ): AdFreeShow? =
        all.firstOrNull { podcastId != null && podcastId in it.podcastIds }
            ?: title?.let { t -> all.firstOrNull { AdFreeMatching.normalizeTitle(it.name) == AdFreeMatching.normalizeTitle(t) } }

    /**
     * The shows whose pages are worth checking for an episode with no show: those whose title pattern
     * [title] fits or, when it fits none, those without a pattern. Never an answer by itself.
     */
    fun candidatesFor(title: String): List<AdFreeShow> =
        all.filter { it.feedTitlePattern?.containsMatchIn(title) == true }.ifEmpty { all.filter { it.feedTitlePattern == null } }

    /** The show a feed episode belongs to, or null when it is not one of [all]. */
    fun forEpisode(metadata: MediaMetadata?): AdFreeShow? {
        if (metadata == null || !metadata.isEpisode || metadata.uploadEntityId != null) return null
        return all.firstOrNull { show ->
            val byId =
                metadata.album?.id?.let { it in show.podcastIds } == true ||
                    metadata.artists.any { artist -> artist.id?.let { it in show.artistIds } == true }
            val byTitle = show.feedTitlePattern?.containsMatchIn(metadata.title) == true
            // Lex: the id says which show, the title says it is the feed edition.
            if (show.idAndTitleRequired) byId && byTitle else byId || byTitle
        }
    }
}

/** One upload from the channel's feed or a search. */
data class ChannelVideo(
    val videoId: String,
    val title: String,
    val description: String? = null,
    val channelId: String? = null,
)

/** One `<item>` of a show's RSS. */
data class RssEpisode(
    val title: String,
    val durationSeconds: Long?,
    val description: String,
    /** `pubDate` as the feed writes it. */
    val pubDate: String? = null,
)

data class Chapter(
    val startSeconds: Long,
    val title: String,
)

object AdFreeMatching {
    /** Lex feed titles: "#507 – Anthropic, …". */
    val HASH_FEED_NUMBER = Regex("^\\s*#(\\d{1,5})\\b")

    /** Lex channel titles: "Future of AI … | Lex Fridman Podcast #507". */
    val HASH_UPLOAD_NUMBER = Regex("#(\\d{1,5})\\b")

    /** Lex feed titles: "#507 – Anthropic, …". */
    fun feedEpisodeNumber(title: String): Int? =
        HASH_FEED_NUMBER.find(decodeEntities(title))?.groupValues?.get(1)?.toIntOrNull()

    /** Channel titles: "Future of AI … | Lex Fridman Podcast #507" (the last number wins). */
    fun uploadEpisodeNumber(title: String): Int? =
        HASH_UPLOAD_NUMBER.findAll(decodeEntities(title)).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    /** Lowercase letters and digits only, words single-spaced; entities, quotes and dashes ignored. */
    fun normalizeTitle(title: String): String =
        decodeEntities(title)
            .lowercase()
            .replace('’', '\'')
            .replace("'", "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    /**
     * The upload [feedTitle] should play from, or null. Only uploads from [show]'s channel (when the
     * source says which channel) are considered; the newest match wins.
     */
    fun pick(
        show: AdFreeShow,
        feedTitle: String,
        candidates: List<ChannelVideo>,
    ): ChannelVideo? {
        val own = candidates.filter { it.channelId == null || it.channelId == show.channelId }
        return when (show.match) {
            AdFreeMatch.EPISODE_NUMBER -> {
                val number = show.feedNumber(feedTitle) ?: return null
                own.firstOrNull { show.uploadNumber(it.title) == number }
            }

            AdFreeMatch.TITLE -> {
                val wanted = normalizeTitle(feedTitle)
                if (wanted.isEmpty()) return null
                val withShowName = "$wanted ${normalizeTitle(show.name)}"
                own.firstOrNull { normalizeTitle(it.title).let { t -> t == wanted || t == withShowName } }
            }
        }
    }

    // ---- Parsing ----

    private val entryPattern = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private val itemPattern = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)

    private fun tag(
        xml: String,
        name: String,
    ): String? =
        Regex("<$name(?:\\s[^>]*)?>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)
            ?.groupValues
            ?.get(1)
            ?.let(::unwrapCdata)

    private fun unwrapCdata(text: String): String =
        text.trim().let { if (it.startsWith("<![CDATA[") && it.endsWith("]]>")) it.substring(9, it.length - 3) else it }

    /** A channel's public feed, `youtube.com/feeds/videos.xml?channel_id=…`: its 15 latest uploads. */
    fun parseChannelFeed(xml: String): List<ChannelVideo> =
        entryPattern.findAll(xml).mapNotNull { match ->
            val entry = match.groupValues[1]
            val videoId = tag(entry, "yt:videoId")?.trim()?.takeIf { it.length == 11 } ?: return@mapNotNull null
            ChannelVideo(
                videoId = videoId,
                title = decodeEntities(tag(entry, "title").orEmpty()),
                description = tag(entry, "media:description")?.let(::decodeEntities),
                channelId = tag(entry, "yt:channelId")?.trim(),
            )
        }.toList()

    /** A podcast RSS feed's items: title, `itunes:duration` and description. */
    fun parseRss(xml: String): List<RssEpisode> =
        itemPattern.findAll(xml).map { match ->
            val item = match.groupValues[1]
            RssEpisode(
                title = decodeEntities(tag(item, "title").orEmpty()),
                durationSeconds = tag(item, "itunes:duration")?.let(::parseDuration),
                description = tag(item, "description").orEmpty(),
                pubDate = tag(item, "pubDate")?.trim(),
            )
        }.toList()

    /** [items] of [show]'s RSS that are the episode titled [feedTitle]. */
    fun rssMatches(
        show: AdFreeShow,
        feedTitle: String,
        items: List<RssEpisode>,
    ): List<RssEpisode> =
        when (show.match) {
            AdFreeMatch.EPISODE_NUMBER -> {
                val number = show.feedNumber(feedTitle)
                if (number == null) emptyList() else items.filter { show.feedNumber(it.title) == number }
            }

            AdFreeMatch.TITLE -> {
                val wanted = normalizeTitle(feedTitle)
                if (wanted.isEmpty()) emptyList() else items.filter { normalizeTitle(it.title) == wanted }
            }
        }

    /**
     * Row 257: when the episode titled [feedTitle] came out, by [show]'s own RSS. Null when it is not
     * there, or when the same title came out on two different days (a rerun), which would be a guess.
     */
    fun rssReleaseDate(
        show: AdFreeShow,
        feedTitle: String,
        items: List<RssEpisode>,
    ): LocalDateTime? {
        val dates = rssMatches(show, feedTitle, items).map { EpisodeReleaseDate.parseRssDate(it.pubDate) }
        return dates.firstOrNull()?.takeIf { first -> dates.all { it?.toLocalDate() == first.toLocalDate() } }
    }

    /** "2:40:26", "40:26" or "9626". */
    fun parseDuration(text: String): Long? {
        val parts = text.trim().split(':')
        if (parts.isEmpty() || parts.size > 3) return null
        var seconds = 0L
        for (part in parts) seconds = seconds * 60 + (part.trim().toLongOrNull() ?: return null)
        return seconds
    }

    private val chapterLine =
        Regex("^\\s*[(\\[]?((?:\\d{1,2}:)?\\d{1,2}:\\d{2})[)\\]]?\\s*(?:[-–—:|]\\s*)?(.+?)\\s*$")

    /**
     * Chapters from a description, in the RSS form "(03:04) – Sponsors, …" (HTML) or the YouTube form
     * "3:18 - Engineering behind Claude". Only a run that starts at 0:00 counts as the outline.
     */
    fun parseChapters(description: String): List<Chapter> {
        // Some feeds escape the HTML instead of wrapping it in CDATA.
        val html = if ("&lt;" in description) decodeEntities(description) else description
        val text =
            decodeEntities(
                html
                    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("<[^>]+>"), ""),
            )
        val chapters = mutableListOf<Chapter>()
        for (line in text.lines()) {
            val match = chapterLine.find(line) ?: continue
            val start = parseDuration(match.groupValues[1]) ?: continue
            val title = match.groupValues[2].trim().takeIf { it.isNotEmpty() } ?: continue
            if (start == 0L) chapters.clear()
            if (chapters.isEmpty() && start != 0L) continue
            if (chapters.isNotEmpty() && start <= chapters.last().startSeconds) continue
            chapters += Chapter(start, title)
        }
        return chapters
    }

    fun decodeEntities(text: String): String =
        text
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
            .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
}

/**
 * Feed time ↔ upload time for a show whose upload cuts one contiguous block (Lex's sponsor block).
 * Deltas are feed − upload. Before the cut the intro's delta applies (0, or −87 s when the upload adds
 * a highlight reel in front); feed positions inside the cut land on the cut point; after it the body's
 * constant delta applies.
 */
data class AdFreeOffsetMap(
    val cutFeedStartMs: Long,
    val preDeltaMs: Long,
    val postDeltaMs: Long,
) {
    val cutLengthMs: Long get() = postDeltaMs - preDeltaMs
    val cutFeedEndMs: Long get() = cutFeedStartMs + cutLengthMs
    val cutUploadMs: Long get() = (cutFeedStartMs - preDeltaMs).coerceAtLeast(0L)

    fun feedToUpload(feedMs: Long): Long =
        when {
            feedMs < cutFeedStartMs -> (feedMs - preDeltaMs).coerceAtLeast(0L)
            feedMs < cutFeedEndMs -> cutUploadMs
            else -> (feedMs - postDeltaMs).coerceAtLeast(cutUploadMs)
        }

    fun uploadToFeed(uploadMs: Long): Long =
        if (uploadMs < cutUploadMs) (uploadMs + preDeltaMs).coerceAtLeast(0L) else uploadMs + postDeltaMs

    companion object {
        val IDENTITY = AdFreeOffsetMap(0L, 0L, 0L)

        private const val MAX_CUT_MS = 15 * 60 * 1000L
        private val sponsorChapter = Regex("sponsor", RegexOption.IGNORE_CASE)

        /**
         * From the feed outline and the upload's chapters, paired by title. With no pairs on one side
         * of the cut, the lengths fill in: the cut is the feed's sponsor chapter (or 0:00) and as long
         * as the difference in length. Null when the result is not a plausible single cut.
         */
        fun build(
            feedChapters: List<Chapter>,
            uploadChapters: List<Chapter>,
            feedDurationMs: Long,
            uploadDurationMs: Long,
        ): AdFreeOffsetMap? {
            val sponsorIndex = feedChapters.indexOfFirst { sponsorChapter.containsMatchIn(it.title) }
            val cutStartMs = if (sponsorIndex >= 0) feedChapters[sponsorIndex].startSeconds * 1000 else 0L
            val cutEndMs =
                if (sponsorIndex >= 0) {
                    feedChapters.getOrNull(sponsorIndex + 1)?.startSeconds?.times(1000) ?: Long.MAX_VALUE
                } else {
                    0L
                }
            val uploadByTitle = uploadChapters.associateBy { AdFreeMatching.normalizeTitle(it.title) }
            val pre = mutableListOf<Long>()
            val post = mutableListOf<Long>()
            feedChapters.forEachIndexed { index, chapter ->
                if (index == sponsorIndex) return@forEachIndexed
                val upload = uploadByTitle[AdFreeMatching.normalizeTitle(chapter.title)] ?: return@forEachIndexed
                val delta = (chapter.startSeconds - upload.startSeconds) * 1000
                val feedMs = chapter.startSeconds * 1000
                when {
                    feedMs < cutStartMs -> pre += delta
                    feedMs >= cutEndMs -> post += delta
                }
            }
            val preDelta = pre.median() ?: 0L
            val postDelta =
                post.median()
                    // Both end together, so after the cut the delta is the difference in length.
                    ?: (feedDurationMs - uploadDurationMs).takeIf { feedDurationMs > 0 && uploadDurationMs > 0 }
                    ?: return null
            val map = AdFreeOffsetMap(cutStartMs, preDelta, postDelta)
            return map.takeIf { it.cutLengthMs in 0..MAX_CUT_MS }
        }

        private fun List<Long>.median(): Long? = if (isEmpty()) null else sorted()[size / 2]
    }
}

/** Where an item's audio is coming from, for the player page's source chip. */
enum class EpisodeAudioSource {
    /** A podcast-feed episode playing its show's channel upload (no inserted ads). */
    ADFREE_UPLOAD,

    /** The publisher's own audio file from the podcast's RSS (ads inserted by the host). */
    PODCAST_FEED,

    /** YouTube's own stream for the item itself. */
    YOUTUBE,
}

/** A feed episode paired with its channel upload, decided once per play. */
data class AdFreeSwap(
    val episodeId: String,
    val videoId: String,
    val showKey: String,
    val feedDurationMs: Long,
    val uploadDurationMs: Long,
    val map: AdFreeOffsetMap,
    val translate: Boolean,
) {
    /** The cache key for the upload's bytes and stream URL; never the feed episode's own key. */
    val cacheKey: String get() = CACHE_KEY_PREFIX + videoId

    /** The player's position (upload time) as the position stored and synced for the episode. */
    fun toFeed(uploadMs: Long): Long = if (translate) map.uploadToFeed(uploadMs) else uploadMs

    /** A stored or synced episode position as a position in the upload. */
    fun toUpload(feedMs: Long): Long = if (translate) map.feedToUpload(feedMs) else feedMs

    companion object {
        const val CACHE_KEY_PREFIX = "adfree:"
    }
}
