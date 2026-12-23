package com.metrolist.music.ui.component

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayActionsTest {
    private val play = NewAction(icon = {}, text = "Play", onClick = {})
    private val shuffle = NewAction(icon = {}, text = "Shuffle", onClick = {})

    @Test
    fun aMenuOffersPlayAndShuffle() =
        assertEquals(listOf("Play", "Shuffle"), playActions(isGuest = false, play, shuffle).map { it.text })

    @Test
    fun aListenTogetherGuestGetsNeither() =
        assertEquals(emptyList<NewAction>(), playActions(isGuest = true, play, shuffle))
}
