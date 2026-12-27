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
import com.metrolist.music.constants.PlaylistSortType
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.logging.AppLog
import com.metrolist.music.playback.MyMusic
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** FletchTunes (row 280): alerts for new albums and singles by the artists on his list. */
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
        private val notifier = NewReleaseNotifier(context)
        private val running = Mutex()

        /** Null until read. */
        val state: StateFlow<NewReleaseState?> = store.state

        /** Null until read. Follows the library, the playlist and his choices while a screen shows it. */
        val artists: StateFlow<AlertArtists?> =
            artistsFlow().stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

        init {
            scope.launch(Dispatchers.IO) { store.load() }
        }

        private fun artistsFlow(): Flow<AlertArtists> {
            val choices =
                context.dataStore.data
                    .map { it[NewReleaseMutedArtistsKey].toNames() to it[NewReleaseAddedArtistsKey].toNames() }
                    .distinctUntilChanged()
            return combine(database.alertArtistRows().distinctUntilChanged(), countedPlaylist(), choices) { rows, (playlist, songs), (muted, added) ->
                AlertArtists.of(rows, playlist, songs, muted, added)
            }.flowOn(Dispatchers.IO)
        }

        /** The name and songs of the playlist whose songs count: the one that is My music in the car. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private fun countedPlaylist(): Flow<Pair<String?, List<PlaylistArtistSong>>> =
            combine(
                database.playlists(PlaylistSortType.NAME, descending = false),
                context.dataStore.data.map { it[AndroidAutoMyMusicPlaylistKey] }.distinctUntilChanged(),
            ) { playlists, chosen ->
                MyMusic.choose(playlists, chosen, { it.id }, { it.playlist.name })?.let { it.id to it.playlist.name }
            }.distinctUntilChanged()
                .flatMapLatest { playlist ->
                    if (playlist == null) return@flatMapLatest flowOf(null to emptyList())
                    val (id, name) = playlist
                    // "3.🎸 Songs I like" reads better without its number and emoji.
                    val spoken = if (name.contains(MyMusic.DEFAULT_NAME, ignoreCase = true)) MyMusic.DEFAULT_NAME else name
                    database.playlistArtistSongs(id).distinctUntilChanged().map { spoken to it }
                }

        /** Turns an artist's alerts on or off. Off is always "muted", so that he stays listed and it can be undone. */
        fun setAlerts(alert: ArtistAlert, on: Boolean) {
            scope.launch(Dispatchers.IO) {
                context.safeDataStoreEdit { settings ->
                    val muted = settings[NewReleaseMutedArtistsKey].toNames()
                    settings[NewReleaseMutedArtistsKey] =
                        (if (on) muted - alert.id else muted + (alert.id to alert.artist.name)).toText()
                    if (on && !alert.qualifies) {
                        settings[NewReleaseAddedArtistsKey] =
                            (settings[NewReleaseAddedArtistsKey].toNames() + (alert.id to alert.artist.name)).toText()
                    }
                }
            }
        }

        /** He has the list open: nothing in it needs a notification any more. */
        fun markSeen() {
            scope.launch(Dispatchers.IO) {
                val waiting = store.load().releases.filter { !it.notified }.mapTo(HashSet()) { it.id }
                if (waiting.isNotEmpty()) store.update { it.notified(waiting) }
                notifier.cancel()
            }
        }

        fun canNotify(): Boolean = notifier.canNotify()

        /** Starts a round now, or carries on with the open one. False if one is running or began within the hour. */
        suspend fun checkNow(): Boolean {
            val state = state.filterNotNull().first()
            val recent = System.currentTimeMillis() - state.roundStartedAt in 0 until HOUR_MS
            if (running.isLocked || (recent && !state.roundOpen)) return false
            NewReleaseJob.runNow(context, newRound = !state.roundOpen)
            return true
        }

        /** One run, called by [NewReleaseJob]. Returns how long to wait before the next. */
        suspend fun run(force: Boolean): Long =
            running.withLock {
                val outcome =
                    if (isReady()) {
                        checker().run(force)
                    } else {
                        store.update { it.stopped(System.currentTimeMillis()) }
                        NewReleaseChecker.Outcome(NewReleaseChecker.End.STOPPED, 0, 0, 0, "YouTube not reached")
                    }
                AppLog.event(
                    "releases.run",
                    "end" to outcome.end.name.lowercase(),
                    "checked" to outcome.checked,
                    "failed" to outcome.failed,
                    "new" to outcome.found,
                    "why" to outcome.why,
                )
                store.load().nextRunIn(System.currentTimeMillis())
            }

        fun nextRunIn(): Long = store.load().nextRunIn(System.currentTimeMillis())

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

        private fun checker() =
            NewReleaseChecker(
                store = store,
                alerts = { artistsFlow().first() },
                fetch = { YouTube.artist(it) },
                creditedOn = { albumId ->
                    YouTube.album(albumId, withSongs = false).getOrNull()?.album?.artists?.flatMapTo(HashSet()) { listOfNotNull(it.id, it.name) }
                },
                pause = { delay(Random.nextLong(3_000, 5_000)) },
                clock = System::currentTimeMillis,
                canNotify = notifier::canNotify,
                notify = notifier::show,
            )

        private companion object {
            const val HOUR_MS = 3_600_000L
            val NAMES = MapSerializer(String.serializer(), String.serializer())

            fun String?.toNames(): Map<String, String> =
                this?.let { runCatching { Json.decodeFromString(NAMES, it) }.getOrNull() }.orEmpty()

            fun Map<String, String>.toText(): String = Json.encodeToString(NAMES, this)
        }
    }
