/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * FletchTunes: an episode's release date, shown under its title in the full player.
 *
 * The date comes from YouTube ([com.metrolist.innertube.YouTube.releaseDateText]) and is stored in
 * the episode's `song.date` column, which nothing else writes for YouTube items (it was meant for a
 * local file's ID3 date). It is the publisher's local date, so an episode released late on the
 * 14th in California reads "14 Dec" everywhere.
 */
object EpisodeReleaseDate {
    private val absoluteFormats =
        listOf("MMM d, yyyy", "MMMM d, yyyy", "d MMM yyyy", "d MMMM yyyy")
            .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    private val prefixes =
        listOf("streamed live on", "premiered on", "premiered", "published on", "uploaded on", "streamed live", "streamed", "released on", "released")

    private val relative = Regex("""(\d+)\s+(second|minute|hour|day)s?\s+ago""", RegexOption.IGNORE_CASE)

    private val displayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    /**
     * Parses what YouTube gives: an ISO date or date-time from the player's microformat, or the
     * watch page's English date line. A relative line ("3 days ago") is accepted only when it is
     * exact to the day; "7 months ago" is not a date, so it gives null.
     */
    fun parse(text: String?, today: LocalDate = LocalDate.now()): LocalDateTime? {
        val raw = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        parseIso(raw)?.let { return it }

        var line = raw.lowercase(Locale.ENGLISH)
        prefixes.firstOrNull { line.startsWith(it) }?.let { line = line.removePrefix(it).trim() }
        line = line.removePrefix("on ").trim()

        relative.find(line)?.let { match ->
            val n = match.groupValues[1].toLong()
            val days = when (match.groupValues[2].lowercase(Locale.ENGLISH)) {
                "day" -> n
                "hour" -> if (n < 24) 0 else n / 24
                else -> 0
            }
            return today.minusDays(days).atStartOfDay()
        }

        if (line.startsWith("today")) return today.atStartOfDay()
        if (line.startsWith("yesterday")) return today.minusDays(1).atStartOfDay()

        val absolute = capitalizeWords(line)
        for (format in absoluteFormats) {
            try {
                return LocalDate.parse(absolute, format).atStartOfDay()
            } catch (_: DateTimeParseException) {
            }
        }
        return null
    }

    private fun parseIso(text: String): LocalDateTime? {
        try {
            return OffsetDateTime.parse(text).toLocalDateTime()
        } catch (_: DateTimeParseException) {
        }
        try {
            return LocalDateTime.parse(text)
        } catch (_: DateTimeParseException) {
        }
        try {
            return LocalDate.parse(text).atStartOfDay()
        } catch (_: DateTimeParseException) {
        }
        return null
    }

    /** DateTimeFormatter wants "Dec", not "dec": capitalise each word of a lowercased line. */
    private fun capitalizeWords(text: String): String =
        text.split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

    /** "Released 14 Dec 2026 · 8 days ago". */
    fun label(date: LocalDate, today: LocalDate = LocalDate.now()): String =
        "Released ${date.format(displayFormat)} · ${ago(date, today)}"

    /** How long ago, to the day for the last two weeks and coarser after that. */
    fun ago(date: LocalDate, today: LocalDate = LocalDate.now()): String {
        val days = ChronoUnit.DAYS.between(date, today)
        if (days <= 0) return "today"
        if (days == 1L) return "yesterday"
        if (days < 14) return "$days days ago"
        val months = ChronoUnit.MONTHS.between(date, today)
        if (months < 2) return "${days / 7} weeks ago"
        if (months < 12) return "$months months ago"
        val years = ChronoUnit.YEARS.between(date, today)
        return if (years == 1L) "1 year ago" else "$years years ago"
    }
}
