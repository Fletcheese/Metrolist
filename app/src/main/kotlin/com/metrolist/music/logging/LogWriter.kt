/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Writes the log's lines on one background thread. [add] only puts the event in a bounded queue, so
 * it never waits for the disk; when the queue is full the event is dropped and counted.
 *
 * One file per local day, split at [Limits.file] bytes. The oldest files go before the total would
 * pass [Limits.total]. Past [Limits.day] bytes in one day only urgent events are written.
 */
internal class LogWriter(
    private val directory: () -> File,
    private val run: String,
    private val limits: Limits = Limits(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    startThread: Boolean = true,
) {
    data class Limits(
        val total: Long = 100_000_000L,
        val day: Long = 25_000_000L,
        /** Room past [day] for urgent events. */
        val urgent: Long = 5_000_000L,
        val file: Long = 5_000_000L,
        val waiting: Int = 2_000,
    )

    private class Entry(val at: Long, val n: Long, val name: String, val urgent: Boolean, val fields: List<Pair<String, Any?>>)

    private class LogFile(val file: File, val day: String, val part: Int)

    private val waiting = ArrayBlockingQueue<Entry>(limits.waiting)
    private val signal = Semaphore(0)
    private val count = AtomicLong()
    private val dropped = AtomicInteger()

    // Everything below is used only with this held. Events leave the queue only under it too, so a
    // crash that gets the lock finds every event either in the file or still waiting.
    private val lock = ReentrantLock()
    private var output: OutputStream? = null
    private var file: File? = null
    private var fileDay = ""
    private var fileBytes = 0L
    private var dayBytes = 0L
    private var dayLimitNoted = false

    init {
        if (startThread) {
            thread(name = "app-log", isDaemon = true, priority = Thread.MIN_PRIORITY) {
                while (true) {
                    signal.acquireUninterruptibly()
                    signal.drainPermits()
                    flush()
                }
            }
        }
    }

    fun add(name: String, urgent: Boolean, fields: List<Pair<String, Any?>>) {
        if (!waiting.offer(Entry(now(), count.incrementAndGet(), name, urgent, fields))) dropped.incrementAndGet()
        if (signal.availablePermits() == 0) signal.release()
    }

    /** Writes everything waiting, then this event, on the calling thread. False if the log was busy for [waitMs]. */
    fun addNow(name: String, fields: List<Pair<String, Any?>>, waitMs: Long): Boolean {
        val entry = Entry(now(), count.incrementAndGet(), name, true, fields)
        if (!lock.tryLock(waitMs, TimeUnit.MILLISECONDS)) return false
        try {
            writeWaiting()
            return writeAll(listOf(entry))
        } finally {
            lock.unlock()
        }
    }

    /** Writes everything waiting, on the calling thread. */
    fun flush() = lock.withLock { writeWaiting() }

    private fun writeWaiting() {
        val batch = ArrayList<Entry>()
        waiting.drainTo(batch)
        val lost = dropped.getAndSet(0)
        if (lost > 0) batch += Entry(now(), count.incrementAndGet(), "log.dropped", true, listOf("events" to lost))
        if (batch.isNotEmpty() && !writeAll(batch)) dropped.addAndGet(batch.size)
    }

    private fun writeAll(batch: List<Entry>): Boolean =
        try {
            for (entry in batch) writeLine(entry)
            output?.flush()
            true
        } catch (_: Exception) {
            // A full disk, say. The next batch opens the file again.
            runCatching { output?.close() }
            output = null
            file = null
            fileDay = ""
            false
        }

    private fun writeLine(entry: Entry) {
        val time = Instant.ofEpochMilli(entry.at).atZone(zone())
        val line = render(entry, TIME.format(time)).toByteArray()
        val day = time.toLocalDate().toString()
        if (day != fileDay) openDay(day)
        if (dayBytes + line.size > limits.day) {
            if (!dayLimitNoted) {
                dayLimitNoted = true
                writeLine(Entry(entry.at, count.incrementAndGet(), "log.day_limit", true, listOf("bytes" to dayBytes)))
            }
            if (!entry.urgent || dayBytes + line.size > limits.day + limits.urgent) return
        }
        if (output == null || (fileBytes > 0 && fileBytes + line.size > limits.file)) openPart(day, line.size)
        output?.write(line)
        fileBytes += line.size
        dayBytes += line.size
    }

    private fun openDay(day: String) {
        output?.close()
        output = null
        file = null
        fileDay = day
        dayBytes = files().filter { it.day == day }.sumOf { it.file.length() }
        dayLimitNoted = false
    }

    private fun openPart(day: String, incoming: Int) {
        output?.close()
        output = null
        val folder = directory().apply { mkdirs() }
        val last = files().lastOrNull { it.day == day }
        val part =
            when {
                last == null -> 1
                last.file == file || last.file.length() + incoming > limits.file -> last.part + 1
                else -> last.part
            }
        val next = File(folder, "events-$day-${part.toString().padStart(3, '0')}.log")
        makeRoom(next)
        fileBytes = next.length()
        // A power cut can leave half a line; the next one must not join it.
        val halfLine = fileBytes > 0 && lastByte(next) != NEW_LINE
        val stream = BufferedOutputStream(FileOutputStream(next, true), 32 * 1024)
        output = stream
        file = next
        if (halfLine) {
            stream.write(NEW_LINE)
            fileBytes++
        }
    }

    /** Deletes the oldest files until [next] can grow to its full size within the total. */
    private fun makeRoom(next: File) {
        val others = files().filter { it.file != next }
        var total = others.sumOf { it.file.length() }
        for (old in others) {
            if (total + limits.file <= limits.total) break
            val size = old.file.length()
            if (old.file.delete()) total -= size
        }
    }

    /** Oldest first. */
    private fun files(): List<LogFile> =
        directory().listFiles().orEmpty()
            .mapNotNull { file -> NAME.matchEntire(file.name)?.let { LogFile(file, it.groupValues[1], it.groupValues[2].toInt()) } }
            .sortedWith(compareBy({ it.day }, { it.part }))

    private fun lastByte(file: File): Int =
        RandomAccessFile(file, "r").use {
            it.seek(it.length() - 1)
            it.read()
        }

    private fun render(entry: Entry, time: String): String {
        val json = LinkedHashMap<String, JsonElement>()
        json["t"] = JsonPrimitive(time)
        json["run"] = JsonPrimitive(run)
        json["n"] = JsonPrimitive(entry.n)
        json["ev"] = JsonPrimitive(entry.name)
        for ((key, value) in entry.fields) {
            when (value) {
                null -> Unit
                is Number -> json[key] = JsonPrimitive(value)
                is Boolean -> json[key] = JsonPrimitive(value)
                is Collection<*> -> json[key] = JsonArray(value.take(MAX_LIST).map { JsonPrimitive(clean(it)) })
                else -> json[key] = JsonPrimitive(clean(value))
            }
        }
        return JsonObject(json).toString() + "\n"
    }

    // Cut to length last: cutting first could leave half a secret that no longer looks like one.
    private fun clean(value: Any?): String {
        val text = value.toString()
        val read = if (text.length <= MAX_TEXT_READ) text else text.take(MAX_TEXT_READ).substringBeforeLast(' ')
        return LogRedactor.redact(read).take(MAX_TEXT)
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        val NAME = Regex("""events-(\d{4}-\d{2}-\d{2})-(\d{3,})\.log""")
        const val NEW_LINE = 10
        const val MAX_TEXT = 300
        const val MAX_TEXT_READ = 4_000
        const val MAX_LIST = 110
    }
}
