package com.metrolist.music.playback

import com.metrolist.innertube.EpisodeReports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 252: what YouTube may be told about an episode before it is finished. The innertube module's own tests do not run in CI. */
class EpisodeReportsTest {
    @Test
    fun `only a length that can be right counts`() {
        assertEquals(600L, EpisodeReports.trueLength(600, null))
        assertEquals(600L, EpisodeReports.trueLength(600, "600.5"))
        assertNull(EpisodeReports.trueLength(null, null))
        assertNull(EpisodeReports.trueLength(null, "600"))
        assertNull(EpisodeReports.trueLength(0, null))
        // The URL's own length is the one the reports go out with.
        assertNull(EpisodeReports.trueLength(9626, "0"))
        assertNull(EpisodeReports.trueLength(9626, "30"))
        assertNull(EpisodeReports.trueLength(9626, ""))
    }

    @Test
    fun `a podcast-feed episode is never reported part-way`() {
        assertFalse(EpisodeReports.mayReportPartWay(fromPublisher = true, episode = true, length = null))
        assertFalse(EpisodeReports.mayReportPartWay(fromPublisher = true, episode = true, length = 9626))
        assertFalse(EpisodeReports.mayReportPartWay(fromPublisher = true, episode = false, length = 9626))
        assertFalse(EpisodeReports.mayReportPartWay(fromPublisher = false, episode = true, length = null))
        // An episode or upload YouTube holds, and any song, as before.
        assertTrue(EpisodeReports.mayReportPartWay(fromPublisher = false, episode = true, length = 9229))
        assertTrue(EpisodeReports.mayReportPartWay(fromPublisher = false, episode = false, length = null))
    }
}
