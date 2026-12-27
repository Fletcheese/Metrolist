/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

/**
 * Takes anything that looks like a secret or an address out of a text on its way to the log. A
 * second check: events are not given such things in the first place, but an error's message can
 * carry a URL, and a voice request is whatever was said.
 */
internal object LogRedactor {
    private const val CUT = "[cut]"

    private val url = Regex("""\b([a-z][a-z0-9+.-]{0,30})://([^\s"'<>]*)""", RegexOption.IGNORE_CASE)
    private val header =
        Regex(
            """\b((?:proxy-)?authorization|(?:set-)?cookie2?|x-goog-[\w-]+|x-youtube-[\w-]+)["']?\s*[:=][^\r\n]*""",
            RegexOption.IGNORE_CASE,
        )

    /** A URL's parameters without its start, e.g. "videoplayback?expire=1&sig=2". */
    private val query = Regex("""[?&][\w.%-]+=[^\s"'<>]*""")
    private val scheme = Regex("""\b(bearer|sapisid\w*hash)\s+[\w+/=.:~-]{6,}""", RegexOption.IGNORE_CASE)
    private val named =
        Regex(
            """((?:sapisid|apisid|psid|psidts|psidcc|sidcc|hsid|ssid|login_info|token|secret|passw(?:or)?d|visitor_?data|visitor_?info\w*|visitor_?id|datasyncid|api_?key|signature|credentials?)|\b(?:sid|pot|sig|lsig|auth|key))["']?\s*[=:]\s*["']?[^\s"',;}&)\]]+""",
            RegexOption.IGNORE_CASE,
        )
    private val jwt = Regex("""\beyJ[\w-]+\.[\w-]+(?:\.[\w-]*)?""")
    private val email = Regex("""[\w.+%-]{1,64}@[\w-]+(?:\.[\w-]+)+""")
    private val ipv4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val ipv6 = Regex("""(?<![\w:])(?:[0-9a-f]{1,4}:){3,7}[0-9a-f:]*""", RegexOption.IGNORE_CASE)

    /** No id the app logs is this long: a YouTube playlist's is at most 43 characters. */
    private val long = Regex("""[\w+/=%~-]{48,}""")

    fun redact(text: String): String =
        text
            .replace(url) { "[${it.groupValues[1].lowercase()} ${site(it.groupValues[2])}]" }
            .replace(header) { "${it.groupValues[1]}=$CUT" }
            .replace(query, CUT)
            .replace(scheme) { "${it.groupValues[1]} $CUT" }
            .replace(named) { "${it.groupValues[1]}=$CUT" }
            .replace(jwt, CUT)
            .replace(email, "[email]")
            .replace(ipv4, "[ip]")
            .replace(ipv6, "[ip]")
            .replace(long, CUT)

    /** The site only: "googlevideo.com", without the server name in front, which hints at where the phone is. */
    private fun site(rest: String): String {
        val host = rest.takeWhile { it !in "/?#" }.substringAfterLast('@').substringBefore(':')
        val parts = host.split('.')
        val number = parts.all { part -> part.all(Char::isDigit) }
        return if (parts.size < 2 || number) "address" else parts.takeLast(2).joinToString(".")
    }
}
