/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Follows each request to play something from when it reaches the app to when sound starts, or to
 * how it ended instead. Events: `start.request`, `start.queue_loaded`, `start.stream`,
 * `start.error`, then `start.playing` or `start.end`. `sid` ties one start's events together and
 * `ms` counts from its request. A start that was heard and then stopped within seconds is followed
 * by `start.cut`.
 *
 * `start.steps` follows the last one: what happened on the way ([step]), in one line, so that the
 * wait between finding the audio and hearing it can be split up.
 *
 * One start is followed at a time, since a new one takes over the player. The code a start runs
 * through finds its id in [currentId], which [within] and [carry] pass along, so a tap on the phone
 * while the car's request is still loading is not taken for part of it.
 */
class StartTracker internal constructor(
    private val log: (String, List<Pair<String, Any?>>) -> Unit,
    private val enabled: () -> Boolean,
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
    private val surroundings: () -> List<Pair<String, Any?>>,
    /** Runs something on the main thread after a delay. It coming late is how a busy main thread shows. */
    private val beat: ((Long, () -> Unit) -> Unit)? = null,
) {
    private class Start(val sid: Int, val at: Long, val target: List<String?>) {
        /** The player has been told what to play; until then, what is heard is still the last thing. */
        var ready = false
        var song: String? = null
        var error: String? = null
        var ended = false

        /** When it was heard, until it has lasted or was cut off. */
        var heardAt: Long? = null
        val sources = HashSet<String>()
        val steps = LinkedHashMap<String, Any?>()
        var beatDue = 0L
        var stall = 0L
        var stallEnd = 0L
    }

    private val current = ThreadLocal<Int?>()
    private var count = 0
    private var latest: Start? = null

    fun currentId(): Int? = current.get()

    /** Runs [block] as part of start [sid]. */
    fun <T> within(sid: Int?, block: () -> T): T {
        val before = current.get()
        current.set(sid)
        try {
            return block()
        } finally {
            current.set(before)
        }
    }

    /** For launching a coroutine that goes on with start [sid]. */
    fun carry(sid: Int? = current.get()): CoroutineContext =
        if (sid == null) EmptyCoroutineContext else current.asContextElement(sid)

    /** The start already under way in this code, or a new one. */
    fun begin(
        from: String,
        kind: String,
        list: String? = null,
        song: String? = null,
        shuffle: Boolean = false,
        name: String? = null,
    ): Int? = current.get() ?: request(from, kind, list, song, shuffle, name)

    /** A new request to play. Null when nothing is being logged. */
    fun request(
        from: String,
        kind: String,
        list: String? = null,
        song: String? = null,
        shuffle: Boolean = false,
        name: String? = null,
        caller: String? = null,
    ): Int? {
        if (!enabled()) return null
        val around = surroundings()
        val sid = open(from, kind, list, song, shuffle, name, caller, around)
        later(GIVE_UP_MS) { end(sid, "never_played") }
        nextBeat(sid)
        return sid
    }

    @Synchronized
    private fun nextBeat(sid: Int) {
        val start = active(sid) ?: return
        val post = beat ?: return
        noteStall(start)
        if (since(start) >= BEAT_FOR_MS) {
            start.beatDue = 0
            return
        }
        start.beatDue = clock() + BEAT_MS
        post(BEAT_MS) { nextBeat(sid) }
    }

    private fun noteStall(start: Start) {
        val late = if (start.beatDue == 0L) 0L else clock() - start.beatDue
        if (late > start.stall) {
            start.stall = late
            start.stallEnd = since(start)
        }
    }

    /**
     * Something on the way to sound, at [at] on the clock; [took] is how long it took, from [at] on
     * unless it says otherwise. Goes into `start.steps` as `name_ms`, counted from the request, with
     * `name_took` and [more]; the second time as `name_2_ms`, and later ones are left out. Without a
     * [sid] it is the start whose song the player has, and only if [song], where given, is that song.
     * Any thread.
     */
    @Synchronized
    fun step(
        name: String,
        sid: Int? = null,
        song: String? = null,
        at: Long = clock(),
        took: Long? = null,
        more: List<Pair<String, Any?>> = emptyList(),
    ) {
        val start = latest?.takeIf { !it.ended && it.ready && at >= it.at } ?: return
        if ((sid != null && sid != start.sid) || (song != null && song != start.song)) return
        val key = listOf(name, "${name}_2").firstOrNull { "${it}_ms" !in start.steps } ?: return
        start.steps["${key}_ms"] = at - start.at
        if (took != null) start.steps["${key}_took"] = took
        more.forEach { (field, value) -> start.steps["${key}_$field"] = value }
    }

    /** Runs [block] as step [name] of start [sid]. */
    fun <T> timed(sid: Int?, name: String, vararg more: Pair<String, Any?>, block: () -> T): T {
        if (sid == null) return block()
        val at = clock()
        return block().also { step(name, sid, at = at, took = clock() - at, more = more.asList()) }
    }

    private fun logSteps(start: Start) {
        noteStall(start)
        val stall = if (start.stall > 0) listOf("stall_took" to start.stall, "stall_end_ms" to start.stallEnd) else emptyList()
        if (start.steps.isEmpty() && stall.isEmpty()) return
        log("start.steps", listOf<Pair<String, Any?>>("sid" to start.sid) + start.steps.toList() + stall)
    }

    @Synchronized
    private fun open(
        from: String,
        kind: String,
        list: String?,
        song: String?,
        shuffle: Boolean,
        name: String?,
        caller: String?,
        around: List<Pair<String, Any?>>,
    ): Int {
        val sid = ++count
        val target = listOf(kind, list, song)
        val before = latest?.takeUnless { it.ended }
        if (before != null) finish(before, "replaced", "by" to sid) else cut("replaced", "by" to sid)
        latest = Start(sid, clock(), target)
        log(
            "start.request",
            listOf(
                "sid" to sid,
                "from" to from,
                "caller" to caller,
                "kind" to kind,
                "list" to list,
                "name" to name,
                "song" to song,
                "shuffle" to shuffle.takeIf { it },
                // The same thing asked for again before it started: a sign that it felt slow.
                "again" to (before?.target == target).takeIf { it },
            ) + around,
        )
        return sid
    }

    /** The queue's songs are in hand. */
    @Synchronized
    fun queueLoaded(sid: Int?, songs: Int, name: String? = null) {
        val start = latest?.takeIf { it.sid == sid } ?: return
        log("start.queue_loaded", listOf("sid" to sid, "songs" to songs, "name" to name, "ms" to since(start)))
    }

    /** The player is told to play [song]. [playing]: it already is. */
    @Synchronized
    fun ready(sid: Int?, song: String?, playing: Boolean = false) {
        val start = active(sid) ?: return
        start.ready = true
        start.song = song
        if (playing) played(start, song, already = true)
    }

    /**
     * Where the audio of [song] comes from, and how long finding that took. The player asks for each
     * part of a song, so only a start's first answer is logged, plus every new [lookup]: those are
     * the slow ones, for the next song too. [file]: which file it is and which one was cached, see
     * [streamFile]. Called off the main thread.
     */
    @Synchronized
    fun stream(
        song: String,
        source: String,
        tookMs: Long,
        lookup: Boolean = false,
        client: String? = null,
        error: String? = null,
        file: List<Pair<String, Any?>> = emptyList(),
    ) {
        val start = latest?.takeIf { !it.ended && it.song == song }
        if (!lookup && start?.sources?.add(source) != true) return
        log(
            if (start != null) "start.stream" else "stream.lookup",
            listOf(
                "sid" to start?.sid,
                "song" to song,
                "source" to source,
                "took_ms" to tookMs,
                "client" to client,
                "ok" to (error == null),
                "error" to error,
                "ms" to start?.let(::since),
            ) + file,
        )
    }

    @Synchronized
    fun error(song: String?, code: String) {
        val start = latest?.takeIf { !it.ended && it.ready }
        start?.error = code
        log(
            if (start != null) "start.error" else "play.error",
            listOf("sid" to start?.sid, "song" to song, "code" to code, "ms" to start?.let(::since)),
        )
    }

    /** The player started to be heard, [positionMs] into the song. */
    @Synchronized
    fun playing(song: String?, positionMs: Long? = null) {
        latest?.takeIf { !it.ended && it.ready }?.let { played(it, song, already = false, positionMs) }
    }

    /** The player was paused, by someone or by a failure. */
    @Synchronized
    fun paused(reason: String) {
        cut(reason)
        val start = latest?.takeIf { !it.ended && it.ready } ?: return
        if (start.error != null) finish(start, "failed", "error" to start.error) else finish(start, "paused", "why" to reason)
    }

    /** The sound has stopped, or something else starts: was the last start only just heard? */
    private fun cut(why: String, vararg more: Pair<String, Any?>) {
        val start = latest ?: return
        val after = clock() - (start.heardAt ?: return)
        start.heardAt = null
        if (after > CUT_WITHIN_MS) return
        log("start.cut", listOf<Pair<String, Any?>>("sid" to start.sid, "song" to start.song, "after_ms" to after, "why" to why) + more)
    }

    @Synchronized
    fun end(sid: Int?, result: String) {
        val start = active(sid) ?: return
        finish(start, result, "error" to start.error)
    }

    /** The code loading start [sid] failed. Once the player has its song, that song decides instead. */
    @Synchronized
    fun threw(sid: Int?, error: Throwable?) {
        if (error == null || error is CancellationException) return
        val start = active(sid)?.takeUnless { it.ready } ?: return
        finish(start, "failed", "error" to error.javaClass.simpleName, "message" to error.message)
    }

    private fun active(sid: Int?): Start? = latest?.takeIf { it.sid == sid && !it.ended }

    private fun since(start: Start): Long = clock() - start.at

    private fun played(start: Start, song: String?, already: Boolean, positionMs: Long? = null) {
        start.ended = true
        start.heardAt = clock()
        log(
            "start.playing",
            listOf(
                "sid" to start.sid,
                "song" to song,
                "total_ms" to since(start),
                "from_ms" to positionMs,
                "already" to already.takeIf { it },
                "after_error" to start.error,
            ),
        )
        logSteps(start)
    }

    private fun finish(start: Start, result: String, vararg more: Pair<String, Any?>) {
        start.ended = true
        log("start.end", listOf<Pair<String, Any?>>("sid" to start.sid, "result" to result, "ms" to since(start)) + more)
        logSteps(start)
    }

    companion object {
        const val GIVE_UP_MS = 60_000L

        /** A start that stops within this long of being heard was cut off. */
        const val CUT_WITHIN_MS = 10_000L

        /** How often the main thread is asked for a sign of life, and for how long at most. */
        const val BEAT_MS = 25L
        const val BEAT_FOR_MS = 10_000L
    }
}

/**
 * Starts a saved queue: [load] reads its songs, then [play] hands them to the player. The request is
 * logged before the read, so that `queue_loaded` counts it.
 */
fun <T> StartTracker.launchQueue(
    scope: CoroutineScope,
    list: String,
    load: suspend () -> List<T>,
    context: CoroutineContext = EmptyCoroutineContext,
    play: suspend (List<T>) -> Unit,
): Job {
    val sid = begin(from = "app", kind = "queue", list = list)
    val job =
        scope.launch(context + carry(sid)) {
            val songs = load()
            if (songs.isEmpty()) end(sid, "nothing_found") else play(songs)
        }
    job.invokeOnCompletion { if (it is CancellationException) end(sid, "cancelled") else threw(sid, it) }
    return job
}
