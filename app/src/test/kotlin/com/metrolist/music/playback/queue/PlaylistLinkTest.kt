package com.metrolist.music.playback.queue

import com.metrolist.music.db.entities.QueueEntity
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistLinkTest {
    private fun queue(
        id: String,
        sourceKey: String? = null,
        title: String = "Road",
        lastPlayedAt: Long = 1L,
        archived: Boolean = false,
    ) = QueueEntity(id = id, title = title, sourceKey = sourceKey, createdAt = 0L, lastPlayedAt = lastPlayedAt, archived = archived)

    private fun choose(
        queues: List<QueueEntity>,
        link: PlaylistLink,
        handArchived: Set<String> = emptySet(),
        unique: Boolean = true,
        fromPlaylist: (QueueEntity) -> Boolean = { true },
    ) = runBlocking { chooseLinkedQueue(queues, link, handArchived, unique) { fromPlaylist(it) }?.id }

    // --- A song under another id ---

    private fun song(id: String, title: String = "Some Song", artist: String? = "The Examples", seconds: Int = 200) =
        MediaMetadata(id = id, title = title, artists = listOfNotNull(artist?.let { MediaMetadata.Artist(null, it) }), duration = seconds)

    @Test
    fun aSongUnderAnotherIdIsTheSameSong() {
        assertEquals(setOf("new"), swappedSongs(listOf(song("new", " some  SONG", seconds = 203)), listOf(song("old"))))
    }

    @Test
    fun anotherSongIsNotASwap() {
        val old = listOf(song("old"))
        val others =
            listOf(
                song("new", title = "Some Song (Live)"),
                song("new", artist = "Somebody Else"),
                song("new", seconds = 206),
                song("new").copy(explicit = true),
                // Nothing to go by: added, as before.
                song("new", seconds = -1),
                song("new", artist = null),
            )
        for (new in others) assertEquals(new.toString(), emptySet<String>(), swappedSongs(listOf(new), old))
        assertEquals(emptySet<String>(), swappedSongs(listOf(song("new")), listOf(song("old", seconds = -1))))
        assertEquals(emptySet<String>(), swappedSongs(listOf(song("new")), listOf(song("old").copy(explicit = true))))
        assertEquals(setOf("new"), swappedSongs(listOf(song("new").copy(explicit = true)), listOf(song("old").copy(explicit = true))))
        assertEquals(emptySet<String>(), swappedSongs(listOf(song("new")), emptyList()))
    }

    @Test
    fun eachSongThatHasGoneAccountsForOneNewOne() {
        assertEquals(setOf("n1"), swappedSongs(listOf(song("n1"), song("n2")), listOf(song("old"))))
        assertEquals(setOf("n1", "n2"), swappedSongs(listOf(song("n1"), song("n2")), listOf(song("o1"), song("o2"), song("o3"))))
    }

    // --- One key per playlist ---

    @Test
    fun libraryAndOnlinePagesOfAPlaylistShareAKey() {
        val library = PlaylistLink.local("LPabc", "PL1", "Road")
        assertEquals("yt_playlist:PL1", library.key)
        assertEquals(library.key, PlaylistLink.online("PL1", "Road")!!.key)
        assertEquals(library.key, PlaylistLink.online("VLPL1", "Another title")!!.key)
        assertEquals(library.key, PlaylistLink.local("LPotherDevice", "VLPL1", "Road").key)
    }

    @Test
    fun aPlaylistThatIsNotOnYouTubeIsKeyedByItsLibraryId() {
        assertEquals("playlist:LPabc", PlaylistLink.local("LPabc", null, "Road").key)
        assertNotEquals(PlaylistLink.local("LP1", null, "Road").key, PlaylistLink.local("LP2", null, "Road").key)
    }

    @Test
    fun mixesRadiosAndPodcastFeedsAreNotLinked() {
        assertNull(PlaylistLink.online("RDAMPLPL1", "Radio"))
        assertNull(PlaylistLink.online("RDTMAK5uy_x", "Discover Mix"))
        assertNull(PlaylistLink.online("MPSPxyz", "A show"))
        assertNull(PlaylistLink.online(null, "?"))
        assertEquals("yt_playlist:RDCLAK5uy_x", PlaylistLink.online("RDCLAK5uy_x", "Curated")!!.key)
    }

    @Test
    fun aSharedLinkNamesThePlaylistsOwnQueueButNotForAnAlbumOrAMix() {
        assertEquals(PlaylistLink.local("LPabc", "PL1", "Road").key, PlaylistLink.shared("PL1")!!.key)
        assertNull(PlaylistLink.shared("OLAK5uy_x"))
        assertNull(PlaylistLink.shared("RDAMVMabc"))
        assertNull(PlaylistLink.shared(null))
    }

    // --- Finding the queue ---

    @Test
    fun aQueueUnderAnyOfThePlaylistsKeysIsFound() {
        val link = PlaylistLink.local("LPabc", "PL1", "Road")
        for (key in listOf("yt_playlist:PL1", "yt_playlist:VLPL1", "yt_watch:PL1", "playlist:LPabc")) {
            assertEquals("q", choose(listOf(queue("q", key, title = "Renamed")), link))
        }
        assertNull(choose(listOf(queue("q", "yt_playlist:PL2", title = "Other")), link))
    }

    @Test
    fun oldQueuesAreMatchedByTitleWhenOnlyOnePlaylistHasIt() {
        val link = PlaylistLink.local("LPabc", null, "Road")
        assertEquals("q", choose(listOf(queue("q", "list:Road", title = "Renamed")), link))
        // Shuffle play kept no key at all.
        assertEquals("q", choose(listOf(queue("q", null)), link))
        assertNull(choose(listOf(queue("q", "list:Road")), link, unique = false))
        assertNull(choose(listOf(queue("q", null)), link, fromPlaylist = { false }))
        assertNull(choose(listOf(queue("q", "album:Road")), link))
    }

    @Test
    fun aQueueWithThePlaylistsKeyBeatsANewerTitleMatch() {
        val link = PlaylistLink.local("LPabc", null, "Road")
        val queues = listOf(queue("title", null, lastPlayedAt = 9L), queue("key", "playlist:LPabc", lastPlayedAt = 2L))
        assertEquals("key", choose(queues, link))
    }

    @Test
    fun amongSeveralTheMostRecentlyPlayedStillListedQueueWins() {
        val link = PlaylistLink.local("LPabc", null, "Road")
        val queues = listOf(
            queue("old", "playlist:LPabc", lastPlayedAt = 1L),
            queue("new", "playlist:LPabc", lastPlayedAt = 5L),
            queue("swept", "playlist:LPabc", lastPlayedAt = 9L, archived = true),
        )
        assertEquals("new", choose(queues, link))
    }

    @Test
    fun aSweptQueueIsFoundButOneArchivedByHandIsNot() {
        val link = PlaylistLink.local("LPabc", null, "Road")
        val swept = listOf(queue("q", "playlist:LPabc", archived = true))
        assertEquals("q", choose(swept, link))
        assertNull(choose(swept, link, handArchived = setOf("q")))
    }

    @Test
    fun aTitleMatchNeedsHalfTheSongs() {
        assertTrue(songsAreFromPlaylist(listOf("a", "b"), listOf("a", "c")))
        assertFalse(songsAreFromPlaylist(listOf("a", "b", "c"), listOf("a")))
        assertFalse(songsAreFromPlaylist(listOf("a"), emptyList()))
    }

    @Test
    fun anAlbumMatchNeedsEveryOneOfItsSongsFirst() {
        assertTrue(songsAreTheAlbums(listOf("b", "a"), listOf("a", "b")))
        assertTrue(songsAreTheAlbums(listOf("a", "b", "radio"), listOf("a", "b")))
        assertFalse(songsAreTheAlbums(listOf("a", "radio", "b"), listOf("a", "b")))
        assertFalse(songsAreTheAlbums(listOf("a"), listOf("a", "b")))
        assertFalse(songsAreTheAlbums(listOf("a"), emptyList()))
    }

    // --- Songs added to the playlist ---

    @Test
    fun onlySongsNewToThePlaylistAndTheQueueAreAppended() {
        assertEquals(listOf("d", "e"), songsToAppend(listOf("e0", "d", "b", "e", "d"), setOf("e0", "a", "b"), listOf("a", "b")))
        assertEquals(emptyList<String>(), songsToAppend(listOf("a", "b", "c"), setOf("a", "b"), listOf("c")))
    }

    @Test
    fun aSongTakenOutOfTheQueueStaysOutAfterAResync() {
        assertEquals(emptyList<String>(), songsToAppend(listOf("a", "b", "c"), setOf("a", "b", "c"), listOf("a", "c")))
    }

    @Test
    fun theFirstLookAppendsNothing() {
        assertEquals(emptyList<String>(), songsToAppend(listOf("a", "b"), null, emptyList()))
        assertEquals(setOf("a", "b"), seenAfter(listOf("a", "b"), null))
        assertNull(seenAfter(emptyList(), null))
    }

    @Test
    fun anEmptiedPlaylistForgetsNothingButARemovedSongIsForgotten() {
        assertEquals(setOf("a", "b"), seenAfter(emptyList(), setOf("a", "b")))
        val seen = seenAfter(listOf("a"), setOf("a", "b"))
        assertEquals(listOf("b"), songsToAppend(listOf("a", "b"), seen, listOf("a")))
    }

    @Test
    fun theUnloadedTailIsWhatFollowsTheLastSongTheQueueHas() {
        assertEquals(listOf("d", "e"), unloadedTail(listOf("a", "b", "c", "d", "e"), listOf("c", "a")))
        assertEquals(emptyList<String>(), unloadedTail(listOf("a", "b"), listOf("x")))
    }

    // --- Where the queue starts ---

    @Test
    fun playAndShuffleKeepTheSavedSongAndPosition() {
        val songs = listOf("c", "a", "b")
        assertEquals(LinkedStart(listOf(0, 1, 2), 1, 42_000L), planLinkedStart(songs, 1, 42_000L, null))
        // Shuffled: loaded in its saved play order, which playQueue() puts back with its shuffle.
        assertEquals(LinkedStart(listOf(0, 1, 2), 2, 5L), planLinkedStart(songs, 2, 5L, listOf(2, 0, 1)))
        assertEquals(2, planLinkedStart(songs, 9, 5L, null)!!.index)
        assertNull(planLinkedStart(emptyList(), 0, 0L, null))
    }

    @Test
    fun aTappedSongStartsFromItsBeginningInRealOrder() {
        val songs = listOf("c", "a", "b")
        assertEquals(LinkedStart(listOf(0, 1, 2), 2, 0L), planLinkedStart(songs, 0, 9L, null, tappedSongId = "b"))
        val start = planLinkedStart(songs, 0, 9L, listOf(2, 0, 1), tappedSongId = "b")!!
        assertEquals(listOf("a", "b", "c"), start.order.map { songs[it] })
        assertEquals(LinkedStart(listOf(1, 2, 0), 1, 0L, unshuffled = true), start)
        assertNull(planLinkedStart(songs, 0, 0L, null, tappedSongId = "x"))
    }

    @Test
    fun persistentShuffleKeepsAShuffledQueueShuffledOnATap() {
        val start = planLinkedStart(listOf("c", "a", "b"), 0, 9L, listOf(2, 0, 1), tappedSongId = "b", keepShuffle = true)
        assertEquals(LinkedStart(listOf(0, 1, 2), 2, 0L), start)
    }
}
