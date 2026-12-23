package com.metrolist.music.ui.menu

import com.metrolist.music.ui.component.NewAction
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistMenuTest {
    private val play = NewAction(icon = {}, text = "Play", onClick = {})
    private val shuffle = NewAction(icon = {}, text = "Shuffle", onClick = {})

    @Test
    fun theMenuOffersPlayAndShuffle() =
        assertEquals(listOf("Play", "Shuffle"), playlistPlayActions(isGuest = false, play, shuffle).map { it.text })

    @Test
    fun aListenTogetherGuestGetsNeither() =
        assertEquals(emptyList<NewAction>(), playlistPlayActions(isGuest = true, play, shuffle))
}
