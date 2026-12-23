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
        // The shape of a live WEB_REMIX answer.
        val response = decode(
            ""","microformat":{"microformatDataRenderer":{"urlCanonical":"https://music.youtube.com/watch?v=videobbbbb2","viewCount":"123456","publishDate":"2026-05-21T13:30:00-07:00","category":"Education","uploadDate":"2026-05-21T13:30:00-07:00"}}""",
        )
        assertEquals("2026-05-21T13:30:00-07:00", response.publishDate)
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
