/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 280: this device's copy of the shared list. All artists and devices are made up. */
class ReleaseListTest {
    private val day = 24 * 3_600_000L
    private var ids = 0

    private fun newId() = "new-${++ids}"

    private fun choice(artistId: String, choice: Choice, at: Long = 100) =
        ListChange(newId(), ListChange.CHOICE, choice.wire, at, artistId, "Artist $artistId")

    private fun reply(vararg artists: ListArtist, full: Boolean = false, cursor: Long = 9) =
        SyncReply(serverTime = 5_000, cursor = cursor, full = full, artists = artists.toList())

    @Test
    fun `mutes and additions of the version before are all taken in, once`() {
        val list = ReleaseList().withImported(mapOf("UCa" to "A", "UCb" to "B"), mapOf("UCb" to "B", "UCc" to "C"), 100, ::newId)
        assertEquals(mapOf("UCa" to Choice.MUTED, "UCb" to Choice.MUTED, "UCc" to Choice.ALWAYS), list.choices)
        assertEquals("C", list.names["UCc"])
        assertTrue(list.outbox.all { it.imported })
        assertEquals(list, list.withImported(mapOf("UCa" to "A"), mapOf("UCc" to "C"), 200, ::newId))
    }

    @Test
    fun `an imported setting does not cover a choice, a waiting change does`() {
        val server = ReleaseList(cursor = 5, artists = mapOf("UCa" to ListArtist("UCa", "A", choice = Choice.AUTO, choiceAt = 50)))
        val imported = server.copy(outbox = listOf(choice("UCa", Choice.MUTED).copy(imported = true)))
        assertEquals(Choice.AUTO, imported.choices["UCa"])
        assertEquals(Choice.MUTED, server.changed(choice("UCa", Choice.MUTED)).choices["UCa"])
    }

    @Test
    fun `a sync takes the server's word and keeps what was changed meanwhile`() {
        val sent = choice("UCa", Choice.MUTED)
        val later = choice("UCb", Choice.MUTED)
        val list =
            ReleaseList().changed(sent).changed(later)
                .synced(reply(ListArtist("UCa", "A", choice = Choice.ALWAYS, choiceAt = 70)), listOf(sent), 42, 1_000, ::newId)
        assertEquals(mapOf("UCa" to Choice.ALWAYS, "UCb" to Choice.MUTED), list.choices)
        assertEquals(listOf(later), list.outbox)
        assertEquals(4_000, list.clockOffset)
        assertEquals("no report was sent", 0, list.reportHash)
    }

    @Test
    fun `a server that started afresh gets his choices back`() {
        val list = ReleaseList(cursor = 90, artists = mapOf("UCa" to ListArtist("UCa", "A", choice = Choice.MUTED, choiceAt = 50)))
        val after = list.synced(reply(full = true, cursor = 1), emptyList(), null, 1_000, ::newId)
        assertEquals(Choice.MUTED, after.choices["UCa"])
        assertEquals(1, after.outbox.size)
    }

    @Test
    fun `without a server the outbox keeps the last choice for every artist`() {
        var list = ReleaseList()
        repeat(600) { list = list.changed(choice("UC${it % 5}", if (it % 2 == 0) Choice.MUTED else Choice.AUTO)) }
        assertTrue(list.outbox.size <= 500)
        assertEquals(5, list.choices.size)
        assertEquals(Choice.AUTO, list.choices["UC4"])
        assertEquals("newest first", list.outbox.last().id, list.changesOf("UC4", "this device").maxByOrNull { it.id.removePrefix("new-").toInt() }!!.id)
    }

    @Test
    fun `it says so when nothing will alert`() {
        val phone = ListDevice("p", "Phone", lastSeenAt = 10 * day, canNotify = true)
        val tablet = ListDevice("t", "Tablet", lastSeenAt = 10 * day, canNotify = true)
        fun trouble(phone: ListDevice, alertDevice: String? = "p") =
            ReleaseList(cursor = 1, settings = ListSettings(alertDevice = alertDevice), devices = listOf(phone, tablet)).alertTrouble()
        assertNull(trouble(phone))
        assertEquals(AlertTrouble.NoDevice, trouble(phone, null))
        assertEquals(AlertTrouble.NoDevice, trouble(phone, "gone"))
        assertTrue(trouble(phone.copy(canNotify = false)) is AlertTrouble.NotAllowed)
        assertNull(trouble(phone.copy(lastSeenAt = 8 * day)))
        assertEquals(4, (trouble(phone.copy(lastSeenAt = 6 * day)) as AlertTrouble.Quiet).days)
        assertNull("nothing is shared", ReleaseList().alertTrouble())
        assertFalse(ReleaseList(cursor = 1, alone = true).isShared)
    }
}
