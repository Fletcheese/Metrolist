package com.metrolist.innertube

import kotlin.math.abs

/** FletchTunes (row 252): when a part-way listen may be reported to YouTube at all. */
object EpisodeReports {
    /**
     * The video's length in seconds, or null when YouTube's answer has none that can be right:
     * [given] is the player's, [inUrl] the one its tracking URL already carries, which the reports
     * go out with.
     */
    fun trueLength(given: Long?, inUrl: String?): Long? {
        val length = given?.takeIf { it > 0 } ?: return null
        if (inUrl == null) return length
        val sent = inUrl.toDoubleOrNull() ?: return null
        return length.takeIf { abs(sent - it) <= maxOf(5.0, it / 10.0) }
    }

    /**
     * A podcast-feed episode ([fromPublisher]) is not reported before it is finished: YouTube showed
     * ones he had heard a minute of as played. Nor is any [episode] without a true [length].
     */
    fun mayReportPartWay(fromPublisher: Boolean, episode: Boolean, length: Long?): Boolean =
        !fromPublisher && (!episode || length != null)
}
