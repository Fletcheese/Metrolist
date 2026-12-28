/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.music.constants.AndroidAutoMyMusicPlaylistKey
import com.metrolist.music.constants.NewReleaseAddedArtistsKey
import com.metrolist.music.constants.NewReleaseMutedArtistsKey
import com.metrolist.music.constants.DEFAULT_QUEUE_SYNC_URL
import com.metrolist.music.constants.PlaylistSortType
import com.metrolist.music.constants.QueueSyncEnabledKey
import com.metrolist.music.constants.QueueSyncTokenKey
import com.metrolist.music.constants.QueueSyncUrlKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.logging.AppLog
import com.metrolist.music.playback.MyMusic
import com.metrolist.music.playback.queue.sync.QueueSyncApi
import com.metrolist.music.playback.queue.sync.syncDeviceName
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * FletchTunes (row 280): alerts for new albums and singles by the artists on his list.
 *
 * With a sync token the list, what is known and what was found are shared by all his devices
 * (ReleaseListSync): one of them does the day's check, and one of them alerts. Without a token,
 * or with a server that has no list, this device does it all by itself.
 */
@Singleton
class NewReleases
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val database: MusicDatabase,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        // Not in a backup: a phone set up from one records what is out first, like a new one.
        private val store = NewReleaseStore(File(context.noBackupFilesDir, "new_releases.json"))
        private val listStore = ReleaseListStore(File(context.noBackupFilesDir, "release_list.json"))
        private val albumStore = AlbumListStore(File(context.noBackupFilesDir, "album_tracks.json"))
        private val notifier = NewReleaseNotifier(context)
        private val running = Mutex()
        private val importing = Mutex()
        private val client by lazy { QueueSyncApi.defaultClient() }
        private var soon: Job? = null

        private val sync =
            ReleaseListSync(
                known = store,
                list = listStore,
                api = ::api,
                deviceName = { syncDeviceName(context) },
                canNotify = { canNotify() },
                library = { libraryFlow().first().report() },
            )

        /** Null until read. */
        val state: StateFlow<NewReleaseState?> = store.state

        /** Null until read. */
        val list: StateFlow<ReleaseList?> = listStore.state

        /** Null until read. Follows the library, the playlist and his choices while a screen shows it. */
        val artists: StateFlow<AlertArtists?> =
            artistsFlow().stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

        init {
            scope.launch(Dispatchers.IO) {
                store.load()
                albumStore.load()
                importChoices()
                listStore.state.filterNotNull().map { it.choices to it.names }.distinctUntilChanged().collect { mirrorChoices() }
            }
        }

        private suspend fun api(): ReleaseListApi? {
            val settings = context.dataStore.data.first()
            val token = settings[QueueSyncTokenKey].orEmpty().trim()
            if (token.isEmpty() || settings[QueueSyncEnabledKey] == false) return null
            val url = settings[QueueSyncUrlKey].orEmpty().trim().ifEmpty { DEFAULT_QUEUE_SYNC_URL }
            return ReleaseListApi(url, token, client)
        }

        /**
         * The choices are also kept in the settings, where the version before the list kept them:
         * they are in the app's backup there, and an older version finds them. If the settings hold
         * something other than what was last written, they come from such a version or a backup,
         * and what the list does not know yet is taken in.
         */
        private suspend fun importChoices() =
            importing.withLock {
                val settings = context.dataStore.data.first()
                val muted = settings[NewReleaseMutedArtistsKey]
                val added = settings[NewReleaseAddedArtistsKey]
                val held = mirrorOf(muted, added)
                val mirrored = listStore.load().mirrored
                if (held == mirrored || (muted == null && added == null)) return@withLock
                listStore.update {
                    it.withImported(muted.toNames(), added.toNames(), System.currentTimeMillis(), ::newId).copy(mirrored = held)
                }
            }

        private suspend fun mirrorChoices() =
            importing.withLock {
                val list = listStore.load()
                val settings = context.dataStore.data.first()
                // Not taken in yet, as that could not be saved: it stays for the next start.
                if ((settings[NewReleaseMutedArtistsKey] ?: settings[NewReleaseAddedArtistsKey]) != null &&
                    mirrorOf(settings[NewReleaseMutedArtistsKey], settings[NewReleaseAddedArtistsKey]) != list.mirrored
                ) {
                    return@withLock
                }

                fun names(choice: Choice) =
                    list.choices.filterValues { it == choice }.keys.sorted().associateWith { list.names[it] ?: it }.toText()
                val muted = names(Choice.MUTED)
                val added = names(Choice.ALWAYS)
                if (mirrorOf(muted, added) == list.mirrored) return@withLock
                context.safeDataStoreEdit {
                    it[NewReleaseMutedArtistsKey] = muted
                    it[NewReleaseAddedArtistsKey] = added
                }
                listStore.update { it.copy(mirrored = mirrorOf(muted, added)) }
            }

        private fun artistsFlow(): Flow<AlertArtists> =
            combine(libraryFlow(), listStore.state.filterNotNull().distinctUntilChanged(), AlertArtists::of)
                .onStart { importChoices() }
                .flowOn(Dispatchers.IO)

        private fun libraryFlow(): Flow<AlertLibrary> =
            combine(
                database.alertArtistRows().distinctUntilChanged(),
                database.alertAlbumArtists().distinctUntilChanged(),
                countedPlaylist(),
                albumStore.state.filterNotNull().distinctUntilChanged(),
                store.state.filterNotNull().map { it.photos }.distinctUntilChanged(),
            ) { rows, albumArtists, counted, lists, photos ->
                AlertLibrary(rows, counted.name, counted.songs, albumArtists, counted.albumTracks, counted.albums).with(lists).withPhotos(photos)
            }

        private class Counted(
            val name: String? = null,
            val songs: List<PlaylistArtistSong> = emptyList(),
            val albumTracks: List<AlbumTrack> = emptyList(),
            val albums: List<String> = emptyList(),
        )

        /** The name and songs of the playlist whose songs count: the one that is My music in the car. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private fun countedPlaylist(): Flow<Counted> =
            combine(
                database.playlists(PlaylistSortType.NAME, descending = false),
                context.dataStore.data.map { it[AndroidAutoMyMusicPlaylistKey] }.distinctUntilChanged(),
            ) { playlists, chosen ->
                MyMusic.choose(playlists, chosen, { it.id }, { it.playlist.name })?.let { it.id to it.playlist.name }
            }.distinctUntilChanged()
                .flatMapLatest { playlist ->
                    if (playlist == null) return@flatMapLatest flowOf(Counted())
                    val (id, name) = playlist
                    // "3.🎸 Songs I like" reads better without its number and emoji.
                    val spoken = if (name.contains(MyMusic.DEFAULT_NAME, ignoreCase = true)) MyMusic.DEFAULT_NAME else name
                    combine(
                        database.playlistArtistSongs(id).distinctUntilChanged(),
                        database.albumTracksInPlaylist(id).distinctUntilChanged(),
                        database.albumsInPlaylist(id, least = 2).distinctUntilChanged(),
                    ) { songs, tracks, albums -> Counted(spoken, songs, tracks, albums) }
                }

        /** The bell. Off is always "muted", so that he stays listed and it can be undone. On needs no choice if there are reasons. */
        fun setAlerts(alert: ArtistAlert, on: Boolean) =
            choose(
                alert,
                when {
                    !on -> Choice.MUTED
                    alert.hasReasons -> Choice.AUTO
                    else -> Choice.ALWAYS
                },
            )

        fun choose(alert: ArtistAlert, choice: Choice) = change(ListChange.CHOICE, choice.wire, alert)

        fun setMinSongs(songs: Int) =
            change(ListChange.MIN_SONGS, songs.coerceIn(1, ReleaseList.MAX_SONGS_NEEDED).toString())

        /** Off leaves singles out of the alerts, not out of what is recorded: turning it on again brings none of the old ones. */
        fun setSingles(on: Boolean) = change(ListChange.SINGLES, if (on) ListChange.ON else ListChange.OFF)

        fun setAlertDevice(id: String) = change(ListChange.ALERT_DEVICE, id)

        private fun change(kind: String, value: String, alert: ArtistAlert? = null) {
            scope.launch(Dispatchers.IO) {
                importChoices()
                val change = ListChange(newId(), kind, value, System.currentTimeMillis(), alert?.id, alert?.artist?.name)
                listStore.update { it.changed(change) }
                syncSoon()
            }
        }

        /** Sends what changed and gets what is new, unless that is about to happen. If it cannot now, it does once there is a network. */
        fun syncSoon() {
            synchronized(this) {
                soon?.cancel()
                soon =
                    scope.launch(Dispatchers.IO) {
                        delay(SYNC_DELAY_MS)
                        // From here on another call starts one of its own and lets this one finish.
                        synchronized(this@NewReleases) { soon = null }
                        if (!syncOnly()) NewReleaseJob.syncWhenOnline(context)
                    }
            }
        }

        /** False if there is a shared list that could not be reached. */
        suspend fun syncOnly(): Boolean {
            importChoices()
            return sync.sync() != ReleaseListSync.Mode.UNREACHABLE
        }

        /** He has the list open: nothing in it needs a notification any more. */
        fun markSeen() {
            scope.launch(Dispatchers.IO) {
                val waiting = store.load().releases.filter { !it.notified }.mapTo(HashSet()) { it.id }
                mark(waiting) { it.seen(waiting, sync.now()) }
                notifier.cancel()
            }
        }

        fun markOpened(id: String) {
            scope.launch(Dispatchers.IO) { mark(setOf(id)) { it.opened(setOf(id), sync.now()) } }
        }

        /** He swiped the notification for these away. */
        fun markDismissed(ids: Set<String>) {
            mark(ids) { it.dismissed(ids, sync.now()) }
        }

        private fun mark(ids: Set<String>, change: (NewReleaseState) -> NewReleaseState) {
            if (ids.isEmpty()) return
            val before = store.load()
            store.update(change = change)
            if (store.load() != before) syncSoon()
        }

        fun canNotify(): Boolean = notifier.canNotify()

        /** Starts a round now, or carries on with the open one. False if one is running or began within the hour. */
        suspend fun checkNow(): Boolean {
            val state = state.filterNotNull().first()
            val recent = sync.now() - state.roundStartedAt in 0 until HOUR_MS
            if (running.isLocked || (recent && !state.roundOpen)) return false
            NewReleaseJob.runNow(context, newRound = !state.roundOpen)
            return true
        }

        /** One run, called by [NewReleaseJob]. Returns how long to wait before the next. */
        suspend fun run(force: Boolean): Long =
            running.withLock {
                importChoices()
                when (sync.sync()) {
                    ReleaseListSync.Mode.LOCAL -> {
                        check(force, shared = false)
                        store.load().nextRunIn(sync.now())
                    }
                    ReleaseListSync.Mode.SHARED -> runShared(force)
                    ReleaseListSync.Mode.UNREACHABLE -> {
                        store.update { it.stopped(sync.now()) }
                        AppLog.event("releases.run", "end" to "unreachable", "why" to listStore.load().problem)
                        store.load().nextRunIn(sync.now())
                    }
                }
            }

        private suspend fun runShared(force: Boolean): Long {
            var next: Long? = null
            // After YouTube refused, a wake-up for alerts alone does not ask it again too soon.
            if (force || store.load().retryAt <= sync.now()) {
                val claim = sync.claimCheck(force)
                if (claim?.granted == true) {
                    // What the claim changed, and what another device did of the round before it stopped.
                    sync.sync()
                    store.update { it.inRound(claim.round) }
                    check(force = false, shared = true)
                    val done = !store.load().roundOpen
                    next = store.load().nextRunIn(sync.now())
                    // Finished only once everything found is there for the device that alerts.
                    if (sync.sync() == ReleaseListSync.Mode.SHARED && done) sync.finishCheck(claim.round)
                } else {
                    AppLog.event("releases.run", "end" to "not_mine", "why" to (claim?.reason ?: "unreachable"))
                    next = claim?.retryIn
                }
            }
            val finds = sync.claimAlerts()
            if (finds.isNotEmpty()) {
                AppLog.event("releases.alert", "count" to finds.size)
                notifier.show(finds)
            }
            val wait = next ?: store.load().nextRunIn(sync.now()).coerceAtLeast(NewReleaseState.BETWEEN_RUNS_MS)
            val list = listStore.load()
            // Another device may have done the check: the one that alerts looks more often.
            return if (list.alertDevice == list.deviceId) wait.coerceAtMost(ALERTS_EVERY_MS) else wait
        }

        private suspend fun check(force: Boolean, shared: Boolean) {
            val outcome =
                if (isReady()) {
                    checker(shared).run(force)
                } else {
                    store.update { it.stopped(sync.now()) }
                    NewReleaseChecker.Outcome(NewReleaseChecker.End.STOPPED, 0, 0, 0, "YouTube not reached")
                }
            // The round's last bit of work: a few more track lists, for the albums he likes every song of.
            val albums =
                if (outcome.end != NewReleaseChecker.End.ROUND_DONE) {
                    0
                } else {
                    albumReader().run(libraryFlow().first().unread, store.load().roundStartedAt)
                }
            AppLog.event(
                "releases.run",
                "end" to outcome.end.name.lowercase(),
                "checked" to outcome.checked,
                "failed" to outcome.failed,
                "new" to outcome.found,
                "fullLists" to store.load().fullListsRead,
                "albums" to albums,
                "why" to outcome.why,
            )
        }

        fun nextRunIn(): Long = store.load().nextRunIn(sync.now())

        /**
         * The app sets the proxy and the locale a moment after its process starts, then fetches
         * YouTube's visitor id if it has none. Asking earlier could go round the proxy.
         */
        private suspend fun isReady(): Boolean {
            repeat(24) {
                if (YouTube.visitorData != null) return true
                delay(500)
            }
            return false
        }

        private fun albumReader() =
            AlbumListReader(
                store = albumStore,
                fetch = { id ->
                    YouTube.album(id).map { page ->
                        AlbumList(
                            title = page.album.title,
                            artists = page.album.artists.orEmpty().mapNotNull { artist -> artist.id?.let { ReleaseArtist(it, artist.name) } },
                            tracks = page.songs.map { ListedTrack(it.id, it.title) },
                            readAt = 0,
                        )
                    }
                },
                pause = ::pause,
                clock = sync::now,
            )

        private suspend fun pause() = delay(Random.nextLong(3_000, 5_000))

        private fun checker(shared: Boolean) =
            NewReleaseChecker(
                store = store,
                alerts = { artistsFlow().first() },
                fetch = { YouTube.artist(it) },
                creditedOn = { albumId ->
                    YouTube.album(albumId, withSongs = false).getOrNull()?.album?.artists?.flatMapTo(HashSet()) { listOfNotNull(it.id, it.name) }
                },
                fetchList = { YouTube.artistItems(it) },
                fetchNext = { YouTube.artistItemsContinuation(it) },
                tracksOf = { albumId -> YouTube.album(albumId).getOrNull()?.songs?.map { it.title } },
                librarySongs = { database.librarySongsBy(it) },
                singles = { listStore.load().singles },
                pause = ::pause,
                clock = sync::now,
                canNotify = notifier::canNotify,
                notify = notifier::show,
                shared = shared,
                deviceName = syncDeviceName(context),
            )

        private fun newId() = UUID.randomUUID().toString()

        private companion object {
            const val HOUR_MS = 3_600_000L
            const val ALERTS_EVERY_MS = 3 * HOUR_MS
            const val SYNC_DELAY_MS = 1_500L
            val NAMES = MapSerializer(String.serializer(), String.serializer())

            fun String?.toNames(): Map<String, String> =
                this?.let { runCatching { Json.decodeFromString(NAMES, it) }.getOrNull() }.orEmpty()

            fun mirrorOf(muted: String?, added: String?) = "${muted.orEmpty()}\n${added.orEmpty()}"

            fun Map<String, String>.toText(): String = Json.encodeToString(NAMES, this)
        }
    }
