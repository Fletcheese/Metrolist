/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * FletchTunes (row 252): which of YouTube's "Played" marks can be believed. Older builds made
 * YouTube show podcast-feed episodes as played after half a minute, so a mark that was already
 * there when this device first looked says nothing ([Seen.OLD]). One that appears later does
 * ([Seen.NEW]): the video was watched to its end, or marked as played, in a YouTube app.
 *
 * A mark is only new with proof that it was not there before. Either the video was read as not
 * played earlier, or it was not in the list at all when that list was last read, and stands where only
 * something later can. "Never read" is no proof, so such a mark is old.
 *
 * Kept for each YouTube account on this device, and not in a backup: a phone set up from one starts
 * over, and so trusts nothing that happened before. What a new mark leads to is an [EpisodeMarks]
 * mark, which travels with the queues, so devices that started at different times agree.
 */
object YouTubeMarks {
    @Serializable
    enum class Seen { UNPLAYED, OLD, NEW }

    /**
     * @param at when it was read as this: the last time for [Seen.UNPLAYED], the first for the others.
     * @param after for [Seen.NEW], a time at which the mark was certainly not there yet.
     */
    @Serializable
    data class Reading(val seen: Seen, val at: Long, val after: Long = 0L)

    /** The ids a list had, in order, when it was last read. */
    @Serializable
    data class Listing(val ids: List<String>, val at: Long)

    /** A show's own YouTube upload that was watched to its end. */
    @Serializable
    data class Upload(val title: String, val showKey: String, val seconds: Int? = null)

    @Serializable
    data class Ledger(
        val readings: Map<String, Reading> = emptyMap(),
        val shows: Map<String, Listing> = emptyMap(),
        val history: Listing? = null,
        val uploads: Map<String, Upload> = emptyMap(),
    )

    /** One episode or video in an answer from YouTube. [show] is null if the row does not name it. */
    data class Row(val id: String, val percent: Int?, val show: String? = null)

    /** A watch history entry that is an upload of one of the shows. */
    data class HistoryRow(val id: String, val percent: Int?, val upload: Upload?)

    /** YouTube can take a while to show what it was told, so an answer sooner than this is not news. */
    const val SETTLES_MS = 60 * 60_000L

    private const val MAX_READINGS = 5_000
    private const val MAX_SHOWS = 200
    private const val MAX_UPLOADS = 200

    /** Fewer entries than this, and a history with none of them left may just have been cleared. */
    private const val MIN_HISTORY = 10

    private val lock = Any()
    private val writer by lazy { Executors.newSingleThreadExecutor { Thread(it, "YouTubeMarks").apply { isDaemon = true } } }
    private var file: JsonFile<Map<String, Ledger>>? = null

    @Volatile private var ledgers: Map<String, Ledger> = emptyMap()

    fun attach(path: File) {
        synchronized(lock) {
            val opened = JsonFile(path, MapSerializer(String.serializer(), Ledger.serializer()))
            file = opened
            ledgers = opened.read().orEmpty()
        }
    }

    fun ledger(account: String): Ledger = ledgers[account] ?: Ledger()

    fun reading(account: String, id: String): Reading? = ledgers[account]?.readings?.get(id)

    /**
     * An answer with podcast episodes in it, each show's newest first. [signedIn] is what the answer
     * says of itself; signed out, YouTube gives every episode as 0%. [playing] is the episode
     * playing here, which is left for the next answer. False if the answer proves nothing.
     */
    fun observeEpisodes(
        account: String,
        rows: List<Row>,
        signedIn: Boolean?,
        playing: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Boolean =
        synchronized(lock) {
            val ledger = ledger(account)
            if (!believable(ledger, rows.map { it.id to it.percent }, signedIn)) return false
            val readings = HashMap(ledger.readings)
            val shows = LinkedHashMap(ledger.shows)
            rows.filter { it.show == null }.forEach { readings.read(it.id, it.percent, null, playing, now) }
            rows.filter { it.show != null }.groupBy { it.show!! }.forEach { (show, listed) ->
                val last = ledger.shows[show]
                // Came out since the list was last read: above everything that was in it then.
                val firstKnown = last?.let { l -> listed.indexOfFirst { it.id in l.ids } } ?: -1
                listed.forEachIndexed { i, row -> readings.read(row.id, row.percent, last?.at.takeIf { i < firstKnown }, playing, now) }
                shows.remove(show)
                shows[show] = Listing(listed.map { it.id }.distinct(), now)
            }
            save(account, ledger.copy(readings = readings, shows = shows.entries.toList().takeLast(MAX_SHOWS).associate { it.toPair() }))
            true
        }

    /**
     * The newest part of the account's YouTube watch history, without gaps, last watched first.
     * [rows] has every entry, since what was not there last time is known from the ones that were.
     */
    fun observeHistory(
        account: String,
        rows: List<HistoryRow>,
        signedIn: Boolean?,
        now: Long = System.currentTimeMillis(),
    ): Boolean =
        synchronized(lock) {
            val ledger = ledger(account)
            if (rows.isEmpty() || !believable(ledger, rows.map { it.id to it.percent }, signedIn)) return false
            val entries = rows.distinctBy { it.id }
            val last = ledger.history
            val before = last?.ids.orEmpty().toHashSet()
            val lastKnown = entries.indexOfLast { it.id in before }
            val readings = HashMap(ledger.readings)
            val uploads = LinkedHashMap(ledger.uploads)
            entries.forEachIndexed { i, row ->
                val upload = row.upload ?: return@forEachIndexed
                // Not there last time, and above something that was: watched since.
                val watchedSince = row.id !in before && if (lastKnown >= 0) i < lastKnown else before.size >= MIN_HISTORY
                readings.read(row.id, row.percent, last?.at.takeIf { watchedSince }, null, now)
                if (readings[row.id]?.seen == Seen.NEW) uploads[row.id] = upload else uploads.remove(row.id)
            }
            save(
                account,
                ledger.copy(
                    readings = readings,
                    history = Listing(entries.map { it.id }, now),
                    uploads = uploads.entries.toList().takeLast(MAX_UPLOADS).associate { it.toPair() },
                ),
            )
            true
        }

    /** FletchTunes itself reports [videoId] as watched, so a mark on it now is not news. */
    fun told(
        account: String,
        videoId: String,
        now: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val ledger = ledger(account)
            val before = ledger.readings[videoId]
            if (before != null && before.seen != Seen.UNPLAYED && now - before.at < SETTLES_MS / 6) return
            save(account, ledger.copy(readings = ledger.readings + (videoId to Reading(Seen.OLD, now)), uploads = ledger.uploads - videoId))
        }
    }

    /**
     * Whether the new mark [reading] makes an episode with the mark [mark] played. Being listened to
     * again ([EpisodeMarks.State.KEPT]) stands unless the mark certainly appeared after that began;
     * an Undo stands against a mark already seen when it was done.
     */
    fun counts(
        reading: Reading?,
        mark: EpisodeMarks.Mark?,
    ): Boolean =
        reading?.seen == Seen.NEW &&
            when (mark?.state) {
                null -> true
                EpisodeMarks.State.FINISHED -> false
                EpisodeMarks.State.KEPT -> reading.after >= mark.at
                EpisodeMarks.State.OPEN -> reading.at > mark.at
            }

    /** An answer read as signed out, or in which everything known as played is suddenly at 0, is no evidence. */
    private fun believable(
        ledger: Ledger,
        rows: List<Pair<String, Int?>>,
        signedIn: Boolean?,
    ): Boolean {
        if (signedIn == false) return false
        if (rows.any { (_, percent) -> (percent ?: 0) > 0 }) return true
        if (signedIn == null) return false
        return rows.count { (id, percent) -> percent != null && ledger.readings[id]?.seen.let { it == Seen.OLD || it == Seen.NEW } } < 2
    }

    /** [appearedAfter]: when the list was last read, if the row was certainly not in it then. */
    private fun MutableMap<String, Reading>.read(
        id: String,
        percent: Int?,
        appearedAfter: Long?,
        playing: String?,
        now: Long,
    ) {
        if (percent == null || id == playing) return
        val before = this[id]
        this[id] =
            if (EpisodeProgress.isPlayed(percent)) {
                when {
                    before == null -> if (appearedAfter != null) Reading(Seen.NEW, now, appearedAfter) else Reading(Seen.OLD, now)
                    before.seen == Seen.UNPLAYED -> Reading(Seen.NEW, now, before.at)
                    else -> before
                }
            } else if (before == null || before.seen == Seen.UNPLAYED || now - before.at >= SETTLES_MS) {
                Reading(Seen.UNPLAYED, now)
            } else {
                before
            }
    }

    private fun save(
        account: String,
        next: Ledger,
    ) {
        val kept =
            if (next.readings.size <= MAX_READINGS) {
                next
            } else {
                next.copy(readings = next.readings.entries.sortedByDescending { it.value.at }.take(MAX_READINGS).associate { it.toPair() })
            }
        ledgers = ledgers + (account to kept)
        val all = ledgers
        val target = file ?: return
        writer.execute { target.write(all) }
    }

    /** Tests: waits for the file to be written. */
    internal fun awaitWrites() {
        writer.submit {}.get(5, TimeUnit.SECONDS)
    }

    /** Tests: forgets everything, and the file. */
    internal fun reset() {
        synchronized(lock) {
            file = null
            ledgers = emptyMap()
        }
    }
}
