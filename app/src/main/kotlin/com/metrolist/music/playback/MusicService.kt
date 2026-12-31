/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:Suppress("DEPRECATION")

package com.metrolist.music.playback

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.SQLException
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import com.metrolist.music.playback.audio.VolumeNormalizationAudioProcessor
import com.metrolist.music.utils.safeDataStoreEdit
import android.net.ConnectivityManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.datastore.preferences.core.Preferences
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.offline.Download
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY
import androidx.media3.common.Player.EVENT_TIMELINE_CHANGED
import androidx.media3.common.Player.REPEAT_MODE_ALL
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.media3.common.Player.REPEAT_MODE_ONE
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Timeline
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlaybackStats
import androidx.media3.exoplayer.analytics.PlaybackStatsListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.MoreExecutors
import com.metrolist.innertube.InnerTube
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.utils.completed
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.lastfm.LastFM
import com.metrolist.music.BuildConfig
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.constants.AddToPlaylistPosition
import com.metrolist.music.constants.AddToPlaylistPositionKey
import com.metrolist.music.constants.AndroidAutoTargetPlaylistKey
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioOffload
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.AudioTrackPlaybackParamsKey
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.constants.AutoLoadMoreKey
import com.metrolist.music.constants.AutoSkipNextOnErrorKey
import com.metrolist.music.constants.AutoplayKey
import com.metrolist.music.constants.CrossfadeDurationKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfadeGaplessKey
import com.metrolist.music.constants.DisableLoadMoreWhenRepeatAllKey
import com.metrolist.music.constants.DiscordActivityNameKey
import com.metrolist.music.constants.DiscordActivityTypeKey
import com.metrolist.music.constants.DiscordAdvancedModeKey
import com.metrolist.music.constants.DiscordButton1EnabledKey
import com.metrolist.music.constants.DiscordButton1LabelKey
import com.metrolist.music.constants.DiscordButton1UrlKey
import com.metrolist.music.constants.DiscordButton2EnabledKey
import com.metrolist.music.constants.DiscordButton2LabelKey
import com.metrolist.music.constants.DiscordButton2UrlKey
import com.metrolist.music.constants.DiscordDetailsTemplateKey
import com.metrolist.music.constants.DiscordStateTemplateKey
import com.metrolist.music.constants.DiscordUserStatusKey
import com.metrolist.music.constants.EnableDiscordRPCKey
import com.metrolist.music.discord.DiscordActivity
import com.metrolist.music.discord.DiscordDefaults
import com.metrolist.music.discord.DiscordRpcManager
import com.metrolist.music.discord.DiscordActivityBuilder
import com.metrolist.music.discord.DiscordTemplateRenderer
import com.metrolist.music.discord.PresenceStatus
import com.metrolist.music.constants.EnableLastFMScrobblingKey
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HistoryDuration
import com.metrolist.music.constants.LastFMUseNowPlaying
import com.metrolist.music.constants.MediaSessionConstants
import com.metrolist.music.constants.MediaSessionConstants.CommandAddToTargetPlaylist
import com.metrolist.music.constants.MediaSessionConstants.CommandToggleLike
import com.metrolist.music.constants.MediaSessionConstants.CommandToggleRepeatMode
import com.metrolist.music.constants.MediaSessionConstants.CommandToggleShuffle
import com.metrolist.music.constants.MediaSessionConstants.CommandToggleStartRadio
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.constants.PauseOnMute
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.PersistentShuffleAcrossQueuesKey
import com.metrolist.music.constants.PlayerVolumeKey
import com.metrolist.music.constants.PreventDuplicateTracksInQueueKey
import com.metrolist.music.constants.RememberShuffleAndRepeatKey
import com.metrolist.music.constants.RepeatModeKey
import com.metrolist.music.constants.ResumeOnBluetoothConnectKey
import com.metrolist.music.constants.ScrobbleDelayPercentKey
import com.metrolist.music.constants.ScrobbleDelaySecondsKey
import com.metrolist.music.constants.ScrobbleMinSongDurationKey
import com.metrolist.music.constants.ShowLyricsKey
import com.metrolist.music.constants.ShuffleModeKey
import com.metrolist.music.constants.ShufflePlaylistFirstKey
import com.metrolist.music.constants.SimilarContent
import com.metrolist.music.constants.SkipSilenceInstantKey
import com.metrolist.music.constants.SkipSilenceKey
import com.metrolist.music.constants.StopMusicOnTaskClearKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.RelatedSongMap
import com.metrolist.music.db.entities.Song
import com.metrolist.music.di.DownloadCache
import com.metrolist.music.di.PlayerCache
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.extensions.SilentHandler
import com.metrolist.music.extensions.collect
import com.metrolist.music.extensions.collectLatest
import com.metrolist.music.extensions.currentMetadata
import com.metrolist.music.extensions.findNextMediaItemById
import com.metrolist.music.extensions.mediaItems
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.setOffloadEnabled
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.extensions.toPersistQueue
import com.metrolist.music.extensions.toQueue
import com.metrolist.music.logging.AppLog
import com.metrolist.music.logging.Opening
import com.metrolist.music.logging.errorKinds
import com.metrolist.music.playback.queue.EPISODE_PLACE_MIN_MS
import com.metrolist.music.playback.queue.placeLeft
import com.metrolist.music.playback.queue.placeToKeep
import com.metrolist.music.playback.queue.TapGuard
import com.metrolist.music.playback.queue.suggestionIndex
import com.metrolist.music.logging.PlayerMoment
import com.metrolist.music.logging.StartLoads
import com.metrolist.music.logging.StallTracker
import com.metrolist.music.logging.StartSink
import com.metrolist.music.logging.audioFocusName
import com.metrolist.music.logging.audioOutputs
import com.metrolist.music.logging.launchQueue
import com.metrolist.music.logging.playWhenReadyReason
import com.metrolist.music.logging.rangeErrorOf
import com.metrolist.music.logging.songChangeReason
import com.metrolist.music.logging.streamFile
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.models.MediaMetadata as SongMetadata
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.alarm.MusicAlarmScheduler
import com.metrolist.music.playback.alarm.MusicAlarmStore
import com.metrolist.music.playback.audio.LoudnessSet
import com.metrolist.music.playback.audio.SilenceDetectorAudioProcessor
import com.metrolist.music.playback.queues.EmptyQueue
import com.metrolist.music.playback.queue.AlarmStart
import com.metrolist.music.playback.queue.EpisodeStart
import com.metrolist.music.playback.queue.PlaylistLink
import com.metrolist.music.playback.queue.PlaylistQueues
import com.metrolist.music.playback.queue.PlayerPlace
import com.metrolist.music.playback.queue.PodcastQueue
import com.metrolist.music.playback.queue.SingleSongs
import com.metrolist.music.playback.queue.SuggestedSongs
import com.metrolist.music.playback.queue.alarmIsSilent
import com.metrolist.music.playback.queue.alarmSongChoices
import com.metrolist.music.playback.queue.WatchedUndo
import com.metrolist.music.playback.queue.isAlbumKey
import com.metrolist.music.playback.queue.isPlaylistKey
import com.metrolist.music.playback.queue.planAlarmStart
import com.metrolist.music.playback.queue.planLinkedStart
import com.metrolist.music.playback.queue.planRestart
import com.metrolist.music.playback.queue.startAlarm
import com.metrolist.music.playback.queue.suggestionPlaces
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.playback.queues.YouTubePlaylistQueue
import com.metrolist.music.playback.queues.filterExplicit
import com.metrolist.music.playback.queues.filterVideoSongs
import com.metrolist.music.playback.queues.suggestionsAfter
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.LoudnessLevelKey
import com.metrolist.music.utils.CoilBitmapLoader
import com.metrolist.music.utils.EpisodeMarks
import com.metrolist.music.utils.YouTubeMarks
import com.metrolist.music.utils.EpisodeProgress
import com.metrolist.music.utils.EpisodeReleaseDate
import com.metrolist.music.utils.EpisodeResumeHints
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.ScrobbleManager
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.InnerTubeXPlayer
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.reportException
import com.metrolist.music.widget.MetrolistWidgetManager
import com.metrolist.music.widget.MusicWidgetReceiver
import com.metrolist.music.widget.PlaylistWidgetReceiver
import com.metrolist.music.ui.utils.resize
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import timber.log.Timber
import com.metrolist.music.playback.sponsorblock.SponsorBlockCategory
import com.metrolist.music.playback.sponsorblock.SponsorBlockClient
import com.metrolist.music.playback.sponsorblock.categoriesSkippedTo
import com.metrolist.music.constants.sponsorBlockCategoryKey
import com.metrolist.music.playback.sponsorblock.SponsorBlockSkipper
import com.metrolist.music.constants.PodcastSeekOnSkipKey
import com.metrolist.music.constants.SponsorBlockEnabledKey
import com.metrolist.music.constants.adFreeSourceKey
import com.metrolist.music.playback.adfree.AdFreeSourceResolver
import com.metrolist.music.playback.adfree.AdFreeSwap
import com.metrolist.music.playback.adfree.EpisodeAudioSource
import com.metrolist.music.playback.adfree.EpisodeShowLookup
import kotlinx.coroutines.flow.update
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.LocalDateTime
import javax.inject.Inject
import kotlin.random.Random
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

private const val INSTANT_SILENCE_SKIP_STEP_MS = 15_000L
private const val INSTANT_SILENCE_SKIP_SETTLE_MS = 350L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@androidx.annotation.OptIn(UnstableApi::class)
@AndroidEntryPoint
class MusicService :
    MediaLibraryService(),
    Player.Listener,
    PlaybackStatsListener.Callback {
    @Inject
    @com.metrolist.music.di.ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var database: MusicDatabase

    @Inject
    lateinit var lyricsHelper: LyricsHelper

    @Inject
    lateinit var syncUtils: SyncUtils

    @Inject
    lateinit var downloadUtil: DownloadUtil

    @Inject
    lateinit var mediaLibrarySessionCallback: MediaLibrarySessionCallback

    @Inject
    lateinit var equalizerService: EqualizerService

    @Inject
    lateinit var eqProfileRepository: EQProfileRepository

    @Inject
    lateinit var widgetManager: MetrolistWidgetManager

    @Inject
    lateinit var listenTogetherManager: com.metrolist.music.listentogether.ListenTogetherManager

    @Inject
    lateinit var queueBoard: com.metrolist.music.playback.queue.QueueBoard

    /** Injected so queue sync is running whenever playback is, even with no screen open. */
    @Inject
    lateinit var queueSyncRepository: com.metrolist.music.playback.queue.sync.QueueSyncRepository

    /** Row 260: which queue belongs to which playlist. */
    @Inject
    lateinit var playlistQueues: PlaylistQueues

    /** Tells YouTube which episodes were finished here (row 252). */
    @Inject
    lateinit var watchedReporter: WatchedReporter

    /** Counts what was finished in a YouTube app as played (row 252). */
    @Inject
    lateinit var youTubeWatchedSync: YouTubeWatchedSync

    /** Room-backed id of the currently active parallel queue (see QueueBoard), if any. */
    @Volatile
    private var activeQueueBoardId: String? = null

    /**
     * Bumped on every playQueue() so a slow QueueBoard.startQueue() for an earlier queue can't
     * claim activeQueueBoardId after a newer queue has already started.
     */
    private var boardQueueGeneration = 0

    /** The last [boardQueueGeneration] whose QueueBoard row is known; behind it while a queue is loading. */
    private var settledBoardGeneration = 0

    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var lastAudioFocusState = AudioManager.AUDIOFOCUS_NONE
    private var wasPlayingBeforeAudioFocusLoss = false
    private var hasAudioFocus = false
    private var reentrantFocusGain = false
    private var wasPlayingBeforeVolumeMute = false
    private var isPausedByVolumeMute = false

    private var crossfadeEnabled = false
    private var crossfadeDuration = 5000f
    private var crossfadeGapless = true
    private var crossfadeMessage: PlayerMessage? = null

    private val secondaryPlayerListener =
        object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Timber.tag(TAG).e(error, "Secondary player error")
                secondaryPlayer?.let { failedPlayer ->
                    failedPlayer.removeListener(this)
                    failedPlayer.stop()
                    failedPlayer.clearMediaItems()
                    releaseExoPlayer(failedPlayer)
                }
                secondaryPlayer = null
            }
        }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val binder = MusicBinder()

    inner class MusicBinder : Binder() {
        val service: MusicService
            get() = this@MusicService
    }

    private lateinit var connectivityManager: ConnectivityManager
    lateinit var connectivityObserver: NetworkConnectivityObserver
    val waitingForNetworkConnection = MutableStateFlow(false)
    private val isNetworkConnected = MutableStateFlow(false)
    val currentStreamClient = MutableStateFlow<String?>(null)

    /** FletchTunes (row 258): where each recently loaded item's audio came from, by media id. */
    val episodeAudioSources = MutableStateFlow<Map<String, EpisodeAudioSource>>(emptyMap())

    /** FletchTunes (row 258): podcast-feed episodes played from the show's ad-free channel upload. */
    val adFreeSource: AdFreeSourceResolver by lazy {
        AdFreeSourceResolver(
            context = this,
            isShowEnabled = { show -> dataStore.data.first()[adFreeSourceKey(show)] ?: true },
            metadataFor = { id ->
                val queued =
                    runCatching {
                        withContext(Dispatchers.Main) {
                            player.findNextMediaItemById(id)?.metadata
                                ?: secondaryPlayer?.findNextMediaItemById(id)?.metadata
                        }
                    }.getOrNull()
                val stored = withContext(Dispatchers.IO) { database.song(id).first() }?.toMediaMetadata()
                // The queued copy has the live title; the stored row may know the show when it does not.
                when {
                    queued == null -> stored
                    queued.album == null && stored?.album != null -> queued.copy(album = stored.album)
                    else -> queued
                }
            },
            shows =
                EpisodeShowLookup(
                    watchShow = { id -> YouTube.episodeShow(id).getOrThrow()?.let { SongMetadata.Album(it.id, it.name) } },
                    showPage = { id -> YouTube.podcast(id).getOrThrow().episodes },
                    store = { id, show -> withContext(Dispatchers.IO) { database.fillEpisodeShow(id, show.id, show.title) } },
                    isOnline = { connectivityManager.activeNetwork != null },
                ),
        )
    }

    private fun recordAudioSource(
        mediaId: String,
        source: EpisodeAudioSource?,
    ) {
        episodeAudioSources.update { sources ->
            val next = LinkedHashMap(sources)
            next.remove(mediaId)
            if (source != null) next[mediaId] = source
            while (next.size > 50) next.remove(next.keys.first())
            next
        }
    }

    private fun isDownloadedMedia(mediaId: String): Boolean =
        runCatching { downloadCache.getCachedSpans(mediaId).isNotEmpty() }.getOrDefault(false)

    /** Row 258: the player's position as the stored (feed-time) position of [mediaId]. */
    private fun storedPosition(
        mediaId: String?,
        playerPositionMs: Long,
    ): Long = mediaId?.let { adFreeSource.pinnedSwap(it) }?.toFeed(playerPositionMs) ?: playerPositionMs

    /** Row 258: the player's length of [mediaId] as the episode's (feed-time) length. */
    private fun storedDuration(
        mediaId: String,
        playerDurationMs: Long,
    ): Long {
        val swap = adFreeSource.pinnedSwap(mediaId) ?: return playerDurationMs
        return swap.feedDurationMs.takeIf { swap.translate && it > 0 } ?: swap.toFeed(playerDurationMs)
    }

    /** Row 261: the playing episode's live progress, on the same clock as the saved one. Main thread. */
    fun playingEpisodeProgress(): EpisodeProgress.Playing? {
        val metadata = player.currentMediaItem?.metadata?.takeIf { it.isEpisode } ?: return null
        val position =
            castConnectionHandler?.takeIf { it.isCasting.value }?.castPosition?.value ?: player.currentPosition
        val duration = player.duration.takeIf { it != C.TIME_UNSET }?.let { storedDuration(metadata.id, it) } ?: 0L
        return EpisodeProgress.playing(metadata, storedPosition(metadata.id, position), duration)
    }

    /** Row 258: a stored (feed-time) position of [mediaId] as a position in what will play. */
    private suspend fun playerPosition(
        mediaId: String,
        storedPositionMs: Long,
    ): Long =
        adFreeSource.decide(mediaId, downloaded = withContext(Dispatchers.IO) { isDownloadedMedia(mediaId) })
            ?.toUpload(storedPositionMs) ?: storedPositionMs

    private lateinit var audioQuality: com.metrolist.music.constants.AudioQuality

    private var currentQueue: Queue = EmptyQueue
    var queueTitle: String? = null

    val currentMediaMetadata = MutableStateFlow<com.metrolist.music.models.MediaMetadata?>(null)
    private val currentSong =
        currentMediaMetadata
            .flatMapLatest { mediaMetadata ->
                database.song(mediaMetadata?.id)
            }.stateIn(scope, SharingStarted.Lazily, null)
    private val currentFormat =
        currentMediaMetadata.flatMapLatest { mediaMetadata ->
            database.format(mediaMetadata?.id)
        }

    lateinit var playerVolume: MutableStateFlow<Float>
    val isMuted = MutableStateFlow(false)
    private val sleepTimerVolumeMultiplier = MutableStateFlow(1f)
    private val audioFocusVolumeMultiplier = MutableStateFlow(1f)

    fun toggleMute() {
        val newMutedState = !isMuted.value
        isMuted.value = newMutedState
        applyEffectiveVolume()
    }

    fun setMuted(muted: Boolean) {
        isMuted.value = muted
        applyEffectiveVolume()
    }

    private fun calculateEffectiveVolume(
        volume: Float = playerVolume.value,
        muted: Boolean = isMuted.value,
        sleepTimerMultiplier: Float = sleepTimerVolumeMultiplier.value,
        focusMultiplier: Float = audioFocusVolumeMultiplier.value,
    ): Float {
        if (muted) return 0f
        return (volume * sleepTimerMultiplier * focusMultiplier).coerceIn(0f, 1f)
    }

    private fun applyEffectiveVolume() {
        if (!::player.isInitialized || isCrossfading) return
        player.volume = calculateEffectiveVolume()
    }

    var sleepTimer: SleepTimer? = null

    @Inject
    @PlayerCache
    lateinit var playerCache: Cache

    @Inject
    @DownloadCache
    lateinit var downloadCache: Cache

    lateinit var player: ExoPlayer
        private set
    private var secondaryPlayer: ExoPlayer? = null
    private var fadingPlayer: ExoPlayer? = null
    private var isCrossfading = false
    private var crossfadeJob: Job? = null
    private var taskCleared = false
    private var lastSavedPlayerState: PersistPlayerState? = null
    private var mediaSession: MediaLibrarySession? = null

    // FletchTunes (row 255, after upstream #6128): system Previous/Next seek within an episode.
    @Volatile private var cachedPodcastSeekOnSkip = true
    private val podcastPresses = PodcastSkipPresses()

    /**
     * The player the media session drives. Headset, car, notification and lock-screen
     * Previous/Next all reach the session as seekToPrevious/seekToNext, so wrapping it here
     * covers every system control without touching the in-app buttons.
     */
    private fun sessionPlayer(exoPlayer: ExoPlayer): Player =
        object : ForwardingPlayer(exoPlayer) {
            override fun seekToNext() {
                if (!seekWithinEpisode(wrappedPlayer, forward = true)) super.seekToNext()
            }

            override fun seekToPrevious() {
                if (!seekWithinEpisode(wrappedPlayer, forward = false)) super.seekToPrevious()
            }

            // Also when paused already: a pause asked for while FocusRetry waits must end it.
            override fun pause() {
                focusRetry.stop("paused")
                super.pause()
            }

            override fun stop() {
                focusRetry.stop("stopped")
                super.stop()
            }

            override fun setPlayWhenReady(playWhenReady: Boolean) {
                if (!playWhenReady) focusRetry.stop("paused")
                super.setPlayWhenReady(playWhenReady)
            }

            // Keep Next enabled on the last episode in the queue, where it can still seek.
            override fun isCommandAvailable(command: Int): Boolean =
                super.isCommandAvailable(command) || (command == Player.COMMAND_SEEK_TO_NEXT && podcastSeekActive(wrappedPlayer))

            override fun getAvailableCommands(): Player.Commands {
                val commands = super.getAvailableCommands()
                return if (!commands.contains(Player.COMMAND_SEEK_TO_NEXT) && podcastSeekActive(wrappedPlayer)) {
                    commands.buildUpon().add(Player.COMMAND_SEEK_TO_NEXT).build()
                } else {
                    commands
                }
            }
        }

    private fun podcastSeekActive(target: Player): Boolean =
        PodcastSeek.canSeek(target.currentMediaItem?.metadata, cachedPodcastSeekOnSkip) && !target.isCurrentMediaItemLive

    /** Seeks within the current episode; false means change track as usual. */
    private fun seekWithinEpisode(
        target: Player,
        forward: Boolean,
    ): Boolean {
        val metadata = target.currentMediaItem?.metadata
        if (metadata == null || !podcastSeekActive(target)) {
            podcastPresses.reset()
            return false
        }
        if (!podcastPresses.shouldSeek(metadata.id, forward)) return false
        val duration = target.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        target.seekTo(PodcastSeek.target(target.currentPosition, duration, forward))
        return true
    }

    /**
     * FletchTunes (row 256): SponsorBlock for podcast episodes, after upstream Metrolist v14.
     * Fetches an episode's segments in the categories switched on in settings (intro, sponsor,
     * self-promo and interaction by default) when it starts, and seeks past them while it plays.
     * Changing a category refetches.
     */
    private fun observeSponsorBlock() {
        combine(
            currentMediaMetadata,
            dataStore.data.map { it[SponsorBlockEnabledKey] ?: true }.distinctUntilChanged(),
            dataStore.data
                .map { prefs -> SponsorBlockCategory.enabled { prefs[sponsorBlockCategoryKey(it)] } }
                .distinctUntilChanged(),
            // Row 258: an episode playing its ad-free upload is looked up by the upload's id, whose
            // timeline the player is on.
            adFreeSource.activeSwaps,
        ) { metadata, enabled, categories, swaps ->
            SponsorBlockRequest(metadata, metadata?.let { swaps[it.id]?.videoId } ?: metadata?.id, enabled, categories)
        }
            .distinctUntilChanged()
            .collectLatest(scope) { (metadata, lookupId, enabled, categories) ->
                    val lookup = if (metadata != null && lookupId != null && lookupId != metadata.id) metadata.copy(id = lookupId) else metadata
                    val segments = SponsorBlockClient.shared.segments(lookup, enabled, categories)
                    if (metadata == null || segments.isEmpty()) return@collectLatest
                    Timber.tag(TAG).d("SponsorBlock: ${segments.size} segment(s) for ${metadata.id} (looked up as $lookupId)")
                    val skipper = SponsorBlockSkipper(segments)
                    // collectLatest cancels this loop (at the delay) when the episode or setting changes.
                    while (true) {
                        val current = player
                        if (current.currentMediaItem?.mediaId == metadata.id) {
                            val duration = current.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                            val target = skipper.onTick(current.currentPosition, duration, current.isPlaying)
                            if (target != null && !isListenTogetherGuest()) {
                                Timber.tag(TAG).i("SponsorBlock: skipping ${metadata.id} from ${current.currentPosition} to $target")
                                moveByApp { current.seekTo(target) }
                                Toast.makeText(this@MusicService, sponsorBlockSkippedText(segments.categoriesSkippedTo(target)), Toast.LENGTH_SHORT).show()
                            }
                        }
                        delay(if (current.isPlaying) 500L else 1_000L)
                    }
                }
    }

    private data class SponsorBlockRequest(
        val metadata: com.metrolist.music.models.MediaMetadata?,
        val lookupId: String?,
        val enabled: Boolean,
        val categories: Set<SponsorBlockCategory>,
    ) {
        override fun equals(other: Any?): Boolean =
            other is SponsorBlockRequest && other.metadata?.id == metadata?.id && other.lookupId == lookupId &&
                other.enabled == enabled && other.categories == categories

        override fun hashCode(): Int = listOf(metadata?.id, lookupId, enabled, categories).hashCode()
    }

    /** "Skipped intro", "Skipped intro and sponsor". */
    private fun sponsorBlockSkippedText(categories: Set<SponsorBlockCategory>): String {
        val names = categories.map { getString(it.label).lowercase() }
        val what =
            when {
                names.isEmpty() -> getString(R.string.sponsorblock_skipped_segment)
                names.size == 1 -> names.single()
                else -> getString(R.string.sponsorblock_skipped_and, names.dropLast(1).joinToString(", "), names.last())
            }
        return getString(R.string.sponsorblock_skipped, what)
    }

    private fun isListenTogetherGuest(): Boolean =
        ::listenTogetherManager.isInitialized && listenTogetherManager.isInRoom && !listenTogetherManager.isHost

    /** Episode ids whose release date was looked up this run and not found, so they are asked once. */
    private val releaseDateMisses = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * FletchTunes: when an episode becomes current and its row has no release date, ask YouTube once
     * and store it in `song.date`, where the full player reads it (offline and after a restart too).
     */
    private fun observeEpisodeReleaseDate() {
        currentMediaMetadata
            .map { metadata -> metadata?.takeIf { it.isEpisode && it.uploadEntityId == null }?.id }
            .distinctUntilChanged()
            .collectLatest(scope) { episodeId ->
                if (episodeId == null || episodeId in releaseDateMisses) return@collectLatest
                if (withContext(Dispatchers.IO) { database.songEntity(episodeId)?.date } != null) return@collectLatest
                val result = withContext(Dispatchers.IO) { YouTube.releaseDateText(episodeId) }
                    .onFailure { if (it is CancellationException) throw it }
                val text = result.getOrNull()
                var date = EpisodeReleaseDate.parse(text)
                Timber.tag(TAG).d("Release date for $episodeId: '$text' -> $date")
                var retry = result.isFailure
                if (date == null) {
                    // Row 257: YouTube gives none for a podcast-feed episode's own id; its show does.
                    val fromShow = withContext(Dispatchers.IO) { adFreeSource.releaseDate(episodeId) }
                    date = fromShow.date
                    retry = retry || fromShow.retry
                    Timber.tag(TAG).d("Release date for $episodeId from its show: $date (${fromShow.source})")
                }
                if (date == null) {
                    // A network failure is tried again next time; an answer with no usable date is not.
                    if (!retry) releaseDateMisses += episodeId
                    return@collectLatest
                }
                // The player writes the episode's row as it starts; give it a few seconds to appear.
                repeat(5) {
                    if (withContext(Dispatchers.IO) { database.updateReleaseDate(episodeId, date) } > 0) return@collectLatest
                    delay(2_000L)
                }
            }
    }

    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    private val playerInitialized = MutableStateFlow(false)
    val isPlayerReady: kotlinx.coroutines.flow.StateFlow<Boolean> = playerInitialized.asStateFlow()

    // Single batch-read of all DataStore preferences needed during onCreate().
    // Populated once at the very top of onCreate() to replace 15+ individual
    // runBlocking reads that were each blocking the main thread.
    @Volatile
    private var startupPrefs: Preferences? = null

    private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
    val playerFlow = _playerFlow.asStateFlow()

    private val playerSilenceProcessors = HashMap<Player, SilenceDetectorAudioProcessor>()

    private val instantSilenceSkipEnabled = MutableStateFlow(false)

    private var isAudioEffectSessionOpened = false
    private var openedAudioEffectSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private val historyReporters = HashMap<Player, YouTubeHistoryReporter>()
    private val playerNormalizationProcessors = HashMap<Player, VolumeNormalizationAudioProcessor>()
    private val loudnessSet = LoudnessSet<VolumeNormalizationAudioProcessor>()
    private val playerEqualizerProcessors = HashMap<Player, CustomEqualizerAudioProcessor>()

    private var loudnessSetupJob: Job? = null
    private var loudnessSetupGeneration: Long = 0L

    @Volatile
    private var normalizationEnabledCached: Boolean = false

    @Volatile
    private var loudnessLevelCached: LoudnessLevel = LoudnessLevel.BALANCED

    private var cachedNormalizationMediaId: String? = null
    private var cachedNormalizationGainMb: Int? = null
    private var cachedNormalizationEnabled: Boolean = false

    @Volatile private var discordRpcEnabled = false
    @Volatile private var lastDiscordReconnectAttemptAtMs: Long = 0L
    @Volatile private var discordIntentionalDisconnect = false
    @Volatile private var isScreenOff = false
    private val screenOffHandler = Handler(Looper.getMainLooper())
    private val screenOffTimeout = Runnable {
        Timber.tag("DiscordSvc").i("screenOffTimeout: isPlaying=%s, isReady=%s",
            player.isPlaying, DiscordRpcManager.isReady())
        if (!player.isPlaying && DiscordRpcManager.isReady()) {
            Timber.tag("DiscordSvc").i("screenOffTimeout: disconnecting after long idle")
            discordIntentionalDisconnect = true
            DiscordRpcManager.disconnect()
        }
    }
    private val pauseTimeout = Runnable {
        Timber.tag("DiscordSvc").i("pauseTimeout: isPlaying=%s, isReady=%s",
            player.isPlaying, DiscordRpcManager.isReady())
        if (!player.isPlaying && DiscordRpcManager.isReady()) {
            Timber.tag("DiscordSvc").i("pauseTimeout: disconnecting after 1m paused")
            discordIntentionalDisconnect = true
            DiscordRpcManager.disconnect()
        }
    }
    private var lastPlaybackSpeed = 1.0f

    @Volatile
    private var latestMediaNotification: Notification? = null

    private var scrobbleManager: ScrobbleManager? = null

    /**
     * The Autoplay list: suggested songs that are NOT in the user's queue. Shown below the queue
     * in the Queue sheet. When the user queue has nothing left to play, maybePromoteAutoplay()
     * moves the first one into the player just behind the current song, so playback continues
     * gaplessly (and the skip-next button works).
     */
    val automixItems = MutableStateFlow<List<MediaItem>>(emptyList())

    /**
     * The one Autoplay suggestion currently sitting in the player behind the last user-queued
     * song, waiting to play. It is not part of the user's queue: addToQueue() puts it back in
     * the Autoplay list before appending, QueueBoard and the queue file leave it out, and the
     * Queue sheet shows it in the Autoplay section. Null once it starts playing.
     */
    private var pendingAutoplayItem: MediaItem? = null

    /** Player index of [pendingAutoplayItem], or -1. Read by the Queue sheet. */
    val pendingAutoplayIndex = MutableStateFlow(-1)

    // For the next save of the queue (SuggestedSongs.kt): suggestions that began to play, so they
    // are saved with it from now on, and songs put in it by hand, which are its own.
    private val startedSuggestions = mutableListOf<String>()
    private val chosenSongs = mutableSetOf<String>()

    // What feeds the Autoplay list: a single-song radio, or what follows the album being played.
    private var autoplaySource: Queue? = null
    private var autoplayLoadingMore = false

    @Volatile
    private var cachedSimilarContent = true

    // Tracks the original queue size to distinguish original items from auto-added ones
    private var originalQueueSize: Int = 0

    private var consecutivePlaybackErr = 0
    private var retryJob: Job? = null
    private var retryCount = 0
    // Confirms a stream is actually stable before clearing its per-song retry count (see
    // onPlaybackStateChanged's STATE_READY branch) rather than at the instant it reaches
    // STATE_READY, which media3's own StuckPlayerDetector can immediately undo 10s later.
    private var retryResetJob: Job? = null

    /** Songs opened again because their file changed: counted apart from other errors. */
    private val fileChanges = Tries(3)
    private val nextSongErrors = NextSongErrors()
    private var initialBufferRecoveryJob: Job? = null
    private var initialBufferRecoveryAttemptedMediaId: String? = null
    // True only when stopOnError() paused playback purely because of a network outage
    // (waitOnNetworkError exhausting its attempts). Lets triggerRetry() know it's safe —
    // and necessary — to explicitly resume playback once connectivity returns, rather than
    // leaving the player "prepared but paused" forever.
    private var pausedDueToNetworkError = false
    private var silenceSkipJob: Job? = null

    private var historyPaused = true
    private var historyDurationMs = 30_000L

    // Cached preferences to avoid runBlocking DataStore reads in hot paths
    @Volatile
    private var cachedPersistentQueue = true
    @Volatile
    private var cachedAutoplay = true
    @Volatile
    private var cachedDisableLoadMoreWhenRepeatAll = false
    @Volatile
    private var cachedHideExplicit = false
    @Volatile
    private var cachedHideVideoSongs = false
    @Volatile
    private var cachedShufflePlaylistFirst = false
    @Volatile
    private var cachedAutoLoadMore = true

    // URL cache for stream URLs - class-level so it can be invalidated on errors
    private val songUrlCache = StreamUrlCache()

    // Tracks mediaIds for which a recoverSong() coroutine is currently in flight.
    //
    // resolveDataSpec() (createDataSourceFactory()) calls recoverSong() on every
    // dataSpec/chunk resolution, not just once per song. For a song cached a long
    // time ago the cache index can be fragmented into many small CacheSpans
    // (interrupted downloads, LeastRecentlyUsedCacheEvictor reclaiming arbitrary
    // spans), so a single playback can re-resolve dozens or hundreds of times in a
    // very short window. Without this guard, every single resolve would launch its
    // own coroutine doing a Room read + a hop to Dispatchers.Main + a Room
    // transaction — all redundant, since they all converge on the same mediaId and
    // mostly no-op. If those launches outpace how fast they can drain (e.g. the
    // Main thread is busy with playback/UI work), dozens of them pile up in memory
    // at once, which is enough to blow past this app's heap limit on low-RAM
    // devices and surface as an OutOfMemoryError that looks like a leak.
    //
    // This set makes recoverSong() effectively a no-op while a call for the same
    // mediaId is already running, so at most one is ever in flight per song.
    private val recoveringSongs = Collections.synchronizedSet(mutableSetOf<String>())

    // Flag to bypass cache when quality changes - forces fresh stream fetch
    private val bypassCacheForQualityChange = mutableSetOf<String>()

    private var currentMediaIdRetryCount = mutableMapOf<String, Int>()
    private val MAX_RETRY_PER_SONG = 3
    private val RETRY_DELAY_MS = 1000L

    // Track failed songs to prevent infinite retry loops
    private val recentlyFailedSongs = mutableSetOf<String>()
    private var failedSongsClearJob: Job? = null

    var castConnectionHandler: CastConnectionHandler? = null
        private set

    private val screenStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenOff = true
                        stopWidgetUpdates()
                        Timber.tag("DiscordSvc").i("SCREEN_OFF: cancelling pause timeout, delaying disconnect 10m")
                        screenOffHandler.removeCallbacks(pauseTimeout)
                        screenOffHandler.postDelayed(screenOffTimeout, 600_000)
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        isScreenOff = false
                        if (::player.isInitialized && player.isPlaying) {
                            startWidgetUpdates()
                        }
                        Timber.tag("DiscordSvc").i("SCREEN_ON: removing disconnect delay")
                        screenOffHandler.removeCallbacks(screenOffTimeout)
                        screenOffHandler.removeCallbacks(pauseTimeout)
                        discordIntentionalDisconnect = false
                        syncDiscordState()
                    }
                }
            }
        }

    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                super.onAudioDevicesAdded(addedDevices)
                audioOutputs(addedDevices).let { if (it.isNotEmpty()) AppLog.event("audio.added", "outputs" to it) }
                val hasBluetooth =
                    addedDevices?.any {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    } == true

                if (hasBluetooth) {
                    if (dataStore.get(ResumeOnBluetoothConnectKey, false)) {
                        if (player.playbackState == Player.STATE_READY && !player.isPlaying) {
                            player.play()
                        }
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                super.onAudioDevicesRemoved(removedDevices)
                AppLog.event("audio.removed", "outputs" to audioOutputs(removedDevices))
            }
        }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        shutdownDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()

        setListener(
            object : MediaSessionService.Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    handleForegroundServiceStartNotAllowed(null)
                }
            },
        )

        playerInitialized.value = false

        // Call startForeground() as early as possible to satisfy the
        // 5-second timeout imposed by Context.startForegroundService().
        // On some OEMs (e.g. MIUI), even a DataStore read can be slow
        // enough to miss the window, so we promote before any I/O.
        ensureForegroundChannelExists()
        if (!ensureStartedAsForegroundOrStop()) {
            return
        }

        // Read ALL startup preferences in one shot so that subsequent code
        // never calls dataStore.get() (which does runBlocking internally).
        // This consolidates ~15 main-thread-blocking DataStore reads into 1.
        startupPrefs = runBlocking(Dispatchers.IO) { dataStore.data.first() }
        historyPaused = startupPrefs!![PauseListenHistoryKey] ?: false
        historyDurationMs = ((startupPrefs!![HistoryDuration] ?: 30f) * 1000).toLong()

        // 3. Connect the processor to the service
        // handled in createExoPlayer

        seedLoudnessCacheFromPrefs()

        val defaultMediaNotificationProvider =
            DefaultMediaNotificationProvider(
                this,
                { NOTIFICATION_ID },
                CHANNEL_ID,
                R.string.music_player,
            ).apply {
                setSmallIcon(R.drawable.small_icon)
            }

        setMediaNotificationProvider(
            object : MediaNotification.Provider {
                override fun createNotification(
                    mediaSession: MediaSession,
                    mediaButtonPreferences: ImmutableList<CommandButton>,
                    actionFactory: MediaNotification.ActionFactory,
                    onNotificationChangedCallback: MediaNotification.Provider.Callback,
                ): MediaNotification {
                    val trackingCallback =
                        MediaNotification.Provider.Callback { notification ->
                            if (taskCleared) return@Callback
                            latestMediaNotification = notification.notification
                            onNotificationChangedCallback.onNotificationChanged(notification)
                        }

                    return defaultMediaNotificationProvider
                        .createNotification(
                            mediaSession,
                            mediaButtonPreferences,
                            actionFactory,
                            trackingCallback,
                        ).also { mediaNotification ->
                            latestMediaNotification = mediaNotification.notification
                        }
                }

                override fun handleCustomCommand(
                    session: MediaSession,
                    action: String,
                    extras: Bundle,
                ): Boolean = defaultMediaNotificationProvider.handleCustomCommand(session, action, extras)

                override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                    defaultMediaNotificationProvider.notificationChannelInfo
            },
        )
        player = createExoPlayer(prefs = startupPrefs!!)
        player.addListener(this@MusicService)
        sleepTimer =
            SleepTimer(scope, player) { multiplier ->
                sleepTimerVolumeMultiplier.value = multiplier
            }
        player.addListener(sleepTimer!!)

        playerInitialized.value = true
        Timber.tag(TAG).d("Player successfully initialized")

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        setupAudioFocusRequest()

        mediaLibrarySessionCallback.apply {
            service = this@MusicService
            toggleLike = ::toggleLike
            toggleStartRadio = ::toggleStartRadio
            toggleLibrary = ::toggleLibrary
            addToTargetPlaylist = ::addToTargetPlaylist
        }
        mediaSession =
            MediaLibrarySession
                .Builder(this, sessionPlayer(player), mediaLibrarySessionCallback)
                .setSessionActivity(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).setBitmapLoader(CoilBitmapLoader(this, scope))
                // Controllers extrapolate position from the playback state, so the default 3 s
                // position push only woke System UI and the Bluetooth stack for nothing.
                .setPeriodicPositionUpdateEnabled(false)
                .build()
        player.repeatMode = startupPrefs!![RepeatModeKey] ?: REPEAT_MODE_OFF

        if (startupPrefs!![RememberShuffleAndRepeatKey] ?: true) {
            player.shuffleModeEnabled = startupPrefs!![ShuffleModeKey] ?: false
        }

        // Keep a connected controller so that notification works
        val sessionToken = SessionToken(this, ComponentName(this, MusicService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            try {
                controllerFuture?.get()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to initialize MediaController")
                controllerFuture = null
                stopSelf()
            }
        }, MoreExecutors.directExecutor())

        connectivityManager = getSystemService()!!
        connectivityObserver = NetworkConnectivityObserver(this)

        isScreenOff = getSystemService<PowerManager>()?.isInteractive == false
        val screenStateFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        registerReceiver(screenStateReceiver, screenStateFilter)

        audioManager.registerAudioDeviceCallback(audioDeviceCallback, null)

        audioQuality = startupPrefs!![AudioQualityKey]?.let { value ->
            if (value == "VERY_HIGH") com.metrolist.music.constants.AudioQuality.HIGH
            else com.metrolist.music.constants.AudioQuality.entries.find { it.name == value }
        } ?: com.metrolist.music.constants.AudioQuality.AUTO
        playerVolume = MutableStateFlow((startupPrefs!![PlayerVolumeKey] ?: 1f).coerceIn(0f, 1f))

        initializeCast()

        // Collecting this flow activates the internal map that updates lyricsProviders in LyricsHelper
        lyricsHelper.preferred.collectLatest(scope) {}

        // 4. Watch for EQ profile changes
        scope.launch {
            eqProfileRepository.activeProfile.collect { profile ->
                if (profile != null) {
                    val result = equalizerService.applyProfile(profile)
                    if (result.isSuccess && player.playbackState == Player.STATE_READY && player.isPlaying) {
                        // Instant update: flush buffers and seek slightly to re-process audio
                        player.seekTo(player.currentPosition)
                    }
                } else {
                    equalizerService.disable()
                    if (player.playbackState == Player.STATE_READY && player.isPlaying) {
                        player.seekTo(player.currentPosition)
                    }
                }
            }
        }

        scope.launch {
            connectivityObserver.networkStatus.collect { isConnected ->
                isNetworkConnected.value = isConnected
                AppLog.event("net.changed", "connected" to isConnected, "net" to AppLog.network())
                if (isConnected) watchedReporter.kick()
                if (isConnected && waitingForNetworkConnection.value) {
                    triggerRetry()
                }
                if (isConnected && DiscordRpcManager.isReady()) {
                    Timber.tag("DiscordSvc").i("Network reconnected, syncing RPC")
                    syncDiscordState()
                }
            }
        }

        // Watch for audio quality setting changes
        var isFirstQualityEmit = true
        scope.launch {
            dataStore.data
                .map {
                    it[AudioQualityKey]?.let { value ->
                        if (value == "VERY_HIGH") com.metrolist.music.constants.AudioQuality.HIGH
                        else com.metrolist.music.constants.AudioQuality.entries.find { it.name == value }
                    } ?: com.metrolist.music.constants.AudioQuality.AUTO
                }.distinctUntilChanged()
                .collect { newQuality ->
                    val oldQuality = audioQuality
                    audioQuality = newQuality

                    if (isFirstQualityEmit) {
                        isFirstQualityEmit = false
                        Timber.tag(TAG).i("QUALITY INIT: $newQuality")
                        return@collect
                    }

                    Timber.tag(TAG).i("QUALITY CHANGED: $oldQuality -> $newQuality")

                    val mediaId = player.currentMediaItem?.mediaId ?: return@collect
                    val currentPosition = player.currentPosition
                    val wasPlaying = player.isPlaying
                    val currentIndex = player.currentMediaItemIndex

                    Timber.tag(TAG).i("RELOADING STREAM: $mediaId at position ${currentPosition}ms")

                    songUrlCache.invalidate(mediaId)

                    // CRITICAL: Clear caches synchronously to prevent format parsing errors
                    runBlocking(Dispatchers.IO) {
                        try {
                            playerCache.removeResource(mediaId)
                            downloadCache.removeResource(mediaId)
                            Timber.tag(TAG).d("Cleared player and download cache for $mediaId")
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to clear cache for $mediaId")
                        }
                    }

                    // Set bypass flag so resolver skips cache checks
                    bypassCacheForQualityChange.add(mediaId)
                    Timber.tag(TAG).d("Set bypass cache flag for $mediaId")

                    player.stop()
                    player.seekTo(currentIndex, currentPosition)
                    player.prepare()
                    if (wasPlaying) {
                        player.play()
                    }
                }
        }

        combine(
            playerVolume,
            isMuted,
            sleepTimerVolumeMultiplier,
            audioFocusVolumeMultiplier,
        ) { volume, muted, timerMultiplier, focusMultiplier ->
            calculateEffectiveVolume(
                volume = volume,
                muted = muted,
                sleepTimerMultiplier = timerMultiplier,
                focusMultiplier = focusMultiplier,
            )
        }.collectLatest(scope) {
            if (!isCrossfading) {
                player.volume = it
            }
        }

        playerVolume.debounce(1000).collect(scope) { volume ->
            safeDataStoreEdit { settings ->
                settings[PlayerVolumeKey] = volume
            }
        }

        currentSong.debounce(1000).collect(scope) { song ->
            updateNotification()
            updateWidgetUI(player.isPlaying)
        }

        combine(
            currentMediaMetadata.distinctUntilChangedBy { it?.id },
            dataStore.data.map { it[ShowLyricsKey] ?: false }.distinctUntilChanged(),
        ) { mediaMetadata, showLyrics ->
            mediaMetadata to showLyrics
        }.collectLatest(scope) { (mediaMetadata, showLyrics) ->
            if (showLyrics && mediaMetadata != null && database
                    .lyrics(mediaMetadata.id)
                    .first() == null
            ) {
                val lyricsWithProvider = lyricsHelper.getLyrics(mediaMetadata)
                database.query {
                    upsert(
                        LyricsEntity(
                            id = mediaMetadata.id,
                            lyrics = lyricsWithProvider.lyrics,
                            provider = lyricsWithProvider.provider,
                        ),
                    )
                }
            }
        }

        dataStore.data
            .map { (it[SkipSilenceKey] ?: false) to (it[SkipSilenceInstantKey] ?: false) }
            .distinctUntilChanged()
            .collectLatest(scope) { (skipSilence, instantSkip) ->
                player.skipSilenceEnabled = skipSilence
                secondaryPlayer?.skipSilenceEnabled = skipSilence

                val enableInstant = skipSilence && instantSkip
                instantSilenceSkipEnabled.value = enableInstant

                playerSilenceProcessors.values.forEach { processor ->
                    processor.instantModeEnabled = enableInstant
                    if (!enableInstant) {
                        processor.resetTracking()
                    }
                }

                if (!enableInstant) {
                    silenceSkipJob?.cancel()
                }
            }

        combine(
            currentFormat,
            dataStore.data
                .map { it[AudioNormalizationKey] ?: true }
                .distinctUntilChanged(),
            dataStore.data
                .map { prefs -> prefs[LoudnessLevelKey].toEnum(LoudnessLevel.BALANCED) }
                .distinctUntilChanged(),
        ) { format, normalizeAudio, loudnessLevel ->
            Triple(format, normalizeAudio, loudnessLevel)
        }.collectLatest(scope) { (_, normalizeAudio, loudnessLevel) ->
            normalizationEnabledCached = normalizeAudio
            loudnessLevelCached = loudnessLevel
            setupAudioNormalization()
        }

        combine(
            dataStore.data.map { it[AudioOffload] ?: false },
            dataStore.data.map { it[CrossfadeEnabledKey] ?: false },
        ) { offloadPref, crossfadeEnabled ->
            // Force disable offload if crossfade is enabled to prevent volume ramp issues
            if (crossfadeEnabled) false else offloadPref
        }.distinctUntilChanged()
            .collectLatest(scope) { useOffload ->
                player.setOffloadEnabled(useOffload)
                secondaryPlayer?.setOffloadEnabled(useOffload)
            }

        dataStore.data
            .map { (it[PauseListenHistoryKey] ?: false) to ((it[HistoryDuration] ?: 30f) * 1000).toLong() }
            .distinctUntilChanged()
            .collectLatest(scope) { (paused, durationMs) ->
                historyPaused = paused
                historyDurationMs = durationMs
                historyReporters.values.forEach { it.refresh() }
            }

        var isFirstAudioTrackParamsEmit = true
        dataStore.data
            .map { it[AudioTrackPlaybackParamsKey] ?: true }
            .distinctUntilChanged()
            .collectLatest(scope) { useAudioTrackParams ->
                if (isFirstAudioTrackParamsEmit) {
                    isFirstAudioTrackParamsEmit = false
                    return@collectLatest
                }

                Timber.tag("MusicService").i("AudioTrackPlaybackParams changed to: $useAudioTrackParams")

                val currentIndex = player.currentMediaItemIndex
                val currentPosition = player.currentPosition
                val playWhenReady = player.playWhenReady
                val repeatMode = player.repeatMode
                val shuffleModeEnabled = player.shuffleModeEnabled
                val shuffleOrder = player.shuffleOrder
                val playbackParameters = player.playbackParameters
                val volume = player.volume
                val mediaItems = List(player.mediaItemCount) { index ->
                    player.getMediaItemAt(index)
                }

                player.removeListener(this)
                sleepTimer?.let { player.removeListener(it) }
                releaseExoPlayer(player)

                val newPlayer = createExoPlayer()
                newPlayer.addListener(this@MusicService)
                sleepTimer?.let { newPlayer.addListener(it) }

                sleepTimer?.player = newPlayer

                try {
                    mediaSession?.let { (it as MediaSession).player = sessionPlayer(newPlayer) }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to swap player in MediaSession")
                }

                newPlayer.setMediaItems(mediaItems, currentIndex, currentPosition)
                newPlayer.repeatMode = repeatMode
                newPlayer.shuffleModeEnabled = shuffleModeEnabled
                newPlayer.setShuffleOrder(shuffleOrder)
                newPlayer.playbackParameters = playbackParameters
                newPlayer.volume = volume
                newPlayer.playWhenReady = playWhenReady
                newPlayer.prepare()

                player = newPlayer
                _playerFlow.value = newPlayer

                Timber.tag("MusicService").i("Player recreated with AudioTrackPlaybackParams: $useAudioTrackParams")
            }

        // Initialize Discord RPC manager (rehydrates token, reconnects gateway)
        if (DISCORD_RPC_ALLOWED && !DiscordRpcManager.isInitialized()) {
            DiscordRpcManager.init(this@MusicService)
        }

        dataStore.data
            .map { DISCORD_RPC_ALLOWED && (it[EnableDiscordRPCKey] ?: false) }
            .debounce(300)
            .distinctUntilChanged()
            .collect(scope) { enabled ->
                Timber.tag("DiscordSvc").i("RPC toggle: enabled=%s, isReady=%s, hasToken=%s",
                    enabled, DiscordRpcManager.isReady(), DiscordRpcManager.getAccessToken() != null)
                discordRpcEnabled = enabled
                if (enabled) {
                    discordIntentionalDisconnect = false
                    if (DiscordRpcManager.isReady()) {
                        Timber.tag("DiscordSvc").i("RPC toggle: already ready, syncing RPC")
                        syncDiscordState()
                    } else if (DiscordRpcManager.getAccessToken() != null) {
                        Timber.tag("DiscordSvc").i("RPC toggle: not ready but has token, reconnecting")
                        scope.launch(Dispatchers.IO) {
                            if (!DiscordRpcManager.isInitialized()) {
                                Timber.tag("DiscordSvc").i("RPC toggle: initializing")
                                DiscordRpcManager.init(this@MusicService)
                            }
                            DiscordRpcManager.reconnectWithToken(DiscordRpcManager.getAccessToken()!!)
                        }
                    } else {
                        Timber.tag("DiscordSvc").w("RPC toggle: enabled but no token and not ready")
                    }
                } else if (DiscordRpcManager.isReady()) {
                    Timber.tag("DiscordSvc").i("RPC toggle: disabled, disconnecting")
                    scope.launch(Dispatchers.IO) {
                        DiscordRpcManager.disconnect()
                    }
                }
            }

        DiscordRpcManager.accessTokenFlow.collectLatest(scope) { token ->
                Timber.tag("DiscordSvc").i("Token change: hasToken=%s, initialized=%s, authorized=%s, enabled=%s",
                    token != null, DiscordRpcManager.isInitialized(), DiscordRpcManager.isAuthorized(), discordRpcEnabled)
                if (token == null) {
                    if (DiscordRpcManager.isReady()) {
                        Timber.tag("DiscordSvc").i("Token change: empty token, disconnecting")
                        DiscordRpcManager.disconnect()
                    }
                    return@collectLatest
                }
                if (!discordRpcEnabled) {
                    Timber.tag("DiscordSvc").i("Token change: RPC disabled, skipping reconnect")
                    return@collectLatest
                }
                if (!DiscordRpcManager.isInitialized()) {
                    Timber.tag("DiscordSvc").i("Token change: initializing")
                    DiscordRpcManager.init(this@MusicService)
                }
                if (!DiscordRpcManager.isAuthorized()) {
                    Timber.tag("DiscordSvc").i("Token change: reconnecting with token")
                    DiscordRpcManager.reconnectWithToken(token)
                } else {
                    Timber.tag("DiscordSvc").i("Token change: already authorized, skipping reconnect")
                }
            }

        scope.launch {
            DiscordRpcManager.connectionStatus.collect { status ->
                Timber.tag("DiscordSvc").i("Status change: %s (discordRpcEnabled=%s, playing=%s)",
                    status, discordRpcEnabled, player.isPlaying)
                if (status == DiscordRpcManager.Status.Connected && discordRpcEnabled) {
                    Timber.tag("DiscordSvc").i("Status change: connected, syncing RPC")
                    syncDiscordState()
                }
            }
        }

        scope.launch {
            DiscordRpcManager.settingsChanged.collect {
                if (discordRpcEnabled && DiscordRpcManager.isReady()) {
                    Timber.tag("DiscordSvc").i("Settings changed, syncing RPC")
                    syncDiscordState()
                }
            }
        }

        if (DISCORD_RPC_ALLOWED) scope.launch {
            while (isActive) {
                delay(5_000)
                if (!discordRpcEnabled) continue
                Timber.tag("DiscordSvc").v("polling: periodic syncDiscordState tick")
                syncDiscordState()
            }
        }

        dataStore.data
            .map { it[EnableLastFMScrobblingKey] ?: false }
            .debounce(300)
            .distinctUntilChanged()
            .collect(scope) { enabled ->
                if (enabled && scrobbleManager == null) {
                    val delayPercent = dataStore.get(ScrobbleDelayPercentKey, LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT)
                    val minSongDuration =
                        dataStore.get(ScrobbleMinSongDurationKey, LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION)
                    val delaySeconds = dataStore.get(ScrobbleDelaySecondsKey, LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS)
                    scrobbleManager =
                        ScrobbleManager(
                            scope,
                            minSongDuration = minSongDuration,
                            scrobbleDelayPercent = delayPercent,
                            scrobbleDelaySeconds = delaySeconds,
                        )
                    scrobbleManager?.useNowPlaying = dataStore.get(LastFMUseNowPlaying, false)
                } else if (!enabled && scrobbleManager != null) {
                    scrobbleManager?.destroy()
                    scrobbleManager = null
                }
            }

        dataStore.data
            .map { it[LastFMUseNowPlaying] ?: false }
            .distinctUntilChanged()
            .collectLatest(scope) {
                scrobbleManager?.useNowPlaying = it
            }

        dataStore.data
            .map { prefs ->
                Triple(
                    prefs[ScrobbleDelayPercentKey] ?: LastFM.DEFAULT_SCROBBLE_DELAY_PERCENT,
                    prefs[ScrobbleMinSongDurationKey] ?: LastFM.DEFAULT_SCROBBLE_MIN_SONG_DURATION,
                    prefs[ScrobbleDelaySecondsKey] ?: LastFM.DEFAULT_SCROBBLE_DELAY_SECONDS,
                )
            }.distinctUntilChanged()
            .collect(scope) { (delayPercent, minSongDuration, delaySeconds) ->
                scrobbleManager?.let {
                    it.scrobbleDelayPercent = delayPercent
                    it.minSongDuration = minSongDuration
                    it.scrobbleDelaySeconds = delaySeconds
                }
            }

        combine(
            dataStore.data.map { prefs ->
                Triple(
                    prefs[CrossfadeEnabledKey] ?: false,
                    prefs[CrossfadeDurationKey] ?: 5f,
                    prefs[CrossfadeGaplessKey] ?: true,
                )
            },
            listenTogetherManager.roomState,
        ) { (enabled, duration, gapless), roomState ->
            Triple(enabled && roomState == null, duration, gapless)
        }.distinctUntilChanged()
            .collect(scope) { (enabled, duration, gapless) ->
                crossfadeEnabled = enabled
                crossfadeDuration = duration * 1000f // Convert to ms
                crossfadeGapless = gapless
            }

        // Observe and cache common preferences to avoid runBlocking reads in playback callbacks
        scope.launch {
            dataStore.data.map { it[PersistentQueueKey] ?: true }.distinctUntilChanged().collect { cachedPersistentQueue = it }
        }
        scope.launch {
            dataStore.data.map { it[AutoplayKey] ?: true }.distinctUntilChanged().collect { cachedAutoplay = it }
        }
        scope.launch {
            dataStore.data.map { it[PodcastSeekOnSkipKey] ?: true }.distinctUntilChanged().collect { cachedPodcastSeekOnSkip = it }
        }
        observeSponsorBlock()
        observeEpisodeReleaseDate()
        scope.launch {
            dataStore.data.map { it[DisableLoadMoreWhenRepeatAllKey] ?: false }.distinctUntilChanged().collect { cachedDisableLoadMoreWhenRepeatAll = it }
        }
        scope.launch {
            dataStore.data.map { it[HideExplicitKey] ?: false }.distinctUntilChanged().collect { cachedHideExplicit = it }
        }
        scope.launch {
            dataStore.data.map { it[HideVideoSongsKey] ?: false }.distinctUntilChanged().collect { cachedHideVideoSongs = it }
        }
        scope.launch {
            dataStore.data.map { it[ShufflePlaylistFirstKey] ?: false }.distinctUntilChanged().collect { cachedShufflePlaylistFirst = it }
        }
        scope.launch {
            dataStore.data.map { it[AutoLoadMoreKey] ?: true }.distinctUntilChanged().collect { cachedAutoLoadMore = it }
        }
        scope.launch {
            dataStore.data.map { it[SimilarContent] ?: true }.distinctUntilChanged().collect { cachedSimilarContent = it }
        }
        if (startupPrefs!![PersistentQueueKey] ?: true) {
            // Parallel queues: before falling back to the legacy single-queue file, check
            // whether a QueueBoard (Room) queue is already the most-recently-played one - if
            // so, resume *that* row directly instead of letting the legacy file mint a 3rd
            // duplicate QueueBoard entry on every cold start (FLETCHTUNES-QUEUES.md rows 62/73).
            // QueueBoard's own lastPlayedAt ordering already tells us which queue was "last
            // active," so no separate preference/DataStore key is needed.
            val lastActiveBoardQueue =
                runCatching {
                    runBlocking(Dispatchers.IO) { queueBoard.mostRecentQueue() }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to look up last active QueueBoard queue")
                }.getOrNull()?.takeIf { it.second.isNotEmpty() }

            if (lastActiveBoardQueue != null) {
                val (queueEntity, songs) = lastActiveBoardQueue
                scope.launch {
                    playerInitialized.first { it }
                    if (isActive) {
                        playQueue(
                            queue =
                                ListQueue(
                                    title = queueEntity.title,
                                    items = songs.map { it.toMediaItem() },
                                    startIndex = queueEntity.currentIndex.coerceIn(0, songs.size - 1),
                                    position = queueEntity.positionMs,
                                    sourceKey = queueEntity.sourceKey,
                                ),
                            playWhenReady = false,
                            restoringQueue = true,
                            resumeBoardQueueId = queueEntity.id,
                        )
                    }
                }
            } else {
                val queueFile = filesDir.resolve(PERSISTENT_QUEUE_FILE)
                if (queueFile.exists()) {
                    runCatching {
                        queueFile.inputStream().use { fis ->
                            ObjectInputStream(fis).use { oos ->
                                oos.readObject() as PersistQueue
                            }
                        }
                    }.onSuccess { queue ->
                        runCatching {
                            val restoredQueue = queue.toQueue()
                            scope.launch {
                                playerInitialized.first { it }
                                if (isActive) {
                                    playQueue(
                                        queue = restoredQueue,
                                        playWhenReady = false,
                                        restoringQueue = true,
                                    )
                                }
                            }
                        }.onFailure { error ->
                            Timber.tag(TAG).w(error, "Failed to restore persisted queue, clearing data")
                            clearPersistedQueueFiles()
                        }
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "Failed to read persisted queue, clearing data")
                        clearPersistedQueueFiles()
                    }
                }
            }

            val automixFile = filesDir.resolve(PERSISTENT_AUTOMIX_FILE)
            if (automixFile.exists()) {
                runCatching {
                    automixFile.inputStream().use { fis ->
                        ObjectInputStream(fis).use { oos ->
                            oos.readObject() as PersistQueue
                        }
                    }
                }.onSuccess { queue ->
                    runCatching {
                        automixItems.value = queue.items.map { it.toMediaItem() }
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "Failed to restore automix queue, clearing data")
                        clearPersistedQueueFiles()
                    }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to read automix queue, clearing data")
                    clearPersistedQueueFiles()
                }
            }

            val playerStateFile = filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE)
            if (playerStateFile.exists()) {
                runCatching {
                    playerStateFile.inputStream().use { fis ->
                        ObjectInputStream(fis).use { oos ->
                            oos.readObject() as PersistPlayerState
                        }
                    }
                }.onSuccess { playerState ->
                    scope.launch {
                        delay(1000) // Wait for queue to be loaded
                        // Don't restore repeat/shuffle from playerState as they are already set from DataStore (source of truth)
                        // player.repeatMode = playerState.repeatMode
                        // player.shuffleModeEnabled = playerState.shuffleModeEnabled
                        playerVolume.value = playerState.volume

                        // A QueueBoard restore already starts at its own saved song and position
                        // (stored in play order, which this legacy index doesn't know about).
                        if (lastActiveBoardQueue == null && playerState.currentMediaItemIndex < player.mediaItemCount) {
                            player.seekTo(playerState.currentMediaItemIndex, playerState.currentPosition)
                        }
                    }
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to read player state, clearing data")
                    clearPersistedQueueFiles()
                }
            }
        }

        // Queue sync: when a sync changes the queue loaded here, reload it from the database.
        queueBoard.playerAttached = true
        scope.launch {
            queueBoard.reloadRequests.collect { id -> reloadSyncedQueue(id) }
        }
        scope.launch { watchPlaylists() }

        // Row 252: played episodes leave the queue in the player, and every queue as soon as
        // YouTube's progress or another device's mark says they are played.
        scope.launch {
            queueBoard.loadedDrops.collect { drop -> dropFromLoadedQueue(drop, "played") }
        }
        applicationScope.launch {
            combine(EpisodeResumeHints.version, EpisodeMarks.version) { hints, marks -> hints to marks }
                .drop(1)
                .debounce(2.seconds)
                .collect {
                    if (connectivityManager.activeNetwork != null) {
                        runCatching { checkWhoHostsPlayedEpisodes(queueBoard) }
                            .onFailure { if (it is CancellationException) throw it }
                    }
                    sweepPlayed("progress changed")
                }
        }
        // Lengths the ad-free lookups already found, for feed episodes stored without one.
        applicationScope.launch(Dispatchers.IO + SilentHandler) {
            adFreeSource.feedLengths().forEach { (id, seconds) ->
                // Known to be a feed episode, so YouTube need not be asked.
                EpisodeResumeHints.rememberHosting(id, byPublisher = true)
                database.fillEpisodeDuration(id, seconds)
            }
        }
        applicationScope.launch {
            delay(20.seconds)
            while (isActive) {
                if (connectivityManager.activeNetwork != null) {
                    runCatching { checkQueuedEpisodesOnYouTube(queueBoard) }
                        .onFailure { Timber.tag(TAG).w(it, "Could not check the queued episodes on YouTube") }
                    youTubeWatchedSync.readHistory()
                }
                watchedReporter.kick()
                delay(6.hours)
            }
        }

        // Parallel queues: keep the active queue's in-song position fresh, so switching back to
        // it (or a force kill) resumes close to where it was rather than at the song's start.
        scope.launch {
            while (isActive) {
                delay(10.seconds)
                if (player.isPlaying) {
                    heldPlace.listened(10_000)
                    recordActiveQueuePlayback()
                }
            }
        }

        // Save queue periodically to prevent queue loss from crash or force kill
        scope.launch {
            while (isActive) {
                delay(60.seconds)
                if (cachedPersistentQueue) {
                    saveQueueToDisk()
                }
            }
        }

        scope.launch {
            var ticks = 0
            while (isActive) {
                delay(15.seconds)
                ticks++
                if (cachedPersistentQueue) {
                    savePlayerStateToDisk()
                }
                // The episode position is a write to the song table, which re-runs every Room
                // query that reads songs (the library view models keep theirs live). Pause and
                // episode changes already save it, so this is only a crash safety net: once a
                // minute rather than every 15 s.
                val currentMetadata = player.currentMediaItem?.metadata
                // Row 258: episode positions and lengths are kept in feed time (see storedPosition).
                if (currentMetadata?.isEpisode == true && player.duration != C.TIME_UNSET) {
                    previousEpisodeDurationMs = storedDuration(currentMetadata.id, player.duration)
                    saveEpisodeLength(currentMetadata.id, previousEpisodeDurationMs)
                }
                if (currentMetadata?.isEpisode == true && player.isPlaying && player.currentPosition > 0) {
                    previousEpisodePosition = storedPosition(currentMetadata.id, player.currentPosition)
                }
                if (ticks % 4 == 0 && currentMetadata?.isEpisode == true && player.isPlaying && player.currentPosition > 0) {
                    previousEpisodePosition = storedPosition(currentMetadata.id, player.currentPosition)
                    saveEpisodePosition(currentMetadata.id, previousEpisodePosition)
                }
                historyReporters.values.forEach { it.onPlaybackTick() }
            }
        }

        // Parallel queues: auto-archive (not delete) any queue untouched for a week,
        // in place of OuterTune's hard queue-count cap. Runs once on
        // start, then every 6h — archiving is cheap and doesn't need to be more eager than that.
        applicationScope.launch {
            while (isActive) {
                runCatching { queueBoard.sweepStaleQueues() }
                    .onFailure { Timber.tag(TAG).e(it, "Failed to sweep stale queues") }
                delay(6.hours)
            }
        }
    }

    private fun createExoPlayer(prefs: Preferences? = null): ExoPlayer {
        val normalizationProcessor = VolumeNormalizationAudioProcessor()
        val eqProcessor = CustomEqualizerAudioProcessor()

        val silenceProcessor = SilenceDetectorAudioProcessor { handleLongSilenceDetected() }

        // Set initial state — use pre-read prefs when available, otherwise fall back to DataStore
        val useAudioTrackPlaybackParams = if (prefs != null) {
            val skipSilence = prefs[SkipSilenceKey] ?: false
            val instantSkip = prefs[SkipSilenceInstantKey] ?: false
            silenceProcessor.instantModeEnabled = skipSilence && instantSkip
            prefs[AudioTrackPlaybackParamsKey] ?: true
        } else {
            runBlocking {
                val skipSilence = dataStore.get(SkipSilenceKey, false)
                val instantSkip = dataStore.get(SkipSilenceInstantKey, false)
                silenceProcessor.instantModeEnabled = skipSilence && instantSkip
                dataStore.get(AudioTrackPlaybackParamsKey, true)
            }
        }

        var createdPlayer: ExoPlayer? = null
        val player =
            ExoPlayer
                .Builder(this)
                .setMediaSourceFactory(
                    createMediaSourceFactory(normalizationProcessor) { createdPlayer },
                )
                .setRenderersFactory(createRenderersFactory(normalizationProcessor, eqProcessor, silenceProcessor, useAudioTrackPlaybackParams))
                .setLoadControl(
                    // Start playback once ~750ms is buffered (media3's default is 1000ms) so first
                    // audio is audible a touch sooner. min/max/after-rebuffer match the media3 1.x
                    // defaults (50s / 50s / 2000ms) so buffering and post-stall recovery are unchanged.
                    DefaultLoadControl
                        .Builder()
                        .setBufferDurationsMs(50_000, 50_000, 750, 2_000)
                        .build(),
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    false,
                ).setSeekBackIncrementMs(5000)
                .setSeekForwardIncrementMs(5000)
                .setDeviceVolumeControlEnabled(true)
                // Wake the playback thread only when the audio sink can take more data, instead
                // of every 10 ms: that loop was the app's largest CPU cost while playing.
                .experimentalSetDynamicSchedulingEnabled(true)
                .build()
        createdPlayer = player

        playerNormalizationProcessors[player] = normalizationProcessor
        playerSilenceProcessors[player] = silenceProcessor
        playerEqualizerProcessors[player] = eqProcessor
        equalizerService.addAudioProcessor(eqProcessor)

        if (prefs != null) {
            val offload = prefs[AudioOffload] ?: false
            val crossfade = prefs[CrossfadeEnabledKey] ?: false
            player.setOffloadEnabled(if (crossfade) false else offload)
            player.skipSilenceEnabled = prefs[SkipSilenceKey] ?: false
        } else {
            player.apply {
                runBlocking {
                    val offload = dataStore.get(AudioOffload, false)
                    val crossfade = dataStore.get(CrossfadeEnabledKey, false)
                    setOffloadEnabled(if (crossfade) false else offload)
                    skipSilenceEnabled = dataStore.get(SkipSilenceKey, false)
                }
            }
        }
        val historyReporter = YouTubeHistoryReporter(
            player = player,
            // Media3 posts final stats after release, including after the service scope is cancelled.
            scope = CoroutineScope(applicationScope.coroutineContext + Dispatchers.Main),
            thresholdMs = { historyDurationMs },
            isEnabled = { !historyPaused && !YouTube.cookie.isNullOrBlank() },
            createReport = { videoId ->
                val account = Triple(YouTube.cookie, YouTube.dataSyncId, YouTube.authUser)
                val nonce = com.metrolist.innertubex.extraction.generateClientPlaybackNonce()
                // Row 258: an episode playing its ad-free upload reports against the upload, the
                // timeline the watch-time pings describe and the video YouTube then shows progress on.
                val reported = ReportedVideo(videoId) { adFreeSource.pinnedSwap(it)?.videoId }
                suspend {
                    withContext(Dispatchers.IO) {
                        val reportedId = reported.id()
                        failedUploads -= reportedId
                        val episode = database.songEntity(videoId)?.isEpisode == true
                        YouTube.registerPlayback(reportedId, nonce, episode = episode) {
                            !dataStore.get(PauseListenHistoryKey, false) &&
                                account == Triple(YouTube.cookie, YouTube.dataSyncId, YouTube.authUser)
                        }.onFailure { Timber.tag(TAG).w(it, "Playback ping failed for $reportedId") }
                            .getOrNull()
                            ?.let(::watchtimeSink)
                    }
                }
            },
            onStatsReady = this@MusicService,
        )
        historyReporters[player] = historyReporter
        if (AppLog.enabled) player.addAnalyticsListener(StartLoads(AppLog.starts))
        player.addAnalyticsListener(historyReporter.statsListener)
        player.addAnalyticsListener(historyReporter.listener)

        // Cleanup handled manually in onDestroy/release
        _playerFlow.value = player
        return player
    }

    private fun setupAudioFocusRequest() {
        audioFocusRequest =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes
                        .Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                ).setOnAudioFocusChangeListener { focusChange ->
                    handleAudioFocusChange(focusChange)
                }.setAcceptsDelayedFocusGain(true)
                .build()
    }

    /** The log: why the app itself pauses or plays, while it does. Otherwise it would read as asked for. */
    private var soundReason: String? = null

    private inline fun becauseOfSound(why: String, action: () -> Unit) {
        soundReason = why
        try {
            action()
        } finally {
            soundReason = null
        }
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        if (AppLog.enabled) {
            AppLog.event(
                "audio.focus",
                "change" to audioFocusName(focusChange),
                "playing" to player.isPlaying,
                "song" to player.currentMediaItem?.mediaId,
            )
        }
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            -> {
                hasAudioFocus = true
                audioFocusVolumeMultiplier.value = 1f

                if (wasPlayingBeforeAudioFocusLoss && !player.isPlaying && !reentrantFocusGain) {
                    reentrantFocusGain = true
                    scope.launch {
                        delay(300)
                        if (hasAudioFocus && wasPlayingBeforeAudioFocusLoss && !player.isPlaying) {
                            if (castConnectionHandler?.isCasting?.value != true) {
                                becauseOfSound("interruption_over") { player.play() }
                            }
                            wasPlayingBeforeAudioFocusLoss = false
                        }
                        reentrantFocusGain = false
                    }
                }

                applyEffectiveVolume()
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 1f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                val leftAt =
                    FocusRetry
                        .Place(player.currentMediaItem?.mediaId, player.currentMediaItemIndex, player.currentPosition)
                        .takeIf { player.isPlaying }
                if (player.isPlaying) {
                    becauseOfSound("interrupted") { player.pause() }
                }
                abandonAudioFocus()
                lastAudioFocusState = focusChange
                if (leftAt != null) {
                    lossGeneration = boardQueueGeneration
                    lossWithSleepTimer = sleepTimer?.isActive == true
                    focusRetry.lost(leftAt)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // A call, say. Android gives the sound back itself.
                focusRetry.stop("lost_for_a_moment")
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 1f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                if (player.isPlaying) {
                    becauseOfSound("interrupted") { player.pause() }
                }
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasAudioFocus = false
                audioFocusVolumeMultiplier.value = 0.2f
                wasPlayingBeforeAudioFocusLoss = player.isPlaying
                if (player.isPlaying) {
                    applyEffectiveVolume()
                }
                lastAudioFocusState = focusChange
            }

            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                hasAudioFocus = true
                audioFocusVolumeMultiplier.value = 1f
                applyEffectiveVolume()
                lastAudioFocusState = focusChange
            }
        }
    }

    // What was going on when the sound was lost, for soundRetryObstacle().
    private var lossGeneration = 0
    private var lossWithSleepTimer = false

    private val focusRetry =
        FocusRetry(
            clock = { android.os.SystemClock.elapsedRealtime() },
            later = { delayMs, action ->
                scope.launch {
                    delay(delayMs)
                    action()
                }
            },
            obstacle = ::soundRetryObstacle,
            ask = ::askForSoundAgain,
            play = { becauseOfSound("asked_again") { player.play() } },
            putBack = { place ->
                if (player.currentMediaItemIndex == place.index && player.currentMediaItem?.mediaId == place.song) {
                    moveByApp { player.seekTo(place.index, place.positionMs) }
                }
            },
            log = { AppLog.event("focus.retry", *it.toTypedArray()) },
        )

    /**
     * The car asks to play: if something takes the sound in the first seconds, it is asked for again.
     * [sid]: the request's id in the log, or null for a plain Play of what is loaded, which has none.
     */
    fun onCarStart(sid: Int?) = focusRetry.started(sid)

    private fun soundRetryObstacle(answer: (String?) -> Unit) {
        scope.launch {
            // Leaving the car takes the sound too, and nothing else tells: no answer in time counts as gone.
            val reading =
                applicationScope.async(Dispatchers.IO) {
                    runCatching { CarConnection.type(this@MusicService) }.getOrDefault(CarConnection.NONE)
                }
            val car = withTimeoutOrNull(CAR_ANSWER_MS) { reading.await() } ?: CarConnection.NONE
            answer(
                when {
                    car == CarConnection.NONE -> "car_gone"
                    audioManager.mode != AudioManager.MODE_NORMAL -> "call"
                    castConnectionHandler?.isCasting?.value == true -> "casting"
                    isListenTogetherGuest() -> "guest"
                    lossGeneration != boardQueueGeneration || player.mediaItemCount == 0 -> "another_start"
                    lossWithSleepTimer && sleepTimer?.isActive != true -> "sleep_timer"
                    dataStore.get(PauseOnMute, false) && (player.isDeviceMuted || player.deviceVolume == 0) -> "muted"
                    else -> null
                },
            )
        }
    }

    /** The sound now or not at all: Android giving it later could start the music long after. */
    private fun askForSoundAgain(): FocusRetry.Answer {
        val request = audioFocusRequest ?: return FocusRetry.Answer.REFUSED
        wasPlayingBeforeAudioFocusLoss = false
        val result = audioManager.requestAudioFocus(request)
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> FocusRetry.Answer.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                audioManager.abandonAudioFocusRequest(request)
                FocusRetry.Answer.LATER
            }
            else -> FocusRetry.Answer.REFUSED
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true

        audioFocusRequest?.let { request ->
            val result = audioManager.requestAudioFocus(request)
            hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            return hasAudioFocus
        }
        return false
    }

    private fun abandonAudioFocus() {
        if (hasAudioFocus) {
            audioFocusRequest?.let { request ->
                audioManager.abandonAudioFocusRequest(request)
                hasAudioFocus = false
            }
        }
    }

    private fun clearPersistedQueueFiles() {
        runCatching { filesDir.resolve(PERSISTENT_QUEUE_FILE).delete() }
        runCatching { filesDir.resolve(PERSISTENT_AUTOMIX_FILE).delete() }
        runCatching { filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE).delete() }
        lastSavedPlayerState = null
    }

    private fun isDownloadedForOffline(mediaId: String): Boolean =
        downloadUtil.downloads.value[mediaId]?.state == Download.STATE_COMPLETED

    /**
     * FletchTunes offline mode. With no network, a queue item that isn't downloaded can't play,
     * so move to the next downloaded one in play order (honouring shuffle), or pause if none is
     * left. Returns true if it moved or paused, false when there was nothing to do.
     */
    private fun skipUnplayableWhileOffline(): Boolean {
        if (isNetworkConnected.value || connectivityObserver.isCurrentlyConnected()) return false
        val current = player.currentMediaItem ?: return false
        if (isDownloadedForOffline(current.mediaId)) return false
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return false
        val shuffle = player.shuffleModeEnabled
        var index = timeline.getNextWindowIndex(player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, shuffle)
        while (index != C.INDEX_UNSET) {
            if (isDownloadedForOffline(player.getMediaItemAt(index).mediaId)) {
                Timber.tag(TAG).d("Offline: skipping %s, not downloaded", current.mediaId)
                player.seekTo(index, 0L)
                return true
            }
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
        Timber.tag(TAG).d("Offline: nothing downloaded left in the queue, pausing")
        player.pause()
        return true
    }

    private fun waitOnNetworkError() {
        if (waitingForNetworkConnection.value) return

        // Always arm the reconnect listener (connectivityObserver.networkStatus.collect)
        // before anything else can return early. Previously, hitting MAX_RETRY_COUNT while
        // still offline called stopOnError() and returned WITHOUT setting
        // waitingForNetworkConnection = true. That meant the "isConnected && waitingFor...
        // -> triggerRetry()" listener never fired once the network actually came back —
        // the player was left paused in a post-error state, and since ExoPlayer requires an
        // explicit prepare() after a fatal error before play() does anything, no song would
        // play again until the app was killed and relaunched (which recreates the player).
        waitingForNetworkConnection.value = true
        pausedDueToNetworkError = false

        if (retryCount >= MAX_RETRY_COUNT) {
            Timber.tag(TAG).w("Max retry count ($MAX_RETRY_COUNT) reached, pausing until network returns")
            pausedDueToNetworkError = true
            stopOnError()
            retryCount = 0
            // Don't schedule another backoff job — we're out of attempts for now — but stay
            // "waiting" so the connectivity listener can still auto-resume on reconnect.
            retryJob?.cancel()
            return
        }

        retryJob?.cancel()
        retryJob =
            scope.launch {
                // Exponential backoff: 3s, 6s, 12s, 24s... max 30s
                val delayMs = minOf(3000L * (1 shl retryCount), 30000L)
                Timber.tag(TAG).d("Waiting ${delayMs}ms before retry attempt ${retryCount + 1}/$MAX_RETRY_COUNT")
                delay(delayMs)

                if (isNetworkConnected.value && waitingForNetworkConnection.value) {
                    retryCount++
                    triggerRetry()
                }
                // If still offline when the timer fires, just let the job end — we stay
                // "waiting" and the connectivityObserver listener (not this job) is what
                // will catch the eventual reconnection and call triggerRetry().
            }
    }

    private fun triggerRetry() {
        waitingForNetworkConnection.value = false
        retryJob?.cancel()
        val shouldResumePlayback = pausedDueToNetworkError
        pausedDueToNetworkError = false

        if (player.currentMediaItem != null) {
            // After 3+ failed retries, try to refresh the stream URL by seeking to current position
            // This forces ExoPlayer to re-resolve the data source and get a fresh URL
            if (retryCount > 3) {
                Timber.tag(TAG).d("Retry count > 3, attempting to refresh stream URL")
                val currentPosition = player.currentPosition
                player.seekTo(player.currentMediaItemIndex, currentPosition)
            }
            player.prepare()
            if (shouldResumePlayback) {
                // We explicitly paused this ourselves (stopOnError) purely because of the
                // network outage — playWhenReady is now false, so prepare() alone would just
                // sit there "ready but paused" until the user manually pressed play again on
                // this exact item. Resume explicitly so reconnecting actually resumes audio.
                player.playWhenReady = true
            }
            // Otherwise (we never force-paused), leave playWhenReady as-is and let the
            // player auto-resume on its own — this avoids stealing audio focus on ordinary
            // mid-stream retries where the user never lost the "should be playing" intent.
        }
    }

    private fun skipOnError() {
        /**
         * Auto skip to the next media item on error.
         *
         * To prevent a "runaway diesel engine" scenario, force the user to take action after
         * too many errors come up too quickly. Pause to show player "stopped" state
         */
        consecutivePlaybackErr += 2
        val nextWindowIndex = player.nextMediaItemIndex

        if (consecutivePlaybackErr <= MAX_CONSECUTIVE_ERR && nextWindowIndex != C.INDEX_UNSET) {
            player.seekTo(nextWindowIndex, C.TIME_UNSET)
            player.prepare()
            if (castConnectionHandler?.isCasting?.value != true) {
                player.play()
            }
            return
        }

        player.pause()
        consecutivePlaybackErr = 0
    }

    private fun stopOnError() {
        player.pause()
    }

    private fun updateNotification(isLiked: Boolean? = currentSong.value?.song?.let { if (it.isEpisode) it.inLibrary != null else it.liked }) {
        mediaSession?.setCustomLayout(
            listOf(
                CommandButton
                    .Builder()
                    .setDisplayName(getString(if (player.shuffleModeEnabled) R.string.action_shuffle_off else R.string.action_shuffle_on))
                    .setIconResId(if (player.shuffleModeEnabled) R.drawable.shuffle_on else R.drawable.shuffle)
                    .setSessionCommand(CommandToggleShuffle)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(
                        getString(
                            if (isLiked == true) {
                                R.string.action_remove_like
                            } else {
                                R.string.action_like
                            },
                        ),
                    ).setIconResId(if (isLiked == true) R.drawable.ic_heart else R.drawable.ic_heart_outline)
                    .setSessionCommand(CommandToggleLike)
                    .setEnabled(currentSong.value != null)
                    .build(),
                // FletchTunes: Android Auto shows the first custom actions on the bar and the rest
                // under its overflow, so shuffle, like and start radio come first.
                CommandButton
                    .Builder()
                    .setDisplayName(getString(R.string.start_radio))
                    .setIconResId(R.drawable.radio)
                    .setSessionCommand(CommandToggleStartRadio)
                    .setEnabled(currentSong.value != null)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(
                        getString(
                            when (player.repeatMode) {
                                REPEAT_MODE_OFF -> R.string.repeat_mode_off
                                REPEAT_MODE_ONE -> R.string.repeat_mode_one
                                REPEAT_MODE_ALL -> R.string.repeat_mode_all
                                else -> throw IllegalStateException()
                            },
                        ),
                    ).setIconResId(
                        when (player.repeatMode) {
                            REPEAT_MODE_OFF -> R.drawable.repeat
                            REPEAT_MODE_ONE -> R.drawable.repeat_one_on
                            REPEAT_MODE_ALL -> R.drawable.repeat_on
                            else -> throw IllegalStateException()
                        },
                    ).setSessionCommand(CommandToggleRepeatMode)
                    .build(),
                CommandButton
                    .Builder()
                    .setDisplayName(getString(R.string.android_auto_target_playlist))
                    .setIconResId(R.drawable.playlist_add)
                    .setSessionCommand(CommandAddToTargetPlaylist)
                    .setEnabled(currentSong.value != null)
                    .build(),
            ),
        )
    }

    /**
     * Registers / refreshes song metadata (title, duration, isVideo, related songs)
     * for [mediaId]. Pure metadata bookkeeping only — does NOT touch [dateDownload].
     *
     * Looks across player, secondaryPlayer and fadingPlayer so metadata is still
     * found correctly while a crossfade swap is in progress.
     *
     * Safe to call frequently (e.g. on every dataSpec resolution) since it no longer
     * has any side effect tied to caching completeness.
     */
    private suspend fun recoverSong(
        mediaId: String,
        playbackData: InnerTubeXPlayer.PlaybackData? = null,
    ) {
        val song = database.song(mediaId).first()
        val mediaMetadata =
            withContext(Dispatchers.Main) {
                player.findNextMediaItemById(mediaId)?.metadata
                    ?: secondaryPlayer?.findNextMediaItemById(mediaId)?.metadata
                    ?: fadingPlayer?.findNextMediaItemById(mediaId)?.metadata
            }

        if (mediaMetadata == null && song == null) return

        val duration =
            song?.song?.duration?.takeIf { it != -1 }
                ?: mediaMetadata?.duration?.takeIf { it != -1 }
                ?: (
                    playbackData?.videoDetails
                )?.lengthSeconds?.toInt()
                ?: -1

        database.query {
            if (mediaMetadata != null && (song == null || song.orderedArtists.isEmpty())) {
                insert(mediaMetadata.copy(duration = duration))
            }
            if (song != null) {
                var updatedSong = song.song
                if (song.song.duration == -1) {
                    updatedSong = updatedSong.copy(duration = duration)
                }
                if (mediaMetadata != null && song.song.isVideo != mediaMetadata.isVideoSong) {
                    updatedSong = updatedSong.copy(isVideo = mediaMetadata.isVideoSong)
                }
                if (updatedSong != song.song) {
                    update(updatedSong)
                }
            }
        }

        // Related songs only feed the Home screen's recommendations: two requests per song.
        if (BuildConfig.DISCOVERY_FEATURES && !database.hasRelatedSongs(mediaId)) {
            val relatedEndpoint =
                YouTube.next(WatchEndpoint(videoId = mediaId)).getOrNull()?.relatedEndpoint
                    ?: return
            val relatedPage = YouTube.related(relatedEndpoint).getOrNull() ?: return
            database.query {
                relatedPage.songs
                    .map(SongItem::toMediaMetadata)
                    .onEach(::insert)
                    .map {
                        RelatedSongMap(
                            songId = mediaId,
                            relatedSongId = it.id,
                        )
                    }.forEach(::insert)
            }
        }
    }

    /**
     * Launches [recoverSong] for [mediaId] unless a call for the same mediaId is
     * already in flight, in which case this is a no-op.
     *
     * recoverSong() is called from resolveDataSpec() on every dataSpec/chunk
     * resolution rather than once per song, so without this guard a heavily
     * fragmented (e.g. long-cached) file can fan out dozens of redundant,
     * concurrent recoverSong() coroutines — each doing a Room read, a hop to
     * Dispatchers.Main, and a Room transaction — for work that's already done
     * after the first one completes. Always call this instead of launching
     * recoverSong() directly.
     */
    private fun recoverSongDeduped(
        mediaId: String,
        playbackData: InnerTubeXPlayer.PlaybackData? = null,
    ) {
        if (!recoveringSongs.add(mediaId)) return
        scope.launch(Dispatchers.IO) {
            try {
                recoverSong(mediaId, playbackData)
            } finally {
                recoveringSongs.remove(mediaId)
            }
        }
    }

    /**
     * Marks [mediaId] as belonging to the Cache Playlist by setting [dateDownload],
     * but ONLY if the full file (byte 0 through contentLength) is actually present
     * in playerCache. This must only be called from a genuine "track finished
     * naturally" signal (see onMediaItemTransition's AUTO-reason handling) —
     * never from raw dataSpec/chunk resolution, since the player's background
     * prefetch can finish downloading a short file in seconds, long before the
     * user has actually listened to it (or even if they skipped away early).
     *
     * No-op if already marked downloaded, or if the file's content length is unknown.
     */
    private suspend fun markCachedIfFullyDownloaded(mediaId: String) {
        val song = database.song(mediaId).first() ?: return
        if (song.song.dateDownload != null || song.song.isDownloaded) return
        val contentLength =
            song.format?.contentLength
                ?: ContentMetadata
                    .getContentLength(playerCache.getContentMetadata(mediaId))
                    .takeIf { it > 0L }
                ?: return
        if (!playerCache.isCached(mediaId, 0, contentLength)) {
            delay(1_000)
            if (!playerCache.isCached(mediaId, 0, contentLength)) return
        }
        database.query {
            update(song.song.copy(dateDownload = java.time.LocalDateTime.now()))
        }
    }

    /** The log: start [sid] is about to play [song]. Sound from a cast device is not the player's, so that ends it. */
    private fun logStartReady(sid: Int?, song: String?, playing: Boolean = false) {
        if (castConnectionHandler?.isCasting?.value == true) {
            AppLog.starts.end(sid, "on_cast_device")
        } else {
            AppLog.starts.ready(sid, song, playing)
        }
    }

    fun playQueue(
        queue: Queue,
        playWhenReady: Boolean = true,
        restoringQueue: Boolean = false,
        // Parallel queues: when resuming a specific QueueBoard row (cold-start restore, or
        // switching to a queue from the Queues tab), pass its id here so this reuses that exact
        // row via queueBoard.switchTo() instead of going through startQueue()'s sourceKey
        // lookup - which can miss (e.g. a null-sourceKey ad hoc queue) and mint a duplicate row.
        resumeBoardQueueId: String? = null,
        // Parallel queues: always mint a new QueueBoard row instead of reusing the one for this
        // queue's source. Used by every "shuffle play" entry point, which should start a fresh
        // queue and never reset an existing one's progress.
        newBoardQueue: Boolean = false,
        // FletchTunes: start with shuffle on. Pass the songs in their real order: the queue keeps
        // that order (shuffle off returns to it) and a shuffle order is chosen once, here.
        // With resumeBoardQueueId, a queue that was not shuffled keeps its song and position and
        // the rest is shuffled.
        shuffle: Boolean = false,
        // Row 260: the playlist this queue is made from, whatever kind of queue loads it.
        boardSourceKey: String? = null,
    ) {
        if (taskCleared) return
        // A queue put back without playing it (a cold start) is not a start.
        val sid =
            if (restoringQueue || !playWhenReady) {
                AppLog.starts.currentId()
            } else {
                AppLog.starts.begin(
                    from = "app",
                    kind = if (resumeBoardQueueId != null) "queue" else if (queue.isSingleSong) "song" else "list",
                    list = boardSourceKey ?: queue.queueSourceKey ?: resumeBoardQueueId,
                    song = (queue.preloadItem ?: queue.singleSong)?.id,
                    shuffle = shuffle,
                )
            }
        if (!playerInitialized.value) {
            Timber.tag(TAG).w("playQueue called before player initialization, queuing request")
            scope.launch(AppLog.starts.carry(sid)) {
                playerInitialized.first { it }
                playQueue(queue, playWhenReady, restoringQueue, resumeBoardQueueId, newBoardQueue, shuffle, boardSourceKey)
            }
            return
        }
        // FletchTunes: one episode started on its own goes into the pinned Podcasts
        // queue rather than a queue of its own. Shuffle play, a resumed queue and a Listen
        // Together guest keep the old path.
        if (!restoringQueue && resumeBoardQueueId == null && !newBoardQueue && !shuffle) {
            val listenTogetherGuest =
                ::listenTogetherManager.isInitialized && listenTogetherManager.isInRoom && !listenTogetherManager.isHost
            val episode = if (listenTogetherGuest) null else queue.podcastEpisodeToStart()
            if (episode != null) {
                AppLog.starts.within(sid) { playInPodcastQueue(episode, playWhenReady) }
                return
            }
            // One song on its own plays in "Single songs", by the same exceptions.
            if (!listenTogetherGuest && queue.isSingleSong) {
                AppLog.starts.within(sid) { playSingleSong(queue, playWhenReady) }
                return
            }
        }
        // Detach from the outgoing QueueBoard row *before* the player's items change. Otherwise
        // the EVENT_TIMELINE_CHANGED fired by setMediaItem(s) below reaches
        // syncActiveQueueToBoard() while activeQueueBoardId still names the old queue, and the
        // new source's songs overwrite that queue (FletchTunes bug 1). The new id is set once
        // the new row exists, further down. Save where the outgoing queue was up to first, so
        // switching back to it resumes mid-song (FletchTunes bug 4).
        recordActiveQueuePlayback()
        activeQueueBoardId = null
        val generation = ++boardQueueGeneration
        val placeAlreadyRead = episodePlaceRead
        episodePlaceRead = false

        startedSuggestions.clear()
        chosenSongs.clear()
        // Suggestions belong to the queue being replaced. A cold-start restore keeps the
        // Autoplay list that onCreate() read back from persistent_automix.data.
        pendingAutoplayItem = null
        pendingAutoplayIndex.value = -1
        autoplaySource = null
        if (!restoringQueue) automixItems.value = emptyList()
        pendingSessionQueue = null

        currentQueue = queue
        queueTitle = null
        val persistShuffleAcrossQueues = dataStore.get(PersistentShuffleAcrossQueuesKey, false)
        if (!persistShuffleAcrossQueues && !restoringQueue) {
            player.shuffleModeEnabled = false
        }
        if (resumeBoardQueueId != null) {
            // A saved queue is stored in play order. If it was shuffled, its saved shuffle order
            // is put back below; it is never reshuffled.
            player.shuffleModeEnabled = false
        }
        originalQueueSize = 0
        if (queue.preloadItem != null) {
            logStartReady(sid, queue.preloadItem!!.id)
            AppLog.starts.timed(sid, "set_items", "songs" to 1) { player.setMediaItem(queue.preloadItem!!.toMediaItem()) }
            AppLog.starts.timed(sid, "prepare") { player.prepare() }
            player.playWhenReady = playWhenReady
        }
        val loading = scope.launch(SilentHandler + AppLog.starts.carry(sid)) {
            var initialStatus =
                withContext(Dispatchers.IO) {
                    queue
                        .getInitialStatus()
                        .filterExplicit(dataStore.get(HideExplicitKey, false))
                        .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
                }
            if (queue.preloadItem != null && player.playbackState == STATE_IDLE) return@launch
            if (generation != boardQueueGeneration) return@launch
            // A resumed queue that was shuffled: put its songs back in their real order and
            // restore the exact shuffle order it had (FletchTunes).
            val savedShuffleOrder =
                resumeBoardQueueId?.let { id ->
                    withContext(Dispatchers.IO) {
                        runCatching { queueBoard.savedShuffleOrder(id, initialStatus.items.size) }.getOrNull()
                    }
                }
            if (generation != boardQueueGeneration) return@launch
            if (savedShuffleOrder != null) {
                val inRealOrder = arrayOfNulls<MediaItem>(savedShuffleOrder.size)
                savedShuffleOrder.forEachIndexed { playPos, realIndex -> inRealOrder[realIndex] = initialStatus.items[playPos] }
                initialStatus =
                    initialStatus.copy(
                        items = inRealOrder.map { it!! },
                        mediaItemIndex = savedShuffleOrder[initialStatus.mediaItemIndex.coerceIn(0, savedShuffleOrder.size - 1)],
                    )
            } else if (shuffle && resumeBoardQueueId == null && queue.preloadItem == null && initialStatus.items.isNotEmpty()) {
                // Start on a random song; the rest of the shuffle order is chosen below.
                initialStatus = initialStatus.copy(mediaItemIndex = initialStatus.items.indices.random(), position = 0L)
            }
            if (initialStatus.title != null) {
                queueTitle = initialStatus.title
            }
            AppLog.starts.queueLoaded(sid, initialStatus.items.size, initialStatus.title)
            if (initialStatus.items.isEmpty()) {
                AppLog.starts.end(sid, "nothing_found")
                return@launch
            }
            // A queue opened on an episode starts where the episode was left, as restoreEpisodePosition
            // would otherwise move it to a moment later, opening the audio again.
            if (queue.preloadItem == null && !placeAlreadyRead) {
                val episode = initialStatus.items.getOrNull(initialStatus.mediaItemIndex.coerceAtLeast(0))?.metadata?.takeIf { it.isEpisode }
                val place = episode?.let { knownStartPlace(it) }
                if (generation != boardQueueGeneration) return@launch
                if (episode != null && place != null) {
                    placedStart = episode.id to place
                    initialStatus = initialStatus.copy(position = place)
                }
            }
            // Track original queue size for shuffle playlist first feature
            originalQueueSize = initialStatus.items.size
            if (queue.preloadItem != null) {
                player.addMediaItems(
                    0,
                    initialStatus.items.subList(0, initialStatus.mediaItemIndex),
                )
                player.addMediaItems(
                    initialStatus.items.subList(
                        initialStatus.mediaItemIndex + 1,
                        initialStatus.items.size,
                    ),
                )
            } else {
                logStartReady(sid, initialStatus.items.getOrNull(initialStatus.mediaItemIndex.coerceAtLeast(0))?.mediaId)
                AppLog.starts.timed(sid, "set_items", "songs" to initialStatus.items.size, "from_ms" to initialStatus.position) {
                    player.setMediaItems(
                        initialStatus.items,
                        if (initialStatus.mediaItemIndex >
                            0
                        ) {
                            initialStatus.mediaItemIndex
                        } else {
                            0
                        },
                        initialStatus.position,
                    )
                }
                AppLog.starts.timed(sid, "prepare") { player.prepare() }
                player.playWhenReady = playWhenReady
            }

            when {
                savedShuffleOrder != null -> enableShuffleWithOrder(savedShuffleOrder)
                shuffle -> enableShuffleWithOrder(null)
                player.shuffleModeEnabled -> {
                    val shufflePlaylistFirst = dataStore.get(ShufflePlaylistFirstKey, false)
                    applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, shufflePlaylistFirst)
                }
            }

            // Radio, related and automix songs that came with the source go to Autoplay, never
            // into the queue (FletchTunes).
            // A saved album queue is loaded as a plain list, so what follows the album comes from
            // its key, whichever way it was opened. A cold start keeps its saved Autoplay list and
            // only tops it up from there.
            val suggestionsKey = boardSourceKey ?: queue.queueSourceKey
            if (restoringQueue) {
                autoplaySource = suggestionsAfter(queue, suggestionsKey)
            } else {
                adoptSuggestions(queue, initialStatus.suggestions, suggestionsKey)
            }

            // Parallel queues: starting (or restarting) a source creates/reuses its own queue
            // rather than silently replacing whatever board entry was active before, per
            // OuterTune's model (FLETCHTUNES-QUEUES.md Phase 2b). Restored queues keep their
            // existing board id instead of minting a new row.
            val boardItems = initialStatus.items.mapNotNull { it.metadata }
            if (boardItems.isNotEmpty() && generation == boardQueueGeneration) {
                if (resumeBoardQueueId != null) {
                    // Resuming a known row (cold-start restore, or the Queues tab switching to
                    // an existing queue): reuse it by id, don't go through the sourceKey lookup
                    // in startQueue() below, which can fail to match (e.g. a null-sourceKey ad
                    // hoc queue) and mint a duplicate row instead of reusing this one.
                    activeQueueBoardId = resumeBoardQueueId
                    settledBoardGeneration = generation
                    logLoaded(sid, if (restoringQueue) "put_back" else "resumed", resumeBoardQueueId, initialStatus.title ?: queueTitle, initialStatus)
                    // Shuffle was turned on just now, while the row was detached: save it.
                    if (shuffle && savedShuffleOrder == null) syncActiveQueueToBoard()
                    applicationScope.launch(Dispatchers.IO) {
                        runCatching { queueBoard.switchTo(resumeBoardQueueId) }
                            .onFailure { Timber.tag(TAG).e(it, "Failed to mark resumed queue active") }
                    }
                } else {
                    // player.shuffleModeEnabled must be read here, on the main thread (playQueue's
                    // coroutine runs with SilentHandler/Main), NOT inside the Dispatchers.IO block
                    // below - ExoPlayer throws IllegalStateException ("Player is accessed on the
                    // wrong thread") if touched off the application thread. That exception was being
                    // swallowed by runCatching, so queueBoard.startQueue() silently never ran on
                    // every single playQueue() call - the actual cause of the queue/queue_song_map
                    // tables staying empty, not a timing/race issue.
                    val shuffled = player.shuffleModeEnabled
                    val sourceKey = boardSourceKey ?: if (newBoardQueue) null else queue.queueSourceKey
                    applicationScope.launch(Dispatchers.IO) {
                        runCatching {
                            queueBoard.startQueue(
                                sourceKey = sourceKey,
                                title = initialStatus.title ?: queueTitle ?: "Queue",
                                items = boardItems,
                                startIndex = initialStatus.mediaItemIndex,
                                shuffled = shuffled,
                            ).also { id -> playlistQueues.recordStart(id, sourceKey, boardItems.map { it.id }) }
                        }.onSuccess { id ->
                            withContext(Dispatchers.Main) {
                                // A newer playQueue() may have started while this row was being
                                // written; only the latest queue gets to be the active one.
                                if (generation != boardQueueGeneration) return@withContext
                                activeQueueBoardId = id
                                settledBoardGeneration = generation
                                logLoaded(sid, "started", id, initialStatus.title ?: queueTitle, initialStatus)
                                playlistChecks.trySend(Unit)
                                // Catch up on anything the player changed while the row was
                                // being created (e.g. a radio queue's first extra page).
                                syncActiveQueueToBoard()
                            }
                        }.onFailure { Timber.tag(TAG).e(it, "Failed to record queue in QueueBoard") }
                    }
                }
            }
        }
        loading.invokeOnCompletion { AppLog.starts.threw(sid, it) }
    }

    fun adoptQueue(queue: Queue, title: String? = null, initialQueueSize: Int = 0) {
        currentQueue = queue
        queueTitle = title
        originalQueueSize = initialQueueSize
    }

    /**
     * Puts a source's suggestions in the Autoplay list and, when the source's further pages are
     * suggestions too, lets maybeLoadMoreAutoplay() page through it. [sourceKey]: what the queue is
     * saved under, for an album whose songs did not come from its radio (see [suggestionsAfter]).
     * Must run on the main thread.
     */
    private fun adoptSuggestions(queue: Queue, suggestions: List<MediaItem>, sourceKey: String? = null) {
        suggestionsAfter(queue, sourceKey)?.let { autoplaySource = it }
        if (suggestions.isNotEmpty()) {
            val inPlayer = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
            // Distinct ids: the Queue sheet keys the Autoplay rows by mediaId.
            automixItems.value =
                (suggestions + automixItems.value).filter { it.mediaId !in inPlayer }.distinctBy { it.mediaId }
        }
        maybePromoteAutoplay()
    }

    // Set while shuffle is being switched on with an order chosen by the caller, so
    // onShuffleModeEnabledChanged() does not replace that order with a fresh random one.
    private var skipNextShuffleReorder = false

    /**
     * Turns shuffle on with [order] (media item indices in play order), or with a fresh random
     * order that starts at the current song when [order] is null. The songs keep their real
     * order, so turning shuffle off returns to it. Must run on the main thread.
     */
    private fun enableShuffleWithOrder(order: IntArray?) {
        if (player.mediaItemCount == 0) return
        if (!player.shuffleModeEnabled) {
            skipNextShuffleReorder = true
            player.shuffleModeEnabled = true
        }
        if (order != null && order.size == player.mediaItemCount) {
            player.setShuffleOrder(DefaultShuffleOrder(order, System.currentTimeMillis()))
        } else {
            applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, shufflePlaylistFirst = false)
        }
    }

    /**
     * After songs were appended at [firstNewIndex], keeps the existing shuffle order exactly as
     * it was and adds the new songs, shuffled among themselves, at the end of it. Used for
     * "Add to queue" and for the next page of a playlist, which must never reshuffle what is
     * already there (FletchTunes). [inOrder] adds the new songs in their own order instead, so
     * two devices that each add them end up with the same queue. Must run on the main thread.
     */
    private fun appendToShuffleOrder(firstNewIndex: Int, inOrder: Boolean = false) {
        if (!player.shuffleModeEnabled) return
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        val count = timeline.windowCount
        if (firstNewIndex !in 0 until count) return
        val order = ArrayList<Int>(count)
        var index = timeline.getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET && order.size < count) {
            if (index < firstNewIndex) order += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        order += (firstNewIndex until count).let { if (inOrder) it.toList() else it.shuffled() }
        if (order.size != count) return
        player.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.currentTimeMillis()))
    }

    /**
     * A queue that Android Auto or a voice "play from search" is about to set through
     * the media session, which bypasses playQueue(). Consumed by onEvents() once the player
     * holds those songs.
     */
    private class SessionQueueRequest(
        val queue: Queue,
        val title: String?,
        val firstMediaId: String?,
        val size: Int,
        val shuffle: Boolean,
        val suggestions: List<MediaItem>,
        val generation: Int,
    )

    private var pendingSessionQueue: SessionQueueRequest? = null

    /**
     * Called by MediaLibrarySessionCallback.onSetMediaItems() just before the session replaces
     * the player's songs with [items] (in their real order). Does what playQueue() does around
     * that: detaches the outgoing QueueBoard row so it is not overwritten, drops the old
     * suggestions, and once the songs are in, starts a QueueBoard row, turns shuffle on with
     * one fixed order when [shuffle] is set, and puts [suggestions] in Autoplay.
     */
    fun prepareSessionQueue(
        queue: Queue,
        title: String?,
        items: List<MediaItem>,
        shuffle: Boolean = false,
        suggestions: List<MediaItem> = emptyList(),
    ) {
        recordActiveQueuePlayback()
        activeQueueBoardId = null
        val generation = ++boardQueueGeneration
        startedSuggestions.clear()
        chosenSongs.clear()
        pendingAutoplayItem = null
        pendingAutoplayIndex.value = -1
        autoplaySource = null
        automixItems.value = emptyList()
        currentQueue = queue
        queueTitle = title
        originalQueueSize = items.size
        if (!dataStore.get(PersistentShuffleAcrossQueuesKey, false)) player.shuffleModeEnabled = false
        pendingSessionQueue =
            SessionQueueRequest(queue, title, items.firstOrNull()?.mediaId, items.size, shuffle, suggestions, generation)
    }

    private fun consumeSessionQueue() {
        val request = pendingSessionQueue ?: return
        if (request.generation != boardQueueGeneration) {
            pendingSessionQueue = null
            return
        }
        if (player.mediaItemCount != request.size || player.getMediaItemAt(0).mediaId != request.firstMediaId) return
        pendingSessionQueue = null
        if (request.shuffle) enableShuffleWithOrder(null)
        adoptSuggestions(request.queue, request.suggestions, request.queue.queueSourceKey)
        val items = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).metadata }
        if (items.isEmpty()) return
        val startIndex = player.currentMediaItemIndex
        val shuffled = player.shuffleModeEnabled
        // A playlist or album keeps its one queue however it is started (row 260); an artist does not.
        val sourceKey = request.queue.queueSourceKey?.takeIf { !request.shuffle || isPlaylistKey(it) || isAlbumKey(it) }
        applicationScope.launch(Dispatchers.IO) {
            runCatching {
                queueBoard.startQueue(
                    sourceKey = sourceKey,
                    title = request.title ?: "Queue",
                    items = items,
                    startIndex = startIndex,
                    shuffled = shuffled,
                ).also { id -> playlistQueues.recordStart(id, sourceKey, items.map { it.id }) }
            }.onSuccess { id ->
                withContext(Dispatchers.Main) {
                    if (request.generation != boardQueueGeneration) return@withContext
                    activeQueueBoardId = id
                    settledBoardGeneration = request.generation
                    playlistChecks.trySend(Unit)
                    syncActiveQueueToBoard()
                }
            }.onFailure { Timber.tag(TAG).e(it, "Failed to record session queue in QueueBoard") }
        }
    }

    fun startRadioSeamlessly() {
        if (!playerInitialized.value) {
            Timber.tag(TAG).w("startRadioSeamlessly called before player initialization")
            return
        }

        val currentMediaMetadata = player.currentMetadata ?: return

        val currentIndex = player.currentMediaItemIndex
        val currentMediaId = currentMediaMetadata.id

        scope.launch(SilentHandler) {
            // Use simple videoId to let YouTube personalize recommendations
            val radioQueue =
                YouTubeQueue(
                    endpoint =
                        WatchEndpoint(
                            videoId = currentMediaId,
                        ),
                )

            try {
                val initialStatus =
                    withContext(Dispatchers.IO) {
                        radioQueue
                            .getInitialStatus()
                            .filterExplicit(dataStore.get(HideExplicitKey, false))
                            .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
                    }

                if (initialStatus.title != null) {
                    queueTitle = initialStatus.title
                }

                val radioItems =
                    initialStatus.items.filter { item ->
                        item.mediaId != currentMediaId
                    }

                if (radioItems.isNotEmpty()) {
                    val itemCount = player.mediaItemCount

                    if (itemCount > currentIndex + 1) {
                        player.removeMediaItems(currentIndex + 1, itemCount)
                    }

                    player.addMediaItems(currentIndex + 1, radioItems)
                    if (player.shuffleModeEnabled) {
                        val shufflePlaylistFirst = dataStore.get(ShufflePlaylistFirstKey, false)
                        applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, shufflePlaylistFirst)
                    }
                }

                currentQueue = radioQueue
            } catch (e: Exception) {
                try {
                    val nextResult =
                        withContext(Dispatchers.IO) {
                            YouTube.next(WatchEndpoint(videoId = currentMediaId)).getOrNull()
                        }
                    nextResult?.relatedEndpoint?.let { relatedEndpoint ->
                        val relatedPage =
                            withContext(Dispatchers.IO) {
                                YouTube.related(relatedEndpoint).getOrNull()
                            }
                        relatedPage?.songs?.let { songs ->
                            val radioItems =
                                songs
                                    .filter { it.id != currentMediaId }
                                    .map { it.toMediaItem() }
                                    .filterExplicit(cachedHideExplicit)
                                    .filterVideoSongs(cachedHideVideoSongs)

                            if (radioItems.isNotEmpty()) {
                                val itemCount = player.mediaItemCount
                                if (itemCount > currentIndex + 1) {
                                    player.removeMediaItems(currentIndex + 1, itemCount)
                                }
                                player.addMediaItems(currentIndex + 1, radioItems)
                                if (player.shuffleModeEnabled) {
                                    applyShuffleOrder(
                                        player.currentMediaItemIndex,
                                        player.mediaItemCount,
                                        cachedShufflePlaylistFirst,
                                    )
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun getAutomix(playlistId: String) {
        if (dataStore.get(SimilarContent, true) &&
            !(dataStore.get(DisableLoadMoreWhenRepeatAllKey, false) && player.repeatMode == REPEAT_MODE_ALL)
        ) {
            scope.launch(SilentHandler) {
                try {
                    YouTube
                        .next(WatchEndpoint(playlistId = playlistId))
                        .onSuccess { firstResult ->
                            YouTube
                                .next(WatchEndpoint(playlistId = firstResult.endpoint.playlistId))
                                .onSuccess { secondResult ->
                                    automixItems.value =
                                        secondResult.items.map { song ->
                                            song.toMediaItem()
                                        }
                                }.onFailure {
                                    if (firstResult.items.isNotEmpty()) {
                                        automixItems.value =
                                            firstResult.items.map { song ->
                                                song.toMediaItem()
                                            }
                                    }
                                }
                        }.onFailure {
                            val currentSong = player.currentMetadata
                            if (currentSong != null) {
                                // Use simple videoId for better personalized recommendations
                                YouTube
                                    .next(
                                        WatchEndpoint(
                                            videoId = currentSong.id,
                                        ),
                                    ).onSuccess { radioResult ->
                                        val filteredItems =
                                            radioResult.items
                                                .filter { it.id != currentSong.id }
                                                .map { it.toMediaItem() }
                                        if (filteredItems.isNotEmpty()) {
                                            automixItems.value = filteredItems
                                        }
                                    }.onFailure {
                                        YouTube
                                            .next(WatchEndpoint(videoId = currentSong.id))
                                            .getOrNull()
                                            ?.relatedEndpoint
                                            ?.let { relatedEndpoint ->
                                                YouTube.related(relatedEndpoint).onSuccess { relatedPage ->
                                                    val relatedItems =
                                                        relatedPage.songs
                                                            .filter { it.id != currentSong.id }
                                                            .map { it.toMediaItem() }
                                                    if (relatedItems.isNotEmpty()) {
                                                        automixItems.value = relatedItems
                                                    }
                                                }
                                            }
                                    }
                            }
                        }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun addToQueueAutomix(
        item: MediaItem,
        position: Int,
    ) {
        automixItems.value =
            automixItems.value.toMutableList().apply {
                removeAt(position)
            }
        addToQueue(listOf(item))
    }

    fun playNextAutomix(
        item: MediaItem,
        position: Int,
    ) {
        automixItems.value =
            automixItems.value.toMutableList().apply {
                removeAt(position)
            }
        playNext(listOf(item))
    }

    /**
     * A tap on a suggestion in the Queue sheet: it joins the queue behind the current song and plays.
     * Found by its id, as the list may have changed since it was drawn. Main thread.
     */
    fun playSuggestion(mediaId: String) {
        if (!isListenTogetherGuest()) suggestionTaps.tap { startSuggestion(mediaId) }
    }

    private val suggestionTaps = TapGuard { SystemClock.elapsedRealtime() }

    /** False if the suggestion is gone. */
    private fun startSuggestion(mediaId: String): Boolean {
        val suggestions = automixItems.value
        val item = suggestions.firstOrNull { it.mediaId == mediaId }
        if (item != null) {
            // Off the list first: adding it to the player looks for the next suggestion to load.
            automixItems.value = suggestions.filter { it.mediaId != mediaId }
            val wasEmpty = player.mediaItemCount == 0
            playNext(listOf(item))
            // Then that has started it already.
            if (wasEmpty) return true
        } else {
            if (pendingAutoplayItem?.mediaId != mediaId) return false
            val waiting = refreshPendingAutoplayIndex()
            if (waiting < 0) return false
            if (waiting != player.nextMediaItemIndex) {
                // Songs were put before it. Back to the list, so that it is added in front of them:
                // in the next main-thread turn, as two playlist changes in one can crash (row 194).
                demotePendingAutoplay()
                scope.launch(SilentHandler) {
                    kotlinx.coroutines.yield()
                    startSuggestion(mediaId)
                }
                return true
            }
            // The one that waits in the player already stays where it is, now as the queue's own song.
            pendingAutoplayItem = null
            pendingAutoplayIndex.value = -1
            chosenSongs += mediaId
            syncActiveQueueToBoard()
        }
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val index = suggestionIndex(ids, player.currentMediaItemIndex, mediaId) ?: return false
        player.seekToDefaultPosition(index)
        player.prepare()
        if (castConnectionHandler?.isCasting?.value != true) player.playWhenReady = true
        return true
    }

    fun clearAutomix() {
        automixItems.value = emptyList()
        pendingAutoplayItem = null
        pendingAutoplayIndex.value = -1
        autoplaySource = null
    }

    /**
     * Finds [pendingAutoplayItem] in the player: the song right after the current one in play
     * order if it matches, otherwise the first copy of it after the current index. Clears it if
     * it is gone (the queue was replaced or edited). Must run on the main thread.
     */
    private fun refreshPendingAutoplayIndex(): Int {
        val pending = pendingAutoplayItem
        var found = -1
        if (pending != null && player.mediaItemCount > 0) {
            val current = player.currentMediaItemIndex
            val next = player.nextMediaItemIndex
            found =
                if (next != C.INDEX_UNSET && next != current && player.getMediaItemAt(next).mediaId == pending.mediaId) {
                    next
                } else {
                    (current + 1 until player.mediaItemCount).firstOrNull {
                        player.getMediaItemAt(it).mediaId == pending.mediaId
                    } ?: -1
                }
            if (found == -1) pendingAutoplayItem = null
        }
        pendingAutoplayIndex.value = found
        return found
    }

    /**
     * Puts the waiting suggestion back at the top of the Autoplay list, so whatever the user
     * adds next goes ahead of it. maybePromoteAutoplay() brings it back once the user queue
     * runs out again.
     */
    private fun demotePendingAutoplay() {
        val pending = pendingAutoplayItem ?: return
        val index = refreshPendingAutoplayIndex()
        pendingAutoplayItem = null
        pendingAutoplayIndex.value = -1
        if (index < 0) return
        player.removeMediaItem(index)
        automixItems.value = listOf(pending) + automixItems.value
    }

    /**
     * When the user queue has nothing left after the current song, moves the first Autoplay
     * suggestion into the player right behind it, so it plays next without a gap. Only one
     * suggestion is ever in the player at a time. Respects the "Enable similar content" setting
     * (Settings > Player), whose job is exactly this: keep playing similar songs at the end of
     * the queue. Must run on the main thread.
     */
    private fun maybePromoteAutoplay() {
        if (!playerInitialized.value || player.mediaItemCount == 0 || restartingQueue) return
        if (pendingAutoplayItem != null) {
            refreshPendingAutoplayIndex()
            if (pendingAutoplayItem != null) return
        }
        maybeLoadMoreAutoplay()
        if (!cachedSimilarContent) return
        if (player.hasNextMediaItem()) return
        val suggestions = automixItems.value
        if (suggestions.isEmpty()) return
        val item = suggestions.first()
        automixItems.value = suggestions.drop(1)
        pendingAutoplayItem = item
        insertAfterCurrent(listOf(item))
        refreshPendingAutoplayIndex()
        maybeLoadMoreAutoplay()
    }

    /** Tops up the Autoplay list from the radio's continuation pages when it runs low. */
    private fun maybeLoadMoreAutoplay() {
        val source = autoplaySource ?: return
        if (autoplayLoadingMore || !cachedAutoLoadMore || automixItems.value.size > 5 || !source.hasNextPage()) return
        autoplayLoadingMore = true
        scope.launch(SilentHandler) {
            try {
                val more =
                    withContext(Dispatchers.IO) {
                        source
                            .nextPage()
                            .filterExplicit(cachedHideExplicit)
                            .filterVideoSongs(cachedHideVideoSongs)
                    }
                if (autoplaySource !== source) return@launch
                val known =
                    automixItems.value.mapTo(HashSet()) { it.mediaId } +
                        (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                val fresh = more.filter { it.mediaId !in known }.distinctBy { it.mediaId }
                if (fresh.isNotEmpty()) {
                    automixItems.value = automixItems.value + fresh
                    maybePromoteAutoplay()
                }
            } finally {
                autoplayLoadingMore = false
                // Another queue was started meanwhile, and its own first page had to wait.
                if (autoplaySource !== source) maybeLoadMoreAutoplay()
            }
        }
    }

    fun playNext(items: List<MediaItem>) {
        keepQueuedEpisodes(items)
        val guest = isListenTogetherGuest()
        if (player.mediaItemCount == 0 && !guest) {
            playQueue(SingleSongs.queueForAdded(items))
            return
        }
        // If queue is empty or player is idle, play immediately instead. Only for a guest: anyone
        // else has a saved queue here, which replacing the player's songs would overwrite.
        if (guest && (player.mediaItemCount == 0 || player.playbackState == STATE_IDLE)) {
            player.setMediaItems(items)
            player.prepare()
            if (castConnectionHandler?.isCasting?.value != true) {
                player.play()
            }
            return
        }

        chosenSongs += items.map { it.mediaId }
        if (dataStore.get(PreventDuplicateTracksInQueueKey, false)) {
            val itemIds = items.map { it.mediaId }.toSet()
            val indicesToRemove = mutableListOf<Int>()
            val currentIndex = player.currentMediaItemIndex

            for (i in 0 until player.mediaItemCount) {
                if (i != currentIndex && player.getMediaItemAt(i).mediaId in itemIds) {
                    indicesToRemove.add(i)
                }
            }

            // Remove from highest index to lowest to maintain index stability
            indicesToRemove.sortedDescending().forEach { index ->
                player.removeMediaItem(index)
            }
        }

        insertAfterCurrent(items)
        logJoined(null, "play_next", activeQueueBoardId, queueTitle, items.firstOrNull()?.mediaId, player.currentMediaItemIndex + 1, player.mediaItemCount, items.size)
    }

    /**
     * Inserts [items] right after the current song, in both index order and (when shuffle is on)
     * play order, so they play next. Shared by playNext() and maybePromoteAutoplay().
     */
    private fun insertAfterCurrent(items: List<MediaItem>) {
        val insertIndex = player.currentMediaItemIndex + 1
        val shuffleEnabled = player.shuffleModeEnabled

        // Insert items immediately after the current item in the window/index space
        player.addMediaItems(insertIndex, items)
        player.prepare()

        if (shuffleEnabled) {
            // Rebuild shuffle order so that newly inserted items are played next
            val timeline = player.currentTimeline
            if (!timeline.isEmpty) {
                val size = timeline.windowCount
                val currentIndex = player.currentMediaItemIndex

                // Newly inserted indices are a contiguous range [insertIndex, insertIndex + items.size)
                val newIndices = (insertIndex until (insertIndex + items.size)).toSet()

                // Collect existing shuffle traversal order excluding current index
                val orderAfter = mutableListOf<Int>()
                var idx = currentIndex
                while (true) {
                    idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, /*shuffleModeEnabled=*/true)
                    if (idx == C.INDEX_UNSET) break
                    if (idx != currentIndex) orderAfter.add(idx)
                }

                val prevList = mutableListOf<Int>()
                var pIdx = currentIndex
                while (true) {
                    pIdx = timeline.getPreviousWindowIndex(pIdx, Player.REPEAT_MODE_OFF, /*shuffleModeEnabled=*/true)
                    if (pIdx == C.INDEX_UNSET) break
                    if (pIdx != currentIndex) prevList.add(pIdx)
                }
                prevList.reverse() // preserve original forward order

                val existingOrder = (prevList + orderAfter).filter { it != currentIndex && it !in newIndices }

                // Build new shuffle order: current -> newly inserted (in insertion order) -> rest
                val nextBlock = (insertIndex until (insertIndex + items.size)).toList()
                val finalOrder = IntArray(size)
                var pos = 0
                prevList
                    .filter { it !in newIndices }
                    .forEach { if (it in 0 until size) finalOrder[pos++] = it }
                finalOrder[pos++] = currentIndex
                nextBlock.forEach { if (it in 0 until size) finalOrder[pos++] = it }
                orderAfter
                    .filter { it !in newIndices }
                    .forEach { if (pos < size) finalOrder[pos++] = it }

                // Fill any missing indices (safety) to ensure a full permutation
                if (pos < size) {
                    for (i in 0 until size) {
                        if (!finalOrder.contains(i)) {
                            finalOrder[pos++] = i
                            if (pos == size) break
                        }
                    }
                }

                player.setShuffleOrder(DefaultShuffleOrder(finalOrder, System.currentTimeMillis()))
            }
        }
    }

    /** Row 252: an episode queued on purpose after it was played stays until it finishes again. */
    private fun keepQueuedEpisodes(items: List<MediaItem>) {
        val episodes = items.filter { it.metadata?.isEpisode == true }.map { it.mediaId }
        if (episodes.isNotEmpty()) applicationScope.launch { queueBoard.keepPlayed(episodes) }
    }

    fun addToQueue(items: List<MediaItem>) {
        keepQueuedEpisodes(items)
        if (player.mediaItemCount == 0 && !isListenTogetherGuest()) {
            playQueue(SingleSongs.queueForAdded(items), playWhenReady = false)
            return
        }
        // The user's songs always go ahead of Autoplay suggestions (FletchTunes).
        demotePendingAutoplay()
        chosenSongs += items.map { it.mediaId }
        if (dataStore.get(PreventDuplicateTracksInQueueKey, false)) {
            val itemIds = items.map { it.mediaId }.toSet()
            val indicesToRemove = mutableListOf<Int>()
            val currentIndex = player.currentMediaItemIndex

            for (i in 0 until player.mediaItemCount) {
                if (i != currentIndex && player.getMediaItemAt(i).mediaId in itemIds) {
                    indicesToRemove.add(i)
                }
            }

            // Remove from highest index to lowest to maintain index stability
            indicesToRemove.sortedDescending().forEach { index ->
                player.removeMediaItem(index)
            }
        }

        val firstNewIndex = player.mediaItemCount
        player.addMediaItems(items)
        // Added songs go to the end of the shuffle order; what is already there keeps its order.
        appendToShuffleOrder(firstNewIndex)
        player.prepare()
        logJoined(null, "add_to_queue", activeQueueBoardId, queueTitle, items.firstOrNull()?.mediaId, firstNewIndex, player.mediaItemCount, items.size)
    }

    fun toggleLibrary() {
        scope.launch {
            val songToToggle = currentSong.first()
            songToToggle?.let {
                val isInLibrary = it.song.inLibrary != null
                val token = if (isInLibrary) it.song.libraryRemoveToken else it.song.libraryAddToken

                token?.let { feedbackToken ->
                    YouTube.feedback(listOf(feedbackToken))
                }

                database.query {
                    update(it.song.toggleLibrary())
                }
                currentMediaMetadata.value = player.currentMetadata
            }
        }
    }

    fun toggleLike() {
        scope.launch {
            val songToToggle = currentSong.first()
            songToToggle?.let { librarySong ->
                val songEntity = librarySong.song

                // For podcast episodes, toggle save for later instead of like
                if (songEntity.isEpisode) {
                    toggleEpisodeSaveForLater(songEntity)
                    return@let
                }

                val song = songEntity.toggleLike(syncToYouTube = false)

                updateNotification(isLiked = song.liked)
                updateWidgetUI(player.isPlaying, isLiked = song.liked)

                database.query {
                    update(song)
                    syncUtils.likeSong(song)

                    if (dataStore.get(AutoDownloadOnLikeKey, false) && song.liked) {
                        downloadUtil.download(song.id)
                    }
                }
                currentMediaMetadata.value = player.currentMetadata
            }
        }
    }

    fun addToTargetPlaylist() {
        scope.launch {
            val currentSong = currentSong.first() ?: return@launch
            val targetPlaylistId = dataStore.get(AndroidAutoTargetPlaylistKey, MediaSessionConstants.TARGET_PLAYLIST_AUTO)

            if (targetPlaylistId == MediaSessionConstants.TARGET_PLAYLIST_AUTO) {
                Handler(Looper.getMainLooper()).post {
                    Toast
                        .makeText(
                            this@MusicService,
                            getString(R.string.android_auto_target_playlist_not_set),
                            Toast.LENGTH_SHORT,
                        ).show()
                }
                return@launch
            }

            val targetPlaylist = database.playlist(targetPlaylistId).first()
            if (targetPlaylist != null) {
                val addToPlaylistPosition =
                    dataStore
                        .get(AddToPlaylistPositionKey, AddToPlaylistPosition.BEGINNING.name)
                        .toEnum(AddToPlaylistPosition.BEGINNING)
                database.addSongsToPlaylist(
                    targetPlaylist,
                    listOf(currentSong.id to null),
                    prepend = addToPlaylistPosition.prepend,
                )
            }
        }
    }

    private suspend fun toggleEpisodeSaveForLater(songEntity: com.metrolist.music.db.entities.SongEntity) {
        val isCurrentlySaved = songEntity.inLibrary != null
        val shouldBeSaved = !isCurrentlySaved

        updateNotification(isLiked = shouldBeSaved)
        updateWidgetUI(player.isPlaying, isLiked = shouldBeSaved)

        // Update database first (optimistic update)
        // Also ensure isEpisode = true so it appears in saved episodes list
        database.query {
            update(
                songEntity.copy(
                    inLibrary = if (isCurrentlySaved) null else java.time.LocalDateTime.now(),
                    isEpisode = true,
                ),
            )
        }
        currentMediaMetadata.value = player.currentMetadata

        // Sync with YouTube (handles login check internally)
        val setVideoId = if (isCurrentlySaved) database.getSetVideoId(songEntity.id)?.setVideoId else null
        syncUtils.saveEpisode(songEntity.id, shouldBeSaved, setVideoId)
    }

    fun toggleStartRadio() {
        startRadioSeamlessly()
    }

    private fun seedLoudnessCacheFromPrefs() {
        val prefs = startupPrefs!!
        normalizationEnabledCached = prefs[AudioNormalizationKey] ?: true
        loudnessLevelCached = prefs[LoudnessLevelKey].toEnum(LoudnessLevel.BALANCED)

        Timber.tag(TAG).d(
            "Seeded loudness cache: normalization=$normalizationEnabledCached, level=$loudnessLevelCached"
        )
    }

    private fun applyCachedAudioNormalizationNow() {
        if (isCrossfading) return
        val processor = playerNormalizationProcessors[player] ?: return
        loudnessSet.forget(processor)
        try {
            val gain = cachedNormalizationGainMb
            if (cachedNormalizationMediaId == player.currentMediaItem?.mediaId &&
                cachedNormalizationEnabled &&
                gain != null
            ) {
                processor.setTargetGain(gain)
                processor.enabled = true
            } else {
                processor.enabled = false
            }
        } catch (e: Exception) {
            reportException(e)
            processor.enabled = false
        }
    }

    private fun applyAudioNormalization(
        processor: VolumeNormalizationAudioProcessor,
        mediaId: String,
        loudnessDb: Double?,
        perceptualLoudnessDb: Double?,
        updateCache: Boolean,
    ) {
        val gain =
            if (normalizationEnabledCached) {
                normalizationGainMb(loudnessDb, perceptualLoudnessDb, loudnessLevelCached.targetLufs)
            } else {
                null
            }

        if (gain != null) {
            processor.setTargetGain(gain)
            processor.enabled = true
        } else {
            processor.setTargetGain(0)
            processor.enabled = false
        }
        loudnessSet.put(processor, mediaId, loudnessDb, perceptualLoudnessDb)

        if (updateCache) {
            cachedNormalizationMediaId = mediaId
            cachedNormalizationGainMb = gain
            cachedNormalizationEnabled = gain != null
        }
    }

    private fun applyAudioNormalizationBeforePlayback(
        processor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
        mediaId: String,
        loudnessDb: Double?,
        perceptualLoudnessDb: Double?,
        preserveCachedIfMissing: Boolean = false,
        askedAt: Long = SystemClock.elapsedRealtime(),
    ) {
        // The second opening of a start in the middle of a song: nothing to change, so no waiting.
        if (loudnessSet.isSet(processor, mediaId, loudnessDb, perceptualLoudnessDb, keepIfUnknown = preserveCachedIfMissing)) return
        setAudioNormalizationOnMain(processor, playerProvider, mediaId, loudnessDb, perceptualLoudnessDb, preserveCachedIfMissing, askedAt)
    }

    private fun setAudioNormalizationOnMain(
        processor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
        mediaId: String,
        loudnessDb: Double?,
        perceptualLoudnessDb: Double?,
        preserveCachedIfMissing: Boolean,
        askedAt: Long,
    ) = runBlocking(Dispatchers.Main.immediate) {
        AppLog.starts.step("main_wait", song = mediaId, at = askedAt, took = SystemClock.elapsedRealtime() - askedAt)
        val targetPlayer = playerProvider() ?: return@runBlocking
        if (playerNormalizationProcessors[targetPlayer] !== processor ||
            targetPlayer.currentMediaItem?.mediaId != mediaId
        ) {
            return@runBlocking
        }

        val isCurrentPlayer = ::player.isInitialized && targetPlayer === player
        if (preserveCachedIfMissing &&
            loudnessDb == null &&
            perceptualLoudnessDb == null &&
            isCurrentPlayer &&
            cachedNormalizationMediaId == mediaId
        ) {
            return@runBlocking
        }
        if (isCurrentPlayer) {
            loudnessSetupGeneration++
            loudnessSetupJob?.cancel()
            loudnessSetupJob = null
        }
        applyAudioNormalization(
            processor = processor,
            mediaId = mediaId,
            loudnessDb = loudnessDb,
            perceptualLoudnessDb = perceptualLoudnessDb,
            updateCache = isCurrentPlayer,
        )
    }

    private fun setupAudioNormalization() {
        val requestGeneration = ++loudnessSetupGeneration
        loudnessSetupJob?.cancel()

        loudnessSetupJob = scope.launch {
            try {
                val currentMediaId = withContext(Dispatchers.Main) {
                    player.currentMediaItem?.mediaId
                }

                val normalizeAudio = normalizationEnabledCached

                if (normalizeAudio && currentMediaId != null) {
                    val format = withContext(Dispatchers.IO) {
                        database.format(currentMediaId).first()
                    }

                    Timber.tag(TAG).d("Audio normalization enabled: $normalizeAudio")

                    withContext(Dispatchers.Main) {
                        if (!isActive || requestGeneration != loudnessSetupGeneration) return@withContext
                        if (player.currentMediaItem?.mediaId != currentMediaId) return@withContext

                        val processor = playerNormalizationProcessors[player] ?: return@withContext
                        if (format != null || cachedNormalizationMediaId != currentMediaId) {
                            applyAudioNormalization(
                                processor = processor,
                                mediaId = currentMediaId,
                                loudnessDb = format?.loudnessDb,
                                perceptualLoudnessDb = format?.perceptualLoudnessDb,
                                updateCache = true,
                            )
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (!isActive || requestGeneration != loudnessSetupGeneration) return@withContext
                        cachedNormalizationMediaId = null
                        cachedNormalizationGainMb = null
                        cachedNormalizationEnabled = false
                        playerNormalizationProcessors.values.forEach { it.enabled = false }
                        loudnessSet.forgetAll()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                playerNormalizationProcessors.values.forEach { it.enabled = false }
                loudnessSet.forgetAll()
            }
        }
    }

    private fun openAudioEffectSession() {
        val audioSessionId = player.audioSessionId
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId <= 0) {
            return
        }

        if (isAudioEffectSessionOpened && openedAudioEffectSessionId == audioSessionId) {
            return
        }

        if (isAudioEffectSessionOpened && openedAudioEffectSessionId > 0) {
            closeAudioEffectSession(sessionIdOverride = openedAudioEffectSessionId, clearNormalizationCache = false)
        }

        isAudioEffectSessionOpened = true
        openedAudioEffectSessionId = audioSessionId

        sendBroadcast(
            Intent(android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun closeAudioEffectSession(sessionIdOverride: Int? = null, clearNormalizationCache: Boolean = true) {
        val sessionIdToClose = sessionIdOverride ?: openedAudioEffectSessionId

        loudnessSetupGeneration++
        loudnessSetupJob?.cancel()
        loudnessSetupJob = null

        // Guard: only release/reset state if closing the currently active session
        val isClosingCurrentSession =
            isAudioEffectSessionOpened &&
                    openedAudioEffectSessionId != C.AUDIO_SESSION_ID_UNSET &&
                    sessionIdToClose == openedAudioEffectSessionId

        if (isClosingCurrentSession) {

            isAudioEffectSessionOpened = false
            openedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        }

        if (sessionIdToClose != C.AUDIO_SESSION_ID_UNSET && sessionIdToClose > 0) {
            sendBroadcast(
                Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionIdToClose)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                },
            )
        }
    }

    private var previousMediaItemIndex = C.INDEX_UNSET
    private var previousEpisodeId: String? = null

    // Tracks the mediaId that was playing immediately before the current
    // onMediaItemTransition call, so we can decide whether IT finished
    // naturally (and is therefore safe to mark as fully cached).
    private var lastTransitionedMediaId: String? = null
    private var previousEpisodePosition: Long = 0L

    // FletchTunes listened marker: the playing episode's length from the player, for rows whose
    // stored duration is unknown (-1), so a finished episode can still be saved at its end.
    private var previousEpisodeDurationMs: Long = 0L

    private fun watchtimeSink(session: InnerTube.WatchtimeSession) =
        object : WatchtimeSink {
            override val flushIntervalMs = session.flushIntervalMs

            override suspend fun send(
                segments: List<Pair<Double, Double>>,
                currentMediaSeconds: Double,
                realTimeSeconds: Double,
                playing: Boolean,
                final: Boolean,
            ): Boolean =
                // Once the upload failed the feed plays, and its positions are not the upload's.
                session.videoId !in failedUploads && withContext(Dispatchers.IO) {
                    // Row 252: near its end YouTube may call the upload played because of this very
                    // report. That must not come back as "watched on YouTube".
                    val swap = adFreeSource.activeSwaps.value.values.firstOrNull { it.videoId == session.videoId }
                    if (swap != null && currentMediaSeconds * 1000 >= swap.uploadDurationMs * 0.9) {
                        youTubeAccountKey()?.let { YouTubeMarks.told(it, session.videoId) }
                    }
                    runCatching {
                        session.sendWatchtime(segments, currentMediaSeconds, realTimeSeconds, playing, final)
                    }.onFailure {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        Timber.tag(TAG).w(it, "Watchtime ping failed for ${session.videoId}")
                    }.getOrDefault(false)
                }
        }

    /**
     * Save podcast episode playback position to database.
     * Only saves if the item is an episode and position is meaningful (> 3 seconds).
     * [positionMs]: the real place; one held after an error ([HeldPlace]) is saved instead.
     */
    private fun saveEpisodePosition(
        episodeId: String,
        positionMs: Long,
    ) {
        val placeMs = heldPlace.toSave(episodeId, positionMs) ?: return
        if (placeMs < EPISODE_PLACE_MIN_MS) return // Don't save if less than 3 seconds played
        scope.launch(Dispatchers.IO + SilentHandler) {
            database.updatePlaybackPosition(episodeId, placeMs)
            Timber.tag(TAG).d("Saved episode position: $episodeId at ${placeMs}ms")
        }
    }

    /** The episode whose length was last saved, so the 15 s timer writes it once. */
    private var lengthSavedFor: String? = null

    /**
     * Row 252: keeps the length of an episode stored without one (YouTube's lists give none for a
     * podcast-feed episode), so its progress shows when it is not loaded. Main thread.
     */
    private fun saveEpisodeLength(
        episodeId: String,
        durationMs: Long,
    ) {
        if (durationMs < 1000 || lengthSavedFor == episodeId) return
        lengthSavedFor = episodeId
        scope.launch(Dispatchers.IO + SilentHandler) {
            if (database.fillEpisodeDuration(episodeId, (durationMs / 1000).toInt()) > 0) {
                Timber.tag(TAG).d("Saved episode length: $episodeId is ${durationMs}ms")
            }
        }
    }

    /**
     * Restore podcast episode playback position from database.
     * Seeks to saved position if available.
     */
    private fun markEpisodeFinished(
        episodeId: String,
        playerDurationMs: Long,
    ) {
        scope.launch(Dispatchers.IO + SilentHandler) {
            if ((database.getDuration(episodeId) ?: 0) > 0) {
                database.markEpisodeFinished(episodeId)
            } else if (playerDurationMs > 0) {
                database.updatePlaybackPosition(episodeId, playerDurationMs)
            }
            Timber.tag(TAG).d("Episode finished: $episodeId")
        }
    }

    /** True while the app itself moves an episode to its saved place. */
    private var puttingPlaceBack = false

    /** Not a jump of his: saved as one, it would go to the other devices as the newest place. */
    private inline fun putPlaceBack(seek: () -> Unit) {
        puttingPlaceBack = true
        try {
            seek()
        } finally {
            puttingPlaceBack = false
        }
    }

    private val heldPlace = HeldPlace()

    /** Songs with a 416 that were opened again at the same place. */
    private val rangeErrors = Tries(1)

    /** True while the app moves within a song for a reason of its own, which does not end a [heldPlace]. */
    private var movingByApp = false

    private inline fun moveByApp(seek: () -> Unit) {
        movingByApp = true
        try {
            seek()
        } finally {
            movingByApp = false
        }
    }

    /** Where the player is, for saving in player time: the held place, if there is one. */
    private fun playerPlaceToSave(): Long {
        val mediaId = player.currentMediaItem?.mediaId
        val held = heldPlace.of(mediaId) ?: return player.currentPosition
        return mediaId?.let { adFreeSource.pinnedSwap(it) }?.toUpload(held) ?: held
    }

    /**
     * Resumes an episode from the same merged position its listened marker shows: the furthest of
     * the locally saved position and YouTube's playbackProgress (remembered from the list it was
     * tapped in, see EpisodeResumeHints). An episode the marker calls "Played" starts from the top,
     * unless only YouTube says so and it is part-way here ([EpisodeProgress.resumeAt]).
     */
    private fun restoreEpisodePosition(episodeId: String) {
        scope.launch(Dispatchers.IO + SilentHandler) {
            // Row 258: stored positions are feed time; an episode playing its ad-free upload seeks
            // to the matching point of the upload.
            val start = readEpisodeStart(episodeId)
            if (!start.hasPlace) return@launch
            withContext(Dispatchers.Main) {
                // YouTube gives a percentage, so it needs the length; list items from a show page
                // carry none, so wait briefly for the stream or the player to tell it.
                fun lengthNow() =
                    player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { start.swap?.toFeed(it) ?: it }
                        ?: streamLengths[episodeId]?.takeIf { start.swap == null }
                var durationMs = start.lengthMs ?: lengthNow()
                var waited = 0L
                while (durationMs == null && waited < 10_000 && player.currentMediaItem?.mediaId == episodeId) {
                    delay(EPISODE_LENGTH_POLL_MS)
                    waited += EPISODE_LENGTH_POLL_MS
                    durationMs = lengthNow()
                }
                if (player.currentMediaItem?.mediaId != episodeId) return@withContext
                val target = start.placeIn(durationMs)
                if (target == null) {
                    Timber.tag(TAG).d("Episode $episodeId was played, or has no saved place ($start); playing from the start")
                    return@withContext
                }
                val seekTo = start.toPlayer(target)
                // It was started there: a jump to the same place would open the audio again.
                if (EpisodeStart.isAt(player.currentPosition, seekTo)) return@withContext
                placedStart = episodeId to seekTo
                heldPlace.end()
                putPlaceBack { player.seekTo(seekTo) }
                Timber.tag(TAG).d("Restored episode position: $episodeId to ${target}ms of ${durationMs}ms, ${seekTo}ms in the player ($start)")
            }
        }
    }

    /** What is saved about where [episodeId] was left. Decides what audio it plays (row 258), which can take a lookup. */
    private suspend fun readEpisodeStart(
        episodeId: String,
        listSeconds: Int? = null,
    ): EpisodeStart =
        withContext(Dispatchers.IO) {
            val swap = adFreeSource.decide(episodeId, downloaded = isDownloadedMedia(episodeId))
            EpisodeStart.of(
                savedMs = database.getPlaybackPosition(episodeId),
                storedSeconds = database.getDuration(episodeId),
                youtubePercent = EpisodeResumeHints.youtubePercent(episodeId),
                mark = EpisodeMarks.get(episodeId),
                onYouTube = EpisodeResumeHints.isOnYouTube(episodeId),
                swap = swap,
                otherLengthMs = streamLengths[episodeId]?.takeIf { swap == null } ?: listSeconds?.let { it * 1000L },
            )
        }

    /**
     * Where the player is to start [episode], so that it opens the audio there instead of at the top
     * and again at the saved place. Null for the top, and when it is not known soon enough: then
     * [restoreEpisodePosition] moves it. The episode must be in the queue already (row 258's lookup
     * reads it from there).
     */
    private suspend fun knownStartPlace(episode: com.metrolist.music.models.MediaMetadata): Long? {
        if (castConnectionHandler?.isCasting?.value == true) return null
        // Not cancelled by the wait running out: the decision it makes is used later all the same.
        val reading = applicationScope.async { runCatching { readEpisodeStart(episode.id, episode.duration) }.getOrNull() }
        val start = withTimeoutOrNull(EPISODE_PLACE_WAIT_MS) { reading.await() } ?: return null
        return start.place?.let(start::toPlayer)
    }

    /** Lengths YouTube gave with the streams looked up in this run, by media id. */
    private val streamLengths = ConcurrentHashMap<String, Long>()

    /** The next playQueue() was given the episode's place, or it could not be read in time. Main thread. */
    private var episodePlaceRead = false

    /** The episode last started at its saved place, and that place in the player. Main thread. */
    private var placedStart: Pair<String, Long>? = null

    /** How far [mediaId] is past where it was started. */
    private fun playedSinceStart(mediaId: String?): Long {
        val from = placedStart?.takeIf { it.first == mediaId }?.second ?: 0L
        return (player.currentPosition - from).takeIf { it >= 0 } ?: player.currentPosition
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        // Only natural completion transitions mark the previous track as fully cached,
        // never a manual skip or seek. Read lastTransitionedMediaId before replacing it.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ) {
            lastTransitionedMediaId?.let { previousId ->
                scope.launch(Dispatchers.IO) { markCachedIfFullyDownloaded(previousId) }
            }
        }
        if (AppLog.enabled && mediaItem != null &&
            (mediaItem.mediaId != lastTransitionedMediaId || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        ) {
            AppLog.event(
                "song.changed",
                "song" to mediaItem.mediaId,
                "at" to player.currentMediaItemIndex,
                "why" to songChangeReason(reason),
                "playing" to player.playWhenReady,
            )
        }
        lastTransitionedMediaId = mediaItem?.mediaId
        queueBoard.loadedSongId = mediaItem?.mediaId
        // FletchTunes offline mode: arriving at a song that isn't downloaded skips past it.
        // Posted, not run inline, so the seek doesn't re-enter this callback mid-dispatch.
        scope.launch { skipUnplayableWhileOffline() }
        initialBufferRecoveryJob?.cancel()
        initialBufferRecoveryJob = null
        initialBufferRecoveryAttemptedMediaId = null
        retryJob?.cancel()
        retryJob = null
        updateInitialBufferRecovery(player.playbackState)

        val movedOnBySelf = movingOn
        movingOn = false
        previousEpisodeId?.let { episodeId ->
            val left = episodeId != mediaItem?.mediaId
            val playedThrough =
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            val leftAt = episodeLeft?.takeIf { it.id == episodeId }
            val finished =
                playedThrough ||
                    left &&
                    PodcastQueue.finishedOnLeave(
                        playedThrough = false,
                        positionMs = leftAt?.positionMs ?: previousEpisodePosition,
                        durationMs = leftAt?.durationMs?.takeIf { it > 0 } ?: previousEpisodeDurationMs,
                    )
            if (justFinishedEpisodeId == episodeId) {
                // Already finished (it ended the queue) or marked watched.
                if (left) justFinishedEpisodeId = null
            } else if (finished) {
                episodeFinished(episodeId, previousEpisodeDurationMs)
                if (left) {
                    justFinishedEpisodeId = null
                    dropEverywhere(episodeId, "finished in FletchTunes")
                }
            } else if (previousEpisodePosition > 0) {
                saveEpisodePosition(episodeId, placeToKeep(leftAt?.positionMs, previousEpisodePosition))
            }
            if (left) {
                // Row 258: the next play of it decides its source afresh (from the stored answer).
                adFreeSource.release(episodeId)
                // Row 252: if YouTube already had it as played, it only stayed while it was loaded.
                applicationScope.launch { sweepPlayed("playback moved on") }
            }
        }
        // Only now: what is saved for the song just left is its held place.
        heldPlace.end()
        rangeErrors.clear()
        nextSongErrors.clear()
        episodeLeft = null
        previousEpisodeId = null
        previousEpisodePosition = 0L
        previousEpisodeDurationMs = 0L

        val newMetadata = mediaItem?.metadata
        if (newMetadata?.isEpisode == true) {
            previousEpisodeId = newMetadata.id
            val reloaded = syncedReloadEpisodeId == newMetadata.id
            val startedOnPurpose =
                !reloaded && !movedOnBySelf &&
                    reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                    reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            scope.launch {
                delay(100)
                if (startedOnPurpose && player.playWhenReady && player.currentMediaItem?.mediaId == newMetadata.id) {
                    queueBoard.keepPlayed(listOf(newMetadata.id))
                }
                restoreEpisodePosition(newMetadata.id)
            }
        }

        syncedReloadEpisodeId = null

        // Force Repeat One if the player ignored it and auto-advanced
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            if (player.repeatMode == REPEAT_MODE_ONE &&
                previousMediaItemIndex != C.INDEX_UNSET &&
                previousMediaItemIndex != player.currentMediaItemIndex
            ) {
                player.seekTo(previousMediaItemIndex, 0)
            }
        }
        previousMediaItemIndex = player.currentMediaItemIndex

        lastPlaybackSpeed = -1.0f // force update song

        setupAudioNormalization()

        scrobbleManager?.onSongStop()
        if (player.playWhenReady && player.playbackState == Player.STATE_READY) {
            scrobbleManager?.onSongStart(player.currentMetadata, duration = player.duration)
        }

        // Skip if this change was triggered by Cast sync (to prevent loops)
        if (castConnectionHandler?.isCasting?.value == true &&
            castConnectionHandler?.isSyncingFromCast != true &&
            mediaItem != null
        ) {
            val metadata = mediaItem.metadata
            if (metadata != null) {
                // Try to navigate to the item if it's already in Cast queue
                // This avoids a full reload which causes the widget to refresh
                val navigated = castConnectionHandler?.navigateToMediaIfInQueue(metadata.id) ?: false
                if (!navigated) {
                    castConnectionHandler?.loadMedia(metadata)
                }
            }
        }

        // The waiting Autoplay suggestion has started: from here on it is a played song, and
        // onEvents() promotes the next suggestion behind it.
        if (pendingAutoplayItem != null && mediaItem?.mediaId == pendingAutoplayItem?.mediaId) {
            mediaItem?.mediaId?.let { startedSuggestions += it }
            pendingAutoplayItem = null
            pendingAutoplayIndex.value = -1
        }

        // A single-song radio's continuation feeds the Autoplay list (maybeLoadMoreAutoplay()),
        // never the user's queue.
        if (cachedAutoLoadMore &&
            !currentQueue.nextPagesAreSuggestions() &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
            player.mediaItemCount - player.currentMediaItemIndex <= 5 &&
            currentQueue.hasNextPage() &&
            !(cachedDisableLoadMoreWhenRepeatAll && player.repeatMode == REPEAT_MODE_ALL)
        ) {
            val source = currentQueue
            scope.launch(SilentHandler) {
                val page =
                    withContext(Dispatchers.IO) {
                        source.nextPageWithSuggestions().let { page ->
                            Queue.Page(
                                page.items.filterExplicit(cachedHideExplicit).filterVideoSongs(cachedHideVideoSongs),
                                page.suggestions.filterExplicit(cachedHideExplicit).filterVideoSongs(cachedHideVideoSongs),
                            )
                        }
                    }
                if (currentQueue !== source || player.playbackState == STATE_IDLE) return@launch
                // A song added to the playlist may already have joined the queue ahead of its page.
                val pageItems =
                    if (source is YouTubePlaylistQueue) {
                        val inQueue = userSongIndices().mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
                        page.items.filter { it.mediaId !in inQueue }
                    } else {
                        page.items
                    }
                if (pageItems.isNotEmpty()) {
                    // More of the same playlist: ahead of any Autoplay suggestion, and added to
                    // the end of the shuffle order without reshuffling what is there (FletchTunes).
                    demotePendingAutoplay()
                    val firstNewIndex = player.mediaItemCount
                    player.addMediaItems(pageItems)
                    appendToShuffleOrder(firstNewIndex)
                    val boardId = activeQueueBoardId
                    if (source is YouTubePlaylistQueue && boardId != null) {
                        playlistQueues.addSeen(boardId, pageItems.map { it.mediaId })
                    }
                }
                // The playlist ran into YouTube's automix: that goes to Autoplay, as do its pages.
                adoptSuggestions(source, page.suggestions)
            }
        }

        if (cachedPersistentQueue) {
            saveQueueToDisk()
        }
    }

    /**
     * Row 195: the song playing was the last one in play order and was just taken out of the
     * queue, so the end that follows is the queue running out: Autoplay must not jump back into
     * it. Set from PlayerConnection.removeFromQueue; cleared at that end or when a song is ready.
     */
    @Volatile var lastSongRemoved = false

    override fun onPlaybackStateChanged(
        @Player.State playbackState: Int,
    ) {
        updateInitialBufferRecovery(playbackState)
        if (playbackState == Player.STATE_READY) AppLog.starts.step("player_ready", song = player.currentMediaItem?.mediaId)

        if (playbackState == Player.STATE_ENDED) {
            player.currentMediaItem?.mediaId?.let { mediaId ->
                scope.launch(Dispatchers.IO) { markCachedIfFullyDownloaded(mediaId) }
            }
            // FletchTunes listened marker: the last episode in the queue played to its end. Taking
            // the playing last song out also ends the queue, but on its first song, at 0:00.
            val endedEpisodeId =
                player.currentMediaItem?.metadata?.takeIf { episode ->
                    episode.isEpisode && player.duration != C.TIME_UNSET &&
                        PodcastQueue.finishedOnLeave(false, player.currentPosition, player.duration)
                }?.let { episode ->
                    previousEpisodePosition = 0L
                    episodeFinished(episode.id, storedDuration(episode.id, player.duration))
                    episode.id
                }

            // Row 198: the queue ran out (repeat off, nothing after this song, or the playing last
            // song was just removed), so it goes back to its first song, paused, and QueueBoard and
            // the queue sync get that position. Not while casting or as a Listen Together guest.
            val listenTogetherGuest =
                ::listenTogetherManager.isInitialized && listenTogetherManager.isInRoom && !listenTogetherManager.isHost
            if ((!player.hasNextMediaItem() || lastSongRemoved) &&
                castConnectionHandler?.isCasting?.value != true &&
                !listenTogetherGuest
            ) {
                val handler = Handler(Looper.getMainLooper())
                com.metrolist.music.playback.queue.restartQueueAtEnd(player, { handler.post(it) }) {
                    Timber.tag(TAG).d("Queue ended: back to its first song, paused")
                    recordActiveQueuePlayback()
                    queueBoard.nudgeSync(com.metrolist.music.playback.queue.QueueBoard.SyncNudge.FLUSH)
                    // The queue's last episode finished: it leaves the queues.
                    endedEpisodeId?.let { dropEverywhere(it, "finished in FletchTunes", evenCurrent = true) }
                }
            }

            // Check sleep timer guard - don't autoplay/repeat if sleep timer will pause
            val timer = sleepTimer ?: return
            if (timer.isActive && timer.pauseWhenSongEnd) {
                return
            }

            val repeatMode = player.repeatMode

            if (player.playWhenReady && repeatMode == REPEAT_MODE_ALL && player.mediaItemCount > 0) {
                // The first song in play order, so a shuffled queue repeats in the same order.
                player.seekTo(player.currentTimeline.getFirstWindowIndex(player.shuffleModeEnabled).coerceAtLeast(0), 0)
                player.prepare()
                player.play()
                return
            }

            if (player.playWhenReady && repeatMode == REPEAT_MODE_ONE) {
                player.seekTo(player.currentMediaItemIndex, 0)
                player.prepare()
                player.play()
                return
            }

            // Row 195: taking the playing last song out of the queue ends playback at the first
            // song; that is the queue running out, not a song finishing, so nothing plays.
            val endedByRemoval = lastSongRemoved
            lastSongRemoved = false
            if (player.playWhenReady && cachedAutoplay && player.hasNextMediaItem() && !endedByRemoval) {
                player.seekToNextMediaItem()
                player.prepare()
                if (castConnectionHandler?.isCasting?.value != true) {
                    player.play()
                }
            }
        }

        // Save state when playback state changes (but not during silence skipping)
        if (cachedPersistentQueue && !isSilenceSkipping) {
            saveQueueToDisk()
        }

        if (playbackState == Player.STATE_READY) {
            lastSongRemoved = false
            consecutivePlaybackErr = 0
            retryCount = 0
            waitingForNetworkConnection.value = false
            retryJob?.cancel()

            player.currentMediaItem?.mediaId?.let { mediaId ->
                // Reaching STATE_READY only means buffering succeeded, not that playback is
                // actually progressing: media3's StuckPlayerDetector can still kill a "ready"
                // stream ~10s later with no real frames decoded (ArrayIndexOutOfBoundsException
                // in an extractor was the trigger seen in the field). Resetting the per-song
                // retry count immediately here used to let a broken stream reach STATE_READY,
                // get killed, retry, reach STATE_READY again, etc. forever, since the counter
                // was wiped clean before the failure that mattered could ever accumulate.
                // Wait past that detection window and confirm the same song is still ready.
                retryResetJob?.cancel()
                retryResetJob =
                    scope.launch {
                        delay(STUCK_PLAYER_CONFIRM_DELAY_MS)
                        if (player.currentMediaItem?.mediaId == mediaId && player.playbackState == Player.STATE_READY) {
                            resetRetryCount(mediaId)
                            Timber.tag(TAG).d("Playback confirmed stable for $mediaId, reset retry count")
                        }
                    }
            }
            scheduleCrossfade()
        }

        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            scrobbleManager?.onSongStop()
        }
    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        if (AppLog.enabled) {
            val why = soundReason ?: playWhenReadyReason(reason)
            AppLog.event(
                "play.changed",
                "on" to playWhenReady,
                "why" to why,
                "song" to player.currentMediaItem?.mediaId,
                "at_ms" to player.currentPosition.takeIf { !playWhenReady },
            )
            if (!playWhenReady) AppLog.starts.paused(why)
        }
        if (playWhenReady) focusRetry.played() else if (soundReason != "interrupted") focusRetry.stop("paused")

        // Safety net: if local player tries to start while casting, immediately pause it
        if (playWhenReady && castConnectionHandler?.isCasting?.value == true) {
            player.pause()
            return
        }

        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            if (playWhenReady) {
                isPausedByVolumeMute = false
            }

            if (!playWhenReady && !isPausedByVolumeMute) {
                wasPlayingBeforeVolumeMute = false
            }
        }

        if (!playWhenReady) {
            val currentMetadata = player.currentMediaItem?.metadata
            if (currentMetadata?.isEpisode == true && player.currentPosition > 0) {
                previousEpisodePosition = storedPosition(currentMetadata.id, player.currentPosition)
                saveEpisodePosition(currentMetadata.id, previousEpisodePosition)
                if (player.duration != C.TIME_UNSET) {
                    saveEpisodeLength(currentMetadata.id, storedDuration(currentMetadata.id, player.duration))
                }
            }
        }

        if (playWhenReady) {
            applyCachedAudioNormalizationNow()
            // Row 252: Play on a loaded episode that is already played is starting it again.
            player.currentMediaItem?.metadata
                ?.takeIf { it.isEpisode && player.currentPosition < 3_000 && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST }
                ?.let { episode ->
                    if (justFinishedEpisodeId == episode.id) justFinishedEpisodeId = null
                    applicationScope.launch { queueBoard.keepPlayed(listOf(episode.id)) }
                }
        }

        updateInitialBufferRecovery(player.playbackState)
    }

    private fun updateInitialBufferRecovery(
        @Player.State playbackState: Int,
    ) {
        val mediaId = player.currentMediaItem?.mediaId
        val shouldWatch =
            playbackState == Player.STATE_BUFFERING &&
                player.playWhenReady &&
                playedSinceStart(mediaId) < INITIAL_BUFFER_RECOVERY_POSITION_MS &&
                mediaId != null &&
                initialBufferRecoveryAttemptedMediaId != mediaId

        if (!shouldWatch) {
            initialBufferRecoveryJob?.cancel()
            initialBufferRecoveryJob = null
            return
        }
        if (initialBufferRecoveryJob?.isActive == true) return

        initialBufferRecoveryJob =
            scope.launch {
                delay(INITIAL_BUFFER_RECOVERY_DELAY_MS)
                if (player.playbackState != Player.STATE_BUFFERING ||
                    !player.playWhenReady ||
                    playedSinceStart(mediaId) >= INITIAL_BUFFER_RECOVERY_POSITION_MS ||
                    player.currentMediaItem?.mediaId != mediaId
                ) {
                    return@launch
                }

                initialBufferRecoveryAttemptedMediaId = mediaId
                val failedStreamClient = songUrlCache.clientName(mediaId)
                Timber.tag(TAG).w(
                    "Initial stream stalled, refreshing mediaId=%s client=%s",
                    mediaId,
                    failedStreamClient ?: "unknown",
                )
                performAggressiveCacheClear(mediaId)
                refreshStreamAndRetry(
                    mediaId = mediaId,
                    failedStreamClient = failedStreamClient,
                    refreshCipherConfig = false,
                    retryReason = "initial buffer stall",
                )
            }
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying) {
            AppLog.starts.playing(player.currentMediaItem?.mediaId, player.currentPosition)
        }
        if (AppLog.enabled) {
            AppLog.stalls.changed(
                state =
                    when (player.playbackState) {
                        Player.STATE_BUFFERING -> StallTracker.State.BUFFERING
                        Player.STATE_READY -> StallTracker.State.READY
                        Player.STATE_ENDED -> StallTracker.State.ENDED
                        else -> StallTracker.State.IDLE
                    },
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying,
                song = player.currentMediaItem?.mediaId,
                positionMs = player.currentPosition,
            )
        }
        if (AppLog.controls.waiting) AppLog.controls.changed(PlayerMoment.of(player))
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
            )
        ) {
            scheduleCrossfade()
            val isBufferingOrReady =
                player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
            if (isBufferingOrReady && player.playWhenReady) {
                val focusGranted = requestAudioFocus()
                if (focusGranted) {
                    openAudioEffectSession()
                }
            } else if (player.playbackState == Player.STATE_IDLE) {
                closeAudioEffectSession()
            }
        }
        if (events.containsAny(
                EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
        ) {
            if (events.contains(EVENT_TIMELINE_CHANGED)) consumeSessionQueue()
            // Keep one Autoplay suggestion queued behind the user's last song (FletchTunes).
            maybePromoteAutoplay()
            refreshPendingAutoplayIndex()
        }
        if (events.containsAny(EVENT_TIMELINE_CHANGED, EVENT_POSITION_DISCONTINUITY)) {
            currentMediaMetadata.value = player.currentMetadata
            if (events.contains(EVENT_TIMELINE_CHANGED)) {
                syncActiveQueueToBoard()
            }
        }
        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && !events.contains(EVENT_TIMELINE_CHANGED)) {
            // Keeps each queue's "song N of M" current as it plays through. A suggestion that has
            // just started is saved with the queue from now on, marked as one.
            if (startedSuggestions.isEmpty()) recordActiveQueuePlayback() else syncActiveQueueToBoard()
        } else if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying) {
            recordActiveQueuePlayback()
            // Queue sync: a pause is when another device is most likely to pick the queue up.
            queueBoard.nudgeSync(com.metrolist.music.playback.queue.QueueBoard.SyncNudge.FLUSH)
        }
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) queueBoard.playerPlaying = player.isPlaying

        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED)) {
            updateWidgetUI(player.isPlaying)
            if (player.isPlaying) {
                discordIntentionalDisconnect = false
                screenOffHandler.removeCallbacks(screenOffTimeout)
                screenOffHandler.removeCallbacks(pauseTimeout)
                startWidgetUpdates()
            } else {
                stopWidgetUpdates()
                if (isScreenOff) {
                    screenOffHandler.removeCallbacks(screenOffTimeout)
                    screenOffHandler.postDelayed(screenOffTimeout, 600_000)
                } else {
                    screenOffHandler.postDelayed(pauseTimeout, 60_000)
                }
            }
        }

        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_IS_PLAYING_CHANGED,
            )
        ) {
            syncDiscordState()
        }

        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED)) {
            scrobbleManager?.onPlayerStateChanged(player.isPlaying, player.currentMetadata, duration = player.duration)
        }
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        updateNotification()
        // enableShuffleWithOrder() turned shuffle on and sets the order itself.
        val orderChosenByCaller = shuffleModeEnabled && skipNextShuffleReorder
        skipNextShuffleReorder = false
        if (!orderChosenByCaller) {
            // Shuffle reorders the user's queue only: the waiting Autoplay suggestion goes back
            // to the Autoplay list first, and onEvents() brings it back behind whatever is now
            // the last song (FletchTunes).
            demotePendingAutoplay()
        }
        if (shuffleModeEnabled && !orderChosenByCaller && player.mediaItemCount > 0) {
            val shufflePlaylistFirst = dataStore.get(ShufflePlaylistFirstKey, false)
            val currentIndex = player.currentMediaItemIndex
            val totalCount = player.mediaItemCount

            applyShuffleOrder(currentIndex, totalCount, shufflePlaylistFirst)
        }
        // The play order just changed, and QueueBoard stores queues in play order.
        syncActiveQueueToBoard()

        if (dataStore.get(RememberShuffleAndRepeatKey, true)) {
            scope.launch {
                safeDataStoreEdit { settings ->
                    settings[ShuffleModeKey] = shuffleModeEnabled
                }
            }
        }

        if (cachedPersistentQueue) {
            saveQueueToDisk()
        }
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        updateNotification()
        scope.launch {
            safeDataStoreEdit { settings ->
                settings[RepeatModeKey] = repeatMode
            }
        }

        if (cachedPersistentQueue) {
            saveQueueToDisk()
        }
    }

    /**
     * Applies a new shuffle order to the player, maintaining the current item's position.
     * If `shufflePlaylistFirst` is true, it attempts to shuffle original items separately from added items.
     */
    private fun applyShuffleOrder(
        currentIndex: Int,
        totalCount: Int,
        shufflePlaylistFirst: Boolean,
    ) {
        if (totalCount == 0) return

        if (shufflePlaylistFirst && originalQueueSize > 0 && originalQueueSize < totalCount) {
            // Shuffle original items and added items separately
            val originalIndices = (0 until originalQueueSize).filter { it != currentIndex }.toMutableList()
            val addedIndices = (originalQueueSize until totalCount).filter { it != currentIndex }.toMutableList()

            originalIndices.shuffle()
            addedIndices.shuffle()

            val shuffledIndices = IntArray(totalCount)
            var pos = 0
            shuffledIndices[pos++] = currentIndex

            if (currentIndex < originalQueueSize) {
                originalIndices.forEach { shuffledIndices[pos++] = it }
                addedIndices.forEach { shuffledIndices[pos++] = it }
            } else {
                (0 until originalQueueSize).shuffled().forEach { shuffledIndices[pos++] = it }
                addedIndices.forEach { shuffledIndices[pos++] = it }
            }
            player.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
        } else {
            val shuffledIndices = IntArray(totalCount) { it }
            shuffledIndices.shuffle()
            // Ensure current item is first in the shuffle order
            val currentItemIndexInShuffled = shuffledIndices.indexOf(currentIndex)
            if (currentItemIndexInShuffled != -1) { // Should always be true if totalCount > 0
                val temp = shuffledIndices[0]
                shuffledIndices[0] = shuffledIndices[currentItemIndexInShuffled]
                shuffledIndices[currentItemIndexInShuffled] = temp
            }
            player.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        super.onPlaybackParametersChanged(playbackParameters)
        if (playbackParameters.speed != lastPlaybackSpeed) {
            Timber.tag("DiscordSvc").d("onPlaybackParametersChanged: speed changed %s -> %s", lastPlaybackSpeed, playbackParameters.speed)
            lastPlaybackSpeed = playbackParameters.speed
            DiscordRpcManager.notifySettingsChanged()
            scope.launch {
                delay(1000)
                if (player.playWhenReady && player.playbackState == Player.STATE_READY) {
                    syncDiscordState()
                }
            }
        }
    }

    /**
     * Extracts the HTTP response code from an error's cause chain.
     * Returns null if no HTTP response code is found.
     */
    private fun getHttpResponseCode(error: PlaybackException): Int? {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return cause.responseCode
            }
            cause = cause.cause
        }
        return null
    }

    /**
     * Checks if the error is caused by an expired/forbidden URL (HTTP 403 or 410).
     * This typically happens when a YouTube stream URL expires.
     */
    private fun isExpiredUrlError(error: PlaybackException): Boolean {
        val responseCode = getHttpResponseCode(error)
        return responseCode == 403 || responseCode == 410
    }

    /**
     * Checks if the error is a Range Not Satisfiable error (HTTP 416).
     * This happens when cached data doesn't match the actual stream size.
     */
    private fun isRangeNotSatisfiableError(error: PlaybackException): Boolean {
        val responseCode = getHttpResponseCode(error)
        return responseCode == 416
    }

    /**
     * Checks if the error is a "page needs to be reloaded" error.
     * This is a YouTube-specific error that requires refreshing the stream.
     */
    private fun isPageReloadError(error: PlaybackException): Boolean {
        val errorMessage = error.message?.lowercase() ?: ""
        val causeMessage = error.cause?.message?.lowercase() ?: ""
        val innerCauseMessage =
            error.cause
                ?.cause
                ?.message
                ?.lowercase() ?: ""

        val reloadKeywords =
            listOf(
                "page needs to be reloaded",
                "pagina deve essere ricaricata",
                "la pagina deve essere ricaricata",
                "page must be reloaded",
                "reload",
                "ricaricata",
            )

        return reloadKeywords.any { keyword ->
            errorMessage.contains(keyword) ||
                causeMessage.contains(keyword) ||
                innerCauseMessage.contains(keyword)
        }
    }

    private fun isNetworkRelatedError(error: PlaybackException): Boolean {
        // Don't treat specific errors as network errors - they need special handling
        if (isExpiredUrlError(error) || isRangeNotSatisfiableError(error) || isPageReloadError(error)) {
            return false
        }
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.cause is java.net.ConnectException ||
            error.cause is java.net.UnknownHostException ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    }

    /**
     * Checks if the error is caused by AudioTrack write or initialization failures.
     * These errors indicate the audio renderer is in a corrupted/invalid state.
     */
    private fun isAudioRendererError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED

    /**
     * Checks if the error is an IO_FILE_NOT_FOUND (ENOENT).
     *
     * In practice this surfaces when the player cache reports a chunk as cached
     * but the backing file has been evicted/removed (e.g. LRU eviction racing
     * with a buffer read, an external cache wipe, or partial corruption).
     * CacheDataSource then falls back to the upstream DefaultDataSource with a
     * URI that is just the bare mediaId (no scheme), which is interpreted as a
     * local file path and fails to open.
     */
    private fun isFileNotFoundError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND

    private fun isRemotePlaybackError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_REMOTE_ERROR

    private fun isStreamClientError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

    /**
     * Checks if the error is media3's own StuckPlayerDetector killing a renderer that reached
     * STATE_READY but never actually made progress (e.g. a corrupt extractor state left behind
     * by a stream that threw mid-parse). Treated the same as a bad stream from the current
     * client: mark it failed and retry with a different one, rather than just pausing forever.
     */
    private fun isStuckPlayerError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
            (error.cause as? PlaybackException)?.errorCode == PlaybackException.ERROR_CODE_TIMEOUT

    override fun onPlayerError(error: PlaybackException) {
        super.onPlayerError(error)
        AppLog.starts.error(player.currentMediaItem?.mediaId, error.errorCodeName)

        if (!playerInitialized.value) {
            Timber.tag(TAG).e(error, "Player error occurred but player not initialized")
            return
        }

        val mediaId = player.currentMediaItem?.mediaId
        val failedStreamClient = mediaId?.let(songUrlCache::clientName)
        Timber
            .tag(TAG)
            .w(error, "Player error occurred for $mediaId: errorCode=${error.errorCode}, message=${error.message}")
        reportException(error)

        // Any new error means the stream that just reached STATE_READY was not actually
        // healthy; don't let the delayed reset from onPlaybackStateChanged wipe its retry
        // count out from under this failure.
        retryResetJob?.cancel()

        // What is done about it, for the log. `try` counts the attempts already made for this song.
        fun recovering(how: String) =
            AppLog.event("play.recovery", "song" to mediaId, "how" to how, "try" to mediaId?.let { currentMediaIdRetryCount[it] }, "error" to errorKinds(error))

        // First of all: the player gives the next song's errors to the one playing, which is not at fault.
        // Without a next song it cannot be that, and the limits below apply.
        val otherKey = mediaId?.takeIf { player.hasNextMediaItem() }?.let { otherSongIn(error, it, adFreeSource.pinnedSwap(it)?.cacheKey) }
        if (otherKey != null) {
            recovering(handleNextSongError(otherKey, error))
            return
        }

        // Before anything is cleared or counted: the new file's address is saved.
        val changed = fileChangeIn(error)
        if (changed != null) {
            if (fileChanges.again(changed.key)) {
                recovering("file_changed")
                // Opens the song again where it is.
                player.prepare()
            } else {
                recovering("gave_up")
                mediaId?.let(::markSongAsFailed)
                handleFinalFailure()
            }
            return
        }

        if (mediaId != null && handleAdFreeUploadError(mediaId, error)) {
            recovering("upload")
            return
        }

        if (mediaId != null && hasExceededRetryLimit(mediaId)) {
            Timber.tag(TAG).w("Song $mediaId has exceeded retry limit, skipping")
            recovering("gave_up")
            markSongAsFailed(mediaId)
            handleFinalFailure()
            return
        }

        if (mediaId != null) {
            performAggressiveCacheClear(mediaId)
        }

        when {
            isAudioRendererError(error) -> {
                recovering("output")
                Timber.tag(TAG).d("AudioTrack error detected (${error.errorCode}), performing safe recovery")
                handleAudioRendererError(mediaId)
                return
            }

            isRangeNotSatisfiableError(error) -> {
                recovering("range")
                Timber.tag(TAG).d("Range Not Satisfiable (416) detected, performing strict recovery")
                handleRangeNotSatisfiableError(mediaId, error)
                return
            }

            isPageReloadError(error) -> {
                recovering("page_reload")
                Timber.tag(TAG).d("Page reload error detected, performing strict recovery")
                handlePageReloadError(mediaId)
                return
            }

            isExpiredUrlError(error) -> {
                recovering("new_address")
                Timber.tag(TAG).d("Expired URL (403/410) detected, refreshing stream URL")
                handleExpiredUrlError(mediaId, failedStreamClient)
                return
            }

            isFileNotFoundError(error) -> {
                recovering("cache_file_gone")
                Timber.tag(TAG).d("Cache file missing (ENOENT) detected, refreshing stream")
                handleFileNotFoundError(mediaId)
                return
            }

            isRemotePlaybackError(error) -> {
                recovering("new_address_remote")
                Timber.tag(TAG).d("Remote playback error detected (${error.errorCode}), refreshing stream URL")
                handleExpiredUrlError(mediaId, failedStreamClient)
                return
            }

            !isNetworkConnected.value -> {
                if (skipUnplayableWhileOffline()) return
                Timber.tag(TAG).d("No internet connection, waiting for connection")
                recovering("wait_for_network")
                waitOnNetworkError()
                return
            }

            isNetworkRelatedError(error) -> {
                recovering("network")
                Timber.tag(TAG).d("Network-related error detected while connected, attempting recovery")
                handleGenericIOError(mediaId)
                return
            }

            isStreamClientError(error) -> {
                recovering("next_client")
                Timber.tag(TAG).d("Stream client error detected (${error.errorCode}), trying the next client")
                handleStreamClientError(mediaId, failedStreamClient)
                return
            }

            isStuckPlayerError(error) -> {
                recovering("stuck")
                Timber.tag(TAG).d("Stuck-player timeout detected (${error.errorCode}), trying the next client")
                handleStreamClientError(mediaId, failedStreamClient)
                return
            }
        }

        recovering("none")
        if (dataStore.get(AutoSkipNextOnErrorKey, false)) {
            Timber.tag(TAG).d("Auto-skipping to next track due to unrecoverable error")
            skipOnError()
        } else {
            Timber.tag(TAG).d("Stopping playback due to unrecoverable error")
            stopOnError()
        }
    }

    /**
     * The next song, kept under [key], could not be loaded. The one playing is neither stopped nor
     * counted against. Returns what was done, for the log.
     */
    private fun handleNextSongError(
        key: String,
        error: PlaybackException,
    ): String {
        // Only the next one's bytes are at fault. After a change of file the new address is kept.
        val badRange = rangeErrorOf(error) != null
        if (badRange) performAggressiveCacheClear(key)
        val leftMs = player.duration.takeIf { it != C.TIME_UNSET }?.let { it - player.currentPosition }
        val moveOn = nextSongErrors.moveOn(key, player.currentPosition, leftMs)
        if (moveOn) {
            // As at the end of the song: not a song he chose, and paused stays paused.
            movingOn = true
            player.seekToDefaultPosition(player.nextMediaItemIndex)
        }
        player.prepare()
        return if (moveOn) "move_on" else if (badRange) "range_next" else "file_changed_next"
    }

    /**
     * Performs aggressive cache clearing for a media item.
     * Clears both player cache and download cache, plus URL cache.
     */
    private fun performAggressiveCacheClear(mediaId: String) {
        Timber.tag(TAG).d("Performing aggressive cache clear")

        songUrlCache.invalidate(mediaId)

        try {
            playerCache.removeResource(mediaId)
            Timber.tag(TAG).d("Cleared player cache")
        } catch (e: Exception) {
            Timber.tag(TAG).e("Failed to clear player cache type=${e::class.simpleName ?: "unknown"}")
        }
    }

    /**
     * Checks if a song has exceeded the retry limit.
     */
    private fun hasExceededRetryLimit(mediaId: String): Boolean {
        val currentRetries = currentMediaIdRetryCount[mediaId] ?: 0
        return currentRetries >= MAX_RETRY_PER_SONG
    }

    /**
     * Increments the retry count for a song.
     */
    private fun incrementRetryCount(mediaId: String) {
        val currentRetries = currentMediaIdRetryCount[mediaId] ?: 0
        currentMediaIdRetryCount[mediaId] = currentRetries + 1
        Timber.tag(TAG).d("Retry count for $mediaId: ${currentRetries + 1}/$MAX_RETRY_PER_SONG")
    }

    /**
     * Resets the retry count for a song (called on successful playback).
     */
    private fun resetRetryCount(mediaId: String) {
        currentMediaIdRetryCount.remove(mediaId)
        recentlyFailedSongs.remove(mediaId)
        rangeErrors.reset(mediaId)
        fileChanges.reset(mediaId)
        adFreeSource.pinnedSwap(mediaId)?.let { fileChanges.reset(it.cacheKey) }
    }

    /**
     * Marks a song as failed to prevent further retry attempts.
     *
     * FletchTunes: every give-up path (onPlayerError's own retry-limit check, and
     * refreshStreamAndRetry's) routes through here, so this is also where the user finds out
     * playback gave up — previously it just paused/skipped silently with nothing on screen.
     */
    private fun markSongAsFailed(mediaId: String) {
        recentlyFailedSongs.add(mediaId)
        currentMediaIdRetryCount.remove(mediaId)

        val title =
            player.currentMediaItem
                ?.takeIf { it.mediaId == mediaId }
                ?.mediaMetadata
                ?.title
                ?.toString()
        Handler(Looper.getMainLooper()).post {
            Toast
                .makeText(
                    this@MusicService,
                    getString(R.string.playback_failed_toast, title ?: mediaId),
                    Toast.LENGTH_LONG,
                ).show()
        }

        failedSongsClearJob?.cancel()
        failedSongsClearJob =
            scope.launch {
                delay(5 * 60 * 1000L) // 5 minutes
                recentlyFailedSongs.clear()
                Timber.tag(TAG).d("Cleared recently failed songs list")
            }
    }

    /**
     * Handles AudioTrack errors (write failed, init failed) with safe recovery.
     * These errors indicate the audio renderer is corrupted and needs careful reset.
     */
    private fun handleAudioRendererError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                try {
                    player.pause()
                    Timber.tag(TAG).d("Paused playback due to AudioTrack error")

                    // Wait longer for audio renderer to settle before retry
                    // This prevents the renderer from continuing to fail in a loop
                    delay(RETRY_DELAY_MS * 3) // 3 seconds instead of 1 second

                    if (!playerInitialized.value) {
                        Timber.tag(TAG).w("Player no longer initialized, aborting AudioTrack recovery")
                        return@launch
                    }

                    val currentIndex = player.currentMediaItemIndex
                    if (currentIndex != C.INDEX_UNSET) {
                        // Seek to current position to force a clean audio renderer reinit
                        val currentPosition = player.currentPosition
                        player.seekTo(currentIndex, currentPosition)
                        player.prepare()

                        Timber.tag(TAG).d("Retrying playback for $mediaId after AudioTrack error")

                        if (wasPlayingBeforeAudioFocusLoss) {
                            delay(500) // Brief delay to allow renderer to be ready
                            if (hasAudioFocus && playerInitialized.value) {
                                if (castConnectionHandler?.isCasting?.value != true) {
                                    player.play()
                                }
                            }
                        }
                    } else {
                        Timber.tag(TAG).w("Invalid media item index during AudioTrack recovery")
                        handleFinalFailure()
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error during AudioTrack error recovery")
                    handleFinalFailure()
                }
            }
    }

    /**
     * Handles Range Not Satisfiable (416) errors with strict recovery.
     * This error occurs when cached data doesn't match the actual stream size.
     */
    private fun handleRangeNotSatisfiableError(
        mediaId: String?,
        error: PlaybackException,
    ) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)
        val placeMs = player.currentPosition
        val first = rangeErrors.again(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                performAggressiveCacheClear(mediaId)

                delay(RETRY_DELAY_MS)

                val fromStart = !first && !movedSince(placeMs, player.currentPosition)
                if (fromStart) {
                    if (player.currentMediaItem?.metadata?.isEpisode == true) {
                        val held = storedPosition(mediaId, placeMs)
                        heldPlace.hold(mediaId, held)
                        saveEpisodePosition(mediaId, held)
                    }
                    // Not a move the user made, so a paused song keeps its saved place.
                    putPlaceBack { player.seekTo(player.currentMediaItemIndex, 0) }
                }
                player.prepare()
                val toMs = player.currentPosition
                logRangeError(mediaId, error, placeMs, toMs)

                Timber.tag(TAG).d("Retrying playback for $mediaId after 416 error (from ${toMs}ms)")
            }
    }

    /** The log: the byte a 416 was for, and the place before and after. Never the address. */
    private fun logRangeError(
        mediaId: String,
        error: PlaybackException,
        fromMs: Long,
        toMs: Long,
    ) {
        val range = rangeErrorOf(error) ?: return
        AppLog.event(
            "play.range_error",
            "song" to mediaId,
            "byte" to range.byte,
            "file_len" to range.fileLength,
            "at_ms" to fromMs,
            "to_ms" to toMs,
            "try" to currentMediaIdRetryCount[mediaId],
        )
    }

    /**
     * Handles "page needs to be reloaded" errors with strict recovery.
     * This requires clearing decryption caches and getting fresh stream URLs.
     */
    private fun handlePageReloadError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                Timber.tag(TAG).d("Handling page reload error for $mediaId")

                performAggressiveCacheClear(mediaId)

                // Additional delay for page reload errors as they may be rate-limited
                delay(RETRY_DELAY_MS * 2)

                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                player.seekTo(currentIndex, currentPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after page reload error")
            }
    }

    /**
     * Handles expired URL (403/410) errors by clearing caches and retrying.
     */
    private fun handleExpiredUrlError(
        mediaId: String?,
        failedStreamClient: String?,
    ) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        refreshStreamAndRetry(
            mediaId = mediaId,
            failedStreamClient = failedStreamClient,
            refreshCipherConfig = true,
            retryReason = "expired URL error",
        )
    }

    private fun refreshStreamAndRetry(
        mediaId: String,
        failedStreamClient: String?,
        refreshCipherConfig: Boolean,
        retryReason: String,
    ) {
        if (hasExceededRetryLimit(mediaId)) {
            Timber.tag(TAG).w("Song reached the retry limit during $retryReason")
            markSongAsFailed(mediaId)
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        songUrlCache.invalidate(mediaId)
        failedStreamClient?.let { InnerTubeXPlayer.markStreamClientFailed(mediaId, it) }
        Timber.tag(TAG).d("Cleared cached URL after $retryReason (client=$failedStreamClient)")

        if (refreshCipherConfig) {
            // A rejection can mean the cipher produced a wrong-but-non-throwing signature. If a
            // rate-limited refresh corrects the table, allow failed clients again on the next resolution.
            scope.launch {
                if (InnerTubeXPlayer.refreshAfterStreamRejection()) {
                    Timber.tag(TAG).d("Player config changed after stream rejection: restoring stream clients")
                    InnerTubeXPlayer.clearStreamClientFailures()
                }
            }
        }

        val retryPosition = player.currentPosition
        val retryIndex = player.currentMediaItemIndex
        val retryPlayWhenReady = player.playWhenReady
        retryJob?.cancel()
        retryJob =
            scope.launch {
                delay(RETRY_DELAY_MS)

                if (player.currentMediaItem?.mediaId != mediaId ||
                    player.currentMediaItemIndex != retryIndex ||
                    player.currentPosition != retryPosition ||
                    player.playWhenReady != retryPlayWhenReady
                ) {
                    Timber.tag(TAG).d("Skipping stale retry for $mediaId after $retryReason")
                    return@launch
                }

                retryJob = null
                player.seekTo(retryIndex, retryPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after $retryReason")
            }
    }

    /**
     * Handles IO_FILE_NOT_FOUND (ENOENT) by purging any cached state for the
     * media item and forcing the resolver to fetch a fresh stream URL.
     *
     * The aggressive cache clear at the top of [onPlayerError] already drops
     * the player cache entry and the cached stream URL, so re-preparing the
     * player here causes the resolver to take the "fetch fresh stream" path
     * instead of attempting another cache read for a file that no longer
     * exists on disk.
     */
    private fun handleFileNotFoundError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                if (currentIndex == C.INDEX_UNSET) {
                    Timber.tag(TAG).w("Invalid media item index during file-not-found recovery")
                    handleFinalFailure()
                    return@launch
                }
                player.seekTo(currentIndex, currentPosition)
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after IO_FILE_NOT_FOUND")
            }
    }

    private fun handleStreamClientError(
        mediaId: String?,
        failedStreamClient: String?,
    ) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        refreshStreamAndRetry(
            mediaId = mediaId,
            failedStreamClient = failedStreamClient,
            refreshCipherConfig = false,
            retryReason = "stream client error",
        )
    }

    /**
     * Handles generic IO errors with recovery attempt.
     */
    private fun handleGenericIOError(mediaId: String?) {
        if (mediaId == null) {
            handleFinalFailure()
            return
        }

        incrementRetryCount(mediaId)

        retryJob?.cancel()
        retryJob =
            scope.launch {
                performAggressiveCacheClear(mediaId)
                delay(RETRY_DELAY_MS)

                val currentPosition = player.currentPosition
                val currentIndex = player.currentMediaItemIndex
                if (currentIndex != C.INDEX_UNSET) {
                    player.seekTo(currentIndex, currentPosition)
                }
                player.prepare()

                Timber.tag(TAG).d("Retrying playback for $mediaId after generic IO error")
            }
    }

    /**
     * Handles final failure when all recovery attempts have been exhausted.
     */
    private fun handleFinalFailure() {
        val autoSkipOnError = dataStore.get(AutoSkipNextOnErrorKey, false)
        val autoplay = dataStore.get(AutoplayKey, true)
        val canAdvance = player.hasNextMediaItem()

        if (autoSkipOnError || (autoplay && canAdvance)) {
            Timber.tag(TAG).d("All recovery attempts exhausted, auto-skipping to next track")
            skipOnError()
        } else {
            Timber.tag(TAG).d("All recovery attempts exhausted, stopping playback")
            stopOnError()
        }
    }

    override fun onDeviceVolumeChanged(
        volume: Int,
        muted: Boolean,
    ) {
        super.onDeviceVolumeChanged(volume, muted)
        val pauseOnMute = dataStore.get(PauseOnMute, false)

        if ((volume == 0 || muted) && pauseOnMute) {
            if (player.isPlaying) {
                wasPlayingBeforeVolumeMute = true
                isPausedByVolumeMute = true
                player.pause()
            }
        } else if (volume > 0 && !muted && pauseOnMute) {
            if (wasPlayingBeforeVolumeMute && !player.isPlaying && castConnectionHandler?.isCasting?.value != true) {
                wasPlayingBeforeVolumeMute = false
                isPausedByVolumeMute = false
                player.play()
            }
        }
    }

    /** The player cache and the network. */
    private fun createStreamDataSource(): CacheDataSource.Factory =
        CacheDataSource
            .Factory()
            .setCache(playerCache)
            .setUpstreamDataSourceFactory(
                DefaultDataSource.Factory(
                    this,
                    OkHttpDataSource.Factory(
                        OkHttpClient
                            .Builder()
                            .proxy(YouTube.proxy)
                            .proxyAuthenticator { _, response ->
                                YouTube.proxyAuth?.let { auth ->
                                    response.request
                                        .newBuilder()
                                        .header("Proxy-Authorization", auth)
                                        .build()
                                } ?: response.request
                            }.build(),
                    ),
                ),
            )

    /** [stream] behind what is downloaded. */
    private fun createCacheDataSource(stream: CacheDataSource.Factory): CacheDataSource.Factory =
        CacheDataSource
            .Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(stream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(FLAG_IGNORE_CACHE_ON_ERROR)

    private var isSilenceSkipping = false

    private fun handleLongSilenceDetected() {
        if (!instantSilenceSkipEnabled.value) return
        if (silenceSkipJob?.isActive == true) return

        silenceSkipJob =
            scope.launch {
                // Debounce so short fades or transitions do not trigger a jump.
                delay(200)
                performInstantSilenceSkip()
            }
    }

    private suspend fun performInstantSilenceSkip() {
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        if (duration <= INSTANT_SILENCE_SKIP_STEP_MS) return

        isSilenceSkipping = true
        try {
            var hops = 0
            val silenceProcessor = playerSilenceProcessors[player] ?: return
            while (coroutineContext.isActive && instantSilenceSkipEnabled.value && silenceProcessor.isCurrentlySilent()) {
                val current = player.currentPosition
                val target = (current + INSTANT_SILENCE_SKIP_STEP_MS).coerceAtMost(duration - 500)

                if (target <= current) break

                // Reset silence tracking before seeking to prevent immediate re-trigger
                silenceProcessor.resetTracking()
                player.seekTo(target)
                hops++

                if (hops >= 80 || target >= duration - 500) break

                delay(INSTANT_SILENCE_SKIP_SETTLE_MS)
            }
            if (hops > 0) {
                Timber.tag(TAG).d("Silence skip: jumped $hops times")
            }
        } finally {
            isSilenceSkipping = false
        }
    }

    private fun syncDiscordState() {
        if (!discordRpcEnabled) return

        val songId = player.currentMetadata?.id
        if (songId == null) {
            Timber.tag("DiscordSvc").d("syncDiscordState: no song, clearing presence")
            DiscordRpcManager.clear()
            return
        }

            if (!DiscordRpcManager.isReady()) {
            if (discordIntentionalDisconnect) {
                Timber.tag("DiscordSvc").d("syncDiscordState: not ready, skipping (intentional disconnect)")
                return
            }
            val token = DiscordRpcManager.getAccessToken()
            val now = System.currentTimeMillis()
            if (token != null && (now - lastDiscordReconnectAttemptAtMs) > 30_000L) {
                lastDiscordReconnectAttemptAtMs = now
                Timber.tag("DiscordSvc").i("syncDiscordState: not ready, attempting reconnect")
                scope.launch(Dispatchers.IO) {
                    if (!DiscordRpcManager.isInitialized()) {
                        DiscordRpcManager.init(this@MusicService)
                    }
                    DiscordRpcManager.reconnectWithToken(token)
                }
            }
            return
        }

        val isPlaying = player.isPlaying
        if (DiscordRpcManager.isShowingSong(songId, isPlaying)) {
            Timber.tag("DiscordSvc").d("syncDiscordState: dedup, already showing songId=%s isPlaying=%s", songId, isPlaying)
            return
        }

        scope.launch(Dispatchers.IO) {
            val (freshSongId, freshIsPlaying) = withContext(Dispatchers.Main.immediate) {
                player.currentMetadata?.id to player.isPlaying
            }
            if (freshSongId == null) return@launch
            val song = database.song(freshSongId).first() ?: return@launch
            updateDiscordRPC(song, freshIsPlaying)
        }
    }

    private suspend fun updateDiscordRPC(song: Song, isPlaying: Boolean) {
        if (!DiscordRpcManager.isReady()) {
            Timber.tag("DiscordSvc").w("updateDiscordRPC: skipping — not ready")
            return
        }
        if (!discordRpcEnabled) {
            Timber.tag("DiscordSvc").w("updateDiscordRPC: skipping — RPC disabled")
            return
        }

        Timber.tag("DiscordSvc").i("updateDiscordRPC: song=%s, isPlaying=%s", song.song.title, isPlaying)

        // ExoPlayer must be accessed on the main thread
        val (currentPosition, speed) = withContext(Dispatchers.Main.immediate) {
            player.currentPosition to player.playbackParameters.speed
        }
        val adjustedTime = (currentPosition / speed).toLong()
        val now = System.currentTimeMillis()
        val startTime = if (isPlaying) now - adjustedTime else 0L
        val durationMs = song.song.duration.takeIf { it > 0 }?.times(1000L)
        val remainingMs = durationMs?.minus(currentPosition)?.coerceAtLeast(0L)
        val adjustedRemainingMs = remainingMs?.let { (it / speed).toLong() }
        val endTime = if (isPlaying && adjustedRemainingMs != null) now + adjustedRemainingMs else null

        val artistName = song.artists.joinToString { it.name }.ifEmpty { DiscordDefaults.UNKNOWN_ARTIST }
        val albumName = song.album?.title
        val songTitle = if (speed != 1.0f) {
            "${song.song.title} [${String.format("%.2fx", speed)}]"
        } else {
            song.song.title
        }
        val artistThumbnail = song.artists.firstOrNull()?.thumbnailUrl

        val advancedMode = dataStore.get(DiscordAdvancedModeKey, false)
        val activityType = dataStore.get(DiscordActivityTypeKey, DiscordDefaults.ACTIVITY_TYPE).toIntOrNull() ?: DiscordActivity.TYPE_LISTENING
        val activityName = dataStore.get(DiscordActivityNameKey, DiscordDefaults.ACTIVITY_NAME)
        val stateTemplate = dataStore.get(DiscordStateTemplateKey, DiscordDefaults.STATE_TEMPLATE)
        val detailsTemplate = dataStore.get(DiscordDetailsTemplateKey, DiscordDefaults.DETAILS_TEMPLATE)
        val btn1Enabled = dataStore.get(DiscordButton1EnabledKey, true)
        val btn1Label = dataStore.get(DiscordButton1LabelKey, DiscordDefaults.BUTTON1_LABEL)
        val btn1Url = dataStore.get(DiscordButton1UrlKey, DiscordDefaults.BUTTON1_URL_TEMPLATE)
        val btn2Enabled = dataStore.get(DiscordButton2EnabledKey, true)
        val btn2Label = dataStore.get(DiscordButton2LabelKey, DiscordDefaults.BUTTON2_LABEL)
        val btn2Url = dataStore.get(DiscordButton2UrlKey, DiscordDefaults.BUTTON2_URL)

        Timber.tag("DiscordSvc").d(
            "updateDiscordRPC: prefs — advancedMode=%s, activityType=%d, activityName=%s, stateTemplate=%s, detailsTemplate=%s",
            advancedMode, activityType, activityName, stateTemplate, detailsTemplate,
        )

        val activity = DiscordActivityBuilder.build(
            song = song,
            artistName = artistName,
            albumName = albumName,
            artistThumbnail = artistThumbnail,
            songTitle = songTitle,
            startTimestamp = startTime,
            endTimestamp = endTime,
            advancedMode = advancedMode,
            activityType = activityType,
            activityName = activityName,
            stateTemplate = stateTemplate,
            detailsTemplate = detailsTemplate,
            btn1Enabled = btn1Enabled,
            btn1Label = btn1Label,
            btn1Url = btn1Url,
            btn2Enabled = btn2Enabled,
            btn2Label = btn2Label,
            btn2Url = btn2Url,
        )

        Timber.tag("DiscordSvc").i("updateDiscordRPC: type=%d name=%s state=%s details=%s start=%d end=%d isPlaying=%s",
            activity.activityType, activity.name, activity.state, activity.details, startTime, endTime ?: 0L, isPlaying)

        val statusStr = dataStore.get(DiscordUserStatusKey, DiscordDefaults.USER_STATUS)
        val presenceStatus = when (statusStr) {
            DiscordDefaults.STATUS_IDLE -> if (advancedMode) PresenceStatus.Idle else PresenceStatus.Online
            DiscordDefaults.STATUS_DND -> if (advancedMode) PresenceStatus.Dnd else PresenceStatus.Online
            else -> PresenceStatus.Online
        }

        DiscordRpcManager.setActivity(
            activity,
            songId = song.song.id,
            isPlaying = isPlaying,
            status = presenceStatus,
        )

        val fetched = fetchArtistThumbnail(song)
        if (fetched != null && DiscordRpcManager.isReady() && discordRpcEnabled) {
            Timber.tag("DiscordSvc").i("updateDiscordRPC: updating with fetched thumbnail")
            val fetchedArtistName = fetched.artists.joinToString { it.name }.ifEmpty { DiscordDefaults.UNKNOWN_ARTIST }
            val fetchedAlbumName = fetched.album?.title
            val fetchedArtistThumbnail = fetched.artists.firstOrNull()?.thumbnailUrl

            val (freshPosition, freshSpeed, freshIsPlaying) = withContext(Dispatchers.Main.immediate) {
                Triple(player.currentPosition, player.playbackParameters.speed, player.isPlaying)
            }
            val freshAdjustedTime = (freshPosition / freshSpeed).toLong()
            val freshNow = System.currentTimeMillis()
            val freshStartTime = if (freshIsPlaying) freshNow - freshAdjustedTime else 0L
            val freshDurationMs = fetched.song.duration.takeIf { it > 0 }?.times(1000L)
            val freshRemainingMs = freshDurationMs?.minus(freshPosition)?.coerceAtLeast(0L)
            val freshAdjustedRemainingMs = freshRemainingMs?.let { (it / freshSpeed).toLong() }
            val freshEndTime = if (freshIsPlaying && freshAdjustedRemainingMs != null) freshNow + freshAdjustedRemainingMs else null

            val fetchedActivity = DiscordActivityBuilder.build(
                song = fetched,
                artistName = fetchedArtistName,
                albumName = fetchedAlbumName,
                artistThumbnail = fetchedArtistThumbnail,
                songTitle = songTitle,
                startTimestamp = freshStartTime,
                endTimestamp = freshEndTime,
                advancedMode = advancedMode,
                activityType = activityType,
                activityName = activityName,
                stateTemplate = stateTemplate,
                detailsTemplate = detailsTemplate,
                btn1Enabled = btn1Enabled,
                btn1Label = btn1Label,
                btn1Url = btn1Url,
                btn2Enabled = btn2Enabled,
                btn2Label = btn2Label,
                btn2Url = btn2Url,
            )

            DiscordRpcManager.setActivity(
                fetchedActivity,
                songId = song.song.id,
                isPlaying = freshIsPlaying,
                status = presenceStatus,
            )
        } else {
            Timber.tag("DiscordSvc").i("updateDiscordRPC: fetched=%s (no thumbnail update)", fetched != null)
        }
    }

    private suspend fun fetchArtistThumbnail(song: Song): Song? {
        val artist = song.artists.firstOrNull()
        if (artist == null) {
            Timber.tag("DiscordSvc").d("fetchArtistThumbnail: no artist, skipping")
            return null
        }
        if (artist.thumbnailUrl != null) {
            Timber.tag("DiscordSvc").d("fetchArtistThumbnail: artist already has thumbnail, skipping")
            return null
        }

        val browseId = when {
            artist.channelId != null && !artist.channelId.startsWith("LA")
                && !artist.channelId.startsWith("FEmusic_library_privately_owned") -> {
                artist.channelId
            }
            !artist.id.startsWith("LA")
                && !artist.id.startsWith("FEmusic_library_privately_owned") -> {
                artist.id
            }
            else -> {
                Timber.tag("DiscordSvc").d("fetchArtistThumbnail: no valid browseId for artist %s", artist.name)
                return null
            }
        }

        Timber.tag("DiscordSvc").d("fetchArtistThumbnail: fetching for artist=%s, browseId=%s", artist.name, browseId)

        return try {
            val artistPage = withContext(Dispatchers.IO) {
                YouTube.artist(browseId).getOrNull()
            }
            val thumbnail = artistPage?.artist?.thumbnail?.resize(1080, 1080)
            if (thumbnail != null) {
                Timber.tag("DiscordSvc").d("fetchArtistThumbnail: got thumbnail for %s", artist.name)
                withContext(Dispatchers.IO) {
                    database.updateArtistThumbnail(artist.id, thumbnail)
                }
                database.getSongById(song.song.id)
            } else {
                Timber.tag("DiscordSvc").d("fetchArtistThumbnail: no thumbnail found for %s", artist.name)
                null
            }
        } catch (e: Exception) {
            Timber.tag("DiscordSvc").w(e, "fetchArtistThumbnail: failed for artist=%s", artist.name)
            null
        }
    }

    private fun createDataSourceFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
    ): DataSource.Factory {
        val stream = createStreamDataSource()
        val downloads = createCacheDataSource(stream)
        fun resolve(dataSpec: DataSpec, opened: OpenedFile): Source {
            val mediaId = dataSpec.key ?: error("No media id")
            val opening = Opening(mediaId, dataSpec.position, AppLog.starts) { SystemClock.elapsedRealtime() }
            // Row 258: a feed episode with a confident channel-upload match plays the upload.
            resolveAdFreeUpload(dataSpec, mediaId, normalizationProcessor, playerProvider, opening, opened)?.let { return Source(it) }
            val storedFormat =
                recentFormats[mediaId]
                    ?: opening.part("format") { runBlocking(Dispatchers.IO) { database.format(mediaId).first() } }
            opening.part("loudness") {
                applyAudioNormalizationBeforePlayback(
                    processor = normalizationProcessor,
                    playerProvider = playerProvider,
                    mediaId = mediaId,
                    loudnessDb = storedFormat?.loudnessDb,
                    perceptualLoudnessDb = storedFormat?.perceptualLoudnessDb,
                    preserveCachedIfMissing = true,
                )
            }

            fun fileInLog(
                itag: Int? = storedFormat?.itag,
                type: String? = storedFormat?.mimeType,
                length: Long? = storedFormat?.contentLength,
            ): List<Pair<String, Any?>> {
                val cached = songFiles.cached(mediaId)
                return streamFile(itag, type, length, cached?.itag, cached?.type, cached?.length ?: songFiles.cachedLength(mediaId))
            }

            /** Reads from [stream]'s address, together with cached and downloaded bytes of the same file only. */
            fun from(stream: CachedStreamUrl): Source {
                val file = checkNotNull(stream.file)
                songFiles.useAddress(mediaId, dataSpec.position, file, opened)
                return Source(dataSpec.withResolvedStream(stream), downloads = songFiles.downloadFits(mediaId, file))
            }

            val shouldBypassCache = bypassCacheForQualityChange.contains(mediaId)

            if (!shouldBypassCache) {
                val usePlayerCache = opening.part("settings") { dataStore.get(EnableSongCacheKey, true) }

                // Row 258: publisher audio is stored as MP3; YouTube's streams are Opus or AAC.
                val cachedSource =
                    if (storedFormat?.mimeType == "audio/mpeg") EpisodeAudioSource.PODCAST_FEED else EpisodeAudioSource.YOUTUBE
                if (opening.part("downloads") {
                        songFiles.readDownload(mediaId, dataSpec.position, storedFormat, opened, completed = isDownloadedForOffline(mediaId))
                    }
                ) {
                    opening.answered("download", file = fileInLog())
                    recoverSongDeduped(mediaId)
                    recordAudioSource(mediaId, cachedSource)
                    return Source(dataSpec, downloads = true)
                }

                if (usePlayerCache && opening.part("cache") { songFiles.readCached(mediaId, dataSpec.position, storedFormat, opened) }) {
                    opening.answered("cache", file = fileInLog())
                    recoverSongDeduped(mediaId)
                    recordAudioSource(mediaId, cachedSource)
                    return Source(dataSpec)
                }

                songUrlCache[mediaId]?.let { cachedStream ->
                    opening.answered("saved_address", client = cachedStream.clientName, file = cachedStream.file.let { fileInLog(it?.itag, it?.type, it?.length) })
                    recoverSongDeduped(mediaId)
                    currentStreamClient.value = cachedStream.clientName
                    recordAudioSource(
                        mediaId,
                        if (cachedStream.clientName == InnerTubeXPlayer.PUBLISHER_AUDIO_CLIENT) EpisodeAudioSource.PODCAST_FEED else EpisodeAudioSource.YOUTUBE,
                    )
                    return from(cachedStream)
                }
            } else {
                Timber.tag(TAG).i("BYPASSING CACHE for $mediaId due to quality change")
            }

            val cacheGeneration = songUrlCache.generation(mediaId)
            Timber.tag(TAG).i("FETCHING STREAM: $mediaId | quality=$audioQuality")
            val playbackData =
                runBlocking(Dispatchers.IO) {
                    val song = database.songEntity(mediaId)
                    InnerTubeXPlayer.playerResponseForPlayback(
                        mediaId,
                        audioQuality = audioQuality,
                        connectivityManager = connectivityManager,
                        contentHints = ContentHints(
                            isExplicit = song?.explicit,
                            isUploaded = song?.isUploaded,
                        ),
                    )
                }.getOrElse { throwable ->
                    opening.answered(
                        "lookup",
                        lookup = true,
                        error = (throwable as? PlaybackException)?.errorCodeName ?: throwable.javaClass.simpleName,
                    )
                    when (throwable) {
                        is PlaybackException -> {
                            throw throwable
                        }

                        is java.net.ConnectException, is java.net.UnknownHostException -> {
                            throw PlaybackException(
                                getString(R.string.error_no_internet),
                                throwable,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            )
                        }

                        is java.net.SocketTimeoutException -> {
                            throw PlaybackException(
                                getString(R.string.error_timeout),
                                throwable,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                            )
                        }

                        else -> {
                            throw PlaybackException(
                                getString(R.string.error_unknown),
                                throwable,
                                PlaybackException.ERROR_CODE_REMOTE_ERROR,
                            )
                        }
                    }
                }

            val nonNullPlayback =
                requireNotNull(playbackData) {
                    getString(R.string.error_unknown)
                }
            opening.answered(
                "lookup",
                lookup = true,
                client = nonNullPlayback.streamClient,
                file = nonNullPlayback.format.let { fileInLog(it.itag, it.mimeType, it.contentLength) },
            )
            // The publisher's own file has ads put in, so only the player knows its length.
            if (nonNullPlayback.streamClient != InnerTubeXPlayer.PUBLISHER_AUDIO_CLIENT) {
                (nonNullPlayback.format.approxDurationMs?.toLongOrNull() ?: nonNullPlayback.videoDetails?.lengthSeconds?.toLongOrNull()?.times(1000L))
                    ?.takeIf { it > 0 }
                    ?.let { streamLengths[mediaId] = it }
            }
            run {
                val format = nonNullPlayback.format
                val loudnessDb = nonNullPlayback.audioConfig?.loudnessDb
                val perceptualLoudnessDb = nonNullPlayback.audioConfig?.perceptualLoudnessDb

                Timber
                    .tag(TAG)
                    .d("Storing format for $mediaId with loudnessDb: $loudnessDb, perceptualLoudnessDb: $perceptualLoudnessDb")
                if (loudnessDb == null && perceptualLoudnessDb == null) {
                    Timber.tag(TAG).w("No loudness data available from YouTube for video: $mediaId")
                }
                applyAudioNormalizationBeforePlayback(
                    processor = normalizationProcessor,
                    playerProvider = playerProvider,
                    mediaId = mediaId,
                    loudnessDb = loudnessDb,
                    perceptualLoudnessDb = perceptualLoudnessDb,
                )

                val contentLength = format.contentLength
                if (contentLength != null) {
                    val found =
                        FormatEntity(
                            id = mediaId,
                            itag = format.itag,
                            mimeType = format.mimeType.substringBefore(";"),
                            codecs =
                                format.mimeType
                                    .substringAfter("codecs=", missingDelimiterValue = "")
                                    .substringBefore(";")
                                    .trim()
                                    .removeSurrounding("\""),
                            bitrate = format.bitrate,
                            sampleRate = format.audioSampleRate,
                            contentLength = contentLength,
                            loudnessDb = loudnessDb,
                            perceptualLoudnessDb = perceptualLoudnessDb,
                            playbackUrl = nonNullPlayback.playbackTracking?.videostatsPlaybackUrl?.baseUrl,
                        )
                    recentFormats.put(found)
                    database.query { upsert(found) }
                } else {
                    recentFormats.forget(mediaId)
                    Timber.tag(TAG).w("Skipping format persistence without content length for $mediaId")
                }
                recoverSongDeduped(mediaId, nonNullPlayback)

                if (bypassCacheForQualityChange.remove(mediaId)) {
                    Timber.tag(TAG).d("Cleared bypass cache flag for $mediaId after fresh fetch")
                }

                val streamUrl = nonNullPlayback.streamUrl
                val file =
                    FileId.offered(
                        format.itag,
                        format.mimeType,
                        contentLength,
                        streamUrl,
                        publisher = nonNullPlayback.streamClient == InnerTubeXPlayer.PUBLISHER_AUDIO_CLIENT,
                    )
                currentStreamClient.value = nonNullPlayback.streamClient
                recordAudioSource(
                    mediaId,
                    if (nonNullPlayback.streamClient == InnerTubeXPlayer.PUBLISHER_AUDIO_CLIENT) EpisodeAudioSource.PODCAST_FEED else EpisodeAudioSource.YOUTUBE,
                )

                songUrlCache.put(
                    mediaId = mediaId,
                    url = streamUrl,
                    requestHeaders = nonNullPlayback.streamHeaders,
                    clientName = nonNullPlayback.streamClient,
                    expiresInSeconds = nonNullPlayback.streamExpiresInSeconds,
                    requireBoundedRange = nonNullPlayback.requireBoundedRange,
                    rangeChunkSizeBytes = nonNullPlayback.rangeChunkSizeBytes,
                    useRangeChunks = nonNullPlayback.useRangeChunks,
                    file = file,
                    expectedGeneration = cacheGeneration,
                )

                // The address is saved by now: if the song has to be opened again, that is what it finds.
                return from(
                    CachedStreamUrl(
                        url = streamUrl,
                        requestHeaders = nonNullPlayback.streamHeaders,
                        clientName = nonNullPlayback.streamClient,
                        requireBoundedRange = nonNullPlayback.requireBoundedRange,
                        rangeChunkSizeBytes = nonNullPlayback.rangeChunkSizeBytes,
                        useRangeChunks = nonNullPlayback.useRangeChunks,
                        file = file,
                    ),
                )
            }
        }
        return DataSource.Factory { OneFileDataSource(downloads.createDataSource(), stream.createDataSource(), ::resolve) }
    }

    private val songFiles by lazy { SongFiles(playerCache, downloadCache) }

    /** Formats just looked up, for the second opening of a start in the middle of a song. */
    private val recentFormats = RecentFormats({ SystemClock.elapsedRealtime() })

    /** Row 258: loudness of each ad-free upload fetched this run, by its cache key. */
    private val adFreeLoudness = ConcurrentHashMap<String, Pair<Double?, Double?>>()

    /** Row 258: upload cache keys already retried once after a playback error. */
    private val adFreeRetried = ConcurrentHashMap.newKeySet<String>()

    /** Row 252: uploads given up on during the play being reported, by video id. */
    private val failedUploads = ConcurrentHashMap.newKeySet<String>()

    /**
     * Row 258: the upload's stream for [mediaId] when it is a feed episode that plays its ad-free
     * channel upload, or null to resolve [mediaId] as usual. The upload's bytes and stream URL are
     * cached under the swap's own key, never under the episode's. Downloaded episodes play the
     * download. A failed stream extraction throws, and [onPlayerError] then falls back to the feed.
     */
    private fun resolveAdFreeUpload(
        dataSpec: DataSpec,
        mediaId: String,
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
        opening: Opening,
        opened: OpenedFile,
    ): DataSpec? {
        val swap: AdFreeSwap =
            when {
                adFreeSource.pinnedSwap(mediaId) != null -> adFreeSource.pinnedSwap(mediaId)
                adFreeSource.isDecided(mediaId) -> null
                else ->
                    opening.part("swap") {
                        runBlocking(Dispatchers.IO) { adFreeSource.decide(mediaId, downloaded = isDownloadedMedia(mediaId)) }
                    }
            } ?: return null
        val key = swap.cacheKey
        val keyed = dataSpec.buildUpon().setKey(key).build()
        fun ready(stream: CachedStreamUrl?): DataSpec {
            currentStreamClient.value = stream?.clientName ?: currentStreamClient.value
            recordAudioSource(mediaId, EpisodeAudioSource.ADFREE_UPLOAD)
            adFreeLoudness[key]?.let { (loudness, perceptual) ->
                applyAudioNormalizationBeforePlayback(normalizationProcessor, playerProvider, mediaId, loudness, perceptual)
            }
            stream?.let { songFiles.useAddress(key, dataSpec.position, checkNotNull(it.file), opened) }
            return stream?.let { keyed.withResolvedStream(it) } ?: keyed
        }

        if (dataStore.get(EnableSongCacheKey, true) && songFiles.readCached(key, dataSpec.position, stored = null, opened = opened)) {
            opening.answered("upload_cache")
            return ready(null)
        }
        songUrlCache[key]?.let {
            opening.answered("upload_saved_address")
            return ready(it)
        }

        val cacheGeneration = songUrlCache.generation(key)
        Timber.tag(TAG).i("FETCHING AD-FREE STREAM: ${swap.videoId} for episode $mediaId | quality=$audioQuality")
        val playback =
            runBlocking(Dispatchers.IO) {
                InnerTubeXPlayer.playerResponseForPlayback(
                    swap.videoId,
                    audioQuality = audioQuality,
                    connectivityManager = connectivityManager,
                )
            }.getOrNull()?.takeIf { it.streamClient != InnerTubeXPlayer.PUBLISHER_AUDIO_CLIENT }
                .also {
                    opening.answered(
                        "upload_lookup",
                        lookup = true,
                        client = it?.streamClient,
                        error = if (it == null) "no_stream" else null,
                    )
                }
                ?: throw PlaybackException(
                    "No stream for ad-free upload ${swap.videoId}",
                    null,
                    PlaybackException.ERROR_CODE_REMOTE_ERROR,
                )
        val file = playback.format.let { FileId.offered(it.itag, it.mimeType, it.contentLength, playback.streamUrl) }
        adFreeLoudness[key] = playback.audioConfig?.loudnessDb to playback.audioConfig?.perceptualLoudnessDb
        songUrlCache.put(
            mediaId = key,
            url = playback.streamUrl,
            requestHeaders = playback.streamHeaders,
            clientName = playback.streamClient,
            expiresInSeconds = playback.streamExpiresInSeconds,
            requireBoundedRange = playback.requireBoundedRange,
            rangeChunkSizeBytes = playback.rangeChunkSizeBytes,
            useRangeChunks = playback.useRangeChunks,
            file = file,
            expectedGeneration = cacheGeneration,
        )
        return ready(
            CachedStreamUrl(
                url = playback.streamUrl,
                requestHeaders = playback.streamHeaders,
                clientName = playback.streamClient,
                requireBoundedRange = playback.requireBoundedRange,
                rangeChunkSizeBytes = playback.rangeChunkSizeBytes,
                useRangeChunks = playback.useRangeChunks,
                file = file,
            ),
        )
    }

    /**
     * Row 258: a playback error while an episode plays its ad-free upload. The first one refreshes
     * the upload's stream; the next plays the feed from the same point (in feed time). True when
     * handled here.
     */
    private fun handleAdFreeUploadError(
        mediaId: String,
        error: PlaybackException,
    ): Boolean {
        val swap = adFreeSource.pinnedSwap(mediaId) ?: return false
        if (isAudioRendererError(error)) return false
        songUrlCache.invalidate(swap.cacheKey)
        val index = player.currentMediaItemIndex
        val uploadPosition = player.currentPosition.coerceAtLeast(0L)
        if (adFreeRetried.add(swap.cacheKey)) {
            Timber.tag(TAG).w("Ad-free upload ${swap.videoId} failed for $mediaId; refreshing its stream")
            player.seekTo(index, uploadPosition)
        } else {
            failedUploads += swap.videoId
            adFreeSource.markFailed(mediaId)
            recordAudioSource(mediaId, null)
            val feedPosition = swap.toFeed(uploadPosition)
            Timber.tag(TAG).w("Ad-free upload ${swap.videoId} failed again; $mediaId plays the feed from ${feedPosition}ms")
            moveByApp { player.seekTo(index, feedPosition) }
        }
        player.prepare()
        return true
    }

    private fun createMediaSourceFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        playerProvider: () -> ExoPlayer?,
    ) =
        DefaultMediaSourceFactory(
            createDataSourceFactory(normalizationProcessor, playerProvider),
            ExtractorsFactory {
                arrayOf(
                    MatroskaExtractor(),
                    FragmentedMp4Extractor(),
                    Mp4Extractor(),
                    // Publisher (RSS) podcast audio: MP3, raw AAC and Ogg.
                    Mp3Extractor(),
                    AdtsExtractor(),
                    OggExtractor(),
                )
            },
        )

    private fun createRenderersFactory(
        normalizationProcessor: VolumeNormalizationAudioProcessor,
        eqProcessor: CustomEqualizerAudioProcessor,
        silenceProcessor: SilenceDetectorAudioProcessor,
        useAudioTrackPlaybackParams: Boolean,
    ) = object : DefaultRenderersFactory(this) {
        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out,
            )
            val coreRendererIndex = out.indexOfFirst { it is MediaCodecAudioRenderer }
            if (coreRendererIndex == -1) return
            out[coreRendererIndex] =
                object : MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink,
                ) {
                    override fun getCodecOperatingRateV23(
                        targetPlaybackSpeed: Float,
                        format: Format,
                        streamFormats: Array<Format>,
                    ): Float =
                        super.getCodecOperatingRateV23(
                            if (targetPlaybackSpeed in 0.95f..1.05f) 1f else targetPlaybackSpeed,
                            format,
                            streamFormats,
                        )

                    override fun onCodecInitialized(
                        name: String,
                        configuration: MediaCodecAdapter.Configuration,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        AppLog.starts.step("decoder", at = initializedTimestampMs, took = initializationDurationMs, more = listOf("name" to name))
                        super.onCodecInitialized(name, configuration, initializedTimestampMs, initializationDurationMs)
                    }

                    override fun onOutputFormatChanged(
                        format: Format,
                        mediaFormat: android.media.MediaFormat?,
                    ) {
                        AppLog.starts.step("format")
                        super.onOutputFormatChanged(format, mediaFormat)
                    }
                }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ) = DefaultAudioSink
            .Builder(this@MusicService)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(useAudioTrackPlaybackParams)
            .setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(
                    arrayOf(
                        normalizationProcessor,
                        eqProcessor,
                        silenceProcessor,
                    ),
                    SilenceSkippingAudioProcessor(2_000_000, 20_000, 256),
                    SonicAudioProcessor(),
                ),
            ).build()
            .let { if (AppLog.enabled) StartSink(it, AppLog.starts) else it }
    }

    override fun onPlaybackStatsReady(
        eventTime: AnalyticsListener.EventTime,
        playbackStats: PlaybackStats,
    ) {
        val mediaItem = eventTime.timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem
        val historyDurationMs = dataStore[HistoryDuration]?.times(1000f) ?: 30000f

        if (playbackStats.totalPlayTimeMs >= historyDurationMs &&
            !dataStore.get(PauseListenHistoryKey, false)
        ) {
            database.query {
                incrementTotalPlayTime(mediaItem.mediaId, playbackStats.totalPlayTimeMs)
                try {
                    insert(
                        Event(
                            songId = mediaItem.mediaId,
                            timestamp = LocalDateTime.now(),
                            playTime = playbackStats.totalPlayTimeMs,
                        ),
                    )
                } catch (_: SQLException) {
                }
            }
        }
    }

    /**
     * Persists the currently playing queue's songs/position to the Room-backed QueueBoard
     * immediately (not on the 60s timer that `saveQueueToDisk()` uses) — this is the fix for
     * FLETCHTUNES-QUEUES.md's hypothesis 3 (a queue edit lost because `EVENT_TIMELINE_CHANGED`
     * never triggered a save). Called from every queue-mutating event; cheap no-op if nothing
     * is playing or no board queue is active yet.
     */
    /**
     * FletchTunes: plays [episode] in the pinned Podcasts queue. If that queue is in
     * the player, the episode is jumped to, or put in at the current episode's place; otherwise
     * QueueBoard puts it in the saved queue and the queue is loaded. Main thread.
     */
    private fun playInPodcastQueue(episode: com.metrolist.music.models.MediaMetadata, playWhenReady: Boolean) {
        val generation = boardQueueGeneration
        val sid = AppLog.starts.currentId()
        if (activeQueueBoardId == PodcastQueue.ID && player.mediaItemCount > 0) {
            scope.launch(SilentHandler + AppLog.starts.carry(sid)) {
                queueBoard.keepPlayed(listOf(episode.id))
                if (generation != boardQueueGeneration || player.mediaItemCount == 0) return@launch
                val existing = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == episode.id }
                if (existing == null) {
                    player.addMediaItem(player.currentMediaItemIndex.coerceAtLeast(0), episode.toMediaItem())
                    // Row 194: one playlist change per main-thread turn.
                    kotlinx.coroutines.yield()
                }
                val place = if (player.currentMediaItem?.mediaId == episode.id) null else knownStartPlace(episode)
                if (generation != boardQueueGeneration) return@launch
                val target = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == episode.id } ?: return@launch
                Timber.tag(TAG).d("Podcasts queue: playing ${episode.id} at $target (${if (existing != null) "already queued" else "added"})")
                logJoined(sid, if (existing != null) "already_there" else "added", PodcastQueue.ID, queueTitle, episode.id, target, player.mediaItemCount)
                if (target != player.currentMediaItemIndex) {
                    if (place != null) {
                        placedStart = episode.id to place
                        putPlaceBack { player.seekTo(target, place) }
                    } else {
                        player.seekTo(target, 0L)
                    }
                }
                if (player.playbackState == STATE_IDLE) player.prepare()
                player.playWhenReady = playWhenReady
                logStartReady(sid, episode.id, player.isPlaying)
            }
            return
        }
        scope.launch(SilentHandler + AppLog.starts.carry(sid)) {
            queueBoard.keepPlayed(listOf(episode.id))
            val wasThere = AppLog.enabled && runCatching { episode.id in queueBoard.songIds(PodcastQueue.ID) }.getOrDefault(false)
            val (songs, index) =
                runCatching { queueBoard.putInPodcastQueue(episode, getString(R.string.podcasts_queue_title)) }
                    .onFailure { Timber.tag(TAG).e(it, "Failed to put episode in the Podcasts queue") }
                    .getOrNull() ?: return@launch
            if (generation != boardQueueGeneration || songs.isEmpty()) return@launch
            val title = queueBoard.queueFlow(PodcastQueue.ID).first()?.title
            val place = knownStartPlace(episode)
            if (generation != boardQueueGeneration) return@launch
            logJoined(sid, if (wasThere) "already_there" else "added", PodcastQueue.ID, title, episode.id, index, songs.size)
            if (place != null) placedStart = episode.id to place
            episodePlaceRead = true
            Timber.tag(TAG).d("Podcasts queue: loading it at ${episode.id} ($index of ${songs.size})")
            playQueue(
                ListQueue(
                    title = title,
                    items = songs.map { it.toMediaItem() },
                    startIndex = index,
                    position = place ?: 0L,
                    sourceKey = PodcastQueue.SOURCE_KEY,
                ),
                playWhenReady = playWhenReady,
                resumeBoardQueueId = PodcastQueue.ID,
            )
        }
    }

    /** The log: [song] went into [queue] (its id, or null for one not saved), at [at] of [songs]. */
    private fun logJoined(sid: Int?, how: String, queue: String?, name: String?, song: String?, at: Int, songs: Int, added: Int? = null) {
        AppLog.event(
            "queue.joined",
            "sid" to sid,
            "how" to how,
            "queue" to queue,
            "name" to name,
            "song" to song,
            "added" to added,
            "at" to at,
            "songs" to songs,
        )
    }

    /** The log: the queue the player now has, and where in it. */
    private fun logLoaded(sid: Int?, how: String, queue: String, name: String?, status: Queue.Status) {
        val at = status.mediaItemIndex.coerceAtLeast(0)
        AppLog.event(
            "queue.loaded",
            "sid" to sid,
            "how" to how,
            "queue" to queue,
            "name" to name,
            "song" to status.items.getOrNull(at)?.mediaId,
            "at" to at,
            "songs" to status.items.size,
            "from_ms" to status.position,
        )
    }

    // The newest single-song start; an older one still loading its song gives way to it.
    private var singleSongRequest = 0

    /**
     * FletchTunes: plays the one song of [queue] in the "Single songs" queue (SingleSongs.kt). The
     * queue that was playing keeps its song and position. Main thread.
     */
    private fun playSingleSong(queue: Queue, playWhenReady: Boolean) {
        val request = ++singleSongRequest
        queue.singleSong?.let {
            startSingleSong(queue, it, playWhenReady)
            return
        }
        // A bare link: what is playing carries on until YouTube says which song it is.
        val generation = boardQueueGeneration
        val sid = AppLog.starts.currentId()
        val loading = scope.launch(SilentHandler + AppLog.starts.carry(sid)) {
            val status = singleSongStatus(queue)
            if (generation != boardQueueGeneration || request != singleSongRequest) return@launch
            val song =
                status.items.getOrNull(status.mediaItemIndex)?.metadata ?: run {
                    AppLog.starts.end(sid, "nothing_found")
                    return@launch
                }
            if (song.isEpisode) playInPodcastQueue(song, playWhenReady) else startSingleSong(queue, song, playWhenReady, status)
        }
        loading.invokeOnCompletion { AppLog.starts.threw(sid, it) }
    }

    private suspend fun singleSongStatus(queue: Queue): Queue.Status =
        withContext(Dispatchers.IO) {
            queue
                .getInitialStatus()
                .filterExplicit(dataStore.get(HideExplicitKey, false))
                .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
        }

    /**
     * [song] plays at once; then the songs waiting in "Single songs" go in after it, the row is
     * saved, and last (it may need the network) [queue]'s suggestions go to Autoplay.
     */
    private fun startSingleSong(
        queue: Queue,
        song: com.metrolist.music.models.MediaMetadata,
        playWhenReady: Boolean,
        loaded: Queue.Status? = null,
    ) {
        // Read before the player changes. Null when another queue is loaded: QueueBoard has them.
        val waiting =
            if (activeQueueBoardId == SingleSongs.ID && player.mediaItemCount > 0) {
                val order = playOrderIndices()
                SingleSongs
                    .waiting(order, order.indexOf(player.currentMediaItemIndex))
                    .mapNotNull { player.getMediaItemAt(it).metadata }
            } else {
                // The outgoing queue keeps its place, as in playQueue().
                recordActiveQueuePlayback()
                null
            }
        activeQueueBoardId = null
        val generation = ++boardQueueGeneration
        startedSuggestions.clear()
        chosenSongs.clear()
        pendingAutoplayItem = null
        pendingAutoplayIndex.value = -1
        autoplaySource = null
        automixItems.value = emptyList()
        pendingSessionQueue = null
        currentQueue = queue
        val title = getString(R.string.single_songs_queue_title)
        queueTitle = title
        originalQueueSize = 1
        if (!dataStore.get(PersistentShuffleAcrossQueuesKey, false)) player.shuffleModeEnabled = false
        val sid = AppLog.starts.currentId()
        logStartReady(sid, song.id)
        AppLog.starts.timed(sid, "set_items", "songs" to 1) { player.setMediaItem(song.toMediaItem()) }
        AppLog.starts.timed(sid, "prepare") { player.prepare() }
        player.playWhenReady = playWhenReady

        scope.launch(SilentHandler) {
            val saved =
                runCatching { queueBoard.startSingleSong(song, waiting, title) }
                    .onFailure { Timber.tag(TAG).e(it, "Failed to put the song in Single songs") }
                    .getOrNull()
            if (generation != boardQueueGeneration) return@launch
            if (saved != null) {
                Timber.tag(TAG).d("Single songs: playing ${song.id}, ${saved.songs.size - 1} song(s) after it")
                queueTitle = saved.title
                logJoined(sid, "added", SingleSongs.ID, saved.title, song.id, 0, saved.songs.size)
                val after = saved.songs.drop(1)
                if (after.isNotEmpty()) {
                    player.addMediaItems(1, after.map { it.toMediaItem() })
                    // Row 194: one playlist change per main-thread turn.
                    kotlinx.coroutines.yield()
                    if (generation != boardQueueGeneration) return@launch
                    originalQueueSize = player.mediaItemCount
                    if (player.shuffleModeEnabled) {
                        applyShuffleOrder(player.currentMediaItemIndex, player.mediaItemCount, dataStore.get(ShufflePlaylistFirstKey, false))
                    }
                }
                activeQueueBoardId = SingleSongs.ID
                // Catch up on anything the player changed while the row was being written.
                syncActiveQueueToBoard()
            }
            settledBoardGeneration = generation
            playlistChecks.trySend(Unit)

            // Offline there are no suggestions; the song and its queue stand without them.
            val status = loaded ?: runCatching { singleSongStatus(queue) }.getOrNull() ?: return@launch
            if (generation == boardQueueGeneration) adoptSuggestions(queue, status.suggestions)
        }
    }

    // ---- Played episodes (row 252, see queue/PlayedEpisodes.kt) ------------------------------

    /** An episode playback just left, and where, in its own (feed) time. */
    private data class EpisodeLeft(val id: String, val positionMs: Long, val durationMs: Long)

    private var episodeLeft: EpisodeLeft? = null

    /** Finished or marked watched already, so leaving it neither finishes it again nor saves a position. */
    private var justFinishedEpisodeId: String? = null

    /** The next transition is this service taking a song out, not a song being chosen. */
    private var movingOn = false

    /** The episode a synced copy of the queue is being reloaded at: not started on purpose here. */
    private var syncedReloadEpisodeId: String? = null

    /** An episode reached its end, or was left in its last few seconds: played, here and on YouTube. */
    private fun episodeFinished(episodeId: String, durationMs: Long) {
        justFinishedEpisodeId = episodeId
        EpisodeMarks.set(episodeId, EpisodeMarks.State.FINISHED)
        markEpisodeFinished(episodeId, durationMs)
        // After this play's own last watch-time ping.
        watchedReporter.report(episodeId, watchedIds(episodeId), delayMs = 5_000, lengthSeconds = (durationMs / 1000).takeIf { it > 0 })
    }

    /** The ids YouTube is told about: the episode the lists have, and its ad-free upload. */
    private fun watchedIds(episodeId: String) = listOfNotNull(episodeId, adFreeSource.knownUpload(episodeId)).distinct()

    private suspend fun sweepPlayed(trigger: String) {
        runCatching { queueBoard.sweepPlayed(trigger) }
            .onFailure { if (it is CancellationException) throw it else Timber.tag(TAG).e(it, "Failed to take played episodes out of the queues") }
    }

    /** Takes [episodeId] out of every queue that is not archived, now. */
    private fun dropEverywhere(episodeId: String, why: String, evenCurrent: Boolean = false) {
        val drop = mapOf(episodeId to why)
        applicationScope.launch {
            runCatching { queueBoard.dropEpisodes(drop, "finished") }
                .onFailure { Timber.tag(TAG).e(it, "Failed to take $episodeId out of the queues") }
        }
        scope.launch(SilentHandler) {
            // A later turn, never inside the player callback that noticed it.
            kotlinx.coroutines.yield()
            dropFromLoadedQueue(drop, "finished", evenCurrent)
        }
    }

    /** True while [dropFromLoadedQueue] takes songs out: it saves the queue itself. */
    private var droppingPlayed = false
    private val dropLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Takes [drop] (episode id to why) out of the queue in the player, each in its own main-thread
     * turn (the row 194 crash). The current one stays unless [evenCurrent]: then the player moves
     * to the next song, playing or paused as it was, or stops if there is none. The save does not
     * count as playing the queue unless it is playing. Not as a Listen Together guest. Main thread.
     */
    private suspend fun dropFromLoadedQueue(drop: Map<String, String>, trigger: String, evenCurrent: Boolean = false) {
        if (isListenTogetherGuest()) return
        dropLock.lock()
        try {
            val id = activeQueueBoardId
            fun next(): Int? =
                (0 until player.mediaItemCount).firstOrNull {
                    player.getMediaItemAt(it).mediaId in drop && (evenCurrent || it != player.currentMediaItemIndex)
                }
            if (next() == null) return
            droppingPlayed = true
            while (activeQueueBoardId == id) {
                val at = next() ?: break
                val episodeId = player.getMediaItemAt(at).mediaId
                Timber.tag("PlayedEpisodes").i("Removing $episodeId from the queue in the player ($id): ${drop[episodeId]} [$trigger]")
                if (at == player.currentMediaItemIndex) {
                    justFinishedEpisodeId = episodeId
                    if (player.mediaItemCount == 1) {
                        player.clearMediaItems()
                        // The player's own save skips an empty queue.
                        if (id != null) {
                            enqueueBoardWrite {
                                runCatching { queueBoard.emptyAfterDrop(id, drop, trigger) }
                                    .onFailure { Timber.tag(TAG).e(it, "Failed to empty queue $id") }
                            }
                        }
                        break
                    }
                    movingOn = true
                    // Nothing after it: the end that follows is the queue running out (row 195).
                    if (!player.hasNextMediaItem() && player.playbackState != STATE_IDLE) lastSongRemoved = true
                }
                player.removeMediaItem(at)
                kotlinx.coroutines.yield()
            }
            droppingPlayed = false
            syncActiveQueueToBoard(played = player.playWhenReady)
            droppingPlayed = true
            // The player reports the change in later turns.
            delay(100)
        } finally {
            if (droppingPlayed) {
                droppingPlayed = false
                syncActiveQueueToBoard(played = player.playWhenReady)
            }
            dropLock.unlock()
        }
    }

    private suspend fun awaitBoardWrites() {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        enqueueBoardWrite { done.complete(Unit) }
        done.await()
    }

    /** An episode was just marked watched: what its Undo needs, for the confirmation to offer. */
    val markedWatched = kotlinx.coroutines.flow.MutableSharedFlow<WatchedUndo>(extraBufferCapacity = 1)

    /**
     * "Mark watched": what finishing [episodeId] does (played here and on YouTube, out of the lists
     * and the queues). If it is loaded, the player moves on. YouTube is only told once the Undo
     * has gone, since that cannot be taken back. Main thread.
     */
    fun markWatched(episodeId: String) {
        scope.launch(SilentHandler) {
            val current = player.currentMediaItem?.takeIf { it.mediaId == episodeId }
            val positionMs =
                if (current != null) {
                    storedPosition(episodeId, player.currentPosition).let { heldPlace.toSave(episodeId, it) ?: it }
                } else {
                    withContext(Dispatchers.IO) { database.getPlaybackPosition(episodeId) }
                }
            recordActiveQueuePlayback()
            awaitBoardWrites()
            val places = queueBoard.placesOf(episodeId)
            val at = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == episodeId }
            val inPlayer =
                at?.takeIf { !isListenTogetherGuest() }?.let {
                    PlayerPlace(
                        queueId = activeQueueBoardId,
                        item = player.getMediaItemAt(it),
                        realOrder = (0 until player.mediaItemCount).map { i -> player.getMediaItemAt(i).mediaId },
                        playOrder = com.metrolist.music.playback.queue.playOrderOf(player).map { i -> player.getMediaItemAt(i).mediaId },
                        wasCurrent = it == player.currentMediaItemIndex,
                        wasPlaying = player.playWhenReady,
                    )
                }
            val before = EpisodeMarks.set(episodeId, EpisodeMarks.State.FINISHED)
            Timber.tag("PlayedEpisodes").i("Marked watched: $episodeId (was at ${positionMs}ms, in ${places.size} queue(s))")
            if (inPlayer?.wasCurrent == true) justFinishedEpisodeId = episodeId
            markEpisodeFinished(episodeId, 0L)
            val length = withContext(Dispatchers.IO) { database.getDuration(episodeId) }?.toLong()?.takeIf { it > 0 }
            watchedReporter.report(episodeId, watchedIds(episodeId), delayMs = MARK_WATCHED_UNDO_MS, lengthSeconds = length)
            val drop = mapOf(episodeId to "marked watched")
            queueBoard.dropEpisodes(drop, "mark watched")
            dropFromLoadedQueue(drop, "mark watched", evenCurrent = true)
            markedWatched.tryEmit(WatchedUndo(episodeId, before, positionMs, places, inPlayer))
        }
    }

    /** Undo of [markWatched]: not played again, and back in its queues where it was. Main thread. */
    fun undoMarkWatched(undo: WatchedUndo) {
        val episodeId = undo.episodeId
        scope.launch(SilentHandler) {
            if (!watchedReporter.cancel(episodeId)) Timber.tag(TAG).w("Undo of mark watched: YouTube may already have $episodeId")
            val state = undo.before?.state?.takeIf { it == EpisodeMarks.State.KEPT } ?: EpisodeMarks.State.OPEN
            EpisodeMarks.set(episodeId, state)
            withContext(Dispatchers.IO) { database.updatePlaybackPosition(episodeId, undo.positionMs) }
            awaitBoardWrites()
            val inPlayer = undo.player?.takeIf { it.queueId == activeQueueBoardId }
            for (place in undo.places) {
                if (inPlayer != null && player.mediaItemCount > 0 && place.queueId == inPlayer.queueId) continue
                queueBoard.putBack(place, episodeId)
            }
            if (inPlayer == null || isListenTogetherGuest()) return@launch
            val queueId = inPlayer.queueId
            if (player.mediaItemCount > 0) {
                putBackInPlayer(inPlayer, episodeId)
                delay(100)
                awaitBoardWrites()
                undo.places.firstOrNull { it.queueId == queueId }?.let { queueBoard.putBackOriginalOrder(it) }
            } else if (queueId != null) {
                val queue = queueBoard.queueFlow(queueId).first() ?: return@launch
                val songs = queueBoard.loadSongs(queueId)
                if (songs.isEmpty()) return@launch
                syncedReloadEpisodeId = episodeId
                playQueue(
                    ListQueue(
                        title = queue.title,
                        items = songs.map { it.toMediaItem() },
                        startIndex = queue.currentIndex.coerceIn(0, songs.size - 1),
                        position = queue.positionMs,
                        sourceKey = queue.sourceKey,
                    ),
                    playWhenReady = inPlayer.wasPlaying,
                    resumeBoardQueueId = queueId,
                )
            }
        }
    }

    private suspend fun putBackInPlayer(place: PlayerPlace, episodeId: String) {
        val now = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (episodeId in now) return
        val playOrder = com.metrolist.music.playback.queue.playOrderOf(player)
        val at = com.metrolist.music.playback.queue.placeAfterPredecessor(now, place.realOrder, episodeId)
        val playAt = com.metrolist.music.playback.queue.placeAfterPredecessor(playOrder.map { now[it] }, place.playOrder, episodeId)
        player.addMediaItem(at, place.item)
        if (player.shuffleModeEnabled) {
            val order = playOrder.mapTo(ArrayList()) { if (it >= at) it + 1 else it }.apply { add(playAt, at) }
            player.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.currentTimeMillis()))
        }
        if (!place.wasCurrent) return
        // Back to it, at its saved position (restoreEpisodePosition), playing if it was.
        kotlinx.coroutines.yield()
        movingOn = true
        player.seekTo(at, 0L)
        kotlinx.coroutines.yield()
        if (player.playbackState == STATE_IDLE) player.prepare()
        if (place.wasPlaying) player.playWhenReady = true
    }

    // ---- Playlist links (row 260, see queue/PlaylistLink.kt) ---------------------------------

    /**
     * Play or Shuffle on a playlist or album, or ([atSong]) a tap on one of its songs, the one [queue] starts
     * at. If the playlist has a queue, that queue carries on ([resumeLinkedPlaylist]) and
     * [onResumed] runs; if not, [queue] starts and becomes the playlist's queue. Main thread.
     */
    fun playPlaylist(
        link: PlaylistLink,
        queue: Queue,
        shuffle: Boolean = false,
        atSong: Boolean = false,
        onResumed: () -> Unit = {},
    ) {
        if (taskCleared) return
        // An episode goes to the Podcasts queue, as it does from anywhere.
        if (!shuffle && queue.podcastEpisodeToStart() != null) {
            playQueue(queue)
            return
        }
        val sid =
            AppLog.starts.begin(
                from = "app",
                kind = if (link.albumId != null) "album" else "playlist",
                list = link.key,
                song = queue.preloadItem?.id,
                shuffle = shuffle,
                name = link.title,
            )
        scope.launch(SilentHandler + AppLog.starts.carry(sid)) {
            val resumed =
                runCatching {
                    // Not loaded for a queue that knows its song: a YouTubeQueue loads its next page the second time.
                    val tapped =
                        if (!atSong) {
                            null
                        } else {
                            queue.preloadItem?.toMediaItem()
                                ?: queue.getInitialStatus().let { it.items.getOrNull(it.mediaItemIndex) }
                        }
                    (tapped != null || !atSong) && resumeLinkedPlaylist(link, queue, shuffle, tapped)
                }.onFailure { Timber.tag(TAG).e(it, "Failed to resume the queue of ${link.key}") }.getOrDefault(false)
            if (resumed) onResumed() else playQueue(queue, shuffle = shuffle, boardSourceKey = link.key)
        }
    }

    /**
     * Carries on with the queue of playlist [link] at its saved song and position, or from its first
     * song if its own songs have finished ([planRestart]). [shuffle] turns shuffle on for the rest
     * if it is off; a shuffled queue keeps its order. [tapped] starts that
     * song instead, adding it if the queue lacks it. [source] is the playlist as it is now, for the
     * songs of a playlist this device cannot watch. [keepShuffle]: a tapped song leaves shuffle on.
     * False, with nothing done, if the playlist has no queue. Main thread.
     */
    suspend fun resumeLinkedPlaylist(
        link: PlaylistLink,
        source: Queue,
        shuffle: Boolean = false,
        tapped: MediaItem? = null,
        keepShuffle: Boolean = dataStore.get(PersistentShuffleAcrossQueuesKey, false),
    ): Boolean {
        playerInitialized.first { it }
        // A Listen Together guest plays what the host does.
        if (isListenTogetherGuest()) return false
        val sourceItems = (source as? ListQueue)?.items.orEmpty()
        val queue = playlistQueues.find(link, sourceItems.map { it.mediaId }) ?: return false
        val ownSongs = if (tapped == null) playlistQueues.ownSongs(queue.id, link, sourceItems.map { it.mediaId }) else emptyList()
        val casting = castConnectionHandler?.isCasting?.value == true
        val resumed =
            if (activeQueueBoardId == queue.id && player.mediaItemCount > 0 && !(casting && tapped != null)) {
                resumeLoadedQueue(queue.id, source, shuffle, tapped, keepShuffle, ownSongs).also { playsOn ->
                    if (playsOn) logStartReady(AppLog.starts.currentId(), player.currentMediaItem?.mediaId, player.isPlaying)
                }
            } else {
                loadLinkedQueue(queue, shuffle, tapped, keepShuffle, ownSongs)
            }
        if (!resumed) return false
        Timber.tag(TAG).d("Playlist link: ${link.key} carries on in queue ${queue.id} (shuffle=$shuffle, tapped=${tapped?.mediaId})")
        if (link.albumId != null) return true
        playlistChecks.trySend(Unit)
        scope.launch(SilentHandler) { catchUpUnwatchedPlaylist(queue.id, link, sourceItems) }
        return true
    }

    /** [resumeLinkedPlaylist] for the queue already in the player. */
    private suspend fun resumeLoadedQueue(
        id: String,
        source: Queue,
        shuffle: Boolean,
        tapped: MediaItem?,
        keepShuffle: Boolean,
        ownSongs: List<String>,
    ): Boolean {
        if (tapped != null) {
            fun tappedIndex() = userSongIndices().firstOrNull { player.getMediaItemAt(it).mediaId == tapped.mediaId }
            if (tappedIndex() == null) appendToLoadedQueue(listOf(tapped))
            if (player.shuffleModeEnabled && !keepShuffle) {
                player.shuffleModeEnabled = false
                kotlinx.coroutines.yield()
            }
            val index = tappedIndex() ?: return false
            if (player.playbackState == STATE_IDLE) player.prepare()
            player.seekTo(index, 0L)
            player.playWhenReady = true
            return true
        }
        if (startedSuggestions.isNotEmpty()) syncActiveQueueToBoard()
        awaitBoardWrites()
        val suggested = queueBoard.suggestedSongs(id)
        // Something else was started meanwhile: that wins.
        if (activeQueueBoardId != id || player.mediaItemCount == 0) return true
        val order = playOrderIndices()
        val finished =
            planRestart(
                songs = order.map { player.getMediaItemAt(it).mediaId },
                currentIndex = order.indexOf(player.currentMediaItemIndex),
                positionMs = player.currentPosition,
                suggested = suggested,
                listed = ownSongs,
            ) != null
        // Played to its end is finished too: from the top (row 198).
        if (finished || com.metrolist.music.playback.queue.queueHasEnded(player)) {
            restartLoadedQueue(id, suggested, ownSongs)
            followWithSuggestionsOf(source)
        }
        if (shuffle && !player.shuffleModeEnabled) {
            demotePendingAutoplay()
            enableShuffleWithOrder(null)
        }
        val cast = castConnectionHandler
        if (cast != null && cast.isCasting.value) {
            cast.play()
        } else {
            if (player.playbackState == STATE_IDLE) player.prepare()
            player.playWhenReady = true
        }
        return true
    }

    /** True while [restartLoadedQueue] takes songs out: it saves the queue itself. */
    private var restartingQueue = false

    /**
     * Starts the queue in the player again from its first own song and takes out the suggestions of
     * its last run, each in its own main-thread turn (the row 194 crash). Those that never played
     * stay in the Autoplay list. Saved once, at the end. Main thread.
     */
    private suspend fun restartLoadedQueue(id: String, suggested: SuggestedSongs?, ownSongs: List<String>) {
        fun order() = playOrderIndices()
        fun ids(order: List<Int>) = order.map { player.getMediaItemAt(it).mediaId }
        restartingQueue = true
        try {
            demotePendingAutoplay()
            kotlinx.coroutines.yield()
            var left = suggested
            val playOrder = order()
            val suggestions = suggestionPlaces(ids(playOrder), left, ownSongs)
            val own = playOrder.filterIndexed { place, _ -> place !in suggestions }.ifEmpty { playOrder }
            if (activeQueueBoardId != id || !com.metrolist.music.playback.queue.seekToQueueStart(player, own)) return
            Timber.tag(TAG).d("Queue $id has finished: from its first song, without ${suggestions.size} suggestion(s)")
            kotlinx.coroutines.yield()
            while (activeQueueBoardId == id) {
                val now = order()
                val songs = ids(now)
                val place = suggestionPlaces(songs, left, ownSongs).maxOrNull() ?: break
                if (now[place] == player.currentMediaItemIndex) break
                left = left?.let { it.copy(songs = it.songs + (songs[place] to it.songs.getValue(songs[place]) - 1)) }
                player.removeMediaItem(now[place])
                kotlinx.coroutines.yield()
            }
        } finally {
            restartingQueue = false
            syncActiveQueueToBoard()
            maybePromoteAutoplay()
        }
    }

    /** After a restart, what follows [source] when it is started anew follows it again. */
    private fun followWithSuggestionsOf(source: Queue) {
        if (autoplaySource == null && source.nextPagesAreSuggestions()) autoplaySource = source
    }

    /** [resumeLinkedPlaylist] for a queue that is not in the player, archived by the weekly sweep perhaps. */
    private suspend fun loadLinkedQueue(
        queue: com.metrolist.music.db.entities.QueueEntity,
        shuffle: Boolean,
        tapped: MediaItem?,
        keepShuffle: Boolean,
        ownSongs: List<String>,
    ): Boolean {
        val generation = boardQueueGeneration
        if (queue.songCount == 0) return false
        if (queue.archived) queueBoard.unarchive(queue.id)
        // Does nothing if the queue has the song.
        tapped?.metadata?.let { queueBoard.appendFromPlaylist(queue.id, listOf(it)) }
        val saved = queueBoard.loadSongs(queue.id)
        val restart =
            if (tapped != null) {
                null
            } else {
                planRestart(saved.map { it.id }, queue.currentIndex, queue.positionMs, queueBoard.suggestedSongs(queue.id), ownSongs)
            }
        val songs = restart?.map { saved[it] } ?: saved
        val shuffleOrder =
            if (restart != null) null else queueBoard.savedShuffleOrder(queue.id, songs.size)?.toList()
        val start =
            planLinkedStart(
                songs.map { it.id },
                if (restart != null) 0 else queue.currentIndex,
                if (restart != null) 0L else queue.positionMs,
                shuffleOrder,
                tapped?.mediaId,
                keepShuffle,
            ) ?: return false
        if (restart != null) {
            if (generation != boardQueueGeneration) return true
            queueBoard.restartWith(queue.id, restart)
        }
        val ordered = start.order.map { songs[it] }
        if (start.unshuffled) queueBoard.recordQueueEdit(queue.id, ordered, start.index, start.positionMs, shuffled = false)
        // Something else was started meanwhile: that wins.
        if (generation != boardQueueGeneration) return true
        playQueue(
            ListQueue(
                title = queue.title,
                items = ordered.map { it.toMediaItem() },
                startIndex = start.index,
                position = start.positionMs,
                sourceKey = queue.sourceKey,
            ),
            resumeBoardQueueId = queue.id,
            shuffle = shuffle,
        )
        return true
    }

    /** Asks for a look at which playlists have songs their queues lack. */
    private val playlistChecks = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /**
     * Puts songs added to a playlist, by any route, on the end of its queue: checked at start (for
     * songs added while the app was closed) and whenever a playlist gains a song.
     */
    private suspend fun watchPlaylists() {
        playerInitialized.first { it }
        // Let the last queue finish loading first.
        delay(3.seconds)
        runCatching {
            playlistQueues.linkLegacyQueues(listOf(PlaylistLink.auto(PlaylistEntity.LIKED_PLAYLIST_ID, getString(R.string.liked))))
        }.onFailure { Timber.tag(TAG).e(it, "Failed to link queues to their playlists") }
        scope.launch {
            combine(database.newestPlaylistSongMapId(), database.likedSongsVersion()) { map, liked -> map to liked }
                .distinctUntilChanged()
                .collect { playlistChecks.trySend(Unit) }
        }
        for (check in playlistChecks) {
            // One look for a burst of additions.
            delay(500)
            runCatching {
                for (additions in playlistQueues.additions()) {
                    receivePlaylistSongs(additions, playlistQueues.load(additions.songIds))
                }
            }.onFailure {
                if (it is CancellationException) throw it
                Timber.tag(TAG).e(it, "Failed to pass playlist songs on to their queues")
            }
        }
    }

    private suspend fun receivePlaylistSongs(additions: PlaylistQueues.Additions, songs: List<SongMetadata>) {
        if (isListenTogetherGuest()) return
        val items =
            songs
                .map { it.toMediaItem() }
                .filterExplicit(dataStore.get(HideExplicitKey, false))
                .filterVideoSongs(dataStore.get(HideVideoSongsKey, false))
        if (items.isNotEmpty()) {
            // A queue still being loaded would save over the song: wait until it is known which it is.
            withTimeoutOrNull(10.seconds) {
                while (settledBoardGeneration != boardQueueGeneration) delay(100)
            }
            Timber.tag(TAG).d("Playlist link: ${items.size} new song(s) for queue ${additions.queueId}")
            if (activeQueueBoardId == additions.queueId && player.mediaItemCount > 0) {
                appendToLoadedQueue(items)
            } else {
                queueBoard.appendFromPlaylist(additions.queueId, items.mapNotNull { it.metadata })
            }
        }
        playlistQueues.markSeen(additions)
        if (AppLog.enabled && (items.isNotEmpty() || additions.heldBack.isNotEmpty())) {
            AppLog.event(
                "queue.from_playlist",
                "queue" to additions.queueId,
                "added" to items.size,
                "songs" to items.map { it.mediaId },
                // The same songs under another YouTube id.
                "held_back" to additions.heldBack.takeIf { it.isNotEmpty() },
            )
        }
    }

    /**
     * For a playlist whose songs are not in the database (an online one not in the library, the
     * Downloaded and Uploaded lists), what it has gained is looked up when it is played, after its
     * queue has carried on, so Play never waits for the network.
     */
    private suspend fun catchUpUnwatchedPlaylist(queueId: String, link: PlaylistLink, sourceItems: List<MediaItem>) {
        if (playlistQueues.playlistSongs(link.key) != null) return
        val browseId = link.browseId
        val songs =
            if (browseId != null) {
                withContext(Dispatchers.IO) { YouTube.playlist(browseId).completed().getOrNull() }
                    ?.songs
                    ?.map { it.toMediaMetadata() }
                    .orEmpty()
            } else {
                sourceItems.mapNotNull { it.metadata }
            }
        val additions = playlistQueues.additionsFrom(queueId, link, songs) ?: return
        val new = additions.songIds.toSet()
        receivePlaylistSongs(additions, songs.filter { it.id in new }.distinctBy { it.id })
    }

    /** True while [appendToLoadedQueue] runs: it saves the queue itself. */
    private var addingPlaylistSongs = false

    /**
     * Puts [items] on the end of the queue in the player, and of its shuffle order, leaving what is
     * playing alone. If nothing is playing the save does not count as playing the queue here, so it
     * cannot pull another device back to this one's position. Main thread.
     */
    private suspend fun appendToLoadedQueue(items: List<MediaItem>) {
        val inQueue = userSongIndices().mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
        val new = items.filter { inQueue.add(it.mediaId) }
        if (new.isEmpty()) return
        addingPlaylistSongs = true
        try {
            // The user's songs always go ahead of Autoplay suggestions.
            demotePendingAutoplay()
            val firstNewIndex = player.mediaItemCount
            player.addMediaItems(new)
            // While an online playlist has pages to come, these are mostly those pages: shuffled,
            // as the page loader would have.
            val source = currentQueue
            appendToShuffleOrder(firstNewIndex, inOrder = !(source is YouTubePlaylistQueue && source.hasNextPage()))
            addingPlaylistSongs = false
            syncActiveQueueToBoard(played = player.playWhenReady)
            addingPlaylistSongs = true
            // The player reports the change in later turns.
            delay(100)
        } finally {
            addingPlaylistSongs = false
            syncActiveQueueToBoard(played = player.playWhenReady)
        }
    }

    private fun syncActiveQueueToBoard(played: Boolean = true) {
        val id = activeQueueBoardId ?: return
        if (player.mediaItemCount == 0) return
        // Row 201: a reorder in progress saves once, when it is done. Row 260: so do added songs.
        if (reorderingQueue || addingPlaylistSongs || droppingPlayed || restartingQueue) return
        // Saved in play order (the shuffle order when shuffle is on), so a queue's saved index
        // is "how far through it you are" and resuming it continues the same shuffle.
        val order = playOrderIndices()
        val items = order.mapNotNull { player.getMediaItemAt(it).metadata }
        if (items.isEmpty() || items.size != order.size) return
        val index = order.indexOf(player.currentMediaItemIndex).coerceAtLeast(0)
        val songId = player.currentMediaItem?.mediaId
        val realMs = storedPosition(songId, player.currentPosition.coerceAtLeast(0L))
        val positionMs = heldPlace.toSave(songId, realMs) ?: realMs
        // For a shuffled queue, also each song's place in the real order, so resuming it later
        // keeps both the real order and this exact shuffle order (FletchTunes).
        val shuffled = player.shuffleModeEnabled
        val realPositions = if (shuffled) com.metrolist.music.playback.queue.realPositionsOf(order) else null
        val started = startedSuggestions.toList().also { startedSuggestions.clear() }
        val chosen = chosenSongs.toSet().also { chosenSongs.clear() }
        enqueueBoardWrite {
            runCatching {
                queueBoard.recordQueueEdit(id, items, index, positionMs, shuffled, realPositions, played, started, chosen)
            }.onFailure { Timber.tag(TAG).e(it, "Failed to sync queue edit to QueueBoard") }
        }
    }

    /**
     * Row 218: the Queues tab's "Play from beginning". Makes queue [id] the playing queue and starts
     * its first song in play order at 0:00, playing (see QueueFromStart.kt). The new position is
     * saved to QueueBoard and the queue sync is nudged, as for any song change. Main thread.
     */
    fun playQueueFromStart(id: String) {
        val listenTogetherGuest =
            ::listenTogetherManager.isInitialized && listenTogetherManager.isInRoom && !listenTogetherManager.isHost
        if (listenTogetherGuest) return
        if (!com.metrolist.music.playback.queue.fromStartReloads(id, activeQueueBoardId, player.mediaItemCount)) {
            if (com.metrolist.music.playback.queue.seekToQueueStart(player, playOrderIndices())) {
                Timber.tag(TAG).d("Play from beginning: playing queue $id back to its first song")
                recordActiveQueuePlayback()
                queueBoard.nudgeSync(com.metrolist.music.playback.queue.QueueBoard.SyncNudge.FLUSH)
            }
            return
        }
        AppLog.starts.launchQueue(scope, id, { queueBoard.loadSongs(id) }, SilentHandler) { songs ->
            val queue = queueBoard.queueFlow(id).first() ?: return@launchQueue
            // Saved first, so the switch's sync flush already sends song 1 at 0:00. Songs are
            // saved in play order, so index 0 is the first song in shuffle order when shuffled.
            runCatching { queueBoard.recordPlaybackState(id, 0, songs.first().id, 0L) }
                .onFailure { Timber.tag(TAG).e(it, "Failed to save queue start position") }
            Timber.tag(TAG).d("Play from beginning: loading queue $id at its first song")
            playQueue(
                ListQueue(
                    title = queue.title,
                    items = songs.map { it.toMediaItem() },
                    startIndex = 0,
                    position = 0L,
                    sourceKey = queue.sourceKey,
                ),
                resumeBoardQueueId = id,
            )
        }
    }

    // ---- Restore original order (row 201) ---------------------------------------------------

    /** True while [reorderQueue] moves songs, so each move is not saved (and synced) on its own. */
    private var reorderingQueue = false

    /** The user's songs as media indices in real order: the player's, minus the waiting Autoplay suggestion. */
    private fun userSongIndices(): List<Int> {
        val pending = refreshPendingAutoplayIndex()
        return (0 until player.mediaItemCount).filter { it != pending }
    }

    private fun orderSnapshot(id: String) = com.metrolist.music.playback.queue.QueueOrderSnapshot(
        queueId = id,
        realOrder = userSongIndices().map { player.getMediaItemAt(it).mediaId },
        playOrder = playOrderIndices().map { player.getMediaItemAt(it).mediaId },
        shuffled = player.shuffleModeEnabled,
    )

    /**
     * The Queue page's "Restore original order": turns shuffle off and puts the playing queue back
     * in its original order (QueueBoard keeps it: the order it was made in, with songs added later
     * on the end), with the current song playing on where it was. Saved and synced as one edit.
     */
    suspend fun restoreOriginalOrder(): com.metrolist.music.playback.queue.RestoreOrderResult =
        withContext(Dispatchers.Main) {
            val notDone = com.metrolist.music.playback.queue.RestoreOrderResult.NotDone
            val id = activeQueueBoardId ?: return@withContext notDone
            if (player.mediaItemCount == 0) return@withContext notDone
            val before = orderSnapshot(id)
            val original = runCatching { queueBoard.originalOrderFor(id, before.realOrder) }.getOrNull()
                ?: return@withContext notDone
            if (!before.shuffled && before.realOrder == original) {
                return@withContext com.metrolist.music.playback.queue.RestoreOrderResult.AlreadyInOrder
            }
            Timber.tag(TAG).d("Restoring original order of queue $id (${original.size} songs, shuffled=${before.shuffled})")
            if (reorderQueue(id, original)) com.metrolist.music.playback.queue.RestoreOrderResult.Restored(before) else notDone
        }

    /** Undo for [restoreOriginalOrder]: the order, and the shuffle order if it had one, from [before]. */
    suspend fun undoRestoreOriginalOrder(before: com.metrolist.music.playback.queue.QueueOrderSnapshot): Boolean =
        withContext(Dispatchers.Main) {
            if (activeQueueBoardId != before.queueId) return@withContext false
            if (!reorderQueue(before.queueId, before.realOrder)) return@withContext false
            if (before.shuffled) {
                demotePendingAutoplay()
                val current = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                val order = com.metrolist.music.playback.queue.positionsInOrder(current, before.playOrder)
                enableShuffleWithOrder(order?.toIntArray())
            }
            true
        }

    /**
     * Turns shuffle off and moves the user's songs into [target] (song ids, real order), one move per
     * main-thread turn so no two playlist changes reach the analytics listeners as one batch (the
     * row 194 crash). Moving songs never changes which song is playing or its position. The queue is
     * saved once at the end. False if it is no longer queue [id] or its songs changed meanwhile.
     */
    private suspend fun reorderQueue(id: String, target: List<String>): Boolean {
        reorderingQueue = true
        try {
            if (player.shuffleModeEnabled) {
                player.shuffleModeEnabled = false
                kotlinx.coroutines.yield()
            }
            repeat(target.size + 2) {
                if (activeQueueBoardId != id) return false
                val songs = userSongIndices()
                val ids = songs.map { player.getMediaItemAt(it).mediaId }
                val (from, to) = com.metrolist.music.playback.queue.nextReorderMove(ids, target) ?: return ids == target
                player.moveMediaItem(songs[from], songs[to])
                kotlinx.coroutines.yield()
            }
            return false
        } finally {
            reorderingQueue = false
            syncActiveQueueToBoard()
        }
    }

    /**
     * Board writes from the player, run one at a time in the order the player changed (FletchTunes).
     * Two quick edits (an Undo re-inserting a song and then restoring its shuffle order, say) each
     * save the whole queue, so the older snapshot must never land after the newer one.
     */
    private val boardWrites = kotlinx.coroutines.channels.Channel<suspend () -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private var boardWriter: Job? = null

    private fun enqueueBoardWrite(write: suspend () -> Unit) {
        if (boardWriter?.isActive != true) {
            boardWriter = applicationScope.launch(Dispatchers.IO) { for (next in boardWrites) next() }
        }
        boardWrites.trySend(write)
    }

    /**
     * Queue sync changed queue [id] in the database (another device edited it, played it further,
     * or deleted it). If it is the queue loaded here, load the synced copy, keeping the player
     * playing or paused as it was; a deleted queue keeps playing, no longer tied to a saved queue.
     */
    private suspend fun reloadSyncedQueue(id: String) {
        if (activeQueueBoardId != id) {
            queueBoard.reloadDone(id)
            return
        }
        val queue = queueBoard.queueFlow(id).first()
        val songs = if (queue != null) queueBoard.loadSongs(id) else emptyList()
        if (queue == null || songs.isEmpty()) {
            activeQueueBoardId = null
            queueBoard.reloadDone(id)
            return
        }
        // Playing (row 195): songs taken out on another device come out of the player in place,
        // so the song playing here carries on. Anything else, or paused, reloads the queue.
        if (player.playWhenReady && removeSyncedSongsInPlace(songs.map { it.id })) {
            queueBoard.reloadDone(id)
            return
        }
        // Detach first, so playQueue() does not save the player's old copy over the synced one.
        activeQueueBoardId = null
        queueBoard.reloadDone(id)
        // The synced copy has the newest place, also for the episode playing now.
        heldPlace.outdate()
        syncedReloadEpisodeId = songs[queue.currentIndex.coerceIn(0, songs.size - 1)].id
        playQueue(
            ListQueue(
                title = queue.title,
                items = songs.map { it.toMediaItem() },
                startIndex = queue.currentIndex.coerceIn(0, songs.size - 1),
                position = queue.positionMs,
                sourceKey = queue.sourceKey,
            ),
            playWhenReady = player.playWhenReady,
            resumeBoardQueueId = id,
        )
    }

    /**
     * Makes the player's queue (in play order) match [target] by taking out the songs it lacks,
     * leaving the current song playing. Each removal runs in its own main-thread turn, so no two
     * playlist changes reach the analytics listeners as one batch (the row 194 crash). False if
     * [target] is not the player's queue with some songs taken out, the current song among them,
     * or the result does not match; the caller then reloads the queue instead.
     */
    private suspend fun removeSyncedSongsInPlace(target: List<String>): Boolean {
        val order = playOrderIndices()
        val ids = order.map { player.getMediaItemAt(it).mediaId }
        if (ids == target) return true
        val removed = com.metrolist.music.playback.queue.removedPositions(ids, target) ?: return false
        val currentPosition = order.indexOf(player.currentMediaItemIndex)
        if (currentPosition < 0 || currentPosition in removed) return false
        for (mediaIndex in removed.map { order[it] }.sortedDescending()) {
            if (mediaIndex >= player.mediaItemCount) return false
            player.removeMediaItem(mediaIndex)
            kotlinx.coroutines.yield()
        }
        val now = playOrderIndices().map { player.getMediaItemAt(it).mediaId }
        Timber.tag(TAG).d("Queue sync: took ${removed.size} song(s) out of the playing queue in place")
        return now == target
    }

    /**
     * Records where the active QueueBoard queue is up to (its play-order index, the current song
     * and the position within it) without rewriting its song list. Must run on the main thread.
     */
    private fun recordActiveQueuePlayback() {
        val id = activeQueueBoardId ?: return
        if (player.mediaItemCount == 0) return
        val index = playOrderIndices().indexOf(player.currentMediaItemIndex)
        if (index < 0) return
        val songId = player.currentMediaItem?.mediaId
        val positionMs = heldPlace.toSave(songId, storedPosition(songId, player.currentPosition.coerceAtLeast(0L))) ?: return
        enqueueBoardWrite {
            runCatching { queueBoard.recordPlaybackState(id, index, songId, positionMs) }
                .onFailure { Timber.tag(TAG).e(it, "Failed to record queue playback state") }
        }
    }

    /**
     * Media item indices in the order the player will actually play them, minus the waiting
     * Autoplay suggestion, which is not part of the user's queue and so is never saved to it.
     */
    private fun playOrderIndices(): List<Int> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val pendingIndex = refreshPendingAutoplayIndex()
        val shuffle = player.shuffleModeEnabled
        val order = ArrayList<Int>(timeline.windowCount)
        var index = timeline.getFirstWindowIndex(shuffle)
        while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
        if (pendingIndex >= 0) order.remove(pendingIndex)
        return order
    }

    private fun saveQueueToDisk() {
        if (player.mediaItemCount == 0) {
            Timber.tag(TAG).d("Skipping queue save - no media items")
            return
        }

        try {
            // The waiting Autoplay suggestion is saved with the Autoplay list, not the queue.
            val pendingIndex = refreshPendingAutoplayIndex()
            val currentIndex = player.currentMediaItemIndex
            val persistQueue =
                currentQueue.toPersistQueue(
                    title = queueTitle,
                    items =
                        player.mediaItems
                            .filterIndexed { i, _ -> i != pendingIndex }
                            .mapNotNull { it.metadata },
                    mediaItemIndex = if (pendingIndex in 0 until currentIndex) currentIndex - 1 else currentIndex,
                    position = playerPlaceToSave(),
                )

            val persistAutomix =
                PersistQueue(
                    title = "automix",
                    items = (listOfNotNull(pendingAutoplayItem) + automixItems.value).mapNotNull { it.metadata },
                    mediaItemIndex = 0,
                    position = 0,
                )

            runCatching {
                filesDir.resolve(PERSISTENT_QUEUE_FILE).outputStream().use { fos ->
                    ObjectOutputStream(fos).use { oos ->
                        oos.writeObject(persistQueue)
                    }
                }
                Timber.tag(TAG).d("Queue saved successfully")
            }.onFailure {
                Timber.tag(TAG).e(it, "Failed to save queue")
                reportException(it)
            }

            runCatching {
                filesDir.resolve(PERSISTENT_AUTOMIX_FILE).outputStream().use { fos ->
                    ObjectOutputStream(fos).use { oos ->
                        oos.writeObject(persistAutomix)
                    }
                }
                Timber.tag(TAG).d("Automix saved successfully")
            }.onFailure {
                Timber.tag(TAG).e(it, "Failed to save automix")
                reportException(it)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during queue save operation")
            reportException(e)
        }
    }

    private fun savePlayerStateToDisk() {
        if (player.mediaItemCount == 0) return

        val playerState = PersistPlayerState(
            playWhenReady = player.playWhenReady,
            repeatMode = player.repeatMode,
            shuffleModeEnabled = player.shuffleModeEnabled,
            volume = playerVolume.value,
            currentPosition = playerPlaceToSave(),
            currentMediaItemIndex = player.currentMediaItemIndex,
            playbackState = player.playbackState,
        )
        // While paused nothing changes, so skip the periodic rewrite.
        if (playerState == lastSavedPlayerState) return
        runCatching {
            filesDir.resolve(PERSISTENT_PLAYER_STATE_FILE).outputStream().use { fos ->
                ObjectOutputStream(fos).use { oos ->
                    oos.writeObject(playerState)
                }
            }
            lastSavedPlayerState = playerState
            Timber.tag(TAG).d("Player state saved successfully")
        }.onFailure {
            Timber.tag(TAG).e(it, "Failed to save player state")
            reportException(it)
        }
    }

    /**
     * [Context.startForegroundService] requires [startForeground] to succeed quickly. If we cannot
     * enter the foreground state, stop immediately so the system does not ANR the app process.
     */
    private fun ensureStartedAsForegroundOrStop(): Boolean =
        startForegroundSafely(
            notification = createFallbackForegroundNotification(),
            deniedMessage = "Foreground service start not allowed; stopping service to avoid ANR",
            failureMessage = "Failed to enter foreground; stopping service to avoid ANR",
        )

    private fun ensureForegroundWithLatestNotificationOrStop(): Boolean =
        startForegroundSafely(
            notification = latestMediaNotification ?: createFallbackForegroundNotification(),
            deniedMessage = "Foreground promotion denied during notification update; stopping service",
            failureMessage = "Failed to promote service during notification update; stopping service",
            stopOnFailure = true,
        )

    /**
     * FletchTunes (row 81): MainActivity promotes the service when a voice request arrives, so
     * playback can still start after the phone locks. If the request played nothing, step back
     * out of the foreground (keeping any notification) so the service is not held there idle.
     */
    fun releaseVoiceForegroundIfIdle() {
        // A Podcasts-queue start finishes asynchronously, so look again a little later.
        scope.launch {
            delay(10_000L)
            if (!::player.isInitialized || player.playWhenReady) return@launch
            runCatching { ServiceCompat.stopForeground(this@MusicService, ServiceCompat.STOP_FOREGROUND_DETACH) }
                .onFailure { Timber.tag(TAG).w(it, "Voice request: failed to leave the foreground") }
        }
    }

    private fun tryEnsureForegroundWithLatestNotification(): Boolean =
        startForegroundSafely(
            notification = latestMediaNotification ?: createFallbackForegroundNotification(),
            deniedMessage = "Foreground promotion denied during notification update",
            failureMessage = "Failed to promote service during notification update",
            stopOnFailure = false,
        )

    private fun ensureForegroundChannelExists() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.music_player),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun createFallbackForegroundNotification(): Notification {
        ensureForegroundChannelExists()
        val pending =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.music_player))
            .setContentText("")
            .setSmallIcon(R.drawable.small_icon)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundSafely(
        notification: Notification,
        deniedMessage: String,
        failureMessage: String,
        stopOnFailure: Boolean = true,
    ): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Timber.tag(TAG).w(e, deniedMessage)
            if (stopOnFailure) {
                stopSelf()
            }
            false
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, failureMessage)
            reportException(e)
            if (stopOnFailure) {
                stopSelf()
            }
            false
        }

    override fun onDestroy() {
        isRunning = false
        queueBoard.loadedSongId = null
        queueBoard.playerAttached = false
        queueBoard.playerPlaying = false

        if (!::player.isInitialized) {
            try {
                scope.cancel()
            } catch (_: Exception) {
            }
            super.onDestroy()
            shutdownDeferred.complete(Unit)
            return
        }

        val currentMetadata = player.currentMediaItem?.metadata
        // Not the first seconds: the saved place may not have been sought to yet.
        val heldMs = heldPlace.of(currentMetadata?.id)
        if (currentMetadata?.isEpisode == true && (heldMs != null || player.currentPosition >= EpisodeProgress.MIN_SAVED_POSITION_MS)) {
            val placeMs = heldMs ?: storedPosition(currentMetadata.id, player.currentPosition)
            runBlocking(Dispatchers.IO) { database.updatePlaybackPosition(currentMetadata.id, placeMs) }
        }

        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
        }
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        castConnectionHandler?.release()
        if (dataStore.get(PersistentQueueKey, true)) {
            saveQueueToDisk()
            savePlayerStateToDisk()
        }
        screenOffHandler.removeCallbacks(screenOffTimeout)
        screenOffHandler.removeCallbacks(pauseTimeout)
        if (DiscordRpcManager.isReady()) {
            Timber.tag("DiscordSvc").i("onDestroy: disconnecting Discord RPC")
            DiscordRpcManager.disconnect()
        }
        DiscordRpcManager.destroy()
        connectivityObserver.unregister()
        focusRetry.stop("stopped")
        abandonAudioFocus()
        closeAudioEffectSession()
        mediaLibrarySessionCallback.release()
        mediaSession?.release()
        crossfadeMessage?.cancel()
        crossfadeMessage = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        secondaryPlayer?.let { pendingPlayer ->
            pendingPlayer.removeListener(secondaryPlayerListener)
            releaseExoPlayer(pendingPlayer)
        }
        secondaryPlayer = null
        fadingPlayer?.let(::releaseExoPlayer)
        fadingPlayer = null
        isCrossfading = false
        player.removeListener(this)
        sleepTimer?.let { player.removeListener(it) }
        initialBufferRecoveryJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        releaseExoPlayer(player)
        scope.cancel()
        super.onDestroy()
        shutdownDeferred.complete(Unit)
    }

    override fun onBind(intent: Intent?) =
        super.onBind(intent) ?: binder.also {
            // The app UI rebinding to a still-alive instance means the user is back.
            taskCleared = false
        }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (dataStore.get(StopMusicOnTaskClearKey, false)) {
            stopOnTaskClear()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    /**
     * Idempotent hard stop: besides the current player, in-flight playQueue work, crossfade
     * players and late Media3 notification updates can otherwise resume audio or repost the
     * notification after the task is cleared.
     */
    fun stopOnTaskClear() {
        if (taskCleared) return
        taskCleared = true
        focusRetry.stop("stopped")
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeMessage?.cancel()
        // Remote playback (Cast) is independent of the local ExoPlayer; ending the session
        // is required or audio keeps playing on the Cast device.
        runCatching {
            if (castConnectionHandler?.isCasting?.value == true) {
                castConnectionHandler?.disconnect()
            }
            if (::player.isInitialized) {
                listOfNotNull(player, secondaryPlayer, fadingPlayer).forEach {
                    it.pause()
                    it.stop()
                }
                wasPlayingBeforeAudioFocusLoss = false
                abandonAudioFocus()
            }
        }.onFailure { Timber.tag(TAG).e(it, "Failed to stop playback on task clear") }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        latestMediaNotification = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        // Media3: coordinates notification/foreground teardown and stopSelf; required when
        // playback was ongoing (default super.onTaskRemoved keeps the service alive).
        runCatching { pauseAllPlayersAndStopSelf() }.onFailure { stopSelf() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // External controllers (Android Auto, Bluetooth, Wear) only connect when the user is using
        // them, and they keep this instance alive after a task clear, so they must lift the guard.
        if (controllerInfo.packageName != packageName) taskCleared = false
        return mediaSession
    }

    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        if (taskCleared) return
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            handleForegroundServiceStartNotAllowed(e)
        } catch (e: IllegalStateException) {
            if (isForegroundServiceStartNotAllowedException(e)) {
                handleForegroundServiceStartNotAllowed(e)
            } else {
                throw e
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (taskCleared) {
            // A media button press (headset, car) is the user resuming; anything else is a stale restart.
            if (intent?.action != Intent.ACTION_MEDIA_BUTTON) {
                stopSelf()
                return START_NOT_STICKY
            }
            taskCleared = false
        }
        // On Android O+, every startForegroundService() call requires
        // Service.startForeground() to be called within a short timeout.
        // Some OEMs (e.g. MIUI) strictly enforce this even when the
        // service is already in the foreground, so promote here unless Media3 is handling a
        // notification dismissal. Re-promoting that intent immediately restores the dismissed
        // media control.
        val isNotificationDismissal =
            intent?.getBooleanExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, false) == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isNotificationDismissal) {
            if (!ensureForegroundWithLatestNotificationOrStop()) {
                return START_NOT_STICKY
            }
        }

        when (intent?.action) {
            ACTION_ALARM_TRIGGER -> {
                handleAlarmTrigger(intent)
            }

            MusicWidgetReceiver.ACTION_PLAY_PAUSE -> {
                if (player.isPlaying) player.pause() else player.play()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_LIKE -> {
                toggleLike()
            }

            MusicWidgetReceiver.ACTION_NEXT -> {
                player.seekToNext()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_PREVIOUS -> {
                player.seekToPrevious()
                updateWidgetUI(player.isPlaying)
            }

            MusicWidgetReceiver.ACTION_UPDATE_WIDGET,
            PlaylistWidgetReceiver.ACTION_UPDATE_WIDGET -> {
                updateWidgetUI(player.isPlaying)
            }

            PlaylistWidgetReceiver.ACTION_PLAY_TARGET -> {
                handlePlaylistWidgetPlay(intent)
            }
        }

        return super.onStartCommand(intent, flags, startId)
    }


    private fun handlePlaylistWidgetPlay(intent: Intent) {
        val sid = AppLog.starts.request("widget", "playlist")
        scope.launch(AppLog.starts.carry(sid)) {
            try {
                val queue = withContext(Dispatchers.IO) {
                    buildPlaylistWidgetQueue(intent)
                }
                if (queue == null) {
                    AppLog.starts.end(sid, "nothing_found")
                    openPlaylistWidgetTarget(intent)
                    return@launch
                }
                val link = playlistWidgetLink(intent)
                if (link != null) playPlaylist(link, queue) else playQueue(queue, playWhenReady = true)
                updateWidgetUI(true)
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Failed to start playlist widget target")
                AppLog.starts.threw(sid, t)
                openPlaylistWidgetTarget(intent)
            }
        }
    }

    private fun openPlaylistWidgetTarget(source: Intent) {
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_WIDGET_TARGET
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                MainActivity.EXTRA_WIDGET_TARGET_TYPE,
                source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE),
            )
            putExtra(
                MainActivity.EXTRA_WIDGET_TARGET_ID,
                source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID),
            )
        }
        try {
            startActivity(activityIntent)
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to open playlist widget target")
        }
    }

    /** The playlist a widget's Play is for (row 260); null for My top, whose songs keep changing. */
    private suspend fun playlistWidgetLink(intent: Intent): PlaylistLink? {
        val targetId = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID).orEmpty()
        return when (intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE)) {
            PlaylistWidgetReceiver.TARGET_TYPE_LOCAL -> playlistQueues.linkFor(targetId)
            PlaylistWidgetReceiver.TARGET_TYPE_ONLINE ->
                PlaylistLink.online(targetId, intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE))
            PlaylistWidgetReceiver.TARGET_TYPE_LIKED ->
                PlaylistLink.auto(PlaylistEntity.LIKED_PLAYLIST_ID, getString(R.string.liked))
            PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED ->
                PlaylistLink.auto(PlaylistEntity.DOWNLOADED_PLAYLIST_ID, getString(R.string.offline))
            else -> null
        }
    }

    private suspend fun buildPlaylistWidgetQueue(intent: Intent): Queue? {
        val targetType = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE) ?: return null
        val targetId = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID).orEmpty()
        val targetTitle = intent.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE)

        return when (targetType) {
            PlaylistWidgetReceiver.TARGET_TYPE_LOCAL -> {
                if (targetId.isBlank()) return null
                val songs = database.playlistSongs(targetId).first()
                if (songs.isEmpty()) return null
                val playlistName = database.playlist(targetId).first()?.playlist?.name ?: targetTitle
                ListQueue(
                    title = playlistName,
                    items = songs.map { it.song.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_ONLINE -> {
                if (targetId.isBlank()) return null
                val cachedPlaylist = database.playlistByBrowseId(targetId).first()
                val cachedSongs = cachedPlaylist?.let { database.playlistSongs(it.playlist.id).first() }.orEmpty()
                if (cachedSongs.isNotEmpty()) {
                    ListQueue(
                        title = cachedPlaylist?.playlist?.name ?: targetTitle,
                        items = cachedSongs.map { it.song.toMediaItem() },
                    )
                } else {
                    YouTubePlaylistQueue(
                        playlistId = targetId,
                        playlistTitle = targetTitle,
                    )
                }
            }

            PlaylistWidgetReceiver.TARGET_TYPE_LIKED -> {
                val songs = database.likedSongsByCreateDateAsc().first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.liked_songs),
                    items = songs.map { it.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED -> {
                val songs = database.downloadedSongsByCreateDateAsc().first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.downloaded_songs),
                    items = songs.map { it.toMediaItem() },
                )
            }

            PlaylistWidgetReceiver.TARGET_TYPE_TOP -> {
                val limit = targetId.toIntOrNull() ?: 50
                val songs = database.mostPlayedSongs(LocalDateTime.of(1970, 1, 1, 0, 0), limit = limit).first()
                if (songs.isEmpty()) return null
                ListQueue(
                    title = getString(R.string.my_top),
                    items = songs.map { it.toMediaItem() },
                )
            }

            else -> null
        }
    }

    private fun handleAlarmTrigger(intent: Intent) {
        scope.launch(Dispatchers.IO) {
            try {
                MusicAlarmScheduler.scheduleFromPreferences(this@MusicService)
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Failed to reschedule alarms after trigger")
            }
        }
        val playlistId = intent.getStringExtra(EXTRA_ALARM_PLAYLIST_ID).orEmpty()
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID).orEmpty()
        if (playlistId.isBlank()) {
            if (alarmId.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    try {
                        val alarms = MusicAlarmStore.load(this@MusicService)
                        val updated =
                            alarms.map { alarm ->
                                if (alarm.id == alarmId) alarm.copy(enabled = false, nextTriggerAt = -1L) else alarm
                            }
                        MusicAlarmScheduler.scheduleAll(this@MusicService, updated)
                    } catch (t: Throwable) {
                        Timber.tag(TAG).e(t, "Failed to disable alarm with invalid playlist")
                    }
                }
            }
            return
        }
        val randomSong = intent.getBooleanExtra(EXTRA_ALARM_RANDOM_SONG, false)
        val sid = AppLog.starts.request("alarm", "playlist", list = playlistId)
        scope.launch(AppLog.starts.carry(sid)) {
            try {
                val playlistSongs =
                    withContext(Dispatchers.IO) {
                        database.playlistSongs(playlistId).first()
                    }
                if (playlistSongs.isEmpty()) {
                    AppLog.starts.end(sid, "nothing_found")
                    if (alarmId.isNotBlank()) {
                        withContext(Dispatchers.IO) {
                            val alarms = MusicAlarmStore.load(this@MusicService)
                            val updated =
                                alarms.map { alarm ->
                                    if (alarm.id == alarmId) alarm.copy(enabled = false, nextTriggerAt = -1L) else alarm
                                }
                            MusicAlarmScheduler.scheduleAll(this@MusicService, updated)
                        }
                    }
                    return@launch
                }
                val items = playlistSongs.map { it.song.toMediaItem() }
                val playlistName =
                    withContext(Dispatchers.IO) {
                        database
                            .playlist(playlistId)
                            .first()
                            ?.playlist
                            ?.name
                    }
                withContext(Dispatchers.IO) {
                    MusicAlarmScheduler.scheduleFromPreferences(this@MusicService)
                }

                val alarmItems =
                    if (randomSong) {
                        val firstIndex = Random.nextInt(items.size)
                        buildList(items.size) {
                            add(items[firstIndex])
                            items.forEachIndexed { index, item ->
                                if (index != firstIndex) add(item)
                            }
                        }
                    } else {
                        items
                    }

                playerInitialized.first { it }
                // The key for the playlist's first queue. Null leaves the playlist's own queue as it
                // is, if it has one that did not play.
                var newQueueKey: String? = null
                var queueId: String? = null
                startAlarm(
                    resumeQueue = {
                        withTimeoutOrNull(ALARM_RESUME_TIMEOUT_MS) {
                            val link = playlistQueues.linkFor(playlistId, playlistName)
                            val queue = if (isListenTogetherGuest()) null else playlistQueues.find(link, items.map { it.mediaId })
                            queueId = queue?.id
                            if (!isListenTogetherGuest() && (queue == null || queue.songCount == 0)) newQueueKey = link.key
                            queue != null && resumeQueueForAlarm(link, queue, items, randomSong)
                        } == true
                    },
                    makesSound = { alarmMakesSound(queueId) },
                    onFailure = { Timber.tag(TAG).e(it, "Failed to resume the alarm playlist's queue") },
                ) {
                    Timber.tag(TAG).d("Alarm: playing playlist $playlistId itself (queue $queueId)")
                    player.stop()
                    player.clearMediaItems()
                    playQueue(
                        ListQueue(
                            title = playlistName,
                            items = alarmItems,
                            startIndex = 0,
                            position = 0L,
                        ),
                        playWhenReady = true,
                        boardSourceKey = newQueueKey,
                    )
                }
            } catch (t: Throwable) {
                Timber.tag(TAG).e(t, "Failed to start alarm playback")
            }
        }
    }

    /** Starts [queue], the queue of the alarm's playlist (see AlarmStart.kt). False if there is nothing in it to play. */
    private suspend fun resumeQueueForAlarm(
        link: PlaylistLink,
        queue: com.metrolist.music.db.entities.QueueEntity,
        items: List<MediaItem>,
        randomSong: Boolean,
    ): Boolean {
        val loaded = activeQueueBoardId == queue.id && player.mediaItemCount > 0
        val order = if (loaded) playOrderIndices() else emptyList()
        val songs = if (loaded) order.map { player.getMediaItemAt(it).mediaId } else queueBoard.songIds(queue.id)
        val currentIndex = if (loaded) order.indexOf(player.currentMediaItemIndex) else queue.currentIndex
        val start = planAlarmStart(songs.size, currentIndex, randomSong)
        Timber.tag(TAG).d("Alarm: queue ${queue.id} at $currentIndex of ${songs.size}, $start")
        return when (start) {
            AlarmStart.PLAYLIST -> false
            AlarmStart.RESUME -> resumeLinkedPlaylist(link, ListQueue(items = items))
            AlarmStart.FROM_TOP -> {
                // Past its own songs, it starts again as Play would: without the last run's suggestions.
                val ownSongs = playlistQueues.ownSongs(queue.id, link, items.map { it.mediaId })
                val finished = planRestart(songs, currentIndex, positionMs = 1L, queueBoard.suggestedSongs(queue.id), ownSongs) != null
                if (!finished || !resumeLinkedPlaylist(link, ListQueue(items = items))) {
                    if (queue.archived) queueBoard.unarchive(queue.id)
                    playQueueFromStart(queue.id)
                }
                true
            }
            AlarmStart.RANDOM_SONG -> {
                val songId = alarmSongChoices(items.map { it.mediaId }, songs).random()
                resumeLinkedPlaylist(link, ListQueue(items = items), tapped = items.first { it.mediaId == songId }, keepShuffle = true)
            }
        }
    }

    /** Waits for queue [queueId], just started by the alarm, to be heard. False if it stays silent. */
    private suspend fun alarmMakesSound(queueId: String?): Boolean {
        var askedToPlay = false
        repeat(ALARM_SOUND_CHECKS) {
            if (castConnectionHandler?.isCasting?.value == true) return true
            if (player.isPlaying && activeQueueBoardId == queueId) return true
            askedToPlay = askedToPlay || (player.playWhenReady && activeQueueBoardId == queueId)
            delay(ALARM_SOUND_CHECK_MS)
        }
        return player.isPlaying || !alarmIsSilent(askedToPlay, player.playWhenReady, player.playerError != null)
    }

    private fun handleForegroundServiceStartNotAllowed(error: Throwable?) {
        if (error != null) {
            Timber.tag(TAG).w(error, "Foreground service start denied during notification update")
        } else {
            Timber.tag(TAG).w("Foreground service start denied by MediaSessionService listener")
        }

        if (tryEnsureForegroundWithLatestNotification()) {
            return
        }

        if (!::player.isInitialized) {
            stopSelf()
            return
        }

        if (player.isPlaying) {
            Timber.tag(TAG).w("Keeping playback alive after denied foreground restart request")
            return
        }

        runCatching {
            pauseAllPlayersAndStopSelf()
        }.onFailure {
            Timber.tag(TAG).w(it, "Failed to stop service after foreground start denial")
            stopSelf()
        }
    }

    private fun isForegroundServiceStartNotAllowedException(error: IllegalStateException): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error.javaClass.name == ForegroundServiceStartNotAllowedException::class.java.name

    /**
     * Updates all app widgets with current playback state
     */
    private var widgetUpdateInFlight = false
    private var pendingWidgetUpdate: Pair<Boolean, Boolean?>? = null

    private fun updateWidgetUI(
        isPlaying: Boolean,
        isLiked: Boolean? = currentSong.value?.song?.let { if (it.isEpisode) it.inLibrary != null else it.liked }
    ) {
        pendingWidgetUpdate = isPlaying to isLiked
        if (widgetUpdateInFlight) return
        widgetUpdateInFlight = true

        scope.launch {
            try {
                while (true) {
                    val (playing, isLikedRequested) = pendingWidgetUpdate ?: break
                    pendingWidgetUpdate = null

                    val songData = currentSong.value
                    val song = songData?.song
                    val songTitle = song?.title ?: getString(R.string.no_song_playing)
                    val artistName = songData?.artists?.joinToArtistString(getArtistSeparator(this@MusicService)) { it.name } ?: getString(R.string.tap_to_open)
                    val resolvedIsLiked = isLikedRequested == true

                    widgetManager.updateWidgets(
                        title = songTitle,
                        artist = artistName,
                        artworkUri = song?.thumbnailUrl,
                        isPlaying = playing,
                        isLiked = resolvedIsLiked,
                        duration = if (player.duration != C.TIME_UNSET) player.duration else 0,
                        currentPosition = player.currentPosition,
                    )
                }
            } catch (e: Exception) {
            } finally {
                widgetUpdateInFlight = false
            }
        }
    }

    private var widgetUpdateJob: Job? = null

    private fun startWidgetUpdates() {
        widgetUpdateJob?.cancel()
        if (isScreenOff) {
            widgetUpdateJob = null
            return
        }
        widgetUpdateJob =
            scope.launch {
                while (isActive) {
                    delay(1.seconds)
                    if (player.isPlaying) {
                        widgetManager.updateProgress(
                            duration = if (player.duration != C.TIME_UNSET) player.duration else 0,
                            currentPosition = player.currentPosition,
                        )
                    }
                }
            }
    }

    private fun stopWidgetUpdates() {
        widgetUpdateJob?.cancel()
        widgetUpdateJob = null
    }

    /**
     * Get the stream URL for a given media ID.
     * This is used for Google Cast to send the audio URL to Chromecast.
     */
    suspend fun getStreamUrl(mediaId: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val song = database.songEntity(mediaId)
                val playbackData =
                    InnerTubeXPlayer
                        .playerResponseForPlayback(
                            videoId = mediaId,
                            audioQuality = audioQuality,
                            connectivityManager = connectivityManager,
                            contentHints = ContentHints(
                                isExplicit = song?.explicit,
                                isUploaded = song?.isUploaded,
                            ),
                        ).getOrNull()
                playbackData?.streamUrl
            } catch (e: Exception) {
                timber.log.Timber.e(e, "Failed to get stream URL for Cast")
                null
            }
        }

    /**
     * Initialize Google Cast support
     */
    private fun initializeCast() {
        if (dataStore.get(com.metrolist.music.constants.EnableGoogleCastKey, true)) {
            try {
                castConnectionHandler = CastConnectionHandler(this, scope, this)
                castConnectionHandler?.initialize()
                timber.log.Timber.d("Google Cast initialized")
            } catch (e: Exception) {
                timber.log.Timber.e(e, "Failed to initialize Google Cast")
            }
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        // The next song following on and skipped silence are the only moves nobody asked for.
        if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION && reason != Player.DISCONTINUITY_REASON_SILENCE_SKIP) {
            AppLog.stalls.jumped()
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            focusRetry.controlled("moved")
            scheduleCrossfade()
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
            !puttingPlaceBack && !isSilenceSkipping && !movingByApp
        ) {
            heldPlace.moved(oldPosition.positionMs, newPosition.positionMs)
        }
        // A pause saves the place and the 10 s timer only runs while playing, so nothing else saves this one.
        if (!puttingPlaceBack && !isSilenceSkipping &&
            com.metrolist.music.playback.queue.jumpedWhilePaused(reason, player.playWhenReady, oldPosition, newPosition)
        ) {
            recordActiveQueuePlayback()
            player.currentMediaItem?.metadata?.takeIf { it.isEpisode }?.let { episode ->
                previousEpisodePosition = storedPosition(episode.id, newPosition.positionMs)
                saveEpisodePosition(episode.id, previousEpisodePosition)
            }
            // As after a pause; several jumps in a row go up as one.
            queueBoard.nudgeSync(com.metrolist.music.playback.queue.QueueBoard.SyncNudge.FLUSH)
        }
        // Row 252: exactly where an episode was left, for the transition that follows.
        val leftId = oldPosition.mediaItem?.takeIf { it.metadata?.isEpisode == true }?.mediaId
        val leftMs = placeLeft(oldPosition, newPosition)
        if (leftId != null && leftMs != null) {
            val timeline = player.currentTimeline
            val durationMs =
                oldPosition.mediaItemIndex.takeIf { it in 0 until timeline.windowCount }
                    ?.let { timeline.getWindow(it, androidx.media3.common.Timeline.Window()) }
                    ?.takeIf { it.mediaItem.mediaId == leftId && it.durationMs != C.TIME_UNSET }
                    ?.durationMs ?: 0L
            episodeLeft =
                EpisodeLeft(
                    id = leftId,
                    positionMs = storedPosition(leftId, leftMs),
                    durationMs = if (durationMs > 0) storedDuration(leftId, durationMs) else 0L,
                )
        }
    }

    private fun scheduleCrossfade() {
        crossfadeMessage?.cancel()
        crossfadeMessage = null
        
        val mediaCrossfadeDuration = crossfadeDuration.toLong()

        if (!crossfadeEnabled || crossfadeDuration <= 0f || player.duration == C.TIME_UNSET || player.duration <= mediaCrossfadeDuration) return
        if (crossfadeGapless && isNextItemGapless()) return
        if (!player.hasNextMediaItem() && player.repeatMode != REPEAT_MODE_ONE) return

        val triggerTime = player.duration - mediaCrossfadeDuration
        val mediaTimeRemaining = triggerTime - player.currentPosition
        if (mediaTimeRemaining <= 0) return

        val targetMediaId = player.currentMediaItem?.mediaId

        crossfadeMessage = player.createMessage { _, _ ->
            val timer = sleepTimer
            if (player.isPlaying && player.currentMediaItem?.mediaId == targetMediaId && (timer == null || !timer.pauseWhenSongEnd)) {
                startCrossfade()
            }
        }.apply {
            setLooper(Looper.getMainLooper())
            setPosition(triggerTime)
            send()
        }
    }

    private fun isNextItemGapless(): Boolean {
        val current = player.currentMediaItem?.mediaMetadata ?: return false
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return false
        val next = player.getMediaItemAt(nextIndex).mediaMetadata
        return current.albumTitle != null && current.albumTitle == next.albumTitle
    }

    private fun startCrossfade() {
        if (isCrossfading) return

        val repeatMode = player.repeatMode
        val shuffleModeEnabled = player.shuffleModeEnabled

        // For repeat-one, crossfade back into the same track
        val targetIndex =
            if (repeatMode == REPEAT_MODE_ONE) {
                player.currentMediaItemIndex
            } else {
                player.nextMediaItemIndex
            }
        if (targetIndex == C.INDEX_UNSET) return

        secondaryPlayer = createExoPlayer()
        val secPlayer = secondaryPlayer!!
        secPlayer.addListener(secondaryPlayerListener)

        val itemCount = player.mediaItemCount
        val items = mutableListOf<MediaItem>()
        for (i in 0 until itemCount) {
            items.add(player.getMediaItemAt(i))
        }

        secPlayer.setMediaItems(items)
        secPlayer.seekTo(targetIndex, 0)
        secPlayer.volume = 0f

        secPlayer.setPlaybackParameters(player.playbackParameters)

        secPlayer.repeatMode = repeatMode
        secPlayer.shuffleModeEnabled = shuffleModeEnabled
        secPlayer.setShuffleOrder(player.shuffleOrder)
        secPlayer.playbackParameters = player.playbackParameters

        try {
            secPlayer.prepare()
            secPlayer.playWhenReady = true
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to prepare secondary player for crossfade")
            secPlayer.removeListener(secondaryPlayerListener)
            releaseExoPlayer(secPlayer)
            secondaryPlayer = null
            return
        }

        performCrossfadeSwap()
    }

    private fun performCrossfadeSwap() {
        isCrossfading = true
        val nextPlayer = secondaryPlayer ?: return
        val currentPlayer = player

        fadingPlayer = currentPlayer
        player = nextPlayer
        _playerFlow.value = player
        secondaryPlayer = null

        // Do not persist the retired player's temporary repeat-off state.
        fadingPlayer?.removeListener(this)
        sleepTimer?.let { timer -> fadingPlayer?.removeListener(timer) }
        fadingPlayer?.repeatMode = Player.REPEAT_MODE_OFF
        fadingPlayer?.let {
            val currentIndex = it.currentMediaItemIndex
            if (currentIndex < it.mediaItemCount - 1) {
                it.removeMediaItems(currentIndex + 1, it.mediaItemCount)
            }
        }

        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isCrossfading && fadingPlayer != null) {
                        if (isPlaying) {
                            fadingPlayer?.play()
                        } else {
                            fadingPlayer?.pause()
                        }
                    } else {
                        player.removeListener(this)
                    }
                }
            },
        )

        nextPlayer.removeListener(secondaryPlayerListener)
        nextPlayer.addListener(this)
        sleepTimer?.let { nextPlayer.addListener(it) }

        sleepTimer?.player = player

        try {
            mediaSession?.let { (it as MediaSession).player = sessionPlayer(player) }
        } catch (e: Exception) {
            timber.log.Timber.e(e, "Failed to swap player in MediaSession")
        }

        // secondaryPlayer was playing this item silently in the background without
        // `this` attached as a listener, so its real transition into this item never
        // reached onMediaItemTransition. Re-fire it manually now that the swap is done
        // so metadata recovery, cache marking, scrobbling, and normalization all run.
        onMediaItemTransition(player.currentMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

        val previousAudioSessionId = fadingPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET

        openAudioEffectSession()

        crossfadeJob =
            scope.launch {
                val speed = fadingPlayer?.playbackParameters?.speed?.coerceAtLeast(0.01f) ?: 1f
                val duration = (crossfadeDuration / speed).toLong()
                val steps = 20
                val stepTime = duration / steps
                val startVolume =
                    try {
                        fadingPlayer?.volume ?: 1f
                    } catch (e: Exception) {
                        1f
                    }

                for (i in 0..steps) {
                    if (!isActive) break
                    while (!player.isPlaying && isActive) {
                        delay(100)
                    }

                    val progress = i / steps.toFloat()
                    val fadeIn = 1.0f - (1.0f - progress) * (1.0f - progress)
                    val fadeOut = (1.0f - progress) * (1.0f - progress)

                    try {
                        player.volume = startVolume * fadeIn
                        fadingPlayer?.volume = startVolume * fadeOut
                    } catch (e: Exception) {
                        break
                    }

                    delay(stepTime)
                }

                try {
                    fadingPlayer?.volume = 0f
                    player.volume = startVolume
                } catch (e: Exception) {
                }

                cleanupCrossfade(fadingPlayerSessionId = previousAudioSessionId)
            }
    }

    private fun cleanupCrossfade(fadingPlayerSessionId: Int = C.AUDIO_SESSION_ID_UNSET) {
        fadingPlayer?.let { previousPlayer ->
            previousPlayer.stop()
            previousPlayer.clearMediaItems()
            releaseExoPlayer(previousPlayer)
        }
        fadingPlayer = null
        crossfadeJob = null
        isCrossfading = false
        applyEffectiveVolume()
        sleepTimer?.notifySongTransition()

        applyCachedAudioNormalizationNow()

        if (fadingPlayerSessionId != C.AUDIO_SESSION_ID_UNSET && fadingPlayerSessionId > 0) {
            closeAudioEffectSession(sessionIdOverride = fadingPlayerSessionId, clearNormalizationCache = true)
        }
    }

    private fun releaseExoPlayer(player: ExoPlayer) {
        historyReporters.remove(player)?.close()
        playerNormalizationProcessors.remove(player)?.let(loudnessSet::forget)
        playerSilenceProcessors.remove(player)
        playerEqualizerProcessors.remove(player)?.let(equalizerService::removeAudioProcessor)
        player.release()
    }

    companion object {
        const val ACTION_ALARM_TRIGGER = "com.metrolist.music.action.ALARM_TRIGGER"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_PLAYLIST_ID = "extra_alarm_playlist_id"
        const val EXTRA_ALARM_RANDOM_SONG = "extra_alarm_random_song"
        private const val ALARM_RESUME_TIMEOUT_MS = 10_000L

        /** How long Android Auto may take to say whether the phone is in a car. */
        private const val CAR_ANSWER_MS = 300L
        private const val ALARM_SOUND_CHECK_MS = 500L
        private const val ALARM_SOUND_CHECKS = 40

        const val ROOT = "root"
        const val SONG = "song"
        const val ARTIST = "artist"
        const val ALBUM = "album"
        const val PLAYLIST = "playlist"
        const val YOUTUBE_PLAYLIST = "youtube_playlist"
        const val SEARCH = "search"
        const val SHUFFLE_ACTION = "__shuffle__"

        const val CHANNEL_ID = "music_channel_01"
        const val NOTIFICATION_ID = 888
        const val ERROR_CODE_NO_STREAM = 1000001

        // FletchTunes: Discord Rich Presence is off for good, whatever the saved setting says.
        // It woke the service every 5 s to poll.
        const val DISCORD_RPC_ALLOWED = false
        const val PERSISTENT_QUEUE_FILE = "persistent_queue.data"
        const val PERSISTENT_AUTOMIX_FILE = "persistent_automix.data"
        const val PERSISTENT_PLAYER_STATE_FILE = "persistent_player_state.data"
        const val MAX_CONSECUTIVE_ERR = 5
        const val MAX_RETRY_COUNT = 10

        private const val INITIAL_BUFFER_RECOVERY_DELAY_MS = 15_000L

        /** How long a start waits to learn an episode's saved place before going ahead without it. */
        private const val EPISODE_PLACE_WAIT_MS = 500L
        private const val EPISODE_LENGTH_POLL_MS = 50L
        /** "Mark watched" tells YouTube this long after, so Undo (shown for less) can still stop it. */
        private const val MARK_WATCHED_UNDO_MS = 15_000L
        private const val INITIAL_BUFFER_RECOVERY_POSITION_MS = 5_000L
        // media3's built-in StuckPlayerDetector raises its own PlaybackException after 10s of
        // no progress; wait a bit past that before trusting STATE_READY as real success.
        private const val STUCK_PLAYER_CONFIRM_DELAY_MS = 12_000L
        private const val TAG = "MusicService"

        @Volatile
        var isRunning = false
            private set
            
        @Volatile
        var shutdownDeferred = kotlinx.coroutines.CompletableDeferred<Unit>().apply { complete(Unit) }
    }
}

internal fun normalizationGainMb(
    loudnessDb: Double?,
    perceptualLoudnessDb: Double?,
    targetLufs: Float,
): Int? {
    val measuredLufs = perceptualLoudnessDb ?: loudnessDb?.let { it + LoudnessLevel.AGGRESSIVE.targetLufs }
    return measuredLufs
        ?.let { (-(it - targetLufs) * 100.0).toInt() }
        ?.coerceIn(-1500, 300)
}
