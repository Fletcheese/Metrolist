package com.metrolist.innertube

import com.metrolist.innertube.models.MediaInfo
import com.metrolist.innertube.models.ReturnYouTubeDislikeResponse
import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.innertube.models.response.NextResponse
import com.metrolist.innertubex.InnerTube as InnerTubeX
import com.metrolist.innertubex.InnerTubeHttpException
import com.metrolist.innertubex.models.response.PlayerResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.TimeUnit
import timber.log.Timber

private const val STATS_TAG = "YTStats"

/**
 * Compatibility facade that keeps Metrolist's parsed response models while InnerTubeX owns
 * YouTube request construction, session handling, retries, and authenticated mutations.
 */
class InnerTube(
    client: HttpClient? = null,
) {
    private var configuredProxy: Proxy? = null
    private var configuredProxyAuth: String? = null
    private var httpClient = client ?: createClient()
    private var innerTubeX = InnerTubeX(httpClient)
    private var transportGeneration = 0L

    class ExtractionTransport internal constructor(
        val innerTube: InnerTubeX,
        val httpClient: HttpClient,
        val generation: Long,
    )

    var locale: YouTubeLocale
        get() = innerTubeX.locale
        set(value) {
            innerTubeX.locale = value
        }

    var visitorData: String?
        get() = innerTubeX.visitorData
        set(value) {
            innerTubeX.visitorData = value
        }

    var dataSyncId: String?
        get() = innerTubeX.dataSyncId
        set(value) {
            innerTubeX.dataSyncId = value
        }

    var authUser: String
        get() = innerTubeX.authUser
        set(value) {
            innerTubeX.authUser = value
        }

    var cookie: String?
        get() = innerTubeX.cookie
        set(value) {
            innerTubeX.cookie = value
        }

    var proxy: Proxy?
        get() = configuredProxy
        set(value) {
            if (configuredProxy == value) return
            configuredProxy = value
            recreateTransport()
        }

    var proxyAuth: String?
        get() = configuredProxyAuth
        set(value) {
            if (configuredProxyAuth == value) return
            configuredProxyAuth = value
            if (configuredProxy != null) recreateTransport()
        }

    var useLoginForBrowse: Boolean
        get() = innerTubeX.useLoginForBrowse
        set(value) {
            innerTubeX.useLoginForBrowse = value
        }

    @Synchronized
    private fun recreateTransport() {
        val session = innerTubeX.sessionSnapshot()
        innerTubeX.close()
        httpClient.close()
        httpClient = createClient()
        innerTubeX =
            InnerTubeX(httpClient).also { replacement ->
                replacement.locale = session.locale
                replacement.replaceSession(
                    cookie = session.cookie,
                    visitorData = session.visitorData,
                    dataSyncId = session.dataSyncId,
                    authUser = session.authUser,
                    useLoginForBrowse = session.useLoginForBrowse,
                )
                replacement.regionOverrideActive = session.regionOverrideActive
            }
        transportGeneration++
    }

    @Synchronized
    fun extractionTransport(): ExtractionTransport =
        ExtractionTransport(
            innerTube = innerTubeX,
            httpClient = httpClient,
            generation = transportGeneration,
        )

    @OptIn(ExperimentalSerializationApi::class)
    private fun createClient() =
        HttpClient(OkHttp) {
            // InnerTubeX handles endpoint-specific status validation and transient retries.
            expectSuccess = false

            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        explicitNulls = false
                        encodeDefaults = true
                    },
                )
            }

            install(ContentEncoding) {
                gzip(0.9F)
                deflate(0.8F)
            }

            engine {
                config {
                    connectionPool(okhttp3.ConnectionPool(10, 5, TimeUnit.MINUTES))
                    connectTimeout(30, TimeUnit.SECONDS)
                    readTimeout(60, TimeUnit.SECONDS)
                    writeTimeout(60, TimeUnit.SECONDS)
                    protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
                    retryOnConnectionFailure(true)
                    cache(okhttp3.Cache(File(System.getProperty("java.io.tmpdir"), "http_cache"), 50L * 1024L * 1024L))
                    configuredProxy?.let(::proxy)
                    configuredProxyAuth?.let { auth ->
                        proxyAuthenticator { _, response ->
                            response.request
                                .newBuilder()
                                .header("Proxy-Authorization", auth)
                                .build()
                        }
                    }
                }
            }

            install(HttpTimeout) {
                requestTimeoutMillis = 60_000
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 60_000
            }

            defaultRequest {
                url("https://music.youtube.com/youtubei/v1/")
                header("Accept", "application/json")
                header("Cache-Control", "no-cache")
            }
        }

    suspend fun search(
        client: YouTubeClient,
        query: String? = null,
        params: String? = null,
        continuation: String? = null,
        setLogin: Boolean = false,
    ) = innerTubeX.search(client, query, params, continuation, setLogin = setLogin)

    suspend fun player(
        client: YouTubeClient,
        videoId: String,
        playlistId: String?,
        signatureTimestamp: Int?,
        poToken: String? = null,
    ) = innerTubeX.player(client, videoId, playlistId, signatureTimestamp, poToken)

    /**
     * Registers a listen and returns the session its watch time is reported on, or null when nothing
     * was sent.
     *
     * FletchTunes (row 252): about 30 s of a podcast-feed episode, reported here and on the session,
     * made YouTube show the whole episode as played (12-23). So one that YouTube serves from the
     * publisher, or an [episode] it gives no true length for, is not reported at all until it is
     * [finishing].
     */
    suspend fun registerPlayback(
        videoId: String,
        cpn: String,
        episode: Boolean = false,
        finishing: Boolean = false,
        isHistoryEnabled: () -> Boolean = { true },
    ): WatchtimeSession? {
        val transport = innerTubeX
        val session = transport.sessionSnapshot()
        if (session.cookie.isNullOrBlank() || !isHistoryEnabled()) return null
        // Streaming clients and cached downloads may not carry account-bound tracking URLs.
        val response = transport.playerWithSessionBound(
            client = YouTubeClient.WEB_REMIX,
            videoId = videoId,
            playlistId = null,
            signatureTimestamp = null,
            poToken = null,
            requestVisitorData = null,
            requestSession = session,
        ).requireSuccess("playbackTracking").body<PlayerResponse>()
        val trackingUrl = checkNotNull(response.playbackTracking?.videostatsPlaybackUrl?.baseUrl) {
            "No playback tracking URL for $videoId (playability=${response.playabilityStatus.status})"
        }
        require(Url(trackingUrl).encodedPath == "/api/stats/playback") { "Invalid playback tracking URL" }
        val watchtimeUrl =
            response.playbackTracking?.videostatsWatchtimeUrl?.baseUrl
                ?.takeIf { runCatching { Url(it).encodedPath == "/api/stats/watchtime" }.getOrDefault(false) }
        val givenLength = response.videoDetails?.lengthSeconds?.toLongOrNull()
        val urlLength = watchtimeUrl?.let { Url(it).parameters["len"] }
        val length = EpisodeReports.trueLength(givenLength, urlLength)
        val fromPublisher = response.publisherFormat() != null
        Timber.tag(STATS_TAG).i(
            "tracking $videoId: length=$givenLength len in the URL=$urlLength publisher=$fromPublisher episode=$episode finishing=$finishing",
        )
        if (!finishing && !EpisodeReports.mayReportPartWay(fromPublisher, episode, length)) {
            Timber.tag(STATS_TAG).i("not reporting $videoId part-way: YouTube would show it as played")
            return null
        }
        if (transport !== innerTubeX || transport.sessionSnapshot() != session || !isHistoryEnabled()) return null
        val status = transport.registerPlaybackWithSession(
            client = YouTubeClient.WEB_REMIX,
            url = trackingUrl,
            cpn = cpn,
            playlistId = null,
            requestSession = session,
        ).requireSuccess("registerPlayback").status.value
        Timber.tag(STATS_TAG).i("playback ping $videoId HTTP $status")
        if (watchtimeUrl == null) Timber.tag(STATS_TAG).w("no watchtime URL for $videoId")
        return WatchtimeSession(
            videoId = videoId,
            cpn = cpn,
            watchtimeUrl = watchtimeUrl,
            lengthSeconds = length,
            flushIntervalSeconds = response.playbackTracking?.videostatsDefaultFlushIntervalSeconds,
            transport = transport,
            session = session,
            isHistoryEnabled = isHistoryEnabled,
        )
    }

    /**
     * Watch-time reporting bound to the player response and nonce of one playback ping, so YouTube
     * records progress and completion against the same listen.
     */
    inner class WatchtimeSession internal constructor(
        val videoId: String,
        private val cpn: String,
        private val watchtimeUrl: String?,
        private val lengthSeconds: Long?,
        flushIntervalSeconds: Int?,
        private val transport: InnerTubeX,
        private val session: InnerTubeX.SessionSnapshot,
        private val isHistoryEnabled: () -> Boolean,
    ) {
        val flushIntervalMs: Long = (flushIntervalSeconds ?: 40).coerceIn(10, 120) * 1000L
        val hasWatchtime: Boolean get() = watchtimeUrl != null

        /**
         * Segments are media-time [start, end] pairs in seconds; returns false when nothing was sent.
         * Nothing is when the true length is not known: YouTube can take any position as the end.
         */
        suspend fun sendWatchtime(
            segments: List<Pair<Double, Double>>,
            currentMediaSeconds: Double,
            realTimeSeconds: Double,
            playing: Boolean,
            final: Boolean,
        ): Boolean =
            lengthSeconds != null && send(segments, currentMediaSeconds, realTimeSeconds, playing, final, lengthSeconds)

        private suspend fun send(
            segments: List<Pair<Double, Double>>,
            currentMediaSeconds: Double,
            realTimeSeconds: Double,
            playing: Boolean,
            final: Boolean,
            length: Long?,
        ): Boolean {
            val baseUrl = watchtimeUrl ?: return false
            if (segments.isEmpty() || transport.sessionSnapshot() != session || !isHistoryEnabled()) return false
            val url =
                buildString {
                    append(baseUrl)
                    val query = Url(baseUrl).parameters
                    if (length != null && !query.contains("len")) append("&len=").append(length)
                    if (!query.contains("state")) append("&state=").append(if (playing) "playing" else "paused")
                }
            val status = transport.registerWatchtimeWithSession(
                client = YouTubeClient.WEB_REMIX,
                url = url,
                cpn = cpn,
                startTimes = segments.joinToString(",") { secs(it.first) },
                endTimes = segments.joinToString(",") { secs(it.second) },
                currentMediaTime = secs(currentMediaSeconds),
                realTime = secs(realTimeSeconds),
                final = final,
                format = null,
                requestSession = session,
            ).requireSuccess("registerWatchtime").status.value
            Timber.tag(STATS_TAG).i(
                "watchtime ping $videoId HTTP $status cmt=${secs(currentMediaSeconds)} segments=${segments.size} " +
                    "playing=$playing final=$final",
            )
            return true
        }

        /**
         * FletchTunes (row 252): reports the whole video as watched, ending a second short of its
         * length, as yt-dlp's --mark-watched does. YouTube can give no length for a podcast-feed
         * episode; [knownLengthSeconds] is then used, or if there is none a minute without a length,
         * which is what was seen to mark one as played. False when nothing was sent.
         */
        suspend fun markWatched(knownLengthSeconds: Long? = null): Boolean {
            val length = lengthSeconds ?: knownLengthSeconds?.takeIf { it > 0 }
            val end = (length?.let { (it - 1).coerceAtLeast(1) } ?: 60L).toDouble()
            return send(
                segments = listOf(0.0 to end),
                currentMediaSeconds = end,
                realTimeSeconds = end,
                playing = false,
                final = true,
                length = length,
            )
        }

        private fun secs(value: Double) = String.format(Locale.US, "%.3f", value.coerceAtLeast(0.0))
    }

    /**
     * Listen-only podcast episodes imported from RSS can answer the signed-in player request with the
     * publisher's own audio file instead of googlevideo media, which stream extraction rejects.
     */
    suspend fun publisherAudio(videoId: String): PublisherAudio? {
        val transport = innerTubeX
        val session = transport.sessionSnapshot()
        if (session.cookie.isNullOrBlank()) return null
        val response = transport.playerWithSessionBound(
            client = YouTubeClient.WEB_REMIX,
            videoId = videoId,
            playlistId = null,
            signatureTimestamp = null,
            poToken = null,
            requestVisitorData = null,
            requestSession = session,
        ).requireSuccess("publisherAudio").body<PlayerResponse>()
        val streamingData = response.streamingData
        val formats = streamingData?.formats.orEmpty() + streamingData?.adaptiveFormats.orEmpty()
        Timber.tag(STATS_TAG).i(
            "publisher audio probe $videoId playability=${response.playabilityStatus.status} " +
                "sabr=${streamingData?.serverAbrStreamingUrl != null} hls=${streamingData?.hlsManifestUrl != null} formats=" +
                formats.joinToString { f ->
                    val host = f.url?.let { runCatching { Url(it).host }.getOrNull() } ?: if (f.signatureCipher != null) "cipher" else "none"
                    "${f.itag}:${f.mimeType.substringBefore(';')}:w=${f.width}:$host"
                },
        )
        val format = response.publisherFormat() ?: return null
        return PublisherAudio(
            url = checkNotNull(format.url),
            mimeType = format.mimeType,
            itag = format.itag,
            bitrate = format.bitrate,
            contentLength = format.contentLength,
            durationSeconds = response.videoDetails?.lengthSeconds?.toLongOrNull(),
            loudnessDb = response.playerConfig?.audioConfig?.loudnessDb,
            perceptualLoudnessDb = response.playerConfig?.audioConfig?.perceptualLoudnessDb,
            playbackUrl = response.playbackTracking?.videostatsPlaybackUrl?.baseUrl,
            watchtimeUrl = response.playbackTracking?.videostatsWatchtimeUrl?.baseUrl,
            expiresInSeconds = streamingData?.expiresInSeconds,
        )
    }

    /** The publisher's own audio file, when that is what YouTube serves for this episode. */
    private fun PlayerResponse.publisherFormat() =
        (streamingData?.formats.orEmpty() + streamingData?.adaptiveFormats.orEmpty()).firstOrNull { f ->
            val url = f.url?.let { runCatching { Url(it) }.getOrNull() } ?: return@firstOrNull false
            f.width == null && f.mimeType.startsWith("audio/", ignoreCase = true) &&
                url.protocol.name == "https" && url.user == null &&
                url.host != "googlevideo.com" && !url.host.endsWith(".googlevideo.com")
        }

    /**
     * FletchTunes (row 252): whether [videoId] is a podcast-feed episode, played from the publisher's
     * file (true), or a video YouTube itself holds, with a length (false). Null when the answer does
     * not say. Only reads.
     */
    suspend fun isPublisherHosted(videoId: String): Boolean? {
        val transport = innerTubeX
        val session = transport.sessionSnapshot()
        if (session.cookie.isNullOrBlank()) return null
        val response = transport.playerWithSessionBound(
            client = YouTubeClient.WEB_REMIX,
            videoId = videoId,
            playlistId = null,
            signatureTimestamp = null,
            poToken = null,
            requestVisitorData = null,
            requestSession = session,
        ).requireSuccess("isPublisherHosted").body<PlayerResponse>()
        val streaming = response.streamingData
        val formats = streaming?.formats.orEmpty() + streaming?.adaptiveFormats.orEmpty()
        val onYouTube =
            streaming?.serverAbrStreamingUrl != null || formats.any { f ->
                f.signatureCipher != null ||
                    f.url?.let { runCatching { Url(it).host }.getOrNull() }?.endsWith(".googlevideo.com") == true
            }
        val length = response.videoDetails?.lengthSeconds?.toLongOrNull()
        val hosted =
            when {
                response.publisherFormat() != null -> true
                onYouTube && length != null && length > 0 -> false
                else -> null
            }
        Timber.tag(STATS_TAG).i("publisher-hosted $videoId: $hosted (length=$length, on YouTube=$onYouTube)")
        return hosted
    }

    class PublisherAudio(
        val url: String,
        val mimeType: String,
        val itag: Int,
        val bitrate: Int?,
        val contentLength: Long?,
        val durationSeconds: Long?,
        val loudnessDb: Double?,
        val perceptualLoudnessDb: Double?,
        val playbackUrl: String?,
        val watchtimeUrl: String?,
        val expiresInSeconds: Int?,
    )

    suspend fun browse(
        client: YouTubeClient,
        browseId: String? = null,
        params: String? = null,
        continuation: String? = null,
        setLogin: Boolean = false,
    ) = innerTubeX.browse(client, browseId, params, continuation, setLogin)

    suspend fun next(
        client: YouTubeClient,
        videoId: String?,
        playlistId: String?,
        playlistSetVideoId: String?,
        index: Int?,
        params: String?,
        continuation: String? = null,
    ) = innerTubeX.next(client, videoId, playlistId, playlistSetVideoId, index, params, continuation)

    suspend fun feedback(
        client: YouTubeClient,
        tokens: List<String>,
    ) = innerTubeX.feedback(client, tokens).requireSuccess("feedback")

    suspend fun getSearchSuggestions(
        client: YouTubeClient,
        input: String,
    ) = innerTubeX.getSearchSuggestions(client, input, setLogin = false)

    suspend fun getQueue(
        client: YouTubeClient,
        videoIds: List<String>?,
        playlistId: String?,
    ) = innerTubeX.getQueue(client, videoIds, playlistId)

    suspend fun getTranscript(
        client: YouTubeClient,
        videoId: String,
    ) = innerTubeX.getTranscript(client, videoId)

    suspend fun fetchFreshVisitorData() = innerTubeX.fetchFreshVisitorData()

    suspend fun accountMenu(client: YouTubeClient) = innerTubeX.accountMenu(client).requireSuccess("accountMenu")

    suspend fun accountsList() = innerTubeX.accountsList(YouTubeClient.WEB).requireSuccess("accountsList")

    suspend fun likeVideo(
        client: YouTubeClient,
        videoId: String,
    ) = innerTubeX.likeVideo(client, videoId).requireSuccess("likeVideo")

    suspend fun unlikeVideo(
        client: YouTubeClient,
        videoId: String,
    ) = innerTubeX.unlikeVideo(client, videoId).requireSuccess("unlikeVideo")

    suspend fun subscribeChannel(
        client: YouTubeClient,
        channelId: String,
        params: String? = null,
    ) = innerTubeX.subscribeChannel(client, channelId, params).requireSuccess("subscribeChannel")

    suspend fun unsubscribeChannel(
        client: YouTubeClient,
        channelId: String,
        params: String? = null,
    ) = innerTubeX.unsubscribeChannel(client, channelId, params).requireSuccess("unsubscribeChannel")

    suspend fun likePlaylist(
        client: YouTubeClient,
        playlistId: String,
    ) = innerTubeX.likePlaylist(client, playlistId).requireSuccess("likePlaylist")

    suspend fun unlikePlaylist(
        client: YouTubeClient,
        playlistId: String,
    ) = innerTubeX.unlikePlaylist(client, playlistId).requireSuccess("unlikePlaylist")

    suspend fun addToPlaylist(
        client: YouTubeClient,
        playlistId: String,
        videoId: String,
    ) = innerTubeX.addToPlaylist(client, playlistId, videoId).requireSuccess("addToPlaylist")

    suspend fun addPlaylistToPlaylist(
        client: YouTubeClient,
        playlistId: String,
        addedPlaylistId: String,
    ) = innerTubeX.addPlaylistToPlaylist(client, playlistId, addedPlaylistId).requireSuccess("addPlaylistToPlaylist")

    suspend fun removeFromPlaylist(
        client: YouTubeClient,
        playlistId: String,
        videoId: String,
        setVideoId: String,
    ) = innerTubeX.removePlaylistSong(client, playlistId, setVideoId, videoId).requireSuccess("removeFromPlaylist")

    suspend fun moveSongPlaylist(
        client: YouTubeClient,
        playlistId: String,
        setVideoId: String,
        successorSetVideoId: String?,
    ) = innerTubeX.movePlaylistSong(client, playlistId, setVideoId, successorSetVideoId).requireSuccess("moveSongPlaylist")

    suspend fun createPlaylist(
        client: YouTubeClient,
        title: String,
    ) = innerTubeX.createPlaylist(client, title).requireSuccess("createPlaylist")

    suspend fun renamePlaylist(
        client: YouTubeClient,
        playlistId: String,
        name: String,
    ) = innerTubeX.renamePlaylist(client, playlistId, name).requireSuccess("renamePlaylist")

    suspend fun setPlaylistThumbnail(
        client: YouTubeClient,
        playlistId: String,
        image: ByteArray,
    ) = innerTubeX.setPlaylistThumbnail(client, playlistId, image).requireSuccess("setPlaylistThumbnail")

    suspend fun removePlaylistThumbnail(
        client: YouTubeClient,
        playlistId: String,
    ) = innerTubeX.removePlaylistThumbnail(client, playlistId).requireSuccess("removePlaylistThumbnail")

    suspend fun deletePlaylist(
        client: YouTubeClient,
        playlistId: String,
    ) = innerTubeX.deletePlaylist(client, playlistId).requireSuccess("deletePlaylist")

    suspend fun uploadSong(
        filename: String,
        contentLength: Long,
        content: () -> InputStream,
    ) = withContext(Dispatchers.IO) {
        innerTubeX
            .uploadSong(filename, contentLength) {
                content().toByteReadChannel(Dispatchers.IO)
            }.requireSuccess("uploadSong")
    }

    suspend fun deletePrivatelyOwnedEntity(entityId: String) =
        innerTubeX
            .deletePrivatelyOwnedEntity(YouTubeClient.WEB_REMIX, entityId)
            .requireSuccess("deletePrivatelyOwnedEntity")

    private suspend fun HttpResponse.requireSuccess(operation: String): HttpResponse {
        if (!status.isSuccess()) {
            bodyAsChannel().cancel(null)
            throw InnerTubeHttpException(operation, status)
        }
        return this
    }

    /**
     * FletchTunes: just a video's channel name and id, from one WEB next call. Unlike
     * [getMediaInfo] it skips the Return YouTube Dislike lookup, which New Episodes never shows.
     */
    suspend fun videoOwner(videoId: String): Result<Pair<String, String?>?> =
        runCatching {
            val owner =
                next(
                    client = YouTubeClient.WEB,
                    videoId = videoId,
                    playlistId = null,
                    playlistSetVideoId = null,
                    index = null,
                    params = null,
                    continuation = null,
                ).body<NextResponse>()
                    .contents.twoColumnWatchNextResults
                    ?.results
                    ?.results
                    ?.content
                    ?.find { it?.videoSecondaryInfoRenderer != null }
                    ?.videoSecondaryInfoRenderer
                    ?.owner
                    ?.videoOwnerRenderer
            owner?.title?.runs?.firstOrNull()?.text?.let { it to owner.navigationEndpoint?.browseEndpoint?.browseId }
        }

    private suspend fun returnYouTubeDislike(videoId: String) =
        withRetry {
            httpClient.get("https://returnyoutubedislikeapi.com/Votes?videoId=$videoId") {
                contentType(ContentType.Application.Json)
            }
        }

    private suspend fun <T> withRetry(
        maxAttempts: Int = 3,
        initialDelay: Long = 500L,
        factor: Double = 2.0,
        block: suspend () -> T,
    ): T {
        var currentDelay = initialDelay
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (exception: IOException) {
                attempt++
                if (attempt >= maxAttempts) throw exception
                delay(currentDelay)
                currentDelay = (currentDelay * factor).toLong()
            }
        }
    }

    suspend fun getMediaInfo(videoId: String): Result<MediaInfo> =
        runCatching {
            val response =
                next(
                    client = YouTubeClient.WEB,
                    videoId = videoId,
                    playlistId = null,
                    playlistSetVideoId = null,
                    index = null,
                    params = null,
                    continuation = null,
                ).body<NextResponse>()

            val baseForInfo =
                response.contents.twoColumnWatchNextResults
                    ?.results
                    ?.results
                    ?.content
                    ?.find { it?.videoSecondaryInfoRenderer != null }
                    ?.videoSecondaryInfoRenderer

            val baseForTitle =
                response.contents.twoColumnWatchNextResults
                    ?.results
                    ?.results
                    ?.content
                    ?.find { it?.videoPrimaryInfoRenderer != null }
                    ?.videoPrimaryInfoRenderer

            val returnYouTubeDislikeResponse =
                returnYouTubeDislike(videoId).body<ReturnYouTubeDislikeResponse>()

            MediaInfo(
                videoId = videoId,
                title = baseForTitle?.title?.runs?.firstOrNull()?.text,
                author = baseForInfo?.owner?.videoOwnerRenderer?.title?.runs?.firstOrNull()?.text,
                authorId = baseForInfo?.owner?.videoOwnerRenderer?.navigationEndpoint?.browseEndpoint?.browseId,
                authorThumbnail =
                    baseForInfo
                        ?.owner
                        ?.videoOwnerRenderer
                        ?.thumbnail
                        ?.thumbnails
                        ?.find { it.height == 48 }
                        ?.url
                        ?.replace("s48", "s960"),
                description = baseForInfo?.attributedDescription?.content,
                subscribers = baseForInfo?.owner?.videoOwnerRenderer?.subscriberCountText?.simpleText?.split(" ")?.firstOrNull(),
                uploadDate = baseForTitle?.dateText?.simpleText,
                viewCount = returnYouTubeDislikeResponse.viewCount,
                like = returnYouTubeDislikeResponse.likes,
                dislike = returnYouTubeDislikeResponse.dislikes,
            )
        }
}
