package com.metrolist.music.playback.sponsorblock

import com.metrolist.music.models.MediaMetadata
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockTest {
    private val healthyGamer = "919XuYNqyjw"

    private fun episode(
        id: String = healthyGamer,
        isEpisode: Boolean = true,
        uploadEntityId: String? = null,
    ) = MediaMetadata(id = id, title = "Episode", artists = emptyList(), duration = 6702, isEpisode = isEpisode, uploadEntityId = uploadEntityId)

    // Trimmed from the live answer for prefix 4ea8 on 2026-12-22.
    private val liveBody =
        """[{"videoID":"4ea8aaaaaaa","hash":"4ea8x","segments":[{"category":"sponsor","actionType":"skip","segment":[1,2]}]},""" +
            """{"videoID":"$healthyGamer","hash":"4ea8y","segments":[{"category":"selfpromo","actionType":"skip",""" +
            """"segment":[980.35,1010.25],"UUID":"u","videoDuration":6701.981,"votes":1}]}]"""

    @Test
    fun parsesOnlyTheRequestedVideo() {
        assertEquals(listOf(SponsorBlockSegment(980_350, 1_010_250)), parseSponsorBlockSegments(liveBody, healthyGamer))
    }

    @Test
    fun keepsOnlySkipSegmentsInTheThreeCategories() {
        val body =
            """[{"videoID":"v","segments":[
                {"category":"sponsor","actionType":"skip","segment":[10,20]},
                {"category":"selfpromo","actionType":"skip","segment":[30,40]},
                {"category":"interaction","actionType":"skip","segment":[50,60]},
                {"category":"intro","actionType":"skip","segment":[0,5]},
                {"category":"outro","actionType":"skip","segment":[90,99]},
                {"category":"sponsor","actionType":"mute","segment":[70,80]},
                {"category":"sponsor","actionType":"poi","segment":[85,85]}
            ]}]"""
        assertEquals(
            listOf(SponsorBlockSegment(10_000, 20_000), SponsorBlockSegment(30_000, 40_000), SponsorBlockSegment(50_000, 60_000)),
            parseSponsorBlockSegments(body, "v"),
        )
    }

    @Test
    fun sortsAndMergesOverlappingSegments() {
        val body =
            """[{"videoID":"v","segments":[
                {"category":"sponsor","actionType":"skip","segment":[100,130]},
                {"category":"selfpromo","actionType":"skip","segment":[10,20]},
                {"category":"interaction","actionType":"skip","segment":[120,150]},
                {"category":"sponsor","actionType":"skip","segment":[20,25]}
            ]}]"""
        assertEquals(
            listOf(SponsorBlockSegment(10_000, 25_000), SponsorBlockSegment(100_000, 150_000)),
            parseSponsorBlockSegments(body, "v"),
        )
    }

    @Test
    fun dropsMalformedSegments() {
        val body =
            """[{"videoID":"v","segments":[
                {"category":"sponsor","actionType":"skip","segment":[20,10]},
                {"category":"sponsor","actionType":"skip","segment":[-1,10]},
                {"category":"sponsor","actionType":"skip","segment":[5]},
                {"category":"sponsor","actionType":"skip","segment":["a","b"]},
                {"category":"sponsor","actionType":"skip"},
                "junk",
                {"category":"sponsor","actionType":"skip","segment":[40,41.5]}
            ]}]"""
        assertEquals(listOf(SponsorBlockSegment(40_000, 41_500)), parseSponsorBlockSegments(body, "v"))
    }

    @Test
    fun garbageOrMissingVideoGivesNothing() {
        assertTrue(parseSponsorBlockSegments("Not Found", "v").isEmpty())
        assertTrue(parseSponsorBlockSegments("{}", "v").isEmpty())
        assertTrue(parseSponsorBlockSegments(liveBody, "otherVideo1").isEmpty())
    }

    @Test
    fun skipTargetIsTheEndOfTheSegmentThePositionIsIn() {
        val segments = listOf(SponsorBlockSegment(980_350, 1_010_250), SponsorBlockSegment(2_000_000, 2_030_000))
        assertNull(segments.skipTarget(980_349, 6_701_981))
        assertEquals(1_010_250L, segments.skipTarget(980_350, 6_701_981))
        assertEquals(1_010_250L, segments.skipTarget(1_000_000, 6_701_981))
        assertNull(segments.skipTarget(1_010_250, 6_701_981))
        assertEquals(2_030_000L, segments.skipTarget(2_000_100, 0))
    }

    @Test
    fun aSegmentPastTheDurationIsIgnored() {
        val segments = listOf(SponsorBlockSegment(50_000, 120_000))
        assertNull(segments.skipTarget(60_000, 100_000))
        assertEquals(120_000L, segments.skipTarget(60_000, 120_000))
    }

    @Test
    fun theSkipperSeeksOncePerEntryAndOnlyWhilePlaying() {
        val skipper = SponsorBlockSkipper(listOf(SponsorBlockSegment(10_000, 20_000)))
        assertNull(skipper.onTick(5_000, 60_000, playing = true))
        assertNull(skipper.onTick(11_000, 60_000, playing = false))
        assertEquals(20_000L, skipper.onTick(11_000, 60_000, playing = true))
        // The seek has not landed yet: do not seek again.
        assertNull(skipper.onTick(11_500, 60_000, playing = true))
        assertNull(skipper.onTick(20_000, 60_000, playing = true))
        // Dragged back into the segment after the skip: a rewind, so it plays.
        assertNull(skipper.onTick(12_000, 60_000, playing = true))
    }

    private fun skipper() = SponsorBlockSkipper(listOf(SponsorBlockSegment(100_000, 160_000)))

    @Test
    fun aForwardSeekIntoTheMiddleOfASegmentSkips() {
        val skipper = skipper()
        assertNull(skipper.onTick(90_000, 600_000, playing = true))
        // +30 s lands mid-segment.
        assertEquals(160_000L, skipper.onTick(120_000, 600_000, playing = true))
    }

    @Test
    fun anEpisodeStartingOrResumingMidSegmentSkips() {
        // The first tick of an episode is already inside the segment.
        assertEquals(160_000L, skipper().onTick(130_000, 600_000, playing = true))
        // Resumed after a pause inside the segment.
        val paused = skipper()
        assertNull(paused.onTick(130_000, 600_000, playing = false))
        assertNull(paused.onTick(130_000, 600_000, playing = false))
        assertEquals(160_000L, paused.onTick(130_000, 600_000, playing = true))
    }

    @Test
    fun normalPlaybackIntoASegmentSkips() {
        val skipper = skipper()
        assertNull(skipper.onTick(99_200, 600_000, playing = true))
        assertNull(skipper.onTick(99_700, 600_000, playing = true))
        assertEquals(160_000L, skipper.onTick(100_200, 600_000, playing = true))
    }

    @Test
    fun aRewindIntoASegmentPlaysItUntilPlaybackLeavesIt() {
        val skipper = skipper()
        assertNull(skipper.onTick(170_000, 600_000, playing = true))
        // -15 s back into the segment's tail.
        assertNull(skipper.onTick(155_000, 600_000, playing = true))
        assertNull(skipper.onTick(155_500, 600_000, playing = true))
        assertNull(skipper.onTick(159_900, 600_000, playing = true))
        // Played out of it; a later normal entry skips again.
        assertNull(skipper.onTick(160_400, 600_000, playing = true))
        assertNull(skipper.onTick(90_000, 600_000, playing = true))
        assertNull(skipper.onTick(99_800, 600_000, playing = true))
        assertEquals(160_000L, skipper.onTick(100_300, 600_000, playing = true))
    }

    @Test
    fun aRewindAfterTheSkippersOwnSeekDoesNotSkipAgain() {
        val skipper = skipper()
        assertEquals(160_000L, skipper.onTick(100_200, 600_000, playing = true))
        // The skipper's own forward seek landed: not a rewind, nothing to do.
        assertNull(skipper.onTick(160_000, 600_000, playing = true))
        assertNull(skipper.onTick(160_500, 600_000, playing = true))
        // Headset Previous (-15 s) lands back in the segment.
        assertNull(skipper.onTick(145_500, 600_000, playing = true))
        assertNull(skipper.onTick(146_000, 600_000, playing = true))
    }

    @Test
    fun aRewindWhilePausedStillCountsWhenPlayResumes() {
        val skipper = skipper()
        assertNull(skipper.onTick(175_000, 600_000, playing = false))
        // Slider dragged back into the segment while paused.
        assertNull(skipper.onTick(120_000, 600_000, playing = false))
        assertNull(skipper.onTick(120_000, 600_000, playing = true))
        assertNull(skipper.onTick(120_500, 600_000, playing = true))
    }

    @Test
    fun aForwardSeekAfterARewindIntoTheSameSegmentSkips() {
        val skipper = skipper()
        assertNull(skipper.onTick(165_000, 600_000, playing = true))
        // Rewound into it.
        assertNull(skipper.onTick(105_000, 600_000, playing = true))
        // +30 s, still inside the segment: the listener is seeking ahead, so skip.
        assertEquals(160_000L, skipper.onTick(135_000, 600_000, playing = true))
    }

    @Test
    fun aRewindPastASegmentThenPlayingIntoItSkips() {
        val skipper = skipper()
        assertNull(skipper.onTick(165_000, 600_000, playing = true))
        // Rewound to before the segment: not inside it, so nothing is held back.
        assertNull(skipper.onTick(95_000, 600_000, playing = true))
        assertEquals(160_000L, skipper.onTick(100_100, 600_000, playing = true))
    }

    @Test
    fun smallBackwardJitterIsNotARewind() {
        val skipper = skipper()
        assertNull(skipper.onTick(120_000, 600_000, playing = false))
        assertEquals(160_000L, skipper.onTick(119_600, 600_000, playing = true))
    }

    @Test
    fun onlyYouTubeEpisodesQualify() {
        assertTrue(canSkipPodcastSegments(episode(), enabled = true))
        assertFalse(canSkipPodcastSegments(episode(), enabled = false))
        assertFalse(canSkipPodcastSegments(null, enabled = true))
        assertFalse(canSkipPodcastSegments(episode(isEpisode = false), enabled = true))
        assertFalse(canSkipPodcastSegments(episode(uploadEntityId = "u"), enabled = true))
        assertFalse(canSkipPodcastSegments(episode(id = "LSabcdefgh"), enabled = true))
    }

    @Test
    fun theHashPrefixIsTheFirstTwoBytesOfSha256() {
        assertEquals("4ea8", sponsorBlockHashPrefix(healthyGamer))
        assertEquals("5f6b", sponsorBlockHashPrefix("dQw4w9WgXcQ"))
    }

    @Test
    fun theClientUsesTheHashPrefixRouteAndCaches() =
        runBlocking {
            val urls = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    urls += request.url.toString()
                    respond(liveBody, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            var now = 0L
            val client = SponsorBlockClient(HttpClient(engine) { expectSuccess = false }, "https://sb.test", nowMs = { now })
            assertEquals(listOf(SponsorBlockSegment(980_350, 1_010_250)), client.segments(episode(), enabled = true))
            assertEquals(
                "https://sb.test/api/skipSegments/4ea8?category=sponsor&category=selfpromo&category=interaction&actionType=skip",
                urls.single(),
            )
            // The video id itself never leaves the device.
            assertFalse(urls.single().contains(healthyGamer))
            now += SponsorBlockClient.LIFETIME_MS - 1
            client.segments(episode(), enabled = true)
            assertEquals(1, urls.size)
            now += 1
            client.segments(episode(), enabled = true)
            assertEquals(2, urls.size)
        }

    @Test
    fun notFoundIsNoSegmentsAndIsCachedBriefly() =
        runBlocking {
            var calls = 0
            val engine =
                MockEngine {
                    calls++
                    respond("Not Found", HttpStatusCode.NotFound)
                }
            var now = 0L
            val client = SponsorBlockClient(HttpClient(engine) { expectSuccess = false }, "https://sb.test", nowMs = { now })
            assertTrue(client.segments(episode(), enabled = true).isEmpty())
            client.segments(episode(), enabled = true)
            assertEquals(1, calls)
            now += SponsorBlockClient.EMPTY_LIFETIME_MS
            client.segments(episode(), enabled = true)
            assertEquals(2, calls)
        }

    @Test
    fun disabledOrMusicMakesNoRequest() =
        runBlocking {
            var calls = 0
            val engine = MockEngine { calls++; respond(liveBody, HttpStatusCode.OK) }
            val client = SponsorBlockClient(HttpClient(engine) { expectSuccess = false }, "https://sb.test")
            assertTrue(client.segments(episode(), enabled = false).isEmpty())
            assertTrue(client.segments(episode(isEpisode = false), enabled = true).isEmpty())
            assertEquals(0, calls)
        }

    @Test
    fun aNetworkFailureIsNoSegments() =
        runBlocking {
            val engine = MockEngine { throw java.io.IOException("offline") }
            val client = SponsorBlockClient(HttpClient(engine) { expectSuccess = false }, "https://sb.test")
            assertTrue(client.segments(episode(), enabled = true).isEmpty())
        }
}
