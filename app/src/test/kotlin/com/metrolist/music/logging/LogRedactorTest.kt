package com.metrolist.music.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Every secret here is made up. */
class LogRedactorTest {
    private val secret = "Zq7" + "x9Kd".repeat(4)

    private fun assertGone(text: String, vararg planted: String) {
        val clean = LogRedactor.redact(text)
        for (each in planted) assertFalse("\"$each\" is still in \"$clean\"", each in clean)
    }

    @Test
    fun `a stream address keeps only its site`() {
        val address = "https://rr3---sn-abc123.googlevideo.com/videoplayback?expire=1&ip=203.0.113.7&sig=$secret"
        assertEquals("Response code: 403 for [https googlevideo.com]", LogRedactor.redact("Response code: 403 for $address"))
        assertEquals("[http address] refused", LogRedactor.redact("http://203.0.113.20:8080/a refused"))
    }

    @Test
    fun `an address without its start loses its parameters`() {
        assertGone("cannot open videoplayback?expire=1&sig=$secret&n=abc", secret, "expire")
    }

    @Test
    fun `sign-in headers and cookies go`() {
        assertGone("Cookie: SID=$secret; HSID=other$secret", secret)
        assertGone("Set-Cookie: YSC=$secret; path=/", secret)
        assertGone("{\"Authorization\": \"Bearer $secret\"}", secret)
        assertGone("sent SAPISIDHASH 1700000000_$secret", secret)
        assertGone("X-Goog-Visitor-Id: $secret", secret)
    }

    @Test
    fun `named secrets go, however they are written`() {
        val names =
            listOf("SAPISID", "__Secure-3PSID", "LOGIN_INFO", "access_token", "syncToken", "poToken", "pot", "visitorData", "dataSyncId", "api_key", "password")
        for (name in names) {
            assertGone("bad $name=$secret here", secret)
            assertGone("{\"$name\":\"$secret\"}", secret)
        }
    }

    @Test
    fun `tokens, emails and network addresses go without a name beside them`() {
        val jwt = "eyJ" + "hbGci." + "eyJ" + "zdWIi." + "c2ln"
        assertGone("refused $jwt", jwt)
        assertGone("refused ${"a1b2".repeat(16)}", "a1b2a1b2")
        assertGone("no account someone.else@example.com", "someone.else", "example.com")
        assertGone("from 203.0.113.7 and 2001:db8:0:0:1:2:3:4", "203.0.113.7", "2001:db8")
    }

    @Test
    fun `ids, names and ordinary words stay`() {
        val kept =
            listOf(
                "PL" + "abcdefgh".repeat(4),
                "RDCLAK5uy_" + "abcdefgh".repeat(4),
                "3f2b8c1e-0d4a-4e6b-9a57-1c2d3e4f5a6b",
                "yt_playlist:PLabc123",
                "play my road trip playlist",
                "What? Yes & No",
                "com.metrolist.music.playback.MusicService.playQueue:2321",
                "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
            )
        for (text in kept) assertEquals(text, LogRedactor.redact(text))
    }
}
