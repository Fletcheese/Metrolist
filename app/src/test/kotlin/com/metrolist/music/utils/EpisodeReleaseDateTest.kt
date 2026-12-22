package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class EpisodeReleaseDateTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun day(text: String?) = EpisodeReleaseDate.parse(text, today)?.toLocalDate()

    @Test
    fun isoDateTimeKeepsThePublishersLocalDate() {
        // The live microformat date for D9nT1mSZ7Nw: late in the day in California is still the 21st.
        assertEquals(LocalDateTime.of(2026, 5, 21, 13, 32, 24), EpisodeReleaseDate.parse("2026-05-21T13:32:24-07:00", today))
        assertEquals(LocalDate.of(2026, 12, 14), day("2026-12-14T23:30:00-08:00"))
        assertEquals(LocalDate.of(2026, 12, 14), day("2026-12-14"))
    }

    @Test
    fun watchPageDateLines() {
        assertEquals(LocalDate.of(2026, 5, 21), day("Streamed live on May 21, 2026"))
        assertEquals(LocalDate.of(2026, 12, 14), day("Dec 14, 2026"))
        assertEquals(LocalDate.of(2026, 12, 14), day("Premiered Dec 14, 2026"))
        assertEquals(LocalDate.of(2026, 9, 3), day("Published on September 3, 2026"))
        assertEquals(LocalDate.of(2026, 12, 14), day("14 Dec 2026"))
    }

    @Test
    fun relativeLinesOnlyWhenExactToTheDay() {
        assertEquals(LocalDate.of(2026, 12, 21), day("1 day ago"))
        assertEquals(LocalDate.of(2026, 12, 19), day("Streamed 3 days ago"))
        assertEquals(today, day("5 hours ago"))
        assertEquals(today, day("Premiered 12 minutes ago"))
        assertNull(day("7 months ago"))
        assertNull(day("Streamed 2 weeks ago"))
    }

    @Test
    fun nothingUsableGivesNull() {
        assertNull(day(null))
        assertNull(day(""))
        assertNull(day("   "))
        assertNull(day("Scheduled for tomorrow"))
        assertNull(day("106,337 views"))
    }

    @Test
    fun labelReadsReleasedDateAndHowLongAgo() {
        assertEquals("Released 14 Dec 2026 · 8 days ago", EpisodeReleaseDate.label(LocalDate.of(2026, 12, 14), today))
        assertEquals("Released 22 Dec 2026 · today", EpisodeReleaseDate.label(today, today))
    }

    @Test
    fun agoGetsCoarserWithAge() {
        fun ago(date: LocalDate) = EpisodeReleaseDate.ago(date, today)
        assertEquals("today", ago(today.plusDays(1))) // a date ahead of the phone's clock
        assertEquals("yesterday", ago(today.minusDays(1)))
        assertEquals("13 days ago", ago(today.minusDays(13)))
        assertEquals("2 weeks ago", ago(today.minusDays(14)))
        assertEquals("7 weeks ago", ago(LocalDate.of(2026, 11, 1)))
        assertEquals("7 months ago", ago(LocalDate.of(2026, 5, 21)))
        assertEquals("1 year ago", ago(LocalDate.of(2025, 6, 1)))
        assertEquals("3 years ago", ago(LocalDate.of(2023, 12, 1)))
    }
}
