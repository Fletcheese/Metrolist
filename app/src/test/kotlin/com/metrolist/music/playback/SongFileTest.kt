/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/** One song, one file. The songs, files and addresses are made up: each file repeats one byte. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SongFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var playerCache: Cache
    private lateinit var downloadCache: Cache
    private lateinit var files: SongFiles

    private val net =
        mapOf(
            ONE_URL to ByteArray(2_000) { 1 },
            "$ONE_URL/again" to ByteArray(2_000) { 1 },
            TWO_URL to ByteArray(3_000) { 2 },
        )
    private val asked = mutableListOf<Pair<String, Long>>()
    private var tellsLength = true

    /** What a lookup gives. Null: no network. */
    private var address: Pair<String, FileId>? = null
    private var completed = false

    private val one = FileId.offered(1, "audio/made-up; codecs=\"one\"", 2_000, ONE_URL)
    private val two = FileId.offered(2, "audio/other", 3_000, TWO_URL)
    private val publisher = FileId.offered(null, "audio/made-up", 2_500, TWO_URL, publisher = true)

    private inner class Net : BaseDataSource(true) {
        private var bytes = ByteArray(0)
        private var at = 0
        private var opened: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            bytes = net[dataSpec.uri.toString()] ?: throw IOException("no such address")
            asked += dataSpec.uri.toString() to dataSpec.position
            if (dataSpec.position > bytes.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            at = dataSpec.position.toInt()
            opened = dataSpec.uri
            transferStarted(dataSpec)
            return if (tellsLength) (bytes.size - at).toLong() else C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (at >= bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - at)
            bytes.copyInto(buffer, offset, at, at + count)
            at += count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = opened

        override fun close() {
            if (opened != null) {
                opened = null
                transferEnded()
            }
        }
    }

    @Before
    fun setUp() {
        val database = StandaloneDatabaseProvider(RuntimeEnvironment.getApplication())
        playerCache = SimpleCache(folder.newFolder("player"), NoOpCacheEvictor(), database)
        downloadCache = SimpleCache(folder.newFolder("download"), NoOpCacheEvictor(), database)
        files = SongFiles(playerCache, downloadCache)
    }

    @After
    fun tearDown() {
        playerCache.release()
        downloadCache.release()
    }

    private fun into(cache: Cache) = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory { Net() }

    /** In the order of the player: downloaded, cached, address. */
    private fun source(): DataSource {
        val stream = into(playerCache)
        val downloads =
            CacheDataSource
                .Factory()
                .setCache(downloadCache)
                .setUpstreamDataSourceFactory(stream)
                .setCacheWriteDataSinkFactory(null)
        return OneFileDataSource(downloads.createDataSource(), stream.createDataSource()) { spec, opened ->
            when {
                files.readDownload(SONG, spec.position, null, opened, completed) -> {
                    Source(spec, downloads = true)
                }

                files.readCached(SONG, spec.position, null, opened) -> {
                    Source(spec)
                }

                else -> {
                    val (url, file) = address ?: throw IOException("no network")
                    files.useAddress(SONG, spec.position, file, opened)
                    Source(spec.withUri(Uri.parse(url)), downloads = files.downloadFits(SONG, file))
                }
            }
        }
    }

    private fun DataSource.part(from: Int, length: Int, url: String = SONG): List<Byte> {
        open(DataSpec.Builder().setUri(url).setKey(SONG).setPosition(from.toLong()).build())
        return try {
            DataSourceUtil.readExactly(this, length).toList()
        } finally {
            close()
        }
    }

    private fun bytes(value: Int, count: Int) = List(count) { value.toByte() }

    private fun assertChanged(read: () -> Unit) {
        assertEquals(SONG, assertThrows(FileChangedException::class.java) { read() }.key)
    }

    @Test
    fun `the cached start of one file is not continued with another`() {
        address = ONE_URL to one
        source().part(0, 500)
        address = TWO_URL to two
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
        assertEquals(two, files.cached(SONG))
    }

    @Test
    fun `another file part-way is an error, and opening again plays the new file`() {
        address = ONE_URL to one
        val playing = source()
        playing.part(0, 500)
        address = TWO_URL to two
        assertChanged { playing.part(500, 100) }
        assertEquals("nothing is dropped part-way", 500L, playerCache.getCachedBytes(SONG, 0, 500))
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
    }

    @Test
    fun `even the start is an error once this source has read another file`() {
        address = ONE_URL to one
        val playing = source()
        playing.part(0, 500)
        address = TWO_URL to two
        assertChanged { playing.part(0, 100) }
        assertEquals(one, files.cached(SONG))
    }

    @Test
    fun `a new address of the same file goes on where the cache ends`() {
        address = ONE_URL to one
        val playing = source()
        playing.part(0, 500)
        asked.clear()
        address = "$ONE_URL/again" to FileId.offered(1, "audio/made-up", 2_000, "$ONE_URL/again")
        assertEquals(bytes(1, 1_500), playing.part(500, 1_500))
        assertEquals(bytes(1, 2_000), source().part(0, 2_000))
        assertTrue(asked.none { it.second < 500 })
    }

    @Test
    fun `two players of one song each keep to their own file`() {
        address = ONE_URL to one
        val first = source()
        first.part(0, 500)
        address = TWO_URL to two
        val second = source()
        second.part(0, 500)
        assertChanged { first.part(500, 100) }
        assertEquals(bytes(2, 2_500), second.part(500, 2_500))
    }

    @Test
    fun `a download that completes while the song plays is not mixed in`() {
        address = ONE_URL to one
        val playing = source()
        playing.part(0, 500)
        into(downloadCache).createDataSource().part(0, 3_000, TWO_URL)
        completed = true
        assertEquals(bytes(1, 1_500), playing.part(500, 1_500))
        assertEquals("the download is whole", 3_000L, downloadCache.getCachedBytes(SONG, 0, 3_000))
        address = null
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
    }

    @Test
    fun `part of a download is used for the same file only`() {
        into(downloadCache).createDataSource().part(0, 1_000, TWO_URL)
        address = ONE_URL to one
        assertEquals(bytes(1, 2_000), source().part(0, 2_000))
        asked.clear()
        address = TWO_URL to two
        playerCache.removeResource(SONG)
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
        assertTrue(asked.none { it.second < 1_000 })
        assertEquals(1_000L, downloadCache.getCachedBytes(SONG, 0, 1_000))
    }

    @Test
    fun `the start of a file of unknown length is not taken for all of it`() {
        tellsLength = false
        address = TWO_URL to publisher
        source().part(0, 1_000)
        assertFalse(files.readCached(SONG, 0, null, OpenedFile()))
        asked.clear()
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
        assertEquals("the same address is the same file", listOf(TWO_URL to 1_000L), asked)
    }

    @Test
    fun `a complete publisher episode plays without a network`() {
        address = TWO_URL to publisher
        source().part(0, 3_000)
        address = null
        val offline = source()
        assertEquals(bytes(2, 3_000), offline.part(0, 3_000))
        assertEquals(bytes(2, 1_000), offline.part(2_000, 1_000))
    }

    @Test
    fun `bytes cached before files were noted are kept when complete`() {
        into(playerCache).createDataSource().part(0, 2_000, ONE_URL)
        assertNull(files.cached(SONG))
        assertEquals(bytes(1, 2_000), source().part(0, 2_000))
        assertEquals(2_000L, files.cached(SONG)?.length)
    }

    @Test
    fun `the start of a song cached before files were noted is dropped`() {
        into(playerCache).createDataSource().part(0, 500, ONE_URL)
        address = TWO_URL to two
        assertEquals(bytes(2, 3_000), source().part(0, 3_000))
    }

    @Test
    fun `files are compared by length and format, or by address when the length is unknown`() {
        assertTrue(one.sameAs(one.copy(itag = null, type = null)))
        assertFalse(one.sameAs(one.copy(itag = 9)))
        assertFalse(one.sameAs(two))
        assertTrue(publisher.sameAs(publisher.copy()))
        assertFalse(publisher.sameAs(FileId.offered(null, "audio/made-up", null, ONE_URL)))
        assertFalse(publisher.sameAs(two))
        listOf(one, two, publisher).forEach { assertEquals(it, FileId.fromText(it.toText())) }
        assertFalse("example" in publisher.toText())
    }

    @Test
    fun `an error of the next song is told apart from one of the song playing`() {
        val error = fileChangeIn(IllegalStateException(IOException(FileChangedException("song2"))))
        assertEquals("song2", error?.key)
        assertFalse(isOfSong("song2", SONG, null))
        assertTrue(isOfSong(SONG, SONG, null))
        assertTrue(isOfSong("upload1", SONG, "upload1"))
        assertNull(fileChangeIn(IOException("made up")))
    }

    @Test
    fun `a song is opened again a few times only, each song counted apart`() {
        val tries = Tries(2)
        assertEquals(listOf(true, true, false), List(3) { tries.again(SONG) })
        assertTrue(tries.again("song2"))
        tries.reset(SONG)
        assertTrue(tries.again(SONG))
    }

    private companion object {
        const val SONG = "song1"
        const val ONE_URL = "https://example.com/one"
        const val TWO_URL = "https://example.com/two"
    }
}
