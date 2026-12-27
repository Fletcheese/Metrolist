package com.metrolist.music.logging

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

class LogWriterTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var folder: File
    private var time = Instant.parse("2026-03-01T10:00:00.120Z").toEpochMilli()

    /** About 100 characters, in words, so that it is not taken for a token. */
    private val filler = "some words ".repeat(9)

    @Before
    fun setUp() {
        folder = File(temporary.root, "logs")
    }

    private fun writer(limits: LogWriter.Limits = LogWriter.Limits(), startThread: Boolean = false) =
        LogWriter({ folder }, "a3f1", limits, now = { time }, zone = { ZoneOffset.ofHours(-6) }, startThread = startThread)

    private fun LogWriter.event(name: String, vararg fields: Pair<String, Any?>, urgent: Boolean = false) = add(name, urgent, fields.asList())

    private fun files() = folder.listFiles().orEmpty().sortedBy { it.name }

    private fun text() = files().joinToString("") { it.readText() }

    private fun lines(): List<JsonObject> = text().lines().filter { it.isNotEmpty() }.map { Json.parseToJsonElement(it).jsonObject }

    private fun JsonObject.name() = getValue("ev").jsonPrimitive.content

    private fun nextDay() {
        time += 24 * 60 * 60 * 1_000L
    }

    @Test
    fun `an event is one line of JSON with its time, run, number and fields`() {
        writer().apply {
            event("start.request", "sid" to 4, "name" to "Say \"hi\"\nthere", "again" to true, "song" to null, "outputs" to listOf("phone", "usb"))
            flush()
        }
        assertEquals(listOf("events-2026-03-01-001.log"), files().map { it.name })
        assertEquals(1, text().count { it == '\n' })
        val line = lines().single()
        assertEquals("2026-03-01T04:00:00.120-06:00", line.getValue("t").jsonPrimitive.content)
        assertEquals("a3f1", line.getValue("run").jsonPrimitive.content)
        assertEquals(1L, line.getValue("n").jsonPrimitive.long)
        assertEquals("Say \"hi\"\nthere", line.getValue("name").jsonPrimitive.content)
        assertEquals("true", line.getValue("again").jsonPrimitive.content)
        assertEquals(2, line.getValue("outputs").jsonArray.size)
        assertFalse("song" in line)
    }

    @Test
    fun `planted secrets never reach the file`() {
        val secret = "Zq7" + "x9Kd".repeat(4)
        val planted =
            listOf(
                "Cookie: SID=$secret; HSID=$secret",
                "Authorization: Bearer $secret",
                "https://rr1.googlevideo.com/videoplayback?sig=$secret&pot=$secret",
                "syncToken=$secret",
                "someone.else@example.com",
            )
        val error = IllegalStateException(planted[0], RuntimeException(planted[2]))
        writer().apply {
            planted.forEach { event("test", "text" to it, "list" to listOf(it)) }
            // Far past what is kept, where cutting to length could leave half of it.
            event("test", "text" to filler.repeat(3).take(290) + " syncToken=" + secret)
            addNow("app.crash", AppLog.describe(error), 1_000)
        }
        val written = text()
        assertEquals(planted.size + 2, lines().size)
        for (gone in listOf(secret, secret.take(8), "videoplayback", "someone.else", "example.com")) assertFalse(gone, gone in written)
        assertTrue("googlevideo.com" in written)
        assertTrue("caused by java.lang.RuntimeException" in written)
    }

    @Test
    fun `the oldest files go so the total stays under the cap`() {
        val limits = LogWriter.Limits(total = 5_000, day = 100_000, file = 1_000)
        val writer = writer(limits)
        repeat(4) {
            repeat(12) {
                writer.event("test", "text" to filler)
                writer.flush()
                assertTrue(files().sumOf { it.length() } <= limits.total)
                assertTrue(files().all { it.length() <= limits.file })
            }
            nextDay()
        }
        val numbers = lines().map { it.getValue("n").jsonPrimitive.long }
        assertEquals("the newest lines are all there, in order", (numbers.first()..48L).toList(), numbers)
        assertTrue(numbers.first() > 1)
        assertFalse(files().any { "2026-03-01" in it.name })
        assertTrue(files().any { "2026-03-04" in it.name })
    }

    @Test
    fun `past the day's limit only urgent events are written, up to a point`() {
        val limits = LogWriter.Limits(total = 100_000, day = 2_000, urgent = 1_000, file = 1_000)
        val writer = writer(limits)
        repeat(30) { writer.event("test", "text" to filler) }
        writer.event("app.exit", urgent = true)
        writer.flush()
        val names = lines().map { it.name() }
        assertEquals(1, names.count { it == "log.day_limit" })
        assertEquals("app.exit", names.last())
        assertTrue(names.count { it == "test" } < 30)

        repeat(30) { writer.event("app.exit", "why" to filler, urgent = true) }
        writer.flush()
        assertTrue(files().sumOf { it.length() } <= limits.day + limits.urgent)

        nextDay()
        writer.event("test")
        writer.flush()
        assertEquals("a new day starts afresh", "test", lines().last().name())
    }

    @Test
    fun `a full queue drops events, counts them and never blocks`() {
        val writer = writer(LogWriter.Limits(waiting = 5))
        repeat(8) { writer.event("test") }
        writer.flush()
        val lines = lines()
        assertEquals(List(5) { "test" } + "log.dropped", lines.map { it.name() })
        assertEquals(3L, lines.last().getValue("events").jsonPrimitive.long)
        writer.event("test")
        writer.flush()
        assertEquals("the numbers show the gap too", 10L, lines().last().getValue("n").jsonPrimitive.long)
    }

    @Test
    fun `a crash writes everything still waiting, then itself`() {
        val writer = writer(startThread = true)
        repeat(500) { writer.event("test") }
        assertTrue(writer.addNow("app.crash", AppLog.describe(IllegalStateException("broken")), 5_000))
        val lines = lines()
        assertEquals((1L..501L).toList(), lines.map { it.getValue("n").jsonPrimitive.long })
        assertEquals("app.crash", lines.last().name())
        assertEquals("broken", lines.last().getValue("message").jsonPrimitive.content)
    }

    @Test
    fun `the background thread writes without being asked`() {
        writer(startThread = true).event("test")
        val deadline = System.nanoTime() + 10_000_000_000L
        while (text().isEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals("test", lines().single().name())
    }

    @Test
    fun `a new run carries on in the day's file, on a line of its own`() {
        writer().apply { event("first"); flush() }
        files().single().appendText("{\"half\":")
        writer().apply { event("second"); flush() }
        val lines = files().single().readText().lines()
        assertEquals("{\"half\":", lines[1])
        assertEquals("second", Json.parseToJsonElement(lines[2]).jsonObject.name())
    }

    @Test
    fun `a folder that cannot be written loses lines but breaks nothing`() {
        temporary.root.mkdirs()
        folder.writeText("a file where the folder should be")
        val writer = writer()
        writer.event("lost")
        writer.flush()
        assertTrue(folder.delete())
        writer.event("test")
        writer.flush()
        assertEquals(setOf("test", "log.dropped"), lines().map { it.name() }.toSet())
    }
}
