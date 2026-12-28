/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

/**
 * What kind of error this is and what caused it, outermost first. Only types and codes: the messages
 * of network errors can hold addresses, which never go into the log.
 */
fun errorKinds(error: Throwable?): String? =
    generateSequence(error) { it.cause }
        .take(5)
        .joinToString(" < ") {
            when (it) {
                is HttpDataSource.InvalidResponseCodeException -> "http_${it.responseCode}"
                is PlaybackException -> it.errorCodeName
                else -> it.javaClass.simpleName.ifEmpty { "unnamed" }
            }
        }.ifEmpty { null }

/** What one sync of the queues did, counted along the way. */
class SyncRun(private val why: String, private val lateMs: Long, private val clock: () -> Long) {
    private val at = clock()

    /** Queues the server had news of, how many of those were taken over here, and how many went up. */
    var pulled = 0
    var applied = 0
    var sent = 0

    /** Queues left for next time, and those that the user has to settle. */
    var deferred = 0
    var conflicts = 0

    /** For `sync.run`, or null when there is nothing to tell: one runs every minute while the app is open. */
    fun fields(ok: Boolean, error: Throwable? = null): List<Pair<String, Any?>>? {
        val ms = clock() - at
        val quiet = ok && applied == 0 && sent == 0 && deferred == 0 && conflicts == 0 && ms < SLOW_MS && lateMs < LATE_MS
        if (quiet) return null
        return listOf(
            "why" to why,
            "ok" to ok,
            "ms" to ms,
            "late_ms" to lateMs.takeIf { it >= 1_000 },
            "pulled" to pulled,
            "applied" to applied,
            "sent" to sent,
            "deferred" to deferred.takeIf { it > 0 },
            "conflicts" to conflicts.takeIf { it > 0 },
            "error" to errorKinds(error),
        )
    }

    companion object {
        const val SLOW_MS = 5_000L
        const val LATE_MS = 30_000L
    }
}
