/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import com.metrolist.music.db.entities.FormatEntity
import timber.log.Timber
import java.io.IOException
import java.security.MessageDigest

/*
 * FletchTunes: one song, one file. YouTube has a song in several files (Opus on Wi-Fi, AAC on mobile),
 * but the caches know it by the song's id only. The start of one file followed by the rest of another
 * is noise to the player: it goes silent, or asks for a byte that the file does not have. So the
 * player cache notes which file its bytes are from, and what the player reads for a song stays one file.
 */

/**
 * One file of a song. A null [itag] or [type] is not known. [address] is only there when the length is
 * unknown: a digest of the address, since the same address then is all that tells the same file.
 */
internal data class FileId(
    val itag: Int?,
    val type: String?,
    val length: Long?,
    val address: String? = null,
) {
    fun sameAs(other: FileId): Boolean =
        if (length != null && other.length != null) {
            length == other.length && agree(itag, other.itag) && agree(type, other.type)
        } else {
            address != null && address == other.address
        }

    private fun agree(one: Any?, other: Any?) = one == null || other == null || one == other

    fun toText(): String = listOf(itag, type, length, address).joinToString("|") { it?.toString().orEmpty() }

    companion object {
        /** [publisher]: the podcast's own file. Ads are put into it, so a length told beforehand is not its length. */
        fun offered(itag: Int?, mimeType: String?, contentLength: Long?, url: String, publisher: Boolean = false): FileId {
            val length = contentLength?.takeIf { it > 0 && !publisher }
            return FileId(itag, mimeType?.substringBefore(';'), length, if (length == null) digest(url) else null)
        }

        fun fromText(text: String?): FileId? {
            val parts = text?.split('|')?.takeIf { it.size == 4 } ?: return null
            return FileId(parts[0].toIntOrNull(), parts[1].ifEmpty { null }, parts[2].toLongOrNull(), parts[3].ifEmpty { null })
        }

        private fun digest(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

/**
 * The song kept under [key] would go on in another file. The player has to open it anew: it still has
 * the index of the old one. The reason given is one that Media3 does not try again by itself, as that
 * would read the new file with the old index.
 */
internal class FileChangedException(val key: String) :
    DataSourceException("Another file of the song", PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)

internal fun fileChangeIn(error: Throwable?): FileChangedException? =
    generateSequence(error) { it.cause }.take(5).filterIsInstance<FileChangedException>().firstOrNull()

/**
 * Whether what is kept under [key] is the song [mediaId], or the upload that plays in its place. The
 * player gives an error to the song that plays, also when it was loading the next one.
 */
internal fun isOfSong(key: String, mediaId: String, uploadKey: String?): Boolean = key == mediaId || key == uploadKey

/**
 * What one [OneFileDataSource] has read so far. Media3 makes a data source for each song it loads, so
 * a second player or a second copy of the song in the queue has its own.
 */
internal class OpenedFile {
    private var key: String? = null

    var file: FileId? = null
        private set

    /** Nothing read yet, or this same file. */
    fun allows(key: String, file: FileId): Boolean = this.file?.let { it.sameAs(file) && this.key == key } ?: true

    fun remember(key: String, file: FileId) {
        if (this.file != null) return
        this.key = key
        this.file = file
    }
}

/** Where to read from. [downloads]: also use what is downloaded. */
internal data class Source(val spec: DataSpec, val downloads: Boolean = false)

/** Asks [resolve] where the audio is each time a part of the song is opened. */
internal class OneFileDataSource(
    private val withDownloads: DataSource,
    private val withoutDownloads: DataSource,
    private val resolve: (DataSpec, OpenedFile) -> Source,
) : DataSource {
    private val opened = OpenedFile()
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        withDownloads.addTransferListener(transferListener)
        withoutDownloads.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = resolve(dataSpec, opened)
        return (if (source.downloads) withDownloads else withoutDownloads).also { current = it }.open(source.spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(current).read(buffer, offset, length)

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()

    override fun close() {
        val open = current
        current = null
        open?.close()
    }
}

/** Which file is in [playerCache] under a key, and which one was downloaded. Downloads are only read. */
internal class SongFiles(
    private val playerCache: Cache,
    private val downloadCache: Cache,
) {
    /** The file that the cached bytes are from. Null for bytes cached before this was noted. */
    fun cached(key: String): FileId? = FileId.fromText(playerCache.getContentMetadata(key).get(MARK, ""))

    fun cachedLength(key: String): Long? = playerCache.lengthOf(key)

    /**
     * True if the song is in the player cache from [position] to its end, and may be read from there.
     * [stored]: the format last stored for the song, which may be another file's.
     */
    fun readCached(key: String, position: Long, stored: FormatEntity?, opened: OpenedFile): Boolean {
        val mark = cached(key)
        val length = mark?.length ?: playerCache.lengthOf(key) ?: stored?.contentLength?.takeIf { mark == null && it > 0 } ?: return false
        if (!playerCache.isCached(key, position, (length - position).coerceAtLeast(1))) return false
        val file = mark ?: known(stored, length)
        if (!opened.allows(key, file)) return false
        if (mark == null) note(key, ContentMetadataMutations(), file)
        opened.remember(key, file)
        return true
    }

    /** The same for a download. [completed]: it is, for one whose length was never told. */
    fun readDownload(key: String, position: Long, stored: FormatEntity?, opened: OpenedFile, completed: Boolean): Boolean {
        val length = downloadCache.lengthOf(key) ?: stored?.contentLength?.takeIf { it > 0 }
        val file =
            if (length != null) {
                if (!downloadCache.isCached(key, position, (length - position).coerceAtLeast(1))) return false
                known(stored, length)
            } else {
                if (!completed) return false
                FileId(null, null, null, DOWNLOAD)
            }
        if (!opened.allows(key, file)) return false
        opened.remember(key, file)
        return true
    }

    /**
     * Before reading from [offered]'s address: makes sure that what is cached is from the same file.
     * At the start of a song, bytes of another file are dropped. Further on it throws instead, and the
     * song is opened again from the start of its file.
     */
    fun useAddress(key: String, position: Long, offered: FileId, opened: OpenedFile) {
        if (!opened.allows(key, offered)) throw FileChangedException(key)
        if (cached(key)?.sameAs(offered) != true) {
            if (position > 0 && playerCache.getCachedSpans(key).isNotEmpty()) throw FileChangedException(key)
            playerCache.removeResource(key)
            // The cache keeps the old file's length if someone is still reading it.
            note(key, ContentMetadataMutations().remove(ContentMetadata.KEY_CONTENT_LENGTH), offered)
        }
        opened.remember(key, offered)
    }

    /** Whether a part that is already downloaded is from [file]. If not, the song is played around it. */
    fun downloadFits(key: String, file: FileId): Boolean =
        downloadCache.lengthOf(key)?.let { FileId(null, null, it).sameAs(file) } ?: false

    private fun note(key: String, change: ContentMetadataMutations, file: FileId) {
        try {
            playerCache.applyContentMetadataMutations(key, change.set(MARK, file.toText()))
        } catch (e: IOException) {
            Timber.tag("SongFiles").w("Could not note the cached file type=${e::class.simpleName}")
        }
    }

    private fun known(stored: FormatEntity?, length: Long): FileId =
        stored?.takeIf { it.contentLength == length }.let { FileId(it?.itag, it?.mimeType, length) }

    private fun Cache.lengthOf(key: String): Long? = ContentMetadata.getContentLength(getContentMetadata(key)).takeIf { it > 0 }

    private companion object {
        const val MARK = ContentMetadata.KEY_CUSTOM_PREFIX + "file"
        const val DOWNLOAD = "download"
    }
}

/** Counts tries for each key, up to [limit]. Main thread. */
internal class Tries(private val limit: Int) {
    private val made = HashMap<String, Int>()

    /** Counts one more. False if [limit] were made already. */
    fun again(key: String): Boolean {
        val before = made[key] ?: 0
        if (before >= limit) return false
        made[key] = before + 1
        return true
    }

    fun reset(key: String) {
        made.remove(key)
    }

    fun clear() = made.clear()
}
