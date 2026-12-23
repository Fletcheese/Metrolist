/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * FletchTunes (row 252): which of YouTube's "Played" marks can be believed. Older builds made
 * YouTube show podcast-feed episodes as played after half a minute, so a mark that was already
 * there when this device first looked says nothing ([Seen.OLD]). One that appears later does
 * ([Seen.NEW]): the video was watched to its end, or marked as played, in a YouTube app.
 *
 * YouTube's lists do not agree with each other: New Episodes can give an episode as not played while
 * the show's page has it at 100%. So what one list says is only ever compared with what the same
 * list said before ([Answer]), and a mark is new only if all of this holds:
 *  - A show's page, or the watch history, itself had it as not played, or did not have it at all and
 *    now has it where only something later can stand. "Never read" is no proof, however late the
 *    first look is. New Episodes proves nothing, it can only speak against.
 *  - That list had been saying so for [SETTLES_MS] when the mark appeared, and the mark is in an
 *    answer at least that long after the last one without it.
 *  - No other list had the mark before that (then it is an old one), and none still gives the episode
 *    as not played, counting what it said in the [SETTLES_MS] before the mark appeared.
 * In doubt a mark does not count: a watch that is missed can be marked by hand, a false one loses a place.
 *
 * Kept for each YouTube account on this device, and not in a backup: a phone set up from one starts
 * over, and so trusts nothing that happened before. What a new mark leads to is an [EpisodeMarks]
 * mark, which travels with the queues, so devices that started at different times agree.
 */
object YouTubeMarks {
    /** Goes up when the rules get stricter: what was concluded under older ones is not used. */
    const val RULES = 2

    @Serializable
    enum class Seen { UNPLAYED, OLD, NEW }

    /** Where an answer came from. */
    @Serializable
    enum class Source(
        val label: String,
        /** Whether a change in it proves a watch. */
        val proves: Boolean,
    ) {
        SHOW_PAGE("show page", true),
        NEW_EPISODES("New Episodes", false),
        HISTORY("watch history", true),

        /** FletchTunes' own report to YouTube ([told]). */
        APP("told by FletchTunes", false),
    }

    /**
     * What one source says of an episode or video.
     * @param since when it was first read as this (played, or not played), without a break.
     * @param at when it was last read.
     * @param after for a played one, when the same source last had it as not played; 0 without proof of that.
     */
    @Serializable
    data class Answer(val percent: Int, val since: Long, val at: Long, val after: Long = 0L) {
        val played get() = EpisodeProgress.isPlayed(percent)
    }

    /**
     * What all the answers come to.
     * @param at when it was read as this: the last time for [Seen.UNPLAYED], the first for the others.
     * @param after for [Seen.NEW], a time at which the mark was certainly not there yet.
     */
    @Serializable
    data class Reading(val seen: Seen, val at: Long, val after: Long = 0L)

    /** The ids a list had, in order, when it was last read, and when it was first read. */
    @Serializable
    data class Listing(val ids: List<String>, val at: Long, val since: Long = at)

    /** A show's own YouTube upload that was watched to its end. */
    @Serializable
    data class Upload(val title: String, val showKey: String, val seconds: Int? = null)

    @Serializable
    data class Ledger(
        val readings: Map<String, Reading> = emptyMap(),
        /** The shows' pages. */
        val shows: Map<String, Listing> = emptyMap(),
        val history: Listing? = null,
        val uploads: Map<String, Upload> = emptyMap(),
        val answers: Map<String, Map<Source, Answer>> = emptyMap(),
        /** The [RULES] it was kept under. A file from before there were any does not say. */
        val rules: Int = 1,
    )

    /** One episode or video in an answer from YouTube. [show] is null if the row does not name it. */
    data class Row(val id: String, val percent: Int?, val show: String? = null)

    /** A watch history entry that is an upload of one of the shows. */
    data class HistoryRow(val id: String, val percent: Int?, val upload: Upload?)

    /** YouTube can take a while to show what it was told, so an answer sooner than this is not news. */
    const val SETTLES_MS = 60 * 60_000L

    private const val TAG = "YouTubeWatched"
    private const val MAX_READINGS = 5_000
    private const val MAX_SHOWS = 200
    private const val MAX_UPLOADS = 200

    /** Fewer entries than this, and a history with none of them left may just have been cleared. */
    private const val MIN_HISTORY = 10

    private val lock = Any()
    private val writer by lazy { Executors.newSingleThreadExecutor { Thread(it, "YouTubeMarks").apply { isDaemon = true } } }
    private var file: JsonFile<Map<String, Ledger>>? = null

    @Volatile private var ledgers: Map<String, Ledger> = emptyMap()

    /** The new marks an older build had noted, dropped by [attach]. */
    @Volatile var dropped: Set<String> = emptySet()
        private set

    /**
     * Loads what is kept in [path]. Notes made under older [RULES] do not say which list said what,
     * so none of them can be used: that account starts over, and every mark there now is old.
     */
    fun attach(path: File) {
        synchronized(lock) {
            val opened = JsonFile(path, MapSerializer(String.serializer(), Ledger.serializer()))
            file = opened
            val (current, older) = opened.read().orEmpty().entries.partition { it.value.rules >= RULES }
            ledgers = current.associate { it.toPair() }
            dropped = older.flatMap { (_, ledger) -> ledger.readings.filterValues { it.seen == Seen.NEW }.keys }.toSet()
            if (older.isNotEmpty()) write()
        }
    }

    fun ledger(account: String): Ledger = ledgers[account] ?: Ledger(rules = RULES)

    fun reading(account: String, id: String): Reading? = ledgers[account]?.readings?.get(id)

    /** Which source says what of [id], for the log. */
    fun describe(account: String, id: String): String = describe(ledger(account).answers[id])

    /** The ids that one source has as played and another as not played. */
    fun disputed(account: String): List<String> = ledger(account).answers.filterValues { disputed(it) }.keys.toList()

    /**
     * An answer of [source] with podcast episodes in it, each show's newest first. [signedIn] is what
     * the answer says of itself; signed out, YouTube gives every episode as 0%. [playing] is the
     * episode playing here, which is left for the next answer. False if the answer proves nothing.
     */
    fun observeEpisodes(
        account: String,
        source: Source,
        rows: List<Row>,
        signedIn: Boolean?,
        playing: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Boolean =
        synchronized(lock) {
            val ledger = ledger(account)
            if (!believable(ledger, source, rows.map { it.id to it.percent }, signedIn)) return false
            val answers = HashMap(ledger.answers)
            val shows = LinkedHashMap(ledger.shows)
            val percents = rows.groupBy({ it.id }, { it.percent })
            val absent = HashMap<String, Listing>()
            if (source == Source.SHOW_PAGE) {
                rows.filter { it.show != null }.groupBy { it.show!! }.forEach { (show, listed) ->
                    val last = ledger.shows[show]
                    // Came out since the page was last read: above everything that was in it then.
                    val firstKnown = last?.let { l -> listed.indexOfFirst { it.id in l.ids } } ?: -1
                    if (last != null) listed.take(firstKnown.coerceAtLeast(0)).forEach { absent[it.id] = last }
                    shows.remove(show)
                    shows[show] = Listing(listed.map { it.id }.distinct(), now, since = last?.since ?: now)
                }
            }
            percents.forEach { (id, given) -> if (id != playing) answers.read(id, source, given, absent[id], now) }
            if (source == Source.NEW_EPISODES && rows.isNotEmpty()) {
                // Episodes leave it, some of them because they were played: it no longer speaks against those.
                ledger.answers.forEach { (id, said) ->
                    if (id !in percents && said[source]?.played == false) answers[id] = said - source
                }
            }
            save(account, ledger.copy(answers = answers, shows = shows.entries.toList().takeLast(MAX_SHOWS).associate { it.toPair() }), now)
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
            if (rows.isEmpty() || !believable(ledger, Source.HISTORY, rows.map { it.id to it.percent }, signedIn)) return false
            val entries = rows.distinctBy { it.id }
            val percents = rows.groupBy({ it.id }, { it.percent })
            val last = ledger.history
            val before = last?.ids.orEmpty().toHashSet()
            val lastKnown = entries.indexOfLast { it.id in before }
            val answers = HashMap(ledger.answers)
            entries.forEachIndexed { i, row ->
                if (row.upload == null) return@forEachIndexed
                // Not there last time, and above something that was: watched since.
                val watchedSince = row.id !in before && if (lastKnown >= 0) i < lastKnown else before.size >= MIN_HISTORY
                answers.read(row.id, Source.HISTORY, percents.getValue(row.id), last.takeIf { watchedSince }, now)
            }
            val uploads = LinkedHashMap(ledger.uploads)
            entries.forEach { row ->
                val upload = row.upload ?: return@forEach
                if (verdict(answers[row.id], now)?.seen == Seen.NEW) uploads[row.id] = upload else uploads.remove(row.id)
            }
            save(
                account,
                ledger.copy(
                    answers = answers,
                    history = Listing(entries.map { it.id }, now, since = last?.since ?: now),
                    uploads = uploads.entries.toList().takeLast(MAX_UPLOADS).associate { it.toPair() },
                ),
                now,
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
            val before = ledger.answers[videoId]?.get(Source.APP)
            if (before != null && now - before.since < SETTLES_MS / 6) return
            val told = mapOf(Source.APP to Answer(EpisodeProgress.PLAYED_PERCENT, now, now))
            save(account, ledger.copy(answers = ledger.answers + (videoId to told), uploads = ledger.uploads - videoId), now)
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

    /** An answer read as signed out, or in which everything the same source had as played is suddenly at 0, is no evidence. */
    private fun believable(
        ledger: Ledger,
        source: Source,
        rows: List<Pair<String, Int?>>,
        signedIn: Boolean?,
    ): Boolean {
        if (signedIn == false) return false
        if (rows.any { (_, percent) -> (percent ?: 0) > 0 }) return true
        if (signedIn == null) return false
        return rows.count { (id, percent) -> percent != null && ledger.answers[id]?.get(source)?.played == true } < 2
    }

    /**
     * Takes in what [source] gives for [id]: usually one percentage, more if the answer has it twice.
     * [absentFrom]: the last reading of that list, if the id was certainly not in it then.
     */
    private fun MutableMap<String, Map<Source, Answer>>.read(
        id: String,
        source: Source,
        given: List<Int?>,
        absentFrom: Listing?,
        now: Long,
    ) {
        val percent = given.filterNotNull().maxOrNull() ?: return
        val split = EpisodeProgress.isPlayed(percent) && given.any { it != null && !EpisodeProgress.isPlayed(it) }
        var said = this[id].orEmpty()
        val told = said[Source.APP]
        if (told != null && !EpisodeProgress.isPlayed(percent)) {
            // YouTube has not caught up with what it was told; part-way later on, it was started again.
            if (now - told.since < SETTLES_MS) return
            if (percent > 0) said = said - Source.APP
        }
        val before = said[source] ?: absentFrom?.let { Answer(0, since = it.since, at = it.at) }
        val answer =
            if (EpisodeProgress.isPlayed(percent)) {
                when {
                    // It contradicts itself, or it had said "not played" too shortly for that to mean anything.
                    split || before == null -> Answer(percent, before?.takeIf { it.played }?.since ?: now, now)
                    before.played -> before.copy(at = now)
                    now - before.since < SETTLES_MS -> Answer(percent, now, now)
                    else -> Answer(percent, now, now, after = before.at)
                }
            } else {
                when {
                    before == null -> Answer(percent, now, now)
                    !before.played -> Answer(percent, before.since, now)
                    // An old mark only goes when the episode was started again, not on a 0%.
                    before.after == 0L && (percent == 0 || now - before.since < SETTLES_MS) -> before
                    else -> Answer(percent, now, now)
                }
            }
        this[id] = said + (source to answer)
    }

    /** What the answers come to at [now]; null without any. */
    private fun verdict(
        said: Map<Source, Answer>?,
        now: Long,
    ): Reading? {
        if (said.isNullOrEmpty()) return null
        val new =
            said.entries
                .filter { (source, answer) -> source.proves && answer.played && answer.after > 0 && now - answer.after >= SETTLES_MS }
                .filter { (source, proof) ->
                    said.none { (other, answer) ->
                        when {
                            other == source -> false
                            other == Source.APP -> true
                            answer.played -> answer.after == 0L && answer.since <= proof.after
                            else -> answer.at >= proof.since - SETTLES_MS
                        }
                    }
                }.maxByOrNull { it.value.after }
                ?.value
        if (new != null) return Reading(Seen.NEW, new.since, new.after)
        val old = said.values.filter { it.played && it.after == 0L }
        if (old.isNotEmpty()) return Reading(Seen.OLD, old.minOf { it.since })
        if (said.keys.none { it.proves } && said.values.all { it.played }) return Reading(Seen.OLD, said.values.minOf { it.since })
        // Not played, or a mark that has yet to prove itself.
        return Reading(Seen.UNPLAYED, said.values.maxOf { if (it.played) it.after else it.at })
    }

    private fun disputed(said: Map<Source, Answer>): Boolean =
        (said - Source.APP).values.let { answers -> answers.any { it.played } && answers.any { !it.played } }

    private fun describe(said: Map<Source, Answer>?): String {
        if (said.isNullOrEmpty()) return "nothing read"
        val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)

        fun time(at: Long) = format.format(Date(at))
        return said.entries.joinToString("; ") { (source, answer) ->
            "${source.label} ${answer.percent}% at ${time(answer.at)}, " +
                (if (answer.played) "played" else "not played") + " since ${time(answer.since)}" +
                if (!answer.played) "" else if (answer.after > 0) ", not played there at ${time(answer.after)}" else ", no proof it was not before"
        }
    }

    private fun save(
        account: String,
        next: Ledger,
        now: Long,
    ) {
        val before = ledger(account)
        val readings = HashMap(before.readings)
        next.answers.forEach { (id, said) ->
            val was = before.answers[id]
            if (said == was) return@forEach
            val seen = verdict(said, now)
            if (seen == null) readings.remove(id) else readings[id] = seen
            val from = before.readings[id]?.seen
            when {
                from != seen?.seen && (from == Seen.NEW || seen?.seen == Seen.NEW) ->
                    Timber.tag(TAG).i("YouTube's mark on $id: ${from ?: "not read"} -> ${seen?.seen}. ${describe(said)}")
                disputed(said) && (was == null || !disputed(was)) ->
                    Timber.tag(TAG).i("YouTube disagrees with itself about $id, which counts as ${seen?.seen}. ${describe(said)}")
            }
        }
        val kept =
            if (readings.size <= MAX_READINGS) readings else readings.entries.sortedByDescending { it.value.at }.take(MAX_READINGS).associate { it.toPair() }
        ledgers = ledgers + (account to next.copy(readings = kept, answers = next.answers.filterKeys { it in kept }, rules = RULES))
        write()
    }

    private fun write() {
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
            dropped = emptySet()
        }
    }
}
