/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants.EXTRAS_KEY_IS_EXPLICIT
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.PodcastItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.music.R
import com.metrolist.music.constants.AndroidAutoMyMusicPlaylistKey
import com.metrolist.music.constants.AndroidAutoSearchLocalLimitKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HidePlayedEpisodesKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.MediaSessionConstants
import com.metrolist.music.constants.PlaylistSortType
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.extensions.toggleRepeatMode
import com.metrolist.music.logging.AppLog
import com.metrolist.music.logging.BrowseNote
import com.metrolist.music.logging.Caller
import com.metrolist.music.logging.PlayerMoment
import com.metrolist.music.logging.controlAction
import com.metrolist.music.playback.queue.PlaylistLink
import com.metrolist.music.playback.queue.PlaylistQueues
import com.metrolist.music.playback.queue.PodcastQueue
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.ArtistNameAliases
import com.metrolist.music.utils.get
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import javax.inject.Inject
import com.metrolist.music.constants.AndroidAutoSectionsOrderKey
import com.metrolist.music.constants.AndroidAutoYouTubePlaylistsKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.playback.queue.QueueBoard
import com.metrolist.music.ui.screens.settings.AndroidAutoSection
import com.metrolist.music.ui.screens.settings.DefaultAndroidAutoSectionsRaw
import com.metrolist.music.ui.screens.settings.deserializeSections
import com.metrolist.music.utils.DiscoverGenres
import com.metrolist.music.utils.DiscoverStart
import com.metrolist.music.utils.AccountMix
import com.metrolist.music.utils.DiscoverMix
import com.metrolist.music.utils.NewReleaseMix
import androidx.media3.session.MediaConstants
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MediaLibrarySessionCallback
@Inject
constructor(
    @ApplicationContext val context: Context,
    val database: MusicDatabase,
    val downloadUtil: DownloadUtil,
    val queueBoard: QueueBoard,
    private val playlistQueues: PlaylistQueues,
) : MediaLibrarySession.Callback {
    // FletchTunes (row 81): a supervisor, because a request can fail on purpose (HandledByService).
    // With a plain Job the first such request cancelled the scope, and every later one with it.
    private val scope = CoroutineScope(Dispatchers.Main) + SupervisorJob()
    lateinit var service: MusicService

    // What a playlist start asks of the service, on the main thread. Tests stand in for it.
    internal var resumeLinked: suspend (PlaylistLink, Queue, Boolean, MediaItem?) -> Boolean =
        { link, queue, shuffle, tapped -> service.resumeLinkedPlaylist(link, queue, shuffle, tapped) }
    internal var prepareQueue: (Queue, String?, List<MediaItem>, Boolean, List<MediaItem>) -> Unit =
        { queue, title, items, shuffle, suggestions -> service.prepareSessionQueue(queue, title, items, shuffle, suggestions) }
    internal var playSingleSong: (Queue) -> Unit = { service.playQueue(it) }
    internal var carAsksToPlay: (Int?) -> Unit = { sid -> service.onCarStart(sid) }
    internal val newEpisodes = CarNewEpisodes(database)
    internal var playLoaded: suspend () -> Unit = {
        if (service.player.mediaItemCount > 0) {
            playOn()
        } else {
            queueBoard.mostRecentQueue()?.first?.id?.let { resumeBoardQueue(it) }
        }
    }

    var toggleLike: () -> Unit = {}
    var toggleStartRadio: () -> Unit = {}
    var toggleLibrary: () -> Unit = {}
    var addToTargetPlaylist: () -> Unit = {}

    fun release() {
        scope.cancel()
    }

    /** Plays what is loaded. Main thread. */
    private fun playOn() {
        service.player.play()
        logPlayingOn()
    }

    // ---- The log (logging/AppLog.kt): what the car and other controllers ask for ------------

    private fun callerOf(session: MediaSession, controller: MediaSession.ControllerInfo) =
        Caller.of(session, controller, context.packageName)

    private fun logPlayingOn() {
        AppLog.starts.ready(AppLog.starts.currentId(), service.player.currentMediaItem?.mediaId, service.player.isPlaying)
    }

    /** A request to play [items], as a start in the log. */
    private fun logStart(session: MediaSession, controller: MediaSession.ControllerInfo, items: List<MediaItem>): Int? {
        if (!AppLog.enabled) return null
        val caller = callerOf(session, controller)
        val first = items.firstOrNull()
        if (first?.voiceQuery() != null) return AppLog.starts.request(caller.kind, "voice", caller = caller.packageName)
        val path = first?.mediaId.orEmpty().split("/")
        val kind = path[0]
        // A search result's path holds what was searched for, not a list.
        val list = path.getOrNull(1)?.takeUnless { kind == MusicService.SONG || kind == MusicService.SEARCH }
        val song = if (kind == MusicService.SONG) path.getOrNull(1) else path.getOrNull(2)
        val shuffle = song == MusicService.SHUFFLE_ACTION
        return AppLog.starts.request(
            caller.kind,
            kind,
            list = list,
            song = song?.takeUnless { it.isEmpty() || shuffle },
            shuffle = shuffle,
            caller = caller.packageName,
        )
    }

    private fun logStartFailure(sid: Int?, error: Throwable) {
        when (error) {
            // MusicService is playing it, and its log lines carry on from here.
            is HandledByService -> Unit
            is NothingToPlay -> AppLog.starts.end(sid, "nothing_found")
            else -> AppLog.starts.threw(sid, error)
        }
    }

    /** What a voice request was taken for. One that turns out to hold nothing is followed by the next try. */
    private fun logVoiceMatch(matched: String, name: String?, how: String? = null) {
        AppLog.event("voice.match", "sid" to AppLog.starts.currentId(), "as" to matched, "name" to name, "how" to how)
    }

    private suspend fun noteBrowseError(error: Throwable) {
        currentCoroutineContext()[BrowseNote]?.error = error.javaClass.simpleName
    }

    /** Logs a browse screen or search once it is answered: how many items, how long, and any error hidden in it. */
    private fun ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>.logged(
        event: String,
        session: MediaSession,
        browser: MediaSession.ControllerInfo,
        note: BrowseNote,
        page: Int,
        vararg asked: Pair<String, Any?>,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (!AppLog.enabled) return this
        val caller = callerOf(session, browser)
        val from = SystemClock.elapsedRealtime()
        addListener(
            {
                val answer = runCatching { get() }
                val items = answer.getOrNull()?.value?.size ?: 0
                val error = note.error ?: answer.exceptionOrNull()?.let { (it.cause ?: it).javaClass.simpleName }
                AppLog.event(
                    event,
                    *asked,
                    "from" to caller.kind,
                    "caller" to caller.packageName,
                    "page" to page,
                    "items" to items,
                    "local" to note.local,
                    "online" to note.online,
                    "ms" to SystemClock.elapsedRealtime() - from,
                    "result" to if (error != null) "error" else if (items == 0) "empty" else "ok",
                    "error" to error,
                    "net" to AppLog.network(),
                )
            },
            MoreExecutors.directExecutor(),
        )
        return this
    }

    override fun onDisconnected(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ) {
        if (AppLog.enabled) {
            val caller = callerOf(session, controller)
            AppLog.event("controller.disconnected", "from" to caller.kind, "caller" to caller.packageName)
        }
        super.onDisconnected(session, controller)
    }

    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        intent: Intent,
    ): Boolean {
        if (AppLog.enabled) {
            val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            if (key != null && key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                val caller = callerOf(session, controllerInfo)
                AppLog.event(
                    "media_button",
                    "from" to caller.kind,
                    "caller" to caller.packageName,
                    "key" to KeyEvent.keyCodeToString(key.keyCode).removePrefix("KEYCODE_").lowercase(),
                    "car" to AppLog.car,
                )
            }
        }
        return super.onMediaButtonEvent(session, controllerInfo, intent)
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onPlayerCommandRequest(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        playerCommand: Int,
    ): Int {
        if (AppLog.enabled) {
            controlAction(playerCommand)?.let {
                AppLog.controls.pressed(callerOf(session, controller), it, PlayerMoment.of(session.player), AppLog.car)
            }
        }
        // One command for both play and pause: a pause that comes while paused still reaches the player, which ends it.
        if (playerCommand == Player.COMMAND_PLAY_PAUSE && !session.player.playWhenReady && callerOf(session, controller).isCar) {
            carAsksToPlay(null)
        }
        return super.onPlayerCommandRequest(session, controller, playerCommand)
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val connectionResult = super.onConnect(session, controller)
        if (AppLog.enabled) {
            val caller = callerOf(session, controller)
            AppLog.event(
                "controller.connected",
                "from" to caller.kind,
                "caller" to caller.packageName,
                "car" to AppLog.car,
                "app_age_ms" to AppLog.appAgeMs(),
            )
        }
        return MediaSession.ConnectionResult.accept(
            connectionResult.availableSessionCommands
                .buildUpon()
                .add(MediaSessionConstants.CommandToggleLike)
                .add(MediaSessionConstants.CommandToggleStartRadio)
                .add(MediaSessionConstants.CommandToggleLibrary)
                .add(MediaSessionConstants.CommandToggleShuffle)
                .add(MediaSessionConstants.CommandToggleRepeatMode)
                .add(MediaSessionConstants.CommandAddToTargetPlaylist)
                .build(),
            connectionResult.availablePlayerCommands,
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val action =
            when (customCommand.customAction) {
                MediaSessionConstants.ACTION_TOGGLE_LIKE -> "like"
                MediaSessionConstants.ACTION_TOGGLE_START_RADIO -> "start_radio"
                MediaSessionConstants.ACTION_TOGGLE_LIBRARY -> "library"
                MediaSessionConstants.ACTION_TOGGLE_SHUFFLE -> "shuffle"
                MediaSessionConstants.ACTION_TOGGLE_REPEAT_MODE -> "repeat"
                MediaSessionConstants.ACTION_ADD_TO_TARGET_PLAYLIST -> "add_to_playlist"
                else -> customCommand.customAction
            }
        if (AppLog.enabled) {
            AppLog.controls.pressed(callerOf(session, controller), action, PlayerMoment.of(session.player), AppLog.car)
        }
        when (customCommand.customAction) {
            MediaSessionConstants.ACTION_TOGGLE_LIKE -> toggleLike()
            MediaSessionConstants.ACTION_TOGGLE_START_RADIO -> toggleStartRadio()
            MediaSessionConstants.ACTION_TOGGLE_LIBRARY -> toggleLibrary()
            MediaSessionConstants.ACTION_TOGGLE_SHUFFLE -> session.player.shuffleModeEnabled =
                !session.player.shuffleModeEnabled

            MediaSessionConstants.ACTION_TOGGLE_REPEAT_MODE -> session.player.toggleRepeatMode()
            MediaSessionConstants.ACTION_ADD_TO_TARGET_PLAYLIST -> addToTargetPlaylist()
        }
        // Shuffle and repeat show in the player, which ends those.
        if (action != "shuffle" && action != "repeat") AppLog.controls.done()
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    /**
     * FletchTunes: "play" from the car, a headset or the system media controls with nothing
     * loaded resumes the last QueueBoard queue. MusicService.onCreate() already restores that
     * queue (with its saved shuffle order) on its own, so this waits for that rather than
     * setting the songs again, which would lose the shuffle order. Once the player has songs,
     * the future fails on purpose: Media3 then just presses play on what is there.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        val sid =
            if (isForPlayback && AppLog.enabled) {
                val caller = callerOf(mediaSession, controller)
                AppLog.starts.request(caller.kind, "resume", caller = caller.packageName)
            } else {
                null
            }
        if (isForPlayback && callerOf(mediaSession, controller).isCar) carAsksToPlay(sid)
        return scope.future(AppLog.starts.carry(sid)) {
            val player = service.player
            awaitPlayerItems(RESTORE_WAIT_MS)
            if (player.mediaItemCount > 0) {
                if (isForPlayback) {
                    logPlayingOn()
                    throw HandledByService()
                }
                return@future MediaItemsWithStartPosition(
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it) },
                    player.currentMediaItemIndex,
                    player.currentPosition,
                )
            }
            val (queue, songs) =
                queueBoard.mostRecentQueue()?.takeIf { it.second.isNotEmpty() }
                    ?: run {
                        AppLog.starts.end(sid, "nothing_found")
                        return@future MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                    }
            val startIndex = queue.currentIndex.coerceIn(0, songs.size - 1)
            if (!isForPlayback) {
                return@future MediaItemsWithStartPosition(songs.map { it.toMediaItem() }, startIndex, queue.positionMs)
            }
            resumeBoardQueue(queue.id)
            awaitPlayerItems(RESTORE_WAIT_MS)
            throw HandledByService()
        }
    }

    private suspend fun awaitPlayerItems(timeoutMs: Long) {
        withContext(Dispatchers.Main) {
            withTimeoutOrNull(timeoutMs) {
                while (service.player.mediaItemCount == 0) delay(100)
            }
        }
    }

    /** Plays a saved QueueBoard queue the way the Queues tab does: same row, saved song, position and shuffle order. */
    private suspend fun resumeBoardQueue(queueId: String): Boolean {
        val queue = queueBoard.queueFlow(queueId).first() ?: return false
        val songs = queueBoard.loadSongs(queueId)
        if (songs.isEmpty()) return false
        withContext(Dispatchers.Main) {
            if (queueBoard.activeQueueId.value == queueId && service.player.mediaItemCount > 0) {
                playOn()
            } else {
                service.playQueue(
                    ListQueue(
                        title = queue.title,
                        items = songs.map { it.toMediaItem() },
                        startIndex = queue.currentIndex.coerceIn(0, songs.size - 1),
                        position = queue.positionMs,
                        sourceKey = queue.sourceKey,
                    ),
                    resumeBoardQueueId = queue.id,
                )
            }
        }
        return true
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(
            LibraryResult.ofItem(
                MediaItem
                    .Builder()
                    .setMediaId(MusicService.ROOT)
                    .setMediaMetadata(
                        MediaMetadata
                            .Builder()
                            .setIsPlayable(false)
                            .setIsBrowsable(true)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build(),
                    ).build(),
                rootParams(params),
            ),
        )

    /** Car content style: playlists, artists and albums as a grid, songs and queues as a list. */
    private fun rootParams(params: MediaLibraryService.LibraryParams?): MediaLibraryService.LibraryParams {
        val extras = Bundle(params?.extras ?: Bundle.EMPTY).apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        }
        return MediaLibraryService.LibraryParams.Builder()
            .setOffline(params?.isOffline ?: false)
            .setRecent(params?.isRecent ?: false)
            .setSuggested(params?.isSuggested ?: false)
            .setExtras(extras)
            .build()
    }

    override fun onSubscribe(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> =
        Futures.immediateFuture(
            if (isBrowsableMediaId(parentId)) {
                LibraryResult.ofVoid(params)
            } else {
                LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, params)
            },
        )

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val note = BrowseNote()
        return scope.future<LibraryResult<ImmutableList<MediaItem>>>(Dispatchers.IO + note) {
            try {
                loadLocalChildren(parentId, page, pageSize)?.let { children ->
                    return@future LibraryResult.ofItemList(children, params)
                }

                val children = when (parentId) {
                    MusicService.ROOT -> {
                        val sectionsRaw = context.dataStore.get(AndroidAutoSectionsOrderKey, DefaultAndroidAutoSectionsRaw)
                        val showYoutubePlaylists = context.dataStore.get(AndroidAutoYouTubePlaylistsKey, false)
                        val rootItems = androidAutoRootSections(sectionsRaw)
                            .map { section ->
                                when (section) {
                                    AndroidAutoSection.QUEUES -> browsableMediaItem(
                                        AA_QUEUES,
                                        context.getString(R.string.queues),
                                        null,
                                        drawableUri(R.drawable.queue_music),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                                    )
                                    AndroidAutoSection.LIKED -> browsableMediaItem(
                                        "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                                        context.getString(R.string.liked_songs),
                                        null,
                                        drawableUri(R.drawable.favorite),
                                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                    )
                                   AndroidAutoSection.SONGS -> browsableMediaItem(
                                        MusicService.SONG,
                                        context.getString(R.string.songs),
                                        null,
                                        drawableUri(R.drawable.music_note),
                                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                    )
                                    AndroidAutoSection.ARTISTS -> browsableMediaItem(
                                        MusicService.ARTIST,
                                        context.getString(R.string.artists),
                                        null,
                                        drawableUri(R.drawable.artist),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
                                    )
                                    AndroidAutoSection.ALBUMS -> browsableMediaItem(
                                        MusicService.ALBUM,
                                        context.getString(R.string.albums),
                                        null,
                                        drawableUri(R.drawable.album),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                                    )
                                    AndroidAutoSection.PLAYLISTS -> browsableMediaItem(
                                        MusicService.PLAYLIST,
                                        context.getString(R.string.playlists),
                                        null,
                                        drawableUri(R.drawable.playlist_play),
                                        MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                    )
                                }
                            }
                        if (showYoutubePlaylists) {
                            rootItems + browsableMediaItem(
                                MusicService.YOUTUBE_PLAYLIST,
                                context.getString(R.string.mixes),
                                null,
                                drawableUri(R.drawable.explore_outlined),
                                MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                            )
                        } else {
                            rootItems
                        }
                    }
                    MusicService.YOUTUBE_PLAYLIST -> {
                        if (!context.dataStore.get(AndroidAutoYouTubePlaylistsKey, false)) {
                            emptyList()
                        } else {
                            try {
                                val allSections = mutableListOf<com.metrolist.innertube.pages.HomePage.Section>()
                                var continuation: String? = null
                                val maxPages = 4

                                for (page in 0 until maxPages) {
                                    val result = YouTube.home(continuation)
                                        .onFailure {
                                            reportException(it)
                                            noteBrowseError(it)
                                        }
                                        .getOrNull() ?: break
                                    allSections.addAll(result.sections)
                                    continuation = result.continuation
                                    if (continuation == null) break
                                }

                                // Drop playlists already saved to the local library,
                                // which are exposed under MusicService.PLAYLIST.
                                val savedBrowseIds = database.bookmarkedPlaylistBrowseIds().toSet()

                                val playlists = allSections
                                    .flatMap { it.items }
                                    .filterIsInstance<PlaylistItem>()
                                    .filterNot { it.id in savedBrowseIds }
                                    .distinctBy { it.id }

                                playlists.map { playlist ->
                                    browsableMediaItem(
                                        "${MusicService.YOUTUBE_PLAYLIST}/${playlist.id}",
                                        playlist.title,
                                        playlist.author?.name,
                                        playlist.thumbnail?.toUri(),
                                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                    )
                                }
                            } catch (e: Exception) {
                                reportException(e)
                                noteBrowseError(e)
                                emptyList()
                            }
                        }
                    }

                    AA_NEW_EPISODES -> newEpisodesChildren()

                    AA_QUEUES -> listOfNotNull(myMusicItem()) + queuesWithArtwork().map { (queue, artwork) ->
                        MediaItem.Builder()
                            .setMediaId("$AA_QUEUES/${queue.id}")
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(queue.title)
                                    .setSubtitle(
                                        context.resources.getQuantityString(R.plurals.n_song, queue.songCount, queue.songCount),
                                    )
                                    .setArtworkUri(artwork ?: drawableUri(R.drawable.queue_music))
                                    .setIsPlayable(true)
                                    .setIsBrowsable(false)
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                    .build(),
                            ).build()
                    }

                    AA_DISCOVER_MIX ->
                        DiscoverMix.playlistId(context)
                            ?.let { youtubePlaylistChildren("${MusicService.YOUTUBE_PLAYLIST}/$it", it) }
                            ?: emptyList()

                    // Nothing stands in for this one, so an empty folder says why it is empty.
                    AA_NEW_RELEASE_MIX ->
                        when (val found = NewReleaseMix.lookup(context)) {
                            is AccountMix.Lookup.Found ->
                                youtubePlaylistChildren("${MusicService.YOUTUBE_PLAYLIST}/${found.playlistId}", found.playlistId)
                            AccountMix.Lookup.NotOffered -> listOf(newReleaseMixMessage(NewReleaseMix.notOffered))
                            AccountMix.Lookup.Unreachable -> listOf(newReleaseMixMessage(R.string.account_mix_unreachable))
                        }

                    // FletchTunes Discover group (row 236): one playable item per genre or mood
                    // row, so a single tap resolves its playlist and plays it from the top as
                    // its own queue (resolveMediaItems, AA_DISCOVER). Shuffle is the player's
                    // Shuffle button, as for any queue. "discover/<row>" is still browsable
                    // below for a car that cached the old folder.
                    AA_DISCOVER -> DiscoverGenres.ROWS.map { row ->
                        MediaItem.Builder()
                            .setMediaId(discoverRowMediaId(row.id))
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(row.title)
                                    .setSubtitle(context.getString(R.string.discover_group))
                                    .setArtworkUri(drawableUri(R.drawable.explore_outlined))
                                    .setIsPlayable(true)
                                    .setIsBrowsable(false)
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                                    .build(),
                            ).build()
                    }

                    else ->
                        when {
                            parentId.startsWith("${MusicService.YOUTUBE_PLAYLIST}/") ->
                                youtubePlaylistChildren(parentId, parentId.removePrefix("${MusicService.YOUTUBE_PLAYLIST}/"))

                            parentId.startsWith("$AA_DISCOVER/") ->
                                DiscoverGenres.playlistId(parentId.removePrefix("$AA_DISCOVER/"))
                                    ?.let { youtubePlaylistChildren("${MusicService.YOUTUBE_PLAYLIST}/$it", it) }
                                    ?: emptyList()

                            else -> emptyList()
                        }
                }
                LibraryResult.ofItemList(children.paginate(page, pageSize), params)
            } catch (e: Exception) {
                reportException(e)
                noteBrowseError(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }.logged(
            "browse.screen",
            session,
            browser,
            note,
            page,
            "screen" to parentId.substringBefore('/'),
            "id" to parentId.substringAfter('/', "").ifEmpty { null },
        )
    }

    private suspend fun youtubePlaylistChildren(parentId: String, playlistId: String): List<MediaItem> =
        try {
            val songs = YouTube.playlist(playlistId).onFailure { noteBrowseError(it) }.getOrNull()?.songs
                ?.take(100)
                ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                ?: emptyList()

            // Add shuffle item at the top
            listOf(
                MediaItem.Builder()
                    .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(context.getString(R.string.shuffle))
                            .setArtworkUri(drawableUri(R.drawable.shuffle))
                            .setIsPlayable(true)
                            .setIsBrowsable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .build()
                    ).build()
            ) + songs.map { songItem ->
                MediaItem.Builder()
                    .setMediaId("$parentId/${songItem.id}")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(songItem.title)
                            .setExtras(Bundle().apply {
                                if (songItem.explicit) putLong(EXTRAS_KEY_IS_EXPLICIT, EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                            })
                            .setSubtitle(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                ArtistNameAliases.resolve(it.id, it.name)
                            })
                            .setArtist(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                ArtistNameAliases.resolve(it.id, it.name)
                            })
                            .setArtworkUri(songItem.thumbnail.toUri())
                            .setIsPlayable(true)
                            .setIsBrowsable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .build()
                    )
                    .build()
            }
        } catch (e: Exception) {
            reportException(e)
            noteBrowseError(e)
            emptyList()
        }

    private suspend fun loadLocalChildren(
        parentId: String,
        page: Int,
        pageSize: Int,
    ): List<MediaItem>? {
        val request = androidAutoPageRequest(page, pageSize)
        return when {
            parentId == MusicService.ARTIST ->
                database.artistsByCreateDateAsc(request.limit, request.offset).map { artist ->
                    browsableMediaItem(
                        "${MusicService.ARTIST}/${artist.id}",
                        ArtistNameAliases.resolve(artist.id, artist.artist.name),
                        context.resources.getQuantityString(
                            R.plurals.n_song,
                            artist.songCount,
                            artist.songCount,
                        ),
                        artist.artist.thumbnailUrl?.toUri(),
                        MediaMetadata.MEDIA_TYPE_ARTIST,
                    )
                }

            parentId == MusicService.ALBUM ->
                database.albumsByCreateDateAsc(request.limit, request.offset).map { album ->
                    browsableMediaItem(
                        "${MusicService.ALBUM}/${album.id}",
                        album.album.title,
                        album.artists.joinToString {
                            ArtistNameAliases.resolve(it.id, it.name)
                        },
                        album.album.thumbnailUrl?.toUri(),
                        MediaMetadata.MEDIA_TYPE_ALBUM,
                    )
                }

            parentId == MusicService.PLAYLIST ->
                loadPlaylistContainers(request)

            parentId == MusicService.SONG ->
                database.songsByCreateDateAsc(request.limit, request.offset)
                    .map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.ARTIST}/") ->
                database.artistSongsByCreateDateAsc(
                    parentId.removePrefix("${MusicService.ARTIST}/"),
                    request.limit,
                    request.offset,
                ).map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.ALBUM}/") ->
                database.albumSongs(
                    parentId.removePrefix("${MusicService.ALBUM}/"),
                    request.limit,
                    request.offset,
                ).map { it.toMediaItem(parentId) }

            parentId.startsWith("${MusicService.PLAYLIST}/") ->
                loadPlaylistChildren(parentId, request)

            else -> null
        }
    }

    /**
     * My music, then the library's playlists by name, each playing with one tap (row 81), then the
     * Discover group, New Episodes, Discover Mix, New Release Mix, Liked songs and Downloaded songs, which open.
     */
    private suspend fun loadPlaylistContainers(request: AndroidAutoPageRequest): List<MediaItem> {
        val likedSongCount = database.likedSongsCount().first()
        val downloadedSongCount = downloadUtil.downloads.value.size
        val playlists = database.playlists(PlaylistSortType.NAME, descending = false).first().map { playlist ->
            playableListItem(
                playlistMediaId(playlist.id),
                playlist.playlist.name,
                context.resources.getQuantityString(R.plurals.n_song, playlist.songCount, playlist.songCount),
                playlist.thumbnails.firstOrNull()?.toUri(),
            )
        }
        val builtInItems = listOf(
            browsableMediaItem(
                AA_DISCOVER,
                context.getString(R.string.discover_group),
                context.getString(R.string.discover_group_count, DiscoverGenres.ROWS.size),
                drawableUri(R.drawable.explore_outlined),
                MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            ),
            browsableMediaItem(
                AA_NEW_EPISODES,
                context.getString(R.string.new_episodes),
                null,
                drawableUri(R.drawable.podcast_feed),
                MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS,
            ),
            browsableMediaItem(
                AA_DISCOVER_MIX,
                context.getString(R.string.discover_mix),
                null,
                drawableUri(R.drawable.explore_outlined),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            browsableMediaItem(
                AA_NEW_RELEASE_MIX,
                context.getString(R.string.new_release_mix),
                null,
                drawableUri(R.drawable.explore_outlined),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            browsableMediaItem(
                "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                context.getString(R.string.liked_songs),
                context.resources.getQuantityString(R.plurals.n_song, likedSongCount, likedSongCount),
                drawableUri(R.drawable.favorite),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            browsableMediaItem(
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                context.getString(R.string.downloaded_songs),
                context.resources.getQuantityString(
                    R.plurals.n_song,
                    downloadedSongCount,
                    downloadedSongCount,
                ),
                drawableUri(R.drawable.download),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
        )
        return (listOfNotNull(myMusicItem()) + playlists + builtInItems).drop(request.offset).take(request.limit)
    }

    /** The queues for the car's list, each with its current song's artwork, all looked up together. */
    private suspend fun queuesWithArtwork(): List<Pair<QueueEntity, Uri?>> {
        val queues = queueBoard.activeQueues.first()
        val artwork =
            queues.mapNotNull { it.currentSongId }.distinct()
                .chunked(MAX_ANDROID_AUTO_PAGE_SIZE)
                .flatMap { database.songThumbnails(it) }
                .associate { it.id to it.thumbnailUrl }
        return queues.map { it to artwork[it.currentSongId]?.toUri() }
    }

    /** New Episodes, each playing with one tap in the Podcasts queue. An empty list says why. */
    private suspend fun newEpisodesChildren(): List<MediaItem> {
        val episodes =
            newEpisodes.list(
                hideVideos = context.dataStore.get(HideVideoSongsKey, false),
                hidePlayed = context.dataStore.get(HidePlayedEpisodesKey, true),
                loadedId = queueBoard.loadedSongId,
            ).getOrElse {
                noteBrowseError(it)
                return listOf(newEpisodesMessage(R.string.account_mix_unreachable))
            }
        if (episodes.isEmpty()) return listOf(newEpisodesMessage(R.string.no_new_episodes))
        return episodes.map { episode ->
            val show = episode.artists.firstOrNull()?.name ?: episode.album?.name
            MediaItem.Builder()
                .setMediaId("$AA_NEW_EPISODES/${episode.id}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(episode.title)
                        .setSubtitle(show)
                        .setArtist(show)
                        .setArtworkUri(episode.thumbnail.toUri())
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                        .build(),
                ).build()
        }
    }

    private fun newEpisodesMessage(text: Int) =
        browsableMediaItem(AA_NEW_EPISODES_MESSAGE, context.getString(text), null, drawableUri(R.drawable.info))

    private fun newReleaseMixMessage(text: Int) =
        browsableMediaItem("$AA_NEW_RELEASE_MIX/message", context.getString(text), null, drawableUri(R.drawable.info))

    /** The playlist behind My music, or null if there is none (then the car does not show the item). */
    private suspend fun myMusicPlaylist(): Playlist? =
        MyMusic.choose(
            database.playlists(PlaylistSortType.NAME, descending = false).first(),
            context.dataStore.get(AndroidAutoMyMusicPlaylistKey),
            { it.id },
            { it.playlist.name },
        )

    private suspend fun myMusicItem(): MediaItem? =
        myMusicPlaylist()?.let { playlist ->
            playableListItem(
                MyMusic.MEDIA_ID,
                context.getString(R.string.my_music),
                playlist.playlist.name,
                playlist.thumbnails.firstOrNull()?.toUri() ?: drawableUri(R.drawable.queue_music),
            )
        }

    /**
     * Plays My music: on in its playlist's queue where it was ([shuffle] only if asked for), or as
     * a new shuffled queue. With no such playlist, what is loaded plays on.
     */
    private suspend fun playMyMusic(shuffle: Boolean = false): MediaItemsWithStartPosition {
        val playlist = myMusicPlaylist()?.playlist
        if (playlist == null) {
            withContext(Dispatchers.Main) { playLoaded() }
            throw HandledByService()
        }
        val link = PlaylistLink.of(playlist)
        // The playlist's songs are only loaded if it has no queue to go on in. A library playlist's
        // queue is found without them.
        carryOnPlaylist(link, ListQueue(title = link.title, items = emptyList(), sourceKey = link.key), shuffle)
        val items = database.playlistSongs(playlist.id).first().map { it.song.toMediaItem() }
        val queue = ListQueue(title = link.title, items = items, sourceKey = link.key)
        return sessionQueue(queue, items, items.indices.randomOrNull() ?: 0, C.TIME_UNSET, shuffle = true)
    }

    private suspend fun loadPlaylistChildren(
        parentId: String,
        request: AndroidAutoPageRequest,
    ): List<MediaItem> {
        val playlistId = parentId.removePrefix("${MusicService.PLAYLIST}/")
        val includeShuffle = request.offset == 0 && request.limit > 0
        val songRequest = request.afterLeadingItems(1)
        val songs = when {
            songRequest.limit == 0 -> emptyList()
            playlistId == PlaylistEntity.LIKED_PLAYLIST_ID ->
                database.likedSongsByCreateDateDesc(songRequest.limit, songRequest.offset)

            playlistId == PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                val downloads = downloadUtil.downloads.value
                val completedSongIds = downloads.entries
                    .asSequence()
                    .filter { it.value.state == Download.STATE_COMPLETED }
                    .sortedBy { it.value.updateTimeMs }
                    .map { it.key }
                    .toList()
                val existingSongIds = completedSongIds
                    .chunked(MAX_ANDROID_AUTO_PAGE_SIZE)
                    .flatMapTo(mutableSetOf()) { database.existingSongIds(it) }
                val songIds = completedSongIds.asSequence()
                    .filter(existingSongIds::contains)
                    .drop(songRequest.offset)
                    .take(songRequest.limit)
                    .toList()
                val songsById = database.getSongsByIds(songIds).associateBy { it.id }
                songIds.mapNotNull(songsById::get)
            }

            else ->
                database.playlistSongs(playlistId, songRequest.limit, songRequest.offset)
                    .map { it.song }
        }

        return buildList {
            if (includeShuffle) {
                add(
                    MediaItem.Builder()
                        .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(context.getString(R.string.shuffle))
                                .setArtworkUri(drawableUri(R.drawable.shuffle))
                                .setIsPlayable(true)
                                .setIsBrowsable(false)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                .build()
                        ).build()
                )
            }
            addAll(songs.map { it.toMediaItem(parentId) })
        }
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        scope.future(Dispatchers.IO) {
            try {
                database.song(mediaId).first()?.toMediaItem()?.let {
                    LibraryResult.ofItem(it, null)
                } ?: LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, 1, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val note = BrowseNote()
        return scope.future<LibraryResult<ImmutableList<MediaItem>>>(Dispatchers.IO + note) {
            if (query.isEmpty()) {
                return@future LibraryResult.ofItemList(emptyList(), params)
            }

            try {
                val searchResults = mutableListOf<MediaItem>()
                val limit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)

                val allLocalSongs = database.searchSongsExtended(query, limit).first()
                note.local = allLocalSongs.size
                allLocalSongs.forEach { song ->
                    searchResults.add(song.toMediaItem(
                        path = "${MusicService.SEARCH}/$query",
                        isPlayable = true,
                        isBrowsable = false,
                    ))
                }

                try {
                    val onlineResults = YouTube.search(query, YouTube.SearchFilter.FILTER_SONG)
                        .onFailure { noteBrowseError(it) }
                        .getOrNull()
                        ?.items
                        ?.filterIsInstance<SongItem>()
                        ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                        ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                        ?.filter { onlineSong ->
                            !allLocalSongs.any { localSong ->
                                localSong.id == onlineSong.id ||
                                (localSong.song.title.equals(onlineSong.title, ignoreCase = true) &&
                                 localSong.artists.any { artist ->
                                     onlineSong.artists.any {
                                         it.name.equals(artist.name, ignoreCase = true)
                                     }
                                 })
                            }
                        } ?: emptyList()

                    note.online = onlineResults.size
                    onlineResults.forEach { songItem ->
                        try {
                            database.query { insert(songItem.toMediaMetadata()) }
                        } catch (e: Exception) {
                        }
                        
                        searchResults.add(
                            MediaItem.Builder()
                                .setMediaId("${MusicService.SEARCH}/$query/${songItem.id}")
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(songItem.title)
                                        .setExtras(Bundle().apply {
                                            if (songItem.explicit) putLong(EXTRAS_KEY_IS_EXPLICIT, EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                                        })
                                        .setSubtitle(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                            ArtistNameAliases.resolve(it.id, it.name)
                                        })
                                        .setArtist(songItem.artists.joinToArtistString(getArtistSeparator(context)) {
                                            ArtistNameAliases.resolve(it.id, it.name)
                                        })
                                        .setArtworkUri(songItem.thumbnail.toUri())
                                        .setIsPlayable(true)
                                        .setIsBrowsable(false)
                                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                                        .build()
                                )
                                .build()
                        )
                    }
                } catch (e: Exception) {
                    reportException(e)
                    noteBrowseError(e)
                }

                LibraryResult.ofItemList(searchResults, params)

            } catch (e: Exception) {
                reportException(e)
                noteBrowseError(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }.logged("browse.search", session, browser, note, page, "query" to query)
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        val sid = logStart(mediaSession, controller, mediaItems)
        if (callerOf(mediaSession, controller).isCar) carAsksToPlay(sid)
        return scope.future(Dispatchers.IO + AppLog.starts.carry(sid)) {
            try {
                resolveMediaItems(mediaItems, startIndex, startPositionMs).also {
                    // Media3 would put an empty list in the player, wiping what is loaded (row 81).
                    if (it.mediaItems.isEmpty() && mediaItems.isNotEmpty()) throw NothingToPlay()
                    logSongsFound(sid, it)
                }
            } catch (e: Exception) {
                logStartFailure(sid, e)
                throw e
            }
        }
    }

    /** The songs are found and go to the player next. */
    private fun logSongsFound(sid: Int?, songs: MediaItemsWithStartPosition) {
        AppLog.starts.queueLoaded(sid, songs.mediaItems.size)
        AppLog.starts.ready(sid, songs.mediaItems.getOrNull(songs.startIndex.coerceAtLeast(0))?.mediaId)
    }

    /**
     * FletchTunes: the phone's MEDIA_PLAY_FROM_SEARCH intent (MainActivity) goes through the same
     * voice path as Android Auto and Assistant. A blank query ("play some music") resumes the
     * last queue.
     */
    fun playFromVoiceSearch(query: String, extras: Map<String, String?>) {
        val sid = AppLog.starts.request("voice_on_phone", "voice")
        scope.launch(AppLog.starts.carry(sid)) {
            try {
                playFromVoiceSearchNow(query, extras)
            } finally {
                // MainActivity promoted the service for this request; a request that played
                // nothing must not leave it in the foreground.
                service.releaseVoiceForegroundIfIdle()
            }
        }
    }

    private suspend fun playFromVoiceSearchNow(query: String, extras: Map<String, String?>) {
        run {
            if (query.isBlank()) {
                playLoaded()
                return
            }
            val request = MediaItem.Builder()
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setSearchQuery(query)
                        .setExtras(Bundle().apply { extras.forEach { (key, value) -> putString(key, value) } })
                        .build(),
                ).build()
            val result =
                try {
                    withContext(Dispatchers.IO) { resolveMediaItems(listOf(request), 0, C.TIME_UNSET) }
                } catch (_: HandledByService) {
                    return
                } catch (e: Exception) {
                    reportException(e)
                    AppLog.starts.threw(AppLog.starts.currentId(), e)
                    return
                }
            if (result.mediaItems.isEmpty()) {
                AppLog.starts.end(AppLog.starts.currentId(), "nothing_found")
                return
            }
            logSongsFound(AppLog.starts.currentId(), result)
            service.player.setMediaItems(result.mediaItems, result.startIndex, result.startPositionMs)
            service.player.prepare()
            service.player.play()
        }
    }

    private suspend fun resolveMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): MediaItemsWithStartPosition {
            val defaultResult = MediaItemsWithStartPosition(emptyList(), startIndex, startPositionMs)
            val voiceQuery = mediaItems.firstOrNull()?.voiceQuery()
            val voiceExtras = mediaItems.firstOrNull()?.requestMetadata?.extras?.let { bundle ->
                bundle.keySet().associateWith { key -> bundle.getString(key) }
            }.orEmpty()

            val path = if (voiceQuery != null) {
                listOf(MusicService.SEARCH, voiceQuery, "")
            } else {
                mediaItems.firstOrNull()?.mediaId?.split("/")
            } ?: return defaultResult

            return when (path.firstOrNull()) {
                MyMusic.MEDIA_ID -> playMyMusic()

                AA_QUEUES -> {
                    val queueId = path.getOrNull(1) ?: return defaultResult
                    if (!resumeBoardQueue(queueId)) return defaultResult
                    throw HandledByService()
                }

                AA_NEW_EPISODES -> {
                    val episode = path.getOrNull(1)?.let { newEpisodes.find(it) } ?: return defaultResult
                    playInPodcastQueue(episode.toMediaMetadata().copy(isEpisode = true))
                }

                // FletchTunes: a song picked from the library or an artist's songs plays in the
                // "Single songs" queue; the songs after it go to Autoplay.
                MusicService.SONG -> {
                    val songId = path.getOrNull(1) ?: return defaultResult
                    val allSongs = database.songsByCreateDateAsc().first().map { it.toMediaItem() }
                    playTappedEpisode(allSongs, allSongs.indexOfFirst { it.mediaId == songId })
                    val index = allSongs.indexOfFirst { it.mediaId == songId }.takeIf { it != -1 } ?: 0
                    playSongOnly(allSongs, index)
                    defaultResult
                }

                // FletchTunes Discover row tapped in the car (row 236): resolve its playlist and
                // play it from the top in playlist order, as a new queue like a playlist start.
                AA_DISCOVER_PLAY -> {
                    val rowId = path.getOrNull(1) ?: return defaultResult
                    val start = DiscoverGenres.start(rowId) as? DiscoverStart.Ready ?: return defaultResult
                    val songs = start.songs
                        .filterExplicit(context.dataStore.get(HideExplicitKey, false))
                        .filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                        .map { it.toMediaItem() }
                    if (songs.isEmpty()) return defaultResult
                    PlaylistLink.online(start.playlistId, start.title)?.let {
                        carryOnPlaylist(it, ListQueue(title = start.title, items = songs))
                    }
                    sessionQueue(
                        ListQueue(title = start.title, items = songs, sourceKey = "yt_playlist:${start.playlistId}"),
                        songs,
                        0,
                        C.TIME_UNSET,
                    )
                }

                MusicService.ARTIST -> {
                    val songId = path.getOrNull(2) ?: return defaultResult
                    val artistId = path.getOrNull(1) ?: return defaultResult
                    val songs = database.artistSongsByCreateDateAsc(artistId).first().map { it.toMediaItem() }
                    playTappedEpisode(songs, songs.indexOfFirst { it.mediaId == songId })
                    val index = songs.indexOfFirst { it.mediaId == songId }.takeIf { it != -1 } ?: 0
                    playSongOnly(songs, index)
                    defaultResult
                }

                MusicService.ALBUM -> {
                    val songId = path.getOrNull(2) ?: return defaultResult
                    val albumId = path.getOrNull(1) ?: return defaultResult
                    val albumWithSongs = database.albumWithSongs(albumId).first() ?: return defaultResult
                    val songs = albumWithSongs.songs.map { it.toMediaItem() }
                    val link = PlaylistLink.of(albumWithSongs.album)
                    val queue = ListQueue(title = link.title, items = songs, sourceKey = link.key)
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        carryOnPlaylist(link, queue, shuffle = true)
                        if (songs.isEmpty()) return defaultResult
                        sessionQueue(queue, songs, songs.indices.random(), C.TIME_UNSET, shuffle = true)
                    } else {
                        val index = songs.indexOfFirst { it.mediaId == songId }
                        playTappedEpisode(songs, index)
                        // No song named (a voice request): on where the album's queue was.
                        carryOnPlaylist(link, queue, tapped = songs.getOrNull(index))
                        sessionQueue(queue, songs, index.coerceAtLeast(0), startPositionMs)
                    }
                }

                MusicService.PLAYLIST -> {
                    val songId = path.getOrNull(2) ?: return defaultResult
                    val playlistId = path.getOrNull(1) ?: return defaultResult
                    val songs = when (playlistId) {
                        PlaylistEntity.LIKED_PLAYLIST_ID -> database.likedSongs(SongSortType.CREATE_DATE, descending = true)
                        PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                            val downloads = downloadUtil.downloads.value
                            database
                                .allSongs()
                                .flowOn(Dispatchers.IO)
                                .map { songs ->
                                    songs.filter {
                                        downloads[it.id]?.state == Download.STATE_COMPLETED
                                    }
                                }.map { songs ->
                                    songs
                                        .map { it to downloads[it.id] }
                                        .sortedBy { it.second?.updateTimeMs ?: 0L }
                                        .map { it.first }
                                }
                        }
                        else -> database.playlistSongs(playlistId).map { list ->
                            list.map { it.song }
                        }
                    }.first()

                    val items = songs.map { it.toMediaItem() }
                    val link =
                        playlistQueues.linkFor(
                            playlistId,
                            when (playlistId) {
                                PlaylistEntity.LIKED_PLAYLIST_ID -> context.getString(R.string.liked)
                                PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> context.getString(R.string.offline)
                                else -> null
                            },
                        )
                    val queue = ListQueue(title = link.title, items = items, sourceKey = link.key)
                    // Check if this is a shuffle action (a request from another app can use it).
                    // FletchTunes: the songs stay in playlist order and shuffle is turned on with
                    // one fixed order, starting on a random song.
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        if (items.isEmpty()) return defaultResult
                        carryOnPlaylist(link, queue, shuffle = true)
                        sessionQueue(queue, items, items.indices.random(), C.TIME_UNSET, shuffle = true)
                    } else {
                        playTappedEpisode(items, songs.indexOfFirst { it.id == songId })
                        carryOnPlaylist(link, queue, tapped = items.firstOrNull { it.mediaId == songId })
                        sessionQueue(
                            queue,
                            items,
                            songs.indexOfFirst { it.id == songId }.takeIf { it != -1 } ?: 0,
                            startPositionMs,
                        )
                    }
                }

                MusicService.YOUTUBE_PLAYLIST -> {
                    val songId = path.getOrNull(2) ?: return defaultResult
                    val playlistId = path.getOrNull(1) ?: return defaultResult
                    val link = PlaylistLink.online(playlistId, null)
                    if (link != null && (songId.isEmpty() || songId == MusicService.SHUFFLE_ACTION)) {
                        carryOnPlaylist(link, ListQueue(items = emptyList()), shuffle = songId == MusicService.SHUFFLE_ACTION)
                    }

                    val page = try {
                        YouTube.playlist(playlistId).getOrNull()
                    } catch (e: Exception) {
                        reportException(e)
                        return defaultResult
                    }
                    val songs = page?.songs?.map { it.toMediaItem() }.orEmpty()

                    val queue = ListQueue(title = page?.playlist?.title, items = songs, sourceKey = link?.key ?: "yt_playlist:$playlistId")
                    // Check if this is a shuffle action
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        if (songs.isEmpty()) return defaultResult
                        sessionQueue(queue, songs, songs.indices.random(), C.TIME_UNSET, shuffle = true)
                    } else {
                        playTappedEpisode(songs, songs.indexOfFirst { it.mediaId.endsWith(songId) })
                        if (link != null && songId.isNotEmpty()) {
                            songs.firstOrNull { it.mediaId.endsWith(songId) }?.let { carryOnPlaylist(link, queue, tapped = it) }
                        }
                        sessionQueue(
                            queue,
                            songs,
                            songs.indexOfFirst { it.mediaId.endsWith(songId) }.takeIf { it != -1 } ?: 0,
                            C.TIME_UNSET,
                        )
                    }
                }

                MusicService.SEARCH -> {
                    val songId = path.getOrNull(2) ?: return defaultResult
                    val spokenQuery = path.getOrNull(1) ?: return defaultResult

                    val isVoiceSearch = songId.isBlank()
                    var searchQuery = spokenQuery

                    if (isVoiceSearch) {
                        // FletchTunes: a playlist, artist or album named by voice plays that
                        // collection; anything else is a song search.
                        val voice = VoiceQuery.parse(spokenQuery, voiceExtras)
                        AppLog.event(
                            "voice.heard",
                            "sid" to AppLog.starts.currentId(),
                            "query" to spokenQuery,
                            "taken_as" to voice.kind.name.lowercase(),
                            "name" to voice.name,
                            "shuffle" to voice.shuffle,
                        )
                        if (voice.kind == VoiceQuery.Kind.MY_MUSIC) {
                            logVoiceMatch("my_music", null)
                            return playMyMusic(voice.shuffle)
                        }
                        voiceCollection(voice, startPositionMs)?.let { return it }
                        // A show or an episode plays in the Podcasts queue (returns only if none was found).
                        voicePodcast(voice)
                        searchQuery = voice.name.ifBlank { spokenQuery }
                        if (searchQuery.isBlank()) return defaultResult
                    }

                    val searchResults = mutableListOf<Song>()
                    val limit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)

                    val allLocalSongs = database.searchSongsExtended(searchQuery, limit).first()
                    searchResults.addAll(allLocalSongs)
                    if (!isVoiceSearch && songId.isNotBlank() && searchResults.indexOfFirst { it.id == songId } == -1) {
                        database.song(songId).first()?.let { searchResults.add(it) }
                    }
                    
                    try {
                        val onlineResults = YouTube.search(searchQuery, YouTube.SearchFilter.FILTER_SONG)
                            .getOrNull()
                            ?.items
                            ?.filterIsInstance<SongItem>()
                            ?.filterExplicit(context.dataStore.get(HideExplicitKey, false))
                            ?.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))
                            ?.filter { onlineSong ->
                                !allLocalSongs.any { localSong ->
                                    localSong.id == onlineSong.id ||
                                    (localSong.song.title.equals(onlineSong.title, ignoreCase = true) &&
                                     localSong.artists.any { artist ->
                                         onlineSong.artists.any {
                                             it.name.equals(artist.name, ignoreCase = true)
                                         }
                                     })
                                }
                            } ?: emptyList()

                        onlineResults.forEach { songItem ->
                            try {
                                database.query { insert(songItem.toMediaMetadata()) }
                                database.song(songItem.id).first()?.let { newSong ->
                                    searchResults.add(newSong)
                                }
                            } catch (e: Exception) {
                            }
                        }
                    } catch (e: Exception) {
                        reportException(e)
                    }
                    
                    if (searchResults.isEmpty()) {
                        return defaultResult
                    }

                    val selectedSong =
                        if (isVoiceSearch) {    //Check if the voiceQuery is about a specific song
                            val snapshot: List<Song> =
                                synchronized(searchResults) { searchResults.toList() }
                            // FletchTunes: nothing in the results is a strong match, so play what
                            // YouTube ranks first (the online results follow the local ones).
                            VoiceSearchMatcher.findBest(searchQuery, snapshot)
                                ?.also { logVoiceMatch("song", it.song.title, "title") }
                                ?: run {
                                    // FletchTunes: no strong song match; an episode whose title
                                    // has every spoken word plays in the Podcasts queue.
                                    voiceEpisode(searchQuery, strict = true)?.let {
                                        logVoiceMatch("episode", it.title)
                                        playInPodcastQueue(it)
                                    }
                                    (snapshot.getOrNull(allLocalSongs.size) ?: snapshot.firstOrNull())
                                        ?.also { logVoiceMatch("song", it.song.title, "first_result") }
                                }
                        } else {
                            searchResults.firstOrNull { it.id == songId }
                        }

                    // FletchTunes (design question 5): an episode, from a car search result or a
                    // voice request, goes into the pinned Podcasts queue rather than its own queue.
                    selectedSong?.takeIf { it.song.isEpisode }?.let { playInPodcastQueue(it.toMediaMetadata()) }

                    // One song, by voice or picked from the car's search: the "Single songs" queue.
                    // Its radio goes to Autoplay, as for a song tapped in the app's search.
                    val song = selectedSong ?: return defaultResult
                    playSingle(
                        if (context.dataStore.get(AutoRadioQueueKey, true)) {
                            YouTubeQueue.radio(song.toMediaMetadata())
                        } else {
                            ListQueue(title = song.song.title, items = listOf(song.toMediaItem()), songOnly = true)
                        },
                    )
                }

                else -> defaultResult
            }
        }

    /**
     * FletchTunes: a voice request for a playlist ("play my running playlist"), an artist ("play
     * artist Y", or a library artist's exact name) or an album. Null when it names none of them,
     * so the caller falls back to a song search.
     */
    private suspend fun voiceCollection(voice: VoiceQuery, startPositionMs: Long): MediaItemsWithStartPosition? {
        if (voice.name.isBlank()) return null
        val kind = voice.kind
        val strict = kind == VoiceQuery.Kind.ANY
        val leaf = if (voice.shuffle) MusicService.SHUFFLE_ACTION else ""

        if (kind == VoiceQuery.Kind.PLAYLIST || kind == VoiceQuery.Kind.ANY) {
            val targets = mutableListOf<Pair<String, String>>()
            listOf("Liked songs", "Liked", "My likes", "Favourites", "Favorites", context.getString(R.string.liked_songs))
                .forEach { targets += it to "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}" }
            listOf("Downloads", "Downloaded", context.getString(R.string.downloaded_songs))
                .forEach { targets += it to "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}" }
            targets += context.getString(R.string.discover_mix) to AA_DISCOVER_MIX
            targets += context.getString(R.string.new_release_mix) to AA_NEW_RELEASE_MIX
            database.playlistsByCreateDateAsc().first().forEach {
                targets += it.playlist.name to "${MusicService.PLAYLIST}/${it.playlist.id}"
            }
            VoiceNameMatcher.bestIndex(voice.name, targets.map { it.first }, strict)?.let { index ->
                val target = targets[index].second
                logVoiceMatch("playlist", targets[index].first)
                val mix =
                    when (target) {
                        AA_DISCOVER_MIX -> DiscoverMix
                        AA_NEW_RELEASE_MIX -> NewReleaseMix
                        else -> null
                    }
                val mediaId =
                    if (mix != null) {
                        mix.playlistId(context)?.let { "${MusicService.YOUTUBE_PLAYLIST}/$it/$leaf" }
                    } else {
                        "$target/$leaf"
                    }
                if (mediaId != null) {
                    val result = resolveMediaItems(listOf(MediaItem.Builder().setMediaId(mediaId).build()), 0, startPositionMs)
                    if (result.mediaItems.isNotEmpty()) return result
                }
                // Not offered: a song search for its name would play something else.
                if (mix == NewReleaseMix) return MediaItemsWithStartPosition(emptyList(), 0, startPositionMs)
            }
        }

        if (kind == VoiceQuery.Kind.ARTIST || kind == VoiceQuery.Kind.ANY) {
            val artists = database.artistsByCreateDateAsc().first()
            val names = artists.map { ArtistNameAliases.resolve(it.id, it.artist.name) }
            VoiceNameMatcher.bestIndex(voice.name, names, strict)?.let { index ->
                val artist = artists[index]
                logVoiceMatch("artist", names[index])
                val items = database.artistSongsByCreateDateAsc(artist.id).first().map { it.toMediaItem() }
                if (items.isNotEmpty()) {
                    // An artist always plays shuffled; in creation order it would start on the same song every time.
                    return sessionQueue(
                        ListQueue(title = names[index], items = items, sourceKey = "artist:${artist.id}"),
                        items,
                        items.indices.random(),
                        C.TIME_UNSET,
                        shuffle = true,
                    )
                }
            }
        }

        if (kind == VoiceQuery.Kind.ALBUM) {
            val albums = database.searchAlbums(voice.name).first()
            VoiceNameMatcher.bestIndex(voice.name, albums.map { it.album.title }, strict = false)?.let { index ->
                logVoiceMatch("album", albums[index].album.title)
                val result = resolveMediaItems(
                    listOf(MediaItem.Builder().setMediaId("${MusicService.ALBUM}/${albums[index].id}/$leaf").build()),
                    0,
                    startPositionMs,
                )
                if (result.mediaItems.isNotEmpty()) return result
            }
        }
        return null
    }

    /**
     * FletchTunes: an episode started from the car or by voice
     * plays in the pinned Podcasts queue, by the in-app rules (jump to it if queued, else in at
     * the current episode's place). MusicService.playQueue() routes a one-episode list there;
     * the session is then told playback is handled, so it sets no songs of its own.
     */
    private suspend fun playInPodcastQueue(episode: com.metrolist.music.models.MediaMetadata): Nothing {
        playSingle(ListQueue(title = episode.title, items = listOf(episode.toMediaItem()), songOnly = true))
    }

    /**
     * Row 260: Play or Shuffle on a playlist or album from the car or by voice, or a tap on its song
     * [tapped], goes on in the playlist's queue, as in the app. Returns, doing nothing, if it has none.
     */
    private suspend fun carryOnPlaylist(link: PlaylistLink, queue: Queue, shuffle: Boolean = false, tapped: MediaItem? = null) {
        val resumed = withContext(Dispatchers.Main) { resumeLinked(link, queue, shuffle, tapped) }
        if (resumed) throw HandledByService()
    }

    /** A car tap on an episode in a list: the Podcasts queue. Returns, doing nothing, for music. */
    private suspend fun playTappedEpisode(items: List<MediaItem>, index: Int) {
        PodcastQueue.tappedEpisode(items, index) { it.metadata?.isEpisode == true }
            ?.metadata
            ?.let { playInPodcastQueue(it) }
    }

    /**
     * FletchTunes: a voice request for a show ("the Night Signal podcast", "the latest episode of
     * Night Signal") plays its newest unfinished episode; one for an episode ("episode <title>")
     * plays that episode; an open query that is exactly a subscribed show's name plays the show.
     * All in the Podcasts queue. Returns, doing nothing, when nothing podcast-shaped matched.
     */
    private suspend fun voicePodcast(voice: VoiceQuery) {
        if (voice.name.isBlank()) return
        when (voice.kind) {
            VoiceQuery.Kind.PODCAST -> {
                voiceShow(voice.name, strict = false)?.let { showId -> newestUnfinishedEpisode(showId)?.let { playVoiceEpisode("show", it) } }
                voiceEpisode(voice.name, strict = false)?.let { playVoiceEpisode("episode", it) }
            }
            VoiceQuery.Kind.EPISODE -> voiceEpisode(voice.name, strict = false)?.let { playVoiceEpisode("episode", it) }
            VoiceQuery.Kind.ANY ->
                voiceShow(voice.name, strict = true)?.let { showId -> newestUnfinishedEpisode(showId)?.let { playVoiceEpisode("show", it) } }
            else -> Unit
        }
    }

    private suspend fun playVoiceEpisode(matched: String, episode: com.metrolist.music.models.MediaMetadata) {
        logVoiceMatch(matched, episode.title)
        playInPodcastQueue(episode)
    }

    /** A show's browse id: a subscribed show by name, else (unless [strict]) YouTube's podcast search. */
    private suspend fun voiceShow(name: String, strict: Boolean): String? {
        val subscribed = database.subscribedPodcasts().first()
        VoiceNameMatcher.bestIndex(name, subscribed.map { it.title }, strict)?.let { return subscribed[it].id }
        if (strict) return null
        val shows = runCatching {
            YouTube.search(name, YouTube.SearchFilter.FILTER_PODCAST).getOrNull()?.items?.filterIsInstance<PodcastItem>()
        }.getOrNull().orEmpty()
        if (shows.isEmpty()) return null
        return shows[VoiceNameMatcher.bestIndex(name, shows.map { it.title }, strict = false) ?: 0].id
    }

    /** The show's newest episode not yet listened to (PodcastQueue.showEpisodeToPlay). */
    private suspend fun newestUnfinishedEpisode(showId: String): com.metrolist.music.models.MediaMetadata? {
        val episodes = runCatching { YouTube.podcast(showId).getOrNull()?.episodes }.getOrNull().orEmpty()
        if (episodes.isEmpty()) return null
        val local = database.episodePositions(episodes.map { it.id }).first()
        val progress = EpisodeProgress.merge(
            episodes.map { EpisodeProgress.Ref(it.id, it.playbackProgressPercent, it.duration) },
            local,
        )
        val id = PodcastQueue.showEpisodeToPlay(episodes.map { it.id }, progress) ?: return null
        return episodes.first { it.id == id }.toMediaMetadata()
    }

    /**
     * An episode by title: one already in the library first, then YouTube's episode search.
     * [strict] needs every spoken word in the title (used for open queries, so a song request
     * with no strong song match is not hijacked by a loosely similar episode).
     */
    private suspend fun voiceEpisode(name: String, strict: Boolean): com.metrolist.music.models.MediaMetadata? {
        if (name.isBlank()) return null
        val local = database.searchSongsExtended(name, 50).first().filter { it.song.isEpisode }
        VoiceNameMatcher.bestIndex(name, local.map { it.song.title }, strict)?.let { return local[it].toMediaMetadata() }
        val online = runCatching {
            YouTube.search(name, YouTube.SearchFilter.FILTER_EPISODE).getOrNull()?.items?.filterIsInstance<EpisodeItem>()
        }.getOrNull().orEmpty()
        if (online.isEmpty()) return null
        val index = VoiceNameMatcher.bestIndex(name, online.map { it.title }, strict) ?: if (strict) return null else 0
        return online[index].toMediaMetadata()
    }

    /**
     * FletchTunes: tells MusicService what the session is about to play (so it gets its own
     * QueueBoard queue, a fixed shuffle order when [shuffle] is set, and [suggestions] in
     * Autoplay), then returns the songs for the session to set.
     */
    private suspend fun sessionQueue(
        queue: Queue,
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        shuffle: Boolean = false,
        title: String? = (queue as? ListQueue)?.title,
        suggestions: List<MediaItem> = emptyList(),
    ): MediaSession.MediaItemsWithStartPosition {
        // With nothing to play, the queue that is loaded stays (see onSetMediaItems).
        if (items.isNotEmpty()) withContext(Dispatchers.Main) { prepareQueue(queue, title, items, shuffle, suggestions) }
        return MediaSession.MediaItemsWithStartPosition(items, startIndex, startPositionMs)
    }

    /** The song at [index] of a car list plays in "Single songs"; the songs after it go to Autoplay. */
    private suspend fun playSongOnly(songs: List<MediaItem>, index: Int) {
        if (index !in songs.indices) return
        playSingle(ListQueue(items = songs, startIndex = index, songOnly = true))
    }

    /** Hands a one-song start to MusicService, which puts an episode in the Podcasts queue. */
    private suspend fun playSingle(queue: Queue): Nothing {
        withContext(Dispatchers.Main) { playSingleSong(queue) }
        throw HandledByService()
    }

    private fun drawableUri(
        @DrawableRes id: Int,
    ) = Uri
        .Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.resources.getResourcePackageName(id))
        .appendPath(context.resources.getResourceTypeName(id))
        .appendPath(context.resources.getResourceEntryName(id))
        .build()

    /** A queue or playlist in the car that plays with one tap. */
    private fun playableListItem(id: String, title: String, subtitle: String?, artworkUri: Uri?) =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artworkUri)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .build(),
            ).build()

    private fun browsableMediaItem(
        id: String,
        title: String,
        subtitle: String?,
        iconUri: Uri?,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_MUSIC,
    ) = MediaItem
        .Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtist(subtitle)
                .setArtworkUri(iconUri)
                .setIsPlayable(false)
                .setIsBrowsable(true)
                .setMediaType(mediaType)
                .build(),
        ).build()

    private fun Song.toMediaItem(path: String, isPlayable: Boolean = true, isBrowsable: Boolean = false): MediaItem {
        return MediaItem
            .Builder()
            .setMediaId("$path/$id")
            .setMediaMetadata(
                 MediaMetadata
                     .Builder()
                     .setTitle(song.title)
                     .setExtras(Bundle().apply {
                         if (song.explicit) putLong(EXTRAS_KEY_IS_EXPLICIT, EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                     })
                     .setSubtitle(artists.joinToArtistString(getArtistSeparator(context)) {
                         ArtistNameAliases.resolve(it.id, it.name)
                     })
                     .setArtist(artists.joinToArtistString(getArtistSeparator(context)) {
                         ArtistNameAliases.resolve(it.id, it.name)
                     })
                     .setArtworkUri(song.thumbnailUrl?.toUri())
                    .setIsPlayable(isPlayable)
                    .setIsBrowsable(isBrowsable)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            ).build()
    }
}

/** FletchTunes browse-tree nodes, kept here rather than in MusicService. */
internal const val AA_QUEUES = "queues"
internal const val AA_DISCOVER_MIX = "discover_mix"
internal const val AA_NEW_RELEASE_MIX = "new_release_mix"
internal const val AA_DISCOVER = "discover"
internal const val AA_NEW_EPISODES = "new_episodes"
private const val AA_NEW_EPISODES_MESSAGE = "new_episodes_message"

/** A playable Discover row in the car: one tap plays its playlist (row 236). */
internal const val AA_DISCOVER_PLAY = "discover_play"

internal fun discoverRowMediaId(rowId: String) = "$AA_DISCOVER_PLAY/$rowId"

/** A playlist played with one tap: the empty song id means "from where its queue was" (row 260). */
internal fun playlistMediaId(playlistId: String) = "${MusicService.PLAYLIST}/$playlistId/"

/**
 * What a voice request says, "" for one that names nothing ("play some music" in the car has a
 * blank query and no media id), or null for anything that is not a voice request.
 */
internal fun MediaItem.voiceQuery(): String? {
    val query = requestMetadata.searchQuery?.takeIf { it.isNotBlank() }
    val namesNothing = mediaId.isEmpty() && localConfiguration == null && requestMetadata.mediaUri == null
    return query ?: if (namesNothing) "" else null
}

/** How long a "play" with nothing loaded waits for MusicService's own queue restore. */
private const val RESTORE_WAIT_MS = 3_000L

/**
 * Thrown from a session callback when MusicService has already started the playback itself
 * (a QueueBoard queue resumes through playQueue() to keep its row and shuffle order). Media3
 * then leaves the player alone: a failed onSetMediaItems is ignored for car/legacy controllers,
 * and a failed onPlaybackResumption just presses play.
 */
internal class HandledByService : Exception("Playback started by MusicService")

/** Thrown from onSetMediaItems when a request finds no songs, so that the player keeps what it has (row 81). */
internal class NothingToPlay : Exception("Nothing found to play")

/** The root sections the car shows, in order. Liked songs when every section is switched off. */
internal fun androidAutoRootSections(raw: String): List<AndroidAutoSection> =
    deserializeSections(raw)
        .filter { (_, enabled) -> enabled }
        .map { it.first }
        .ifEmpty { listOf(AndroidAutoSection.LIKED) }

internal fun isBrowsableMediaId(mediaId: String): Boolean =
    mediaId == MusicService.ROOT ||
        mediaId == AA_QUEUES ||
        mediaId == AA_NEW_EPISODES ||
        mediaId == AA_NEW_EPISODES_MESSAGE ||
        mediaId == AA_DISCOVER_MIX ||
        mediaId == AA_NEW_RELEASE_MIX ||
        mediaId.startsWith("$AA_NEW_RELEASE_MIX/") ||
        mediaId == AA_DISCOVER ||
        mediaId.startsWith("$AA_DISCOVER/") ||
        mediaId == MusicService.SONG ||
        mediaId == MusicService.ARTIST ||
        mediaId == MusicService.ALBUM ||
        mediaId == MusicService.PLAYLIST ||
        mediaId == MusicService.YOUTUBE_PLAYLIST ||
        mediaId.startsWith("${MusicService.ARTIST}/") ||
        mediaId.startsWith("${MusicService.ALBUM}/") ||
        mediaId.startsWith("${MusicService.PLAYLIST}/") ||
        mediaId.startsWith("${MusicService.YOUTUBE_PLAYLIST}/")

internal fun <T> List<T>.paginate(
    page: Int,
    pageSize: Int,
): List<T> {
    val fromIndex = (page.toLong() * pageSize).coerceAtMost(size.toLong()).toInt()
    val toIndex = (fromIndex.toLong() + pageSize).coerceAtMost(size.toLong()).toInt()
    return subList(fromIndex, toIndex)
}

internal const val MAX_ANDROID_AUTO_PAGE_SIZE = 500

internal data class AndroidAutoPageRequest(
    val offset: Int,
    val limit: Int,
) {
    fun afterLeadingItems(count: Int): AndroidAutoPageRequest {
        val leadingItemsOnPage = (count - offset).coerceIn(0, limit)
        return AndroidAutoPageRequest(
            offset = (offset - count).coerceAtLeast(0),
            limit = limit - leadingItemsOnPage,
        )
    }
}

internal fun androidAutoPageRequest(
    page: Int,
    pageSize: Int,
): AndroidAutoPageRequest {
    val safePage = page.coerceAtLeast(0)
    val safePageSize = pageSize.coerceAtLeast(0)
    val effectivePageSize = safePageSize.coerceAtMost(MAX_ANDROID_AUTO_PAGE_SIZE)
    return AndroidAutoPageRequest(
        offset = (safePage.toLong() * effectivePageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        limit = effectivePageSize,
    )
}
