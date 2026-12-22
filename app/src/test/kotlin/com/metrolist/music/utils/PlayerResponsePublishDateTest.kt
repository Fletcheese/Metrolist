package com.metrolist.music.utils

import com.metrolist.innertube.models.response.PlayerResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Lives in the app module because FletchTunes CI runs only testFossDebugUnitTest, not the innertube tests.
class PlayerResponsePublishDateTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun decode(microformat: String) = json.decodeFromString<PlayerResponse>(
        """{"responseContext":{"visitorData":"v"},"playabilityStatus":{"status":"UNPLAYABLE","reason":"x"}$microformat}""",
    )

    @Test
    fun webRemixMicroformatOnAnUnplayableAnswer() {
        // Trimmed from the live WEB_REMIX answer for D9nT1mSZ7Nw (HealthyGamerGG, "An Honest Talk with @LacyHimself"), 2026-12-22.
        val response = decode(
            ""","microformat":{"microformatDataRenderer":{"urlCanonical":"https://music.youtube.com/watch?v=D9nT1mSZ7Nw","viewCount":"106337","publishDate":"2026-05-21T13:32:24-07:00","category":"Education","uploadDate":"2026-05-21T13:32:24-07:00"}}""",
        )
        assertEquals("2026-05-21T13:32:24-07:00", response.publishDate)
    }

    @Test
    fun webPlayerMicroformatAndUploadDateFallback() {
        assertEquals(
            "2026-12-14",
            decode(""","microformat":{"playerMicroformatRenderer":{"uploadDate":"2026-12-14"}}""").publishDate,
        )
    }

    @Test
    fun noMicroformatMeansNoDate() {
        assertNull(decode("").publishDate)
        assertNull(decode(""","microformat":{"microformatDataRenderer":{"urlCanonical":"u"}}""").publishDate)
    }
}
