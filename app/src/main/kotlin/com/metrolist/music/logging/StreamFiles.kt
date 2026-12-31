/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import androidx.media3.datasource.HttpDataSource

/*
 * Which file a song was played from, for the log. Only format numbers, types, lengths and bytes: a
 * stream's address never gets here.
 */

/**
 * The file offered for a song, and the one whose bytes were in the cache (`had_...`). Lengths of 0 or
 * less are unknown and left out, like everything else that is not known.
 */
fun streamFile(
    itag: Int? = null,
    type: String? = null,
    length: Long? = null,
    hadItag: Int? = null,
    hadType: String? = null,
    hadLength: Long? = null,
): List<Pair<String, Any?>> =
    listOf(
        "itag" to itag,
        "type" to type?.substringBefore(';'),
        "len" to length?.takeIf { it > 0 },
        "had_itag" to hadItag,
        "had_type" to hadType?.substringBefore(';'),
        "had_len" to hadLength?.takeIf { it > 0 },
    )

/** A 416: the server has no [byte] in its file of [fileLength]. [key]: the cache key it was read for. */
data class RangeError(val key: String?, val byte: Long, val fileLength: Long?)

/** The 416 behind [error], or null if it is something else. */
fun rangeErrorOf(error: Throwable?): RangeError? =
    generateSequence(error) { it.cause }
        .take(5)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull { it.responseCode == 416 }
        ?.let { failed ->
            RangeError(
                key = failed.dataSpec.key,
                byte = failed.dataSpec.position,
                fileLength =
                    failed.headerFields.entries
                        .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                        ?.value
                        ?.firstOrNull()
                        ?.substringAfterLast('/')
                        ?.trim()
                        ?.toLongOrNull(),
            )
        }
